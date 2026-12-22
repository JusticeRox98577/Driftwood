#!/usr/bin/env python3
"""Nova link monitor: watch the supervisor's messages, mainly the cable #28 tap discovery.

Runs wherever the Nova link UART is reachable (on the compute module, or a PC on the same UART):

    python3 novamon.py /dev/ttyS0              # show the tap result and live tap data
    python3 novamon.py /dev/ttyS0 --rescan     # ask the card to run discovery again
    python3 novamon.py /dev/ttyS0 --all        # stream every tap frame, not only changes
    python3 novamon.py --selftest              # check the decoder, no hardware

While it runs it sends heartbeats with "factory picture" set, so the supervisor powers the card and
reads the tap, but the car's own screen stays on. Stop the Nova app first if it is running: only one
program can own the UART. Protocol: docs/software.md, "Nova link".
"""
import argparse
import os
import struct
import sys
import time

HELLO, HEARTBEAT, STATUS, CAN_FRAMES, CAN_FILTER = 0x01, 0x02, 0x03, 0x10, 0x11
VEHICLE, CARD, TAP, TAP_CTL = 0x20, 0x21, 0x22, 0x23
TAPC_RESCAN, TAPC_ALL = 0x01, 0x02
BUS_TAP_CAN, BUS_TAP_SERIAL = 4, 5

KINDS = ['-', 'no activity (low)', 'no activity (high)', 'CAN', 'LIN', 'serial (UART)', 'PWM',
         'fast bus (not decoded)', 'activity, no pattern']
STATES = ['off', 'measuring voltages', 'timing edges', 'trying CAN bit rates', 'live', 'nothing found']
LINES = ['TAP_A', 'TAP_B', 'TAP_C', 'CAN pair (B = CAN-H, C = CAN-L)']
DLC = [0, 1, 2, 3, 4, 5, 6, 7, 8, 12, 16, 20, 24, 32, 48, 64]


# ---- framing (same as fw/lib/novalink) ----------------------------------------------------------

def crc16(data, crc=0xFFFF):
    for b in data:
        crc ^= b << 8
        for _ in range(8):
            crc = ((crc << 1) ^ 0x1021) & 0xFFFF if crc & 0x8000 else (crc << 1) & 0xFFFF
    return crc


def cobs_encode(data):
    out, block = bytearray(), bytearray()
    for b in data:
        if b == 0:
            out += bytes([len(block) + 1]) + block
            block = bytearray()
        else:
            block.append(b)
            if len(block) == 254:
                out += bytes([255]) + block
                block = bytearray()
    out += bytes([len(block) + 1]) + block
    return bytes(out)


def cobs_decode(data):
    out, i = bytearray(), 0
    while i < len(data):
        code = data[i]
        if code == 0:
            raise ValueError('zero in COBS data')
        block = data[i + 1:i + code]
        if len(block) != code - 1:
            raise ValueError('short COBS block')
        out += block
        i += code
        if code != 0xFF and i < len(data):
            out.append(0)
    return bytes(out)


def frame(ftype, seq, payload=b''):
    raw = struct.pack('<BBH', ftype, seq & 0xFF, len(payload)) + payload
    raw += struct.pack('<H', crc16(raw))
    return cobs_encode(raw) + b'\x00'


def parse_frame(enc):
    raw = cobs_decode(enc)
    if len(raw) < 6:
        raise ValueError('short frame')
    ftype, seq, n = struct.unpack_from('<BBH', raw)
    if len(raw) != 4 + n + 2:
        raise ValueError('length mismatch')
    if struct.unpack_from('<H', raw, 4 + n)[0] != crc16(raw[:4 + n]):
        raise ValueError('bad CRC')
    return ftype, seq, raw[4:4 + n]


# ---- messages -----------------------------------------------------------------------------------

def parse_tap(p):
    if len(p) < 27:
        return None
    state, kind, line, flags, rate = struct.unpack_from('<BBBBI', p)
    mv = struct.unpack_from('<HHH', p, 8)
    conf = p[14]
    line_kind = list(p[15:18])
    data_rate, count = struct.unpack_from('<II', p, 18)
    return dict(state=state, kind=kind, line=line, flags=flags, rate=rate, mv=mv, conf=conf,
                line_kind=line_kind, data_rate=data_rate, count=count, duty=p[26])


def parse_can_frames(p):
    out, off = [], 1
    for _ in range(p[0] if p else 0):
        bus, flags, cid, ts, dlc = struct.unpack_from('<BBIIB', p, off)
        n = DLC[dlc & 15]
        out.append(dict(bus=bus, flags=flags, id=cid, ts=ts, data=bytes(p[off + 11:off + 11 + n])))
        off += 11 + n
    return out


def fmt_rate(r):
    return f'{r / 1e6:g} Mbit/s' if r >= 1e6 else f'{r / 1e3:g} kbit/s' if r >= 1e3 else f'{r} bit/s'


def fmt_mv(mv):
    return '>= 3.3 V (clamped)' if mv >= 3200 else f'{mv / 1000:.2f} V'


def describe_tap(t):
    kind = KINDS[t['kind']] if t['kind'] < len(KINDS) else str(t['kind'])
    lines = [f"Tap: {STATES[t['state']] if t['state'] < len(STATES) else t['state']}"]
    if t['state'] in (4, 5):
        what = f'{kind} on {LINES[t["line"]] if t["line"] < 4 else t["line"]}'
        if t['kind'] == 3:
            what += f', {fmt_rate(t["rate"])}'
            if t['data_rate']:
                what += f' (FD data {fmt_rate(t["data_rate"])})'
        elif t['kind'] in (4, 5):
            what += f', {fmt_rate(t["rate"])}, rests {"high" if t["flags"] & 1 else "low (inverted)"}'
        elif t['kind'] == 6:
            what += f', {t["rate"]} Hz, {t["duty"]} % high'
        lines.append(f'  Answer: {what}  (confidence {t["conf"]} %, {t["count"]} seen)')
    if t['flags'] & 0x10:
        lines.append('  Live data was lost since the last result (the line is faster than the card could read it)')
    if t['flags'] & 0x20:
        lines.append('  A CAN bit rate could not be set and was left out')
    lines.append('  Lines:  ' + '   '.join(
        f'{n}: {fmt_mv(t["mv"][i])}, {KINDS[k] if k < len(KINDS) else k}'
        for i, (n, k) in enumerate(zip(('A', 'B', 'C'), t['line_kind']))))
    return '\n'.join(lines)


def describe_wake(flags):
    """Display wake line (cable #28) from the card flags of a CARD or STATUS message (bits 5-7)."""
    line = 'high' if flags & 0x40 else 'low'
    if flags & 0x80:
        return f'Wake line #28: FAULT, Nova drives 12 V but the line stays low (short, or pulled down); reads {line}'
    if flags & 0x20:
        if not flags & 0x40:      # no fault raised: the level is not known to be low
            return 'Wake line #28: Nova holds it at 12 V, not read back as high (just switched on, or no reading)'
        return f'Wake line #28: Nova holds it at 12 V, reads {line}'
    return f'Wake line #28: not driven by Nova, reads {line}'


def describe_card_fault(p):
    """The FAULT byte at the end of a CARD message; None from a supervisor that doesn't send it."""
    if len(p) < 8:
        return None
    what = [t for bit, t in ((1, 'the FPD-Link chips are not set up (failed or lost, tried again)'),
                             (2, 'their I2C bus is held low')) if p[7] & bit]
    return 'Video card: ' + ('FAULT, ' + ', '.join(what) if what else 'FPD-Link chips set up')


# ---- live view ----------------------------------------------------------------------------------

class Live:
    """Prints tap frames; bytes that changed since the last frame with the same id are highlighted."""

    def __init__(self, color):
        self.last = {}
        self.color = color

    def show(self, f):
        key = (f['bus'], f['id'], f['flags'] & 1)
        prev = self.last.get(key, b'')
        self.last[key] = f['data']
        cells = []
        for i, b in enumerate(f['data']):
            s = f'{b:02X}'
            if self.color and (i >= len(prev) or prev[i] != b):
                s = f'\x1b[1;33m{s}\x1b[0m'
            cells.append(s)
        if f['bus'] == BUS_TAP_SERIAL:
            text = ''.join(chr(b) if 32 <= b < 127 else '.' for b in f['data'])
            return f'{f["ts"] / 1000:10.3f}  serial {LINES[f["id"]] if f["id"] < 3 else f["id"]}  ' \
                   f'{" ".join(cells)}  {text}'
        idfmt = f'{f["id"]:08X}' if f['flags'] & 1 else f'     {f["id"]:03X}'
        fd = ' FD' if f['flags'] & 2 else '   '
        return f'{f["ts"] / 1000:10.3f}  CAN {idfmt}{fd} [{len(f["data"]):2}]  {" ".join(cells)}'


def open_port(path, baud):
    try:
        import serial  # pyserial, if installed
        return serial.Serial(path, baud, timeout=0.05)
    except ImportError:
        os.system(f'stty -F {path} {baud} raw -echo -ixon -ixoff -crtscts 2>/dev/null')
        fd = os.open(path, os.O_RDWR | os.O_NOCTTY | os.O_NONBLOCK)

        class Port:
            def read(self, n):
                try:
                    return os.read(fd, n)
                except BlockingIOError:
                    time.sleep(0.02)
                    return b''

            def write(self, b):
                os.write(fd, b)
        return Port()


def run(args):
    port = open_port(args.port, args.baud)
    live, buf, seq, t0 = Live(sys.stdout.isatty()), bytearray(), 0, time.time()
    last_hb, sent_ctl, last_wake, last_fault = 0.0, False, None, None
    for msg in (HELLO,):
        port.write(frame(msg, seq, b'\x01\x00'))
        seq += 1
    while True:
        now = time.time()
        if now - last_hb >= 0.1:
            # wants_nova = 0: keep the factory picture; the supervisor still runs and reads the card
            port.write(frame(HEARTBEAT, seq, struct.pack('<IBB', int((now - t0) * 1000), 0, 0)))
            seq, last_hb = seq + 1, now
        if not sent_ctl and now - t0 > 0.5 and (args.rescan or args.all):
            ctl = (TAPC_RESCAN if args.rescan else 0) | (TAPC_ALL if args.all else 0)
            port.write(frame(TAP_CTL, seq, bytes([ctl])))
            seq, sent_ctl = seq + 1, True
        data = port.read(512)
        for b in data:
            if b != 0:
                buf.append(b)
                continue
            if not buf:
                continue
            try:
                ftype, _, p = parse_frame(bytes(buf))
            except ValueError:
                buf.clear()
                continue
            buf.clear()
            if ftype == TAP:
                t = parse_tap(p)
                if t:
                    print(describe_tap(t), flush=True)
            elif ftype == CAN_FRAMES:
                for f in parse_can_frames(p):
                    if f['bus'] in (BUS_TAP_CAN, BUS_TAP_SERIAL) or args.can:
                        print(live.show(f), flush=True)
            elif ftype == CARD and p:
                if p[0] & 0xE0 != last_wake:      # only when the wake line's state changes
                    last_wake = p[0] & 0xE0
                    print(describe_wake(p[0]), flush=True)
                fault = describe_card_fault(p)
                if fault != last_fault:
                    last_fault = fault
                    print(fault, flush=True)
            elif ftype == STATUS and args.verbose:
                print('status', p.hex(), flush=True)


def selftest():
    tap = struct.pack('<BBBBIHHHB3BIIB', 4, 3, 3, 0x02, 500000, 2500, 2500, 12, 97, 8, 8, 1, 2000000, 42, 0)
    assert len(tap) == 27
    rec = struct.pack('<BBIIB', BUS_TAP_CAN, 0, 0x3A1, 1234, 8) + bytes(range(8))
    ser = struct.pack('<BBIIB', BUS_TAP_SERIAL, 8, 0, 1300, 4) + b'\x55\x00AB'
    stream = frame(TAP, 1, tap) + frame(CAN_FRAMES, 2, b'\x02' + rec + ser)
    stream += b'garbage\x00' + frame(STATUS, 3, b'\x02\x00\x05\x00\x00\x01')
    got = []
    for part in stream.split(b'\x00'):
        if part:
            try:
                got.append(parse_frame(part))
            except ValueError:
                pass
    assert [g[0] for g in got] == [TAP, CAN_FRAMES, STATUS], got
    t = parse_tap(got[0][2])
    assert t['rate'] == 500000 and t['data_rate'] == 2000000 and t['mv'] == (2500, 2500, 12)
    fr = parse_can_frames(got[1][2])
    assert fr[0]['id'] == 0x3A1 and fr[0]['data'] == bytes(range(8))
    assert fr[1]['bus'] == BUS_TAP_SERIAL and fr[1]['data'] == b'\x55\x00AB'
    # the same frame bytes as the C library (fw/tests/novalink): CRC-16/CCITT-FALSE check value
    assert crc16(b'123456789') == 0x29B1
    assert cobs_decode(cobs_encode(bytes(300))) == bytes(300)
    print(describe_tap(t))
    assert describe_wake(0x0F).endswith('not driven by Nova, reads low')
    assert describe_wake(0x6F).endswith('Nova holds it at 12 V, reads high')
    assert 'FAULT' in describe_wake(0x8F) and 'FAULT' in describe_wake(0xAF)
    assert 'no reading' in describe_wake(0x2F)
    print(describe_wake(0x6F))
    assert 'lost' not in describe_tap(t) and 'left out' not in describe_tap(t)
    assert 'lost' in describe_tap(dict(t, flags=0x12)) and 'left out' in describe_tap(dict(t, flags=0x22))
    card = bytes([0x4F, 0]) + struct.pack('<IB', 148500, 2)
    assert describe_card_fault(card) is None and 'FAULT' not in describe_card_fault(card + b'\x00')
    assert 'not set up' in describe_card_fault(card + b'\x03') and 'held low' in describe_card_fault(card + b'\x03')
    live = Live(False)
    print(live.show(fr[0]))
    print(live.show(fr[1]))
    print('selftest ok')


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument('port', nargs='?', help='Nova link UART, e.g. /dev/ttyS0')
    ap.add_argument('--baud', type=int, default=921600)
    ap.add_argument('--rescan', action='store_true', help='run tap discovery again')
    ap.add_argument('--all', action='store_true', help='stream every tap frame, not only changes')
    ap.add_argument('--can', action='store_true', help='also print the four car CAN buses')
    ap.add_argument('--verbose', action='store_true')
    ap.add_argument('--selftest', action='store_true')
    args = ap.parse_args()
    if args.selftest:
        selftest()
    elif args.port:
        try:
            run(args)
        except KeyboardInterrupt:
            pass
    else:
        ap.print_help()


if __name__ == '__main__':
    main()
