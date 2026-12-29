#!/usr/bin/env python3
"""Puts a new Driftwood Setup into an existing Driftwood Shell key file and leaves its firmware as it is.

The firmware is what a car's USB port talks to, and only a real car can test it. A new Setup alone is no reason to ship
new firmware: this keeps every byte of the firmware that works and changes only the two addresses that say where the app
starts and ends. The app goes behind the firmware; the old one's place is blanked.

    python3 swap_app.py <working key .uf2> <new NovaSetup.apk> <new key .uf2>
"""
import struct
import sys
from pathlib import Path

PAGE, FLASH = 256, 2 * 1024 * 1024


def read(path):
    raw, blocks, family = Path(path).read_bytes(), {}, 0
    for i in range(0, len(raw), 512):
        m0, m1, _, addr, size, _, _, family = struct.unpack_from("<8I", raw, i)
        if (m0, m1, size) != (0x0A324655, 0x9E5D5157, PAGE) or struct.unpack_from("<I", raw, i + 508)[0] != 0x0AB16F30:
            sys.exit(f"{path}: block {i // 512} isn't a UF2 block")
        blocks[addr] = raw[i + 32:i + 32 + PAGE]
    base = min(blocks)
    if sorted(blocks) != list(range(base, base + PAGE * len(blocks), PAGE)):
        sys.exit(f"{path}: has gaps")
    return base, b"".join(blocks[a] for a in sorted(blocks)), family


def app(img):
    """Where the app lies: a .apk is a zip, from its first local header to its end record."""
    start, last = img.find(b"PK\x03\x04"), img.rfind(b"PK\x05\x06")
    if start < 0 or last < 0:
        sys.exit("no app in the key file")
    return start, last + 22 + struct.unpack_from("<H", img, last + 20)[0]


def swap(base, img, apk):
    start, end = app(img)
    # the firmware loads both addresses from one pool: the start, then the end (main.c: apk_start, apk_end)
    pair = struct.pack("<II", base + start, base + end)
    if img.count(pair) != 1 or img.find(pair) % 4 or start <= img.find(pair) < end:
        sys.exit("the firmware doesn't say where its app is in the one way this knows")
    out = bytearray(img)
    out[start:end] = b"\xff" * (end - start)
    out += b"\xff" * (-len(out) % PAGE)
    at = len(out)
    out += apk + b"\xff" * (-len(apk) % PAGE)
    if len(out) > FLASH:
        sys.exit("too big for the board")
    struct.pack_into("<II", out, img.find(pair), base + at, base + at + len(apk))
    return bytes(out)


def write(path, base, img, family):
    n = len(img) // PAGE
    Path(path).write_bytes(b"".join(
        struct.pack("<8I", 0x0A324655, 0x9E5D5157, 0x2000, base + i * PAGE, PAGE, i, n, family)
        + img[i * PAGE:(i + 1) * PAGE] + bytes(476 - PAGE) + struct.pack("<I", 0x0AB16F30) for i in range(n)))


def main(old, apk_path, new):
    base, img, family = read(old)
    apk = Path(apk_path).read_bytes()
    write(new, base, swap(base, img, apk), family)
    # read back what was written
    base2, got, family2 = read(new)
    start, end = app(img)
    changed = [i for i in range(len(img)) if not start <= i < end and got[i] != img[i]]
    s, e = struct.unpack("<II", got[img.find(struct.pack("<II", base + start, base + end)):][:8])
    ok = (base2, family2) == (base, family) and len(changed) <= 8 and got[s - base:e - base] == apk and got.count(apk) == 1
    print(f"firmware: {len(img) - (end - start)} bytes, {len(changed)} changed (the app's two addresses); app: {len(apk)} bytes at 0x{s:08x}")
    sys.exit(0 if ok else "the written file isn't right")


if __name__ == "__main__":
    if len(sys.argv) != 4:
        sys.exit(__doc__)
    main(*sys.argv[1:])
