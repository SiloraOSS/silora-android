#!/usr/bin/env python3
"""Loopback-only, real-time MPEG-TS test feeds for Silora TV multiview."""

import argparse
import json
import select
import signal
import socket
import subprocess
import time
from contextlib import suppress
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from threading import Lock
from urllib.parse import parse_qs, urlsplit


# Simulate another device watching or stale provider state independently of
# the actual request counts. An absent number omits that field from user_info.
SCENARIOS = {
    "two": (2, 1), "full": (2, 2), "single": (1, 0), "three": (3, 2),
    "unknown": (None, None), "missing-active": (2, None), "stale-low": (2, 0),
    "slow": (2, 1), "rejected": (2, 1), "auth-fail": (2, 1), "server-error": (2, 1),
    "slow-tune": (2, 1), "fail-tune": (2, 1),
}
CHANNELS = {"/a.ts": "a", "/b.ts": "b", "/live/local/local/1.ts": "a",
            "/live/local/local/2.ts": "b", "/live/local/local/3.ts": "c"}


def encoder(channel, codec):
    if channel == "a":
        size, fps, color, tone = "1920x1080", 30, "0x163966", 440
    else:
        size, fps, color, tone = "1280x720", 60, "0x682450", 660
    label = f"{channel.upper()}  {codec.upper()}  %{{pts\\:hms}}"
    overlay = (
        f"drawbox=x=0:y=ih*0.4:w=iw:h=ih*0.2:color={color}:t=fill,"
        f"drawtext=font=monospace:text='{label}':fontcolor=white:fontsize=h/12:"
        "x=(w-tw)/2:y=(h-th)/2"
    )
    # The sine source peaks at -18 dBFS before attenuation.
    return [
        "ffmpeg", "-nostdin", "-loglevel", "error",
        "-re", "-f", "lavfi", "-i", f"testsrc2=size={size}:rate={fps}",
        "-f", "lavfi", "-i", f"sine=frequency={tone}:sample_rate=48000",
        "-vf", overlay, "-c:v", "libx264", "-preset", "ultrafast",
        "-tune", "zerolatency", "-threads", "3", "-g", str(fps), "-b:v", "4M",
        "-af", "volume=-30dB", "-c:a", codec,
        "-channel_layout", "5.1" if codec == "ac3" else "stereo",
        "-b:a", "384k" if codec == "ac3" else "128k",
        "-muxdelay", "0", "-f", "mpegts", "pipe:1",
    ]


class Feeds(ThreadingHTTPServer):
    daemon_threads = False  # Wait for encoders to exit before returning.

    def __init__(self, args):
        super().__init__(("127.0.0.1", args.port), Request)
        self.codecs = {"a": args.a, "b": args.b, "c": args.b}
        self.scenario = args.scenario
        self.lock = Lock()
        self.active = {}
        self.opens = self.peak = 0

    def event(self, action, number, channel, detail=""):
        print(f"{time.monotonic():.3f} {action} id={number} channel={channel} "
              f"codec={self.codecs[channel]} active={len(self.active)} "
              f"peak={self.peak} opens={self.opens}{detail}", flush=True)

    def drop(self, channel=None):
        with self.lock:
            for name, connection in self.active.values():
                if channel is None or channel == name:
                    with suppress(OSError):
                        connection.shutdown(socket.SHUT_RDWR)


class Request(BaseHTTPRequestHandler):
    timeout = 10

    def log_message(self, *args):
        pass

    def account(self):
        if parse_qs(urlsplit(self.path).query, keep_blank_values=True) != {
            "username": ["local"], "password": ["local"]
        }:
            self.send_error(403)
            return
        with self.server.lock:
            scenario = self.server.scenario
        print(f"{time.monotonic():.3f} account scenario={scenario}", flush=True)
        if scenario == "server-error":
            self.send_error(503)
            return
        # These GETs have no body. A readable socket during the delay means
        # the client left, so do not start more work for a cancelled request.
        if scenario == "slow" and select.select([self.connection], [], [], 7)[0]:
            return
        limit, active = SCENARIOS[scenario]
        info = {"auth": int(scenario != "auth-fail"), "allowed_output_formats": ["ts"],
                "status": "Expired" if scenario == "rejected" else "Active"}
        if limit is not None:
            info["max_connections"] = str(limit)
        if active is not None:
            info["active_cons"] = str(active)
        body = json.dumps({"user_info": info}).encode()
        self.send_response(200)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(body)))
        self.send_header("Cache-Control", "no-store")
        self.end_headers()
        self.wfile.write(body)

    def do_GET(self):
        if self.path.startswith("/player_api.php?"):
            self.account()
            return
        if self.path.startswith("/scenario/"):
            name = self.path[len("/scenario/"):]
            if name not in SCENARIOS:
                self.send_error(404)
                return
            with self.server.lock:
                self.server.scenario = name
            print(f"{time.monotonic():.3f} scenario={name}", flush=True)
            self.send_response(204)
            self.end_headers()
            return
        if self.path in ("/drop-a", "/drop-b"):
            self.server.drop(self.path[-1])
            self.send_response(204)
            self.end_headers()
            return
        channel = CHANNELS.get(self.path)
        if channel is None:
            self.send_error(404)
            return
        server = self.server
        with server.lock:
            scenario = server.scenario if self.path.startswith("/live/") else "two"
            server.opens += 1
            number = server.opens
            server.active[number] = (channel, self.connection)
            server.peak = max(server.peak, len(server.active))
            server.event("open", number, channel)
        started, sent, status = time.monotonic(), 0, 200
        try:
            if self.headers.get("Range", "bytes=0-") != "bytes=0-":
                status = 416
                self.send_error(status)
                return
            if channel != "a" and scenario == "fail-tune":
                status = 503
                self.send_error(status)
                return
            if channel == "b" and scenario == "slow-tune" and select.select([self.connection], [], [], 3)[0]:
                status = "cancelled"
                return
            self.send_response(200)
            self.send_header("Content-Type", "video/mp2t")
            self.send_header("Cache-Control", "no-store")
            self.end_headers()
            with subprocess.Popen(encoder(channel, server.codecs[channel]), stdout=subprocess.PIPE) as proc:
                try:
                    while packet := proc.stdout.read(188 * 64):
                        self.wfile.write(packet)
                        sent += len(packet)
                finally:
                    proc.kill()
        except (ConnectionError, TimeoutError):
            pass
        finally:
            with server.lock:
                del server.active[number]
                server.event("close", number, channel,
                             f" seconds={time.monotonic() - started:.3f} bytes={sent} status={status}")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--port", type=int, default=18761)
    parser.add_argument("--scenario", choices=SCENARIOS, default="two")
    parser.add_argument("--a", choices=("aac", "ac3"), default="ac3")
    parser.add_argument("--b", choices=("aac", "ac3"), default="aac")
    signal.signal(signal.SIGTERM, signal.default_int_handler)
    with Feeds(parser.parse_args()) as feeds:
        print(f"Listening on {feeds.server_address} {feeds.codecs}", flush=True)
        try:
            feeds.serve_forever()
        except KeyboardInterrupt:
            feeds.drop()
