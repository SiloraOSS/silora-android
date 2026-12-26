#!/usr/bin/env python3
"""DVR standby fixture. Serve live, video-only MPEG-TS with UTC and elapsed clocks.

Run on a trusted LAN with FFmpeg (libx264 and drawtext):
    python3 scripts/dvr-standby-feed.py --bind LAN_IP --port 18768 > /tmp/dvr-feed.log
Each GET /live.ts starts a fresh clock. Compare offline first and last frames
with the JSON log. The byte count measures what the server sent.
"""

import argparse
import json
import shutil
import signal
import subprocess
from datetime import datetime, timezone
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from itertools import count
from threading import Event, Lock
from time import monotonic


FEED = [
    "ffmpeg", "-nostdin", "-loglevel", "error", "-re",
    "-f", "lavfi", "-i", "testsrc2=size=640x360:rate=10",
    "-vf", "drawbox=x=0:y=122:w=iw:h=116:c=black:t=fill,"
           "drawtext=text='UTC %{gmtime}':fontcolor=white:fontsize=32:x=(w-tw)/2:y=138,"
           r"drawtext=text='Elapsed %{pts\:hms}':fontcolor=white:fontsize=30:x=(w-tw)/2:y=188",
    "-an", "-c:v", "libx264", "-threads", "1", "-preset", "veryfast", "-tune", "zerolatency",
    "-g", "10", "-b:v", "320k", "-maxrate", "320k", "-bufsize", "320k",
    "-muxdelay", "0", "-flush_packets", "1", "-f", "mpegts", "pipe:1",
]
stopping = Event()
log_lock = Lock()
requests = count(1)


def log(event, **fields):
    now = datetime.now(timezone.utc).isoformat(timespec="milliseconds")
    with log_lock:
        print(json.dumps(dict(utc=now, event=event, **fields)), flush=True)


class Feed(BaseHTTPRequestHandler):
    timeout = 5

    def do_GET(self):
        if self.path != "/live.ts":
            self.send_error(404)
            return
        if self.headers.get("Range") not in (None, "bytes=0-"):
            self.send_error(416)
            return

        self.send_response(200)
        self.send_header("Content-Type", "video/mp2t")
        self.send_header("Cache-Control", "no-store")
        self.send_header("Accept-Ranges", "none")
        self.end_headers()

        request = next(requests)
        start = monotonic()
        sent = 0
        log("start", id=request, client=self.client_address[0])
        with subprocess.Popen(FEED, stdout=subprocess.PIPE) as encoder:
            try:
                while not stopping.is_set():
                    chunk = encoder.stdout.read1(188 * 64)
                    if not chunk:
                        log("encoder_exit", id=request, status=encoder.wait())
                        break
                    self.wfile.write(chunk)
                    if not sent:
                        log("first_bytes", id=request)
                    sent += len(chunk)
            except (ConnectionError, TimeoutError) as exc:
                log("disconnect", id=request, reason=type(exc).__name__)
            finally:
                encoder.kill()
                log("end", id=request, bytes=sent, seconds=round(monotonic() - start, 3))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--bind", default="127.0.0.1")
    parser.add_argument("--port", type=int, default=18768)
    args = parser.parse_args()
    if not shutil.which("ffmpeg"):
        parser.error("FFmpeg must be on PATH")
    signal.signal(signal.SIGTERM, signal.default_int_handler)
    with ThreadingHTTPServer((args.bind, args.port), Feed) as server:
        server.daemon_threads = False
        log("listening", url=f"http://{args.bind}:{server.server_port}/live.ts")
        try:
            server.serve_forever()
        except KeyboardInterrupt:
            stopping.set()


if __name__ == "__main__":
    main()
