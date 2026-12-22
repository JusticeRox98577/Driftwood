#!/usr/bin/env python3
"""Checks a built Driftwood Shell UF2 without a board: rebuilds the flash image from the UF2 blocks, then looks for
the USB device and configuration descriptors (interface FF/FF/00 named "MTP"), the USB strings, the file name, and
the APK (byte-identical to out/NovaSetup.apk when that exists).
    python3 check_uf2.py [out/nova-key.uf2] [out/NovaSetup.apk]
Exits 1 on the first failed check."""
import struct
import sys
from pathlib import Path

HERE = Path(__file__).resolve().parent
uf2 = Path(sys.argv[1]) if len(sys.argv) > 1 else HERE / "out/nova-key.uf2"
apk = Path(sys.argv[2]) if len(sys.argv) > 2 else HERE / "out/NovaSetup.apk"
failed = False


def check(ok, what):
    global failed
    print(("ok   " if ok else "FAIL ") + what)
    failed |= not ok


raw = uf2.read_bytes()
blocks = {}
for i in range(0, len(raw), 512):
    b = raw[i:i + 512]
    m0, m1, flags, addr, size, _, _, _ = struct.unpack_from("<8I", b)
    if m0 != 0x0A324655 or m1 != 0x9E5D5157 or struct.unpack_from("<I", b, 508)[0] != 0x0AB16F30:
        check(False, f"UF2 block {i // 512} magic")
        sys.exit(1)
    if not flags & 1:                                  # 1: not for flash
        blocks[addr] = b[32:32 + size]
base = min(blocks)
img = bytearray(max(a + len(d) for a, d in blocks.items()) - base)
for a, d in blocks.items():
    img[a - base:a - base + len(d)] = d
img = bytes(img)
print(f"{uf2.name}: {len(raw) // 512} blocks, {len(img)} bytes of flash from 0x{base:08x}")

dev = bytes([18, 1, 0x00, 0x02, 0, 0, 0, 64]) + struct.pack("<HHH", 0x1209, 0x0001, 0x0102) + bytes([1, 2, 3, 1])
check(img.count(dev) == 1, "device descriptor: USB 2.0, class 0 (per interface), 1209:0001, release 1.02")

cfg = bytes([9, 2, 39, 0, 1, 1, 0, 0x80, 50,
             9, 4, 0, 0, 3, 0xFF, 0xFF, 0x00, 4,
             7, 5, 0x01, 2, 64, 0, 0,
             7, 5, 0x82, 2, 64, 0, 0,
             7, 5, 0x83, 3, 28, 0, 6])
check(img.count(cfg) == 1, "configuration: 100 mA, interface ff/ff/00, iInterface 4, bulk 0x01/0x82 (64), interrupt 0x83")
check(bytes([9, 4, 0, 0, 3, 6, 1, 1]) not in img, "no still-image 6/1/1 interface left")
compat = bytes([40, 0, 0, 0, 0, 1, 4, 0, 1, 0, 0, 0, 0, 0, 0, 0, 0, 1]) + b"MTP" + bytes(19)
check(img.count(compat) == 1, "Windows: extended compatible ID MTP for interface 0")
check(bytes([18, 3]) + "MSFT100".encode("utf-16-le") + bytes([0x20, 0]) in img, 'Windows: OS string "MSFT100"')
for s in (b"MTP", b"Driftwood Shell", b"Driftwood Setup.apk", b"Ocean Live"):
    check(b"\0" + s + b"\0" in img, f'string "{s.decode()}"')
for s in (b"Nova Setup.apk", b"Nova Pico"):
    check(s not in img, f'old name "{s.decode()}" gone')

if apk.exists():
    a = apk.read_bytes()
    check(img.count(a) == 1, f"{apk.name} ({len(a)} bytes) is in flash, byte for byte")
sys.exit(1 if failed else 0)
