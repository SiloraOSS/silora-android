"""Prepare and validate the single What Changed file for both APKs and Discord."""

import argparse
import base64
import hashlib
import os
from pathlib import Path
import re
from zipfile import BadZipFile, ZipFile


ASSET = "silora-release-highlights.md"
BULLET = re.compile(r"- (.+) \*\((?:Silora|Silo upstream)\)\*")
# Keep the opt-in inside the reviewed bytes across local builds, cloud handoffs
# and retries. Android reads only "- " lines. Discord omits this line too.
EXTENDED_HEADER = "<!-- silora:extended-highlights -->"
SHORT_MAX_BYTES = 2048
MAX_BYTES = 12 * 1024  # Up to three UTF-8 bytes per Discord UTF-16 unit.
EMBED_LIMIT = 4000


def parse(summary):
    lines = summary.replace("\r\n", "\n").split("\n")
    extended = lines[0] == EXTENDED_HEADER
    if extended:
        lines = lines[1:]
    bullets = [line for line in lines if line]
    if not bullets:
        raise ValueError("Add at least one verified release highlight.")
    if not all(BULLET.fullmatch(line) for line in bullets):
        raise ValueError("Use one bullet per line ending in *(Silora)* or *(Silo upstream)*.")
    return extended, bullets


def embed_body(title, date, url, bullets):
    downloads = url.replace("/releases/tag/", "/releases/download/", 1)
    footer = (f"[Phone and tablet APK]({downloads}/silora-phone.apk) · "
              f"[Android TV APK]({downloads}/silora-tv.apk) · "
              f"[Full release notes]({url})")
    notes = "\n".join(bullets)
    body = (f"## 📢 {title}\n{date} · Android phones, tablets, and TV\n\n"
            f"### What changed\n\n{notes}\n\n{footer}")
    units = len(body.encode("utf-16-le")) // 2
    if units > EMBED_LIMIT:
        raise ValueError("Shorten the release highlights to fit one Discord embed "
                         f"({units}/{EMBED_LIMIT} UTF-16 units).")
    return body + "\n"


def validate(data):
    if len(data) > MAX_BYTES:
        raise ValueError(f"Release highlights exceed {MAX_BYTES} UTF-8 bytes.")
    extended, bullets = parse(data.decode("utf-8"))
    if not extended:
        if len(data) > SHORT_MAX_BYTES:
            raise ValueError(f"Release highlights exceed {SHORT_MAX_BYTES} UTF-8 bytes.")
        if len(bullets) > 4:
            raise ValueError("Write one to four release highlights.")
    limit = 240 if extended else 120
    for line in bullets:
        text = BULLET.fullmatch(line)[1]
        if len(text) > limit or text != text.strip():
            raise ValueError(f"Use up to {limit} characters per highlight before its origin label.")
        if not text.isprintable():
            raise ValueError("Release highlights must use printable text.")
    if extended:
        # The final Pacific date and GitHub run ID are unknown before building.
        # Reserve a 96-unit title and a 20-digit suffix for either release route.
        embed_body("X" * 96, "Dec 31, 2099",
                   "https://github.com/SiloraOSS/silora-android/releases/tag/"
                   "build-2099-12-31.235959.99999999999999999999", bullets)
    return hashlib.sha256(data).hexdigest()


def stage(data, directory):
    digest = validate(data)
    directory.mkdir(parents=True, exist_ok=True)
    (directory / ASSET).write_bytes(data)
    return digest


def decode(encoded, expected):
    if not encoded and not expected:
        return None
    if len(encoded) > 4 * ((MAX_BYTES + 2) // 3):
        raise ValueError("Encoded release highlights exceed the input limit.")
    data = base64.b64decode(encoded, validate=True)
    if validate(data) != expected:
        raise ValueError("Release highlights do not match the supplied SHA-256.")
    return data


def verify(apk, expected):
    try:
        with ZipFile(apk) as archive:
            data = archive.read(f"assets/{ASSET}")
    except (BadZipFile, KeyError) as error:
        raise ValueError(f"{apk.name}: Missing the bundled release highlights.") from error
    if validate(data) != expected:
        raise ValueError(f"{apk.name}: Bundled release highlights differ from the reviewed summary.")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("draft", type=Path, help="plain labeled bullet lines")
    parser.add_argument("--extended-highlights", action="store_true",
                        help="allow longer notes within the single Discord embed budget")
    parser.add_argument("--output", type=Path, required=True, help="new private file to review and bundle")
    args = parser.parse_args()
    try:
        data = args.draft.read_bytes()
        if data.startswith(EXTENDED_HEADER.encode()):
            raise ValueError("Use a plain bullet list as the draft.")
        if args.extended_highlights:
            data = (EXTENDED_HEADER + "\n").encode() + data
        digest = validate(data)
        os.umask(0o077)
        with args.output.open("xb") as output:
            output.write(data)
        print(f"SHA-256 {digest}")
        print("\n".join(parse(data.decode("utf-8"))[1]))
    except (ValueError, OSError) as error:
        parser.exit(1, f"{error}\n")
