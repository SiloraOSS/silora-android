#!/usr/bin/env python3
"""Loopback-only, real-time MPEG-TS test feeds for Silora TV multiview."""

import argparse
import json
import select
import signal
import socket
import subprocess
import time
import xml.etree.ElementTree as ET
from contextlib import nullcontext, suppress
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from random import Random
from tempfile import TemporaryDirectory
from threading import Lock
from urllib.parse import parse_qs, urlsplit


# Simulate another device watching or stale provider state independently of
# the actual request counts. An absent number omits that field from user_info.
SCENARIOS = {
    "two": (2, 1), "full": (2, 2), "single": (1, 0), "three": (3, 2),
    "unknown": (None, None), "missing-active": (2, None), "stale-low": (2, 0),
    "slow": (2, 1), "timeout": (2, 1), "rejected": (2, 1), "auth-fail": (2, 1), "server-error": (2, 1),
    "slow-tune": (2, 1), "fail-tune": (2, 1), "four": (4, 1),
}
STATIONS = {
    "1": ("Trail Sports", "Sports", "A new season of endurance racing in the high desert.",
          ("Red Canyon Ultra", "Run the Ridge", "Trail Report", "Western Cup")),
    "2": ("Atlas Nature", "Documentary", "Explore hidden lakes and the peaks above the tree line.",
          ("Alpine Lakes", "Above the Clouds", "The Silent Forest", "Wild Rivers")),
    "3": ("Sky Weather", "Weather", "Tonight's viewing conditions and a look at the week ahead.",
          ("Night Sky Forecast", "Weather Watch", "Storm Tracker", "The Week Ahead")),
    "4": ("Coast Travel", "Travel", "Discover the islands and sail the turquoise coast.",
          ("Island Hopping", "The Trade Winds", "Sail Away", "Secret Shores")),
}
# Reused stream ids and one identical name, but a different feed order on Harbor.
HARBOR = {
    "1": ("Trail Sports", "Sports", "Watch a coastal sailing regatta.",
          ("Ocean Challenge", "Coastal Cup", "Open Water", "Race Day")),
    "2": ("Island Forecast", *STATIONS["3"][1:]),
    "3": ("Alpine North", *STATIONS["2"][1:]),
    "4": ("Valley Guide", *STATIONS["1"][1:]),
}
# Explicit league and opponent pairs let Sports Guide discover both games
# from the local guide alone, with channels 1 and 2 already playing.
SPORTS = {
    "3": ("NFL: San Francisco 49ers @ Seattle Seahawks", "Football from Seattle."),
    "4": ("NBA: Philadelphia 76ers vs Boston Celtics", "Basketball from Boston."),
}
CHANNELS = {"/a.ts": "a", "/b.ts": "b"}
for stream, channel in enumerate("abcd", 1):
    CHANNELS[f"/live/local/local/{stream}.ts"] = channel
for stream, channel in enumerate("dcba", 1):
    CHANNELS[f"/live/harbor/local/{stream}.ts"] = channel


def listings(stream, stations, sports=False):
    _, genre, description, titles = stations[stream]
    hour = int(time.time()) // 3600 * 3600
    for offset in range(-1, 7):
        start = hour + offset * 3600
        row = {"start_timestamp": start, "stop_timestamp": start + 3600,
               "title": titles[offset % len(titles)], "description": description, "category": genre}
        if sports and offset == 0 and stream in SPORTS:
            row["title"], row["description"] = SPORTS[stream]
            row["category"] = "Sports"
        yield row


def xmltv(stations, sports=False):
    def stamp(seconds):
        return time.strftime("%Y%m%d%H%M%S +0000", time.gmtime(seconds))

    root = ET.Element("tv")
    for stream, (name, *_) in stations.items():
        channel = ET.SubElement(root, "channel", id=f"local.{stream}")
        ET.SubElement(channel, "display-name").text = name
    for stream in stations:
        for row in listings(stream, stations, sports):
            show = ET.SubElement(root, "programme", channel=f"local.{stream}",
                                 start=stamp(row["start_timestamp"]), stop=stamp(row["stop_timestamp"]))
            for tag, key in (("title", "title"), ("desc", "description"), ("category", "category")):
                ET.SubElement(show, tag).text = row[key]
    return ET.tostring(root, encoding="utf-8", xml_declaration=True)


def landscape(channel):
    """Original loopback scenery for clean captures. FFmpeg renders it once and pans slowly."""
    rng = Random(channel)
    art = ['<svg xmlns="http://www.w3.org/2000/svg" width="2160" height="1215" viewBox="0 0 1200 675">']

    def gradient(name, *colors):
        art.append(f'<linearGradient id="{name}" x2="0" y2="1">')
        for i, color in enumerate(colors):
            art.append(f'<stop offset="{i / (len(colors) - 1)}" stop-color="#{color}"/>')
        art.append('</linearGradient>')
        return f'url(#{name})'

    def path(fill, shape):
        art.append(f'<path fill="{fill}" d="M{shape}Z"/>')

    def disk(x, y, r, color):
        art.append(f'<circle cx="{x}" cy="{y}" r="{r}" fill="{color}"/>')

    if channel == "a":
        sky = gradient("sky", "8e4371", "fe8464", "ffd590", "ffb06a")
        path(sky, "0 0H1200V675H0")
        disk(734, 279, 106, "#fff1ac")
        path("#f79664", "0 320L119 240 268 309 330 290 497 337 555 327 777 360 929 293 1200 345V675H0")
        path("#dc6451", "0 376L482 385 567 360 592 301 603 295 607 264 627 264 635 327 673 358 "
             "727 371 795 355 810 286 828 272 835 251 928 251 936 287 955 292 969 338 1200 356V675H0")
        path("#a23c4a", "0 222L105 230 119 261 137 261 158 320 250 349 287 304 298 193 319 185 "
             "326 154 368 154 372 211 395 212 418 336 545 389 657 416 1200 405V675H0")
        path("#722e47", "0 398Q469 430 772 403L937 356 1007 292 1033 100 1082 100 1093 149 1200 137V675H0")
        path("#ffbc78", "687 404C350 485 1118 437 643 563L852 609C1131 422 423 482 687 404")
        path("#4a2342", "0 357Q144 337 304 438L743 528 434 617 0 605")
        path("#241932", "0 466L164 482 201 505 245 505 339 560 534 580Q808 608 1200 427V675H0")
        for x, y, scale in ((134, 497, 1.8), (258, 544, 0.9), (1068, 534, 1.2)):
            art.append(f'<g transform="translate({x} {y}) scale({scale})">')
            path("#241932", "-5 0V-39Q-26 -39 -26 -55V-78H-18V-56Q-18 -47 -5 -47V-99"
                 "Q0 -108 5 -99V-60Q17 -60 17 -68V-90H25V-68Q25 -52 5 -52V0")
            art.append('</g>')
        for x, y in ((455, 145), (505, 129), (546, 156), (568, 131), (599, 109)):
            path("#622a46", f"{x} {y}q8 -4 16 2q6 -9 17 -8q-12 5 -16 14q-8 -7 -17 -8")
    elif channel == "d":
        path(gradient("sky", "40acc2", "ffe8b6", "fff194"), "0 0H1200V675H0")
        disk(348, 220, 73, "#ffffd5")
        path("#61b4a1", "0 164L161 256 195 248 347 319 466 312 582 368 811 357 952 303 1200 327V430H0")
        path("#228682", "0 248L136 310 204 309 246 335 329 332 536 387 834 353 960 320 1022 241 1200 169V430H0")
        path(gradient("sea", "26c3ba", "02838a", "033451"), "0 378H1200V675H0")
        for _ in range(190):
            x, y = rng.randrange(1200), rng.randrange(380, 675)
            art.append(f'<rect x="{x}" y="{y}" width="{rng.randrange(5, 92)}" height="2" fill="#fff" opacity=".24"/>')
        path("#153745", "546 439Q664 446 807 429L778 465H586")
        path("#faad52", "550 444Q666 451 800 435L791 444Q663 458 564 453")
        path("#163748", "695 151H700V444H695")
        path("#fff9e8", "690 159V423H543Q631 311 690 159")
        path("#ffc569", "705 195Q797 316 799 416L705 421")
        path("#f27355", "705 270Q756 336 778 417L705 421")
        path("#0a3945", "0 391L158 427 211 498 279 532 420 600 754 675H0")
        path("#082438", "0 457L270 585 337 637 522 675H0")
        for x, y in ((490, 146), (544, 125), (577, 173), (859, 159)):
            path("#225562", f"{x} {y}q8 -4 16 2q6 -9 17 -8q-12 5 -16 14q-8 -7 -17 -8")
    else:
        night = channel == "c"
        sky = gradient("sky", *("15133f", "745399", "ffa796") if night else ("04628c", "74dcf2", "fffad4"))
        path(sky, "0 0H1200V675H0")
        if night:
            for _ in range(260):
                disk(rng.randrange(1200), rng.randrange(310), rng.choice((1, 2)), "#f9ecdb")
        disk(300, 175, 53, "#fff9e0")
        path("#564276" if night else "#5ca4be", "0 205L256 346 391 252 567 309 952 186 1200 335V675H0")
        path("#30275d" if night else "#1c638b", "0 357L308 399 601 169 642 193 762 83 836 189 "
             "868 195 1030 330 1200 360V675H0")
        path("#9e82bc" if night else "#b4e2ea", "288 416L601 169 540 279 630 218 762 83 719 202 "
             "692 212 699 237 577 347 646 310 477 412")
        path("#f2cee5" if night else "#fffef6", "477 267L601 169 642 193 762 83 836 189 868 195 "
             "936 253 828 210 779 158 791 196 760 154 682 240 692 203 633 248 591 212 552 254 564 225")
        pine = "#201e45" if night else "#0b4960"
        path(pine, "0 211L219 307 292 365 515 418 684 394 766 362 917 340 1080 207 1200 158V450H0")
        lake = gradient("lake", *("af77ab", "4a3879", "231e49") if night else ("96e6ea", "13abae", "025679"))
        path(lake, "0 423H1200V675H0")
        for _ in range(180):
            x, y = rng.randrange(1200), rng.randrange(426, 665)
            art.append(f'<rect x="{x}" y="{y}" width="{rng.randrange(5, 90)}" height="2" fill="#fff" opacity=".22"/>')
        path("#131834" if night else "#053448", "0 456L486 522 219 538 120 589 665 675H0")
        for _ in range(86):
            x = rng.randrange(415)
            y = 475 + x // 8
            h = rng.randrange(40, 320) * (450 - x) // 450
            art.append(f'<g transform="translate({x} {y}) scale({h / 100})">')
            path("#131834" if night else "#053448", "0 -100L-11 -65 -5 -68 -15 -42 -9 -45 -21 -12 "
                 "-2 -16 -2 0 2 0 2 -16 21 -12 9 -45 15 -42 5 -68 11 -65")
            art.append('</g>')
    return "".join(art) + "</svg>"


def encoder(channel, codec, scene=None):
    if channel == "a":
        size, fps, color, tone = "1920x1080", 30, "0x163966", 440
    elif channel == "b":
        size, fps, color, tone = "1280x720", 60, "0x682450", 660
    elif channel == "c":
        size, fps, color, tone = "1280x720", 30, "0x493684", 550
    else:
        size, fps, color, tone = "1280x720", 30, "0x006861", 330
    label = f"{channel.upper()}  {codec.upper()}  %{{pts\\:hms}}"
    overlay = (
        f"drawbox=x=0:y=ih*0.4:w=iw:h=ih*0.2:color={color}:t=fill,"
        f"drawtext=font=monospace:text='{label}':fontcolor=white:fontsize=h/12:"
        "x=(w-tw)/2:y=(h-th)/2"
    )
    video = ["-re", "-f", "lavfi", "-i", f"testsrc2=size={size}:rate={fps}"]
    if scene:
        video = ["-framerate", str(fps), "-i", str(scene)]
        overlay = (
            f"scale={2160 if channel == 'a' else 1440}:-2,format=yuv420p,loop=loop=-1:size=1,"
            f"crop={size.replace('x', ':')}:(iw-ow)/2*(1+sin(t/9)):(ih-oh)/2,realtime"
        )
    # The sine source peaks at -18 dBFS before attenuation.
    return [
        "ffmpeg", "-nostdin", "-loglevel", "error",
        *video,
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
        self.codecs = {"a": args.a, "b": args.b, "c": args.b, "d": args.b}
        self.scenes = {}
        self.scenario = args.scenario
        self.sports = args.sports
        self.lock = Lock()
        self.active = {}
        self.stalled = set()
        self.opens = self.peak = 0

    def event(self, action, number, channel, detail=""):
        print(f"{time.monotonic():.3f} {action} id={number} channel={channel} "
              f"codec={self.codecs[channel]} active={len(self.active)} "
              f"peak={self.peak} opens={self.opens}{detail}", flush=True)

    def drop(self, channel=None):
        with self.lock:
            for name, connection, _ in self.active.values():
                if channel is None or channel == name:
                    with suppress(OSError):
                        connection.shutdown(socket.SHUT_RDWR)


class Request(BaseHTTPRequestHandler):
    timeout = 10

    def log_message(self, *args):
        pass

    def respond(self, body, content_type="application/json"):
        self.send_response(200)
        self.send_header("Content-Type", content_type)
        self.send_header("Content-Length", str(len(body)))
        self.send_header("Cache-Control", "no-store")
        self.end_headers()
        self.wfile.write(body)

    def provider(self):
        path = urlsplit(self.path)
        query = parse_qs(path.query, keep_blank_values=True)
        user = query.pop("username", None)
        if user not in (["local"], ["harbor"]) or query.pop("password", None) != ["local"]:
            self.send_error(403)
            return
        stations = HARBOR if user == ["harbor"] else STATIONS
        sports = self.server.sports and user == ["local"]
        if path.path == "/xmltv.php" and not query:
            self.respond(xmltv(stations, sports), "application/xml")
        elif not query:
            self.account(user[0])
        elif query == {"action": ["get_live_categories"]}:
            self.respond(json.dumps([{"category_id": "1", "category_name": "Outdoors"}]).encode())
        elif query.get("action") == ["get_live_streams"] and query.get("category_id", ["1"]) == ["1"]:
            self.respond(json.dumps([{"stream_id": stream, "name": station[0], "category_id": "1",
                                      "epg_channel_id": f"local.{stream}"}
                                     for stream, station in stations.items()]).encode())
        elif query.get("action") == ["get_simple_data_table"] and query.get("stream_id", [""])[0] in stations:
            rows = listings(query["stream_id"][0], stations, sports)
            self.respond(json.dumps({"epg_listings": list(rows)}).encode())
        else:
            self.send_error(403)

    def account(self, user):
        with self.server.lock:
            scenario = "two" if user == "harbor" else self.server.scenario
            active_here = sum(owner == user for _, _, owner in self.server.active.values())
        print(f"{time.monotonic():.3f} account scenario={scenario} source={user}", flush=True)
        if scenario == "server-error":
            self.send_error(503)
            return
        # These GETs have no body. A readable socket during the delay means
        # the client left, so do not start more work for a cancelled request.
        delay = {"slow": 12, "timeout": 25}.get(scenario)
        if delay and select.select([self.connection], [], [], delay)[0]:
            return
        limit, active = SCENARIOS[scenario]
        if scenario == "four" or user == "harbor":
            active = active_here
        info = {"auth": int(scenario != "auth-fail"), "allowed_output_formats": ["ts"],
                "status": "Expired" if scenario == "rejected" else "Active"}
        if limit is not None:
            info["max_connections"] = str(limit)
        if active is not None:
            info["active_cons"] = str(active)
        self.respond(json.dumps({"user_info": info}).encode())

    def do_GET(self):
        if self.path.startswith("/mirror/"):
            self.path = self.path[len("/mirror"):]
        if self.path.startswith(("/player_api.php?", "/xmltv.php?")):
            self.provider()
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
        if self.path in ("/drop-a", "/drop-b", "/drop-c", "/drop-d"):
            self.server.drop(self.path[-1])
            self.send_response(204)
            self.end_headers()
            return
        if self.path in ("/stall-a", "/stall-b", "/stall-c", "/stall-d"):
            with self.server.lock:
                for number, (name, _, _) in self.server.active.items():
                    if name == self.path[-1]:
                        self.server.stalled.add(number)
            self.send_response(204)
            self.end_headers()
            return
        channel = CHANNELS.get(self.path)
        if channel is None:
            self.send_error(404)
            return
        server = self.server
        user = "harbor" if self.path.startswith("/live/harbor/") else "local"
        with server.lock:
            scenario = server.scenario if self.path.startswith("/live/local/") else "two"
            server.opens += 1
            number = server.opens
            server.active[number] = (channel, self.connection, user)
            server.peak = max(server.peak, len(server.active))
            server.event("open", number, channel, f" source={user}")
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
            command = encoder(channel, server.codecs[channel], server.scenes.get(channel))
            with subprocess.Popen(command, stdout=subprocess.PIPE) as proc:
                try:
                    while packet := proc.stdout.read(188 * 64):
                        with server.lock:
                            if number in server.stalled:
                                server.event("stall", number, channel, f" bytes={sent}")
                                break
                        self.wfile.write(packet)
                        sent += len(packet)
                    else:
                        return
                finally:
                    proc.kill()
            # Hold the body open without sending any more bytes. These GETs
            # have no body, so readability signals a disconnect or /drop.
            select.select([self.connection], [], [])
        except (ConnectionError, TimeoutError):
            pass
        finally:
            with server.lock:
                server.stalled.discard(number)
                del server.active[number]
                server.event("close", number, channel,
                             f" seconds={time.monotonic() - started:.3f} bytes={sent} status={status}")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--port", type=int, default=18761)
    parser.add_argument("--scenario", choices=SCENARIOS, default="two")
    parser.add_argument("--a", choices=("aac", "ac3"), default="ac3")
    parser.add_argument("--b", choices=("aac", "ac3"), default="aac")
    parser.add_argument("--showcase", action="store_true", help="Pan over original scenery (requires FFmpeg librsvg)")
    parser.add_argument("--sports", action="store_true", help="Show two current local games on channels 3 and 4")
    signal.signal(signal.SIGTERM, signal.default_int_handler)
    args = parser.parse_args()
    with (TemporaryDirectory() if args.showcase else nullcontext()) as folder, Feeds(args) as feeds:
        if folder:
            for channel in feeds.codecs:
                scene = Path(folder) / f"{channel}.svg"
                scene.write_text(landscape(channel))
                feeds.scenes[channel] = scene
        print(f"Listening on {feeds.server_address} {feeds.codecs}", flush=True)
        try:
            feeds.serve_forever()
        except KeyboardInterrupt:
            feeds.drop()
