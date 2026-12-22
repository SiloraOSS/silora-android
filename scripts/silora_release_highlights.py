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
HEADING = re.compile(r"### [A-Za-z0-9][A-Za-z0-9 &()/,'’-]{0,63}")
# Keep the opt-in inside the reviewed bytes across local builds, cloud handoffs
# and retries. Only labeled bullets and optional extended headings are visible.
EXTENDED_HEADER = "<!-- silora:extended-highlights -->"
SHORT_MAX_BYTES = 2048
MAX_BYTES = 12 * 1024  # Up to three UTF-8 bytes per Discord UTF-16 unit.
EMBED_LIMIT = 4000


def parse(summary):
    lines = summary.replace("\r\n", "\n").split("\n")
    extended = lines[0] == EXTENDED_HEADER
    if extended:
        lines = lines[1:]
    entries = [line for line in lines if line]
    if not entries:
        raise ValueError("Add at least one verified release highlight.")
    for i, line in enumerate(entries):
        if BULLET.fullmatch(line):
            continue
        if extended and HEADING.fullmatch(line) and line == line.rstrip():
            if not entries[0].startswith("### ") or i + 1 == len(entries) or not BULLET.fullmatch(entries[i + 1]):
                raise ValueError("Start each section with a heading followed by at least one labeled bullet.")
            continue
        raise ValueError("Use one bullet per line ending in *(Silora)* or *(Silo upstream)*. "
                         "Only extended highlights support plain ### section headings.")
    return extended, entries


def markdown(entries):
    """Separate section headings from the surrounding Markdown lists."""
    return "\n".join(f"\n{line}\n" if line.startswith("### ") else line for line in entries).strip()


def embed_body(title, date, url, entries):
    downloads = url.replace("/releases/tag/", "/releases/download/", 1)
    footer = (f"[Phone and tablet APK]({downloads}/silora-phone.apk) · "
              f"[Android TV APK]({downloads}/silora-tv.apk) · "
              f"[Full release notes]({url})")
    notes = markdown(entries)
    if not notes.startswith("### "):
        title = f"📢 {title}"
        notes = f"### What changed\n\n{notes}"
    body = (f"## {title}\n{date} · Android phones, tablets, and TV\n\n"
            f"{notes}\n\n{footer}")
    units = len(body.encode("utf-16-le")) // 2
    if units > EMBED_LIMIT:
        raise ValueError("Shorten the release highlights to fit one Discord embed "
                         f"({units}/{EMBED_LIMIT} UTF-16 units).")
    return body + "\n"


def validate(data):
    if len(data) > MAX_BYTES:
        raise ValueError(f"Release highlights exceed {MAX_BYTES} UTF-8 bytes.")
    extended, entries = parse(data.decode("utf-8"))
    if not extended:
        if len(data) > SHORT_MAX_BYTES:
            raise ValueError(f"Release highlights exceed {SHORT_MAX_BYTES} UTF-8 bytes.")
        if len(entries) > 4:
            raise ValueError("Write one to four release highlights.")
    limit = 240 if extended else 120
    for line in entries:
        if line.startswith("### "):
            continue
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
                   "build-2099-12-31.235959.99999999999999999999", entries)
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
    return data


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("draft", type=Path, help="labeled bullets with optional extended ### headings")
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
