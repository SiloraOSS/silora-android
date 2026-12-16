#!/usr/bin/env python3
"""Loopback-only, real-time MPEG-TS test feeds for Silora TV multiview."""

import argparse
import signal
import socket
import subprocess
import time
from contextlib import suppress
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from threading import Lock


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
        self.codecs = {"a": args.a, "b": args.b}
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

    def do_GET(self):
        if self.path == "/drop-b":
            self.server.drop("b")
            self.send_response(204)
            self.end_headers()
            return
        if self.path not in ("/a.ts", "/b.ts"):
            self.send_error(404)
            return
        if self.headers.get("Range", "bytes=0-") != "bytes=0-":
            self.send_error(416)
            return
        server = self.server
        channel = self.path[1]
        with server.lock:
            server.opens += 1
            number = server.opens
            server.active[number] = (channel, self.connection)
            server.peak = max(server.peak, len(server.active))
            server.event("open", number, channel)
        started, sent = time.monotonic(), 0
        try:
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
                server.event("close", number, channel, f" seconds={time.monotonic() - started:.3f} bytes={sent}")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--port", type=int, default=18761)
    parser.add_argument("--a", choices=("aac", "ac3"), default="ac3")
    parser.add_argument("--b", choices=("aac", "ac3"), default="aac")
    signal.signal(signal.SIGTERM, signal.default_int_handler)
    with Feeds(parser.parse_args()) as feeds:
        print(f"Listening on {feeds.server_address} {feeds.codecs}", flush=True)
        try:
            feeds.serve_forever()
        except KeyboardInterrupt:
            feeds.drop()
