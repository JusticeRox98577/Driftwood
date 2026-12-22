#!/usr/bin/env python3
"""Nova firmware signing, developer certificates, and updates over the Nova link.

Needs: pip install pymonocypher   (EdDSA with BLAKE2b, the same as the bootloader's Monocypher)

Owner (keep owner.key offline; only owner.pub goes into the bootloader build):
    novaboot.py keygen owner                       -> owner.key (secret) and owner.pub
    novaboot.py sign --key owner.key --target supervisor --version 0.2.0 zephyr.bin supervisor.nova
    novaboot.py sign --key owner.key --target nrf --version 1.0.0 build/merged.hex nrf.nova   (nRF9151)
    novaboot.py cert --key owner.key --uid <device uid> --dev-pub alex.pub --serial 7 \\
        --holder "Alex" --targets supervisor,card --lease 20 alex-box1.cert
        (prints the hex to paste into hardware.oceanlive.org/admin, Developer access)
    novaboot.py token --key owner.key --revoke --serial 7 --uid <uid> revoke7.tok   (offline revocation)

Developer (after the owner gave them a certificate for their box):
    novaboot.py keygen alex                         -> send alex.pub to the owner
    novaboot.py sign --key alex.key --dev-serial 7 --target supervisor --version 0.2.0 zephyr.bin my.nova

On the box (any Linux with the Nova link UART: the compute module, or a PC on the same UART):
    novaboot.py info   /dev/ttyNova                  device UID, slot state, certificate, version
    novaboot.py flash  /dev/ttyNova supervisor.nova  restart into the bootloader, upload, check, run
    novaboot.py unlock /dev/ttyNova alex-box1.cert   install a developer certificate
    novaboot.py lock   /dev/ttyNova                  remove it: only owner-signed firmware runs again (see below)
    novaboot.py deliver /dev/ttyNova revoke7.tok     hand a renewal / revocation token to the bootloader
    add --card to any of these to talk to the video card's bootloader instead (relayed by the supervisor):
    novaboot.py --card flash /dev/ttyNova card.nova
    add --nrf for SuperNova's nRF9151, on its own UART to the compute module (SMARC SER2); flash takes the chip
    from the image

lock removes a certificate from the box, it does not revoke it: the developer can install the same certificate
again. To take the access back for good, deliver an owner-signed revocation (token --revoke, above).

docs/updates.md explains the scheme. Image layout: fw/lib/novaboot/include/novaboot.h.
"""
import argparse
import os
import struct
import sys
import time

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import novamon  # noqa: E402  (Nova link framing)

HDR_AREA, HDR_LEN, SIG_LEN, CERT_BODY = 0x100, 64, 64, 96


def hdr_area(target):
    """0x100 on the STM32G0s, 0x200 on the nRF9151 (TF-M's vector table needs 512-byte alignment)."""
    return 0x200 if target == 3 else HDR_AREA
IMG_MAGIC, CERT_MAGIC = 0x4D49564E, 0x4344564E
TARGETS = {'supervisor': 1, 'card': 2, 'nrf': 3}  # nrf: SuperNova's nRF9151, either firmware line
BOOT_ENTER, BL_HELLO, BL_BEGIN, BL_DATA, BL_END, BL_RESULT = 0x50, 0x51, 0x52, 0x53, 0x54, 0x55
BL_CERT_SET, BL_CERT_CLEAR, BL_RUN, BL_TOKEN = 0x56, 0x57, 0x58, 0x59
CARD_BL, CARD_BL_REPLY = 0x5A, 0x5B
TOKEN_MAGIC = 0x544C564E
CHUNK = 256
ERRORS = ['ok', 'no image', 'image is for another chip', 'image too big', 'signature does not match',
          'developer image but no developer certificate', 'certificate not signed by the owner',
          'certificate is for another device', 'certificate does not cover this chip',
          'image signed under another certificate', 'update steps out of order', 'flash error', 'bad message',
          'developer certificate revoked', 'developer lease ran out (needs a renewal)', 'token not valid']


def mono():
    try:
        import monocypher
        return monocypher
    except ImportError:
        sys.exit('needs pymonocypher: pip install pymonocypher')


def read_key(path):
    data = bytes.fromhex(open(path).read().split()[0])
    if len(data) not in (32, 64):
        sys.exit(f'{path}: not a key')
    return data


def parse_version(s):
    parts = [int(x) for x in s.split('.')]
    while len(parts) < 3:
        parts.append(0)
    return (parts[0] << 24) | (parts[1] << 16) | parts[2]


# ---- images and certificates (same layout as novaboot.c) ----------------------------------------

def header(target, signer, version, size, cert_serial, name):
    h = struct.pack('<IBBBBIII', IMG_MAGIC, 1, target, signer, 0, version, size, cert_serial)
    h += name.encode()[:23].ljust(24, b'\0')
    return h.ljust(HDR_LEN, b'\0')


def sign_image(sk, target, version, code, dev_serial=0, name=''):
    m = mono()
    h = header(target, 1 if dev_serial else 0, version, len(code), dev_serial, name)
    sig = m.signature_sign(sk, m.blake2b(h + code))
    return (h + sig).ljust(hdr_area(target), b'\0') + code


def make_cert(sk, uid, dev_pub, serial, holder, targets, lease=20):
    if serial == 0:
        sys.exit('the certificate serial must not be 0')
    body = struct.pack('<IBBHI', CERT_MAGIC, 1, targets, lease, serial) + uid + dev_pub
    body += holder.encode()[:39].ljust(40, b'\0')
    assert len(body) == CERT_BODY
    return body + mono().signature_sign(sk, body)


def make_token(sk, kind, serial, uid, until=0):
    body = struct.pack('<IBBHI', TOKEN_MAGIC, 1, kind, 0, serial) + uid + struct.pack('<II', until, int(time.time()))
    return body + mono().signature_sign(sk, body)


def read_hex(path, base):
    """Intel HEX (the nRF9151 build's merged.hex: TF-M + the Nova firmware) as one image starting at
    base (the slot, 0x10000); gaps are 0xFF."""
    mem, upper = {}, 0
    for line in open(path):
        line = line.strip()
        if not line.startswith(':'):
            continue
        rec = bytes.fromhex(line[1:])
        n, addr, kind, data = rec[0], (rec[1] << 8) | rec[2], rec[3], rec[4:4 + rec[0]]
        if kind == 0:
            for i, b in enumerate(data):
                mem[upper + addr + i] = b
        elif kind == 4:
            upper = ((data[0] << 8) | data[1]) << 16
        elif kind == 2:
            upper = ((data[0] << 8) | data[1]) << 4
    addrs = [a for a in mem if a >= base]
    if not addrs:
        sys.exit(f'{path}: nothing at or above 0x{base:x}')
    out = bytearray(b'\xff' * (max(addrs) + 1 - base))
    for a in addrs:
        out[a - base] = mem[a]
    return bytes(out)


def code_from_bin(path, target=1):
    """zephyr.bin of an app built with CONFIG_ROM_START_OFFSET=0x100 (STM32), or the nRF9151 merged image
    from fw/nrf (0x200 header area, then TF-M and the firmware): the gap at the start is for the header."""
    area = hdr_area(target)
    data = read_hex(path, 0x10000) if path.endswith('.hex') else open(path, 'rb').read()
    if len(data) <= area or data[:area].strip(b'\0\xff'):
        sys.exit(f'{path}: expected 0x{area:x} empty bytes at the start')
    return data[area:]


# ---- talking to the bootloader -------------------------------------------------------------------

class Link:
    """The supervisor's bootloader directly (target 1), the video card's through the supervisor (card=True), or
    the nRF9151's on its own UART (target 3)."""

    def __init__(self, path, baud=921600, card=False, target=1):
        self.port = novamon.open_port(path, baud)
        self.buf = bytearray()
        self.seq = 0
        self.card = card
        self.target = TARGETS['card'] if card else target

    def send(self, ftype, payload=b''):
        if self.card:
            ftype, payload = CARD_BL, bytes([ftype]) + payload
        self.port.write(novamon.frame(ftype, self.seq, payload))
        self.seq = (self.seq + 1) & 0xFF

    def recv(self, want, timeout):
        end = time.time() + timeout
        while time.time() < end:
            for b in self.port.read(512):
                if b:
                    self.buf.append(b)
                    continue
                try:
                    t, _, p = novamon.parse_frame(bytes(self.buf)) if self.buf else (None, 0, b'')
                except ValueError:
                    t = None
                self.buf.clear()
                if self.card:
                    if t != CARD_BL_REPLY or not p:
                        continue
                    t, p = p[0], p[1:]
                if t in want:
                    return t, p
        return None, b''

    def request(self, ftype, payload=b'', timeout=5.0, tries=3):
        for _ in range(tries):
            self.send(ftype, payload)
            t, p = self.recv({BL_RESULT}, timeout)
            if t and p[0] == ftype:
                return p[1], struct.unpack_from('<I', p, 2)[0]
        sys.exit(f'no answer from the bootloader (message 0x{ftype:02x})')


def hello(link, enter=True):
    """Find the bootloader: ask the running app to restart into it, then wait for its HELLO."""
    for attempt in range(10):
        if enter:
            link.send(BOOT_ENTER, bytes([link.target]))   # each chip's firmware only listens to its own number
        t, p = link.recv({BL_HELLO}, 2.5 if link.card else 1.5)
        if t:
            ver, target = p[0], p[1]
            uid = p[2:14]
            valid, serial, appver = p[14], *struct.unpack_from('<II', p, 15)
            info = dict(version=ver, target=target, uid=uid.hex(), valid=bool(valid), cert=serial, app=appver)
            if len(p) >= 35:
                info.update(signer=p[23], starts=struct.unpack_from('<I', p, 24)[0],
                            until=struct.unpack_from('<I', p, 28)[0], lease=struct.unpack_from('<H', p, 32)[0],
                            check=p[34])
            return info
    sys.exit('the bootloader did not answer (is the Nova link UART right, and the box powered?)')


def fmt_version(v):
    return f'{v >> 24}.{(v >> 16) & 0xFF}.{v & 0xFFFF}'


def show(info):
    tname = {v: k for k, v in TARGETS.items()}.get(info['target'], info['target'])
    print(f"bootloader v{info['version']} on the {tname}")
    print(f"device UID   {info['uid']}")
    print(f"firmware     {fmt_version(info['app']) if info['valid'] else 'none / not valid'}")
    print(f"developer    {'certificate ' + str(info['cert']) if info['cert'] else 'locked (owner firmware only)'}")
    if info.get('signer') == 1:
        print('running      a developer build')
    if info.get('lease'):
        print(f"lease        {info['starts']} developer starts of {info['until']} (renewed {info['lease']} at a time)")
    if info.get('check'):
        print(f"won't start  {ERRORS[info['check']] if info['check'] < len(ERRORS) else info['check']}")


def check(err, what):
    if err:
        sys.exit(f'{what}: {ERRORS[err] if err < len(ERRORS) else err}')


def flash(link, image):
    if len(image) <= HDR_AREA or image[5] not in TARGETS.values():
        sys.exit('not a Nova firmware image')
    if (image[5] == TARGETS['card']) != link.card:
        sys.exit("a video card image needs --card" if not link.card else 'this image is not for the video card')
    link.target = image[5]
    info = hello(link)
    show(info)
    target = image[5]
    if target != info['target']:
        sys.exit('this image is for another chip')
    code = image[hdr_area(target):]
    print(f'erasing and writing {len(code)} bytes...')
    err, _ = link.request(BL_BEGIN, image[:HDR_LEN + SIG_LEN], timeout=10)
    check(err, 'begin')
    for off in range(0, len(code), CHUNK):
        err, nxt = link.request(BL_DATA, struct.pack('<I', off) + code[off:off + CHUNK])
        check(err, f'write at {off}')
        if off % (CHUNK * 32) == 0:
            print(f'  {off * 100 // len(code)} %', flush=True)
    err, _ = link.request(BL_END, timeout=10)
    check(err, 'check')
    print('signature ok; starting it')
    err, _ = link.request(BL_RUN, timeout=10)
    check(err, 'run')


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    chip = ap.add_mutually_exclusive_group()
    chip.add_argument('--card', action='store_true', help="the video card's bootloader (through the supervisor)")
    chip.add_argument('--nrf', action='store_true', help="the nRF9151's bootloader (SuperNova, on its own UART)")
    sub = ap.add_subparsers(dest='cmd', required=True)
    k = sub.add_parser('keygen'); k.add_argument('name')
    s = sub.add_parser('sign')
    s.add_argument('--key', required=True); s.add_argument('--target', choices=TARGETS, required=True)
    s.add_argument('--version', required=True); s.add_argument('--dev-serial', type=int, default=0)
    s.add_argument('--name', default=''); s.add_argument('bin'); s.add_argument('out')
    c = sub.add_parser('cert')
    c.add_argument('--key', required=True); c.add_argument('--uid', required=True)
    c.add_argument('--dev-pub', required=True); c.add_argument('--serial', type=int, required=True)
    c.add_argument('--holder', required=True)
    c.add_argument('--targets', default='supervisor',
                   help='the chip the --uid belongs to: supervisor or card (each chip has its own ID and certificate)')
    c.add_argument('--lease', type=int, default=20,
                   help='developer starts per renewal from the server; 0 = never expires (no remote revocation)')
    c.add_argument('out')
    tk = sub.add_parser('token', help='an offline lease renewal or revocation, signed with the owner or lease key')
    tk.add_argument('--key', required=True); tk.add_argument('--uid', required=True)
    tk.add_argument('--serial', type=int, required=True)
    g = tk.add_mutually_exclusive_group(required=True)
    g.add_argument('--revoke', action='store_true'); g.add_argument('--renew-until', type=int)
    tk.add_argument('out')
    for name in ('info', 'flash', 'unlock', 'lock', 'deliver'):
        p = sub.add_parser(name); p.add_argument('port')
        if name == 'deliver':
            p.add_argument('token')
        if name == 'flash':
            p.add_argument('image')
        if name == 'unlock':
            p.add_argument('cert')
    a = ap.parse_args()

    if a.cmd == 'keygen':
        sk, pk = mono().generate_signing_key_pair()
        if os.path.exists(a.name + '.key'):
            sys.exit(f'{a.name}.key exists; not overwriting')
        fd = os.open(a.name + '.key', os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600)
        os.write(fd, (sk.hex() + '\n').encode())
        os.close(fd)
        open(a.name + '.pub', 'w').write(pk.hex() + '\n')
        print(f'{a.name}.key: SECRET, keep it offline.  {a.name}.pub: {pk.hex()}')
    elif a.cmd == 'sign':
        sk = read_key(a.key)
        name = a.name or f'{a.target} {a.version}'
        img = sign_image(sk, TARGETS[a.target], parse_version(a.version), code_from_bin(a.bin, TARGETS[a.target]), a.dev_serial, name)
        open(a.out, 'wb').write(img)
        print(f'{a.out}: {len(img)} bytes, {"developer (certificate " + str(a.dev_serial) + ")" if a.dev_serial else "owner"} signed')
    elif a.cmd == 'cert':
        uid = bytes.fromhex(a.uid)
        if len(uid) != 12:
            sys.exit('the UID is 24 hex digits (novaboot.py info shows it)')
        mask = 0
        for t in a.targets.split(','):
            mask |= 1 << TARGETS[t.strip()]
        if not 0 <= a.lease <= 65535:
            sys.exit('--lease is 0..65535')
        cert = make_cert(read_key(a.key), uid, read_key(a.dev_pub)[-32:], a.serial, a.holder, mask, a.lease)
        open(a.out, 'wb').write(cert)
        print(f'{a.out}: certificate {a.serial} for {a.holder} on device {uid.hex()}, '
              f'{"lease " + str(a.lease) + " starts" if a.lease else "NO lease: it can only be revoked on the box itself"}')
        print('Register it in hardware.oceanlive.org/admin (Developer access) by pasting:')
        print(cert.hex())
    elif a.cmd == 'token':
        uid = bytes.fromhex(a.uid)
        if len(uid) != 12:
            sys.exit('the UID is 24 hex digits')
        tok = make_token(read_key(a.key), 2 if a.revoke else 1, a.serial, uid, 0 if a.revoke else a.renew_until)
        open(a.out, 'wb').write(tok)
        print(f'{a.out}: {"revocation" if a.revoke else "renewal"} of certificate {a.serial} for {uid.hex()}')
    else:
        link = Link(a.port, card=a.card, target=TARGETS['nrf'] if a.nrf else TARGETS['supervisor'])
        if a.cmd == 'info':
            show(hello(link))
            link.request(BL_RUN)
        elif a.cmd == 'flash':
            flash(link, open(a.image, 'rb').read())
        elif a.cmd == 'unlock':
            hello(link)
            err, _ = link.request(BL_CERT_SET, open(a.cert, 'rb').read())
            check(err, 'certificate')
            print('unlocked: this box now also runs firmware signed by the certificate holder')
            link.request(BL_RUN)
        elif a.cmd == 'deliver':
            hello(link)
            check(link.request(BL_TOKEN, open(a.token, 'rb').read())[0], 'token')
            print('token accepted')
            link.request(BL_RUN)
        elif a.cmd == 'lock':
            hello(link)
            check(link.request(BL_CERT_CLEAR)[0], 'lock')
            print('certificate removed: only owner-signed firmware runs')
            print('This does not revoke it: the same certificate can be installed again. To take the access back for '
                  'good, deliver an owner-signed revocation (token --revoke).')
            link.request(BL_RUN)


if __name__ == '__main__':
    main()
