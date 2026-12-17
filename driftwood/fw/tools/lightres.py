#!/usr/bin/env python3
"""Nova Light research build: read captures and ID maps on the PC (docs/light-research.md).

A capture is the file downloaded from /admin (Research tab, the board's capture, Download). An ID map is the
"stats" block the box sends at every awake check-in. Python 3, no dependencies.

    python3 lightres.py info     drive.nlc                  # what is in the file
    python3 lightres.py ids      drive.nlc                  # every message ID, per channel
    python3 lightres.py ids      idmap.nlr                  # the same from an ID map file
    python3 lightres.py dump     drive.nlc --ch 3 --id 0x3C0
    python3 lightres.py csv      drive.nlc -o drive.csv
    python3 lightres.py candump  drive.nlc -o drive.log     # can-utils format, can1..can4
    python3 lightres.py candump  drive.nlc --savvy -o drive-savvy.log   # for SavvyCAN, every byte
    python3 lightres.py savvycan drive.nlc -o drive-gvret.csv   # SavvyCAN's CSV, first 8 bytes
    python3 lightres.py changes  drive.nlc --ch 3 --id 0x3C0   # how each byte and bit of one ID moves
    python3 lightres.py diff     park.nlc reverse.nlc       # what differs between two captures
    python3 lightres.py find     drive.nlc --value 78       # where a known value (battery %) sits
    python3 lightres.py selftest                            # check this script, no hardware

Every command takes --ch N and --id 0x... to look at one channel or one ID only.
Nothing here talks to a car or a box: it only reads files.
"""
import argparse
import json
import os
import shutil
import struct
import subprocess
import sys
import tempfile
import time

# ---- the formats, and where each comes from -----------------------------------------------------

# The capture container, built by the server (Fisker-Ocean-Apps hardware, /admin download):
#   "NLC1\n", one line of JSON, "\n", then per sector: sequence u32 little-endian + 4096 raw bytes.
CONTAINER_MAGIC = b'NLC1\n'

# The log on the 8 MB flash: light/firmware/src/logic/ol_disclog.h and ol_disclog.c (written from
# on_frame() in light/firmware/src/can_domain.c; the chip is light/firmware/src/nor_flash.c).
SECTOR = 4096                # NOR_SECTOR (nor_flash.c): one erase sector, uploaded as it is
DLOG_MAGIC = 0x31474C4F      # OL_DLOG_MAGIC, the bytes "OLG1"
DLOG_HDR = 16                # OL_DLOG_HDR: magic, seq, ~seq, 0 (four u32, little-endian)
REC_HDR = 16                 # OL_DLOG_REC_HDR
REC_MAX = REC_HDR + 64       # OL_DLOG_REC_MAX
# One record: [0] total length (16..80)  [1] channel 1..4  [2] flags  [3] DLC
#             [4..7] the CAN controller's time stamp, microseconds (each channel has its own counter)
#             [8..11] the box's uptime, seconds  [12..15] CAN ID  [16..] the data bytes
# An erased byte (0xFF) where a length should be = the end of the sector's records.
# There is NO checksum in a sector: the header's seq / ~seq pair and the record lengths are all
# there is to check. A sector that fails those checks is skipped with a warning.
F_EXT, F_FD, F_BRS, F_RTR = 0x01, 0x02, 0x04, 0x08   # OL_DLOG_F_*

# The ID map block: lr_stats() in fw/lib/lightres/lightres.c (layout in include/lightres.h).
STATS_MAGIC = b'NLR1'
STATS_HDR = 48               # LR_STATS_HDR: magic, ids, dropped, frames[4], errors[4], 0 (u32 each)
STATS_REC = 36               # LR_STATS_REC: ch, flags, dlc, changed, id u32 (bit 31 = extended),
                             #   count u32, last[8], min[8], max[8]
STATS_FD, STATS_BRS = 0x01, 0x02   # lr_entry.flags: not the same bits as the log's flags

# Bit rates a channel can be on: lr_rates[] in lightres.c. The capture's "rates" are indexes into it.
RATES = [(500000, 2000000), (500000, 5000000), (250000, 2000000), (1000000, 2000000),
         (125000, 1000000), (500000, 1000000)]

# The log filter (LR_CHANGED_GAP_MS, LR_REPEAT_MS in lightres.h): only said in messages here.
CHANGED_GAP_MS, REPEAT_MS = 50, 1000

# CAN FD lengths per DLC: fd_len[] in light/firmware/src/logic/ol_mcp2518fd.c.
FD_LEN = [0, 1, 2, 3, 4, 5, 6, 7, 8, 12, 16, 20, 24, 32, 48, 64]

# Which network each channel is wired to: the harness table in docs/light-bringup.md
# (the spider port's pinout is not verified on the car yet).
CH_NAMES = {1: 'EV', 2: 'Thermal', 3: 'Body', 4: 'Inverter'}


def dlc_len(dlc, fd):
    """Data bytes for a DLC, as ol_mcp_dlc_to_len() does."""
    return FD_LEN[dlc & 15] if fd else min(dlc & 15, 8)


def warn(msg):
    print('warning: ' + msg, file=sys.stderr)


# ---- reading files ------------------------------------------------------------------------------

class Frame:
    """One logged CAN frame. t = seconds on the box's clock (see assign_times)."""
    __slots__ = ('seq', 'ch', 'flags', 'dlc', 'ts_us', 'up_s', 'id', 'data', 't', 'boot', 'up_adj')

    def __init__(self, seq, ch, flags, dlc, ts_us, up_s, can_id, data):
        self.seq, self.ch, self.flags, self.dlc = seq, ch, flags, dlc
        self.ts_us, self.up_s, self.id, self.data = ts_us, up_s, can_id, data
        self.t, self.boot, self.up_adj = 0.0, 0, 0

    ext = property(lambda s: bool(s.flags & F_EXT))
    fd = property(lambda s: bool(s.flags & F_FD))
    brs = property(lambda s: bool(s.flags & F_BRS))
    rtr = property(lambda s: bool(s.flags & F_RTR))

    @property
    def key(self):
        """(channel, ID with bit 31 set for an extended ID): the same key the ID map uses."""
        return (self.ch, self.id | (0x80000000 if self.ext else 0))

    def same(self, o):
        return (self.ch, self.flags, self.dlc, self.ts_us, self.up_s, self.id, self.data) == \
               (o.ch, o.flags, o.dlc, o.ts_us, o.up_s, o.id, o.data)


def parse_sector(raw, want_seq=None):
    """The frames of one 4096-byte log sector, or None if its header is not a log header."""
    if len(raw) != SECTOR:
        return None, 'is %d bytes, not %d' % (len(raw), SECTOR)
    magic, seq, nseq, _ = struct.unpack_from('<4I', raw, 0)
    if magic != DLOG_MAGIC:
        return None, 'has no log header (erased or not a log sector)'
    if nseq != (~seq & 0xFFFFFFFF):
        return None, 'has a damaged header (sequence check failed)'
    if want_seq is not None and seq != want_seq:
        return None, 'says sequence %d in its header' % seq
    frames, off, note = [], DLOG_HDR, None
    while off + REC_HDR <= SECTOR:
        total = raw[off]
        if total == 0xFF:
            break                                   # erased: the end of this sector's records
        if total < REC_HDR or total > REC_MAX or off + total > SECTOR:
            note = 'record at byte %d has a bad length (%d): the rest of the sector is dropped' % (off, total)
            break
        ch, flags, dlc = raw[off + 1], raw[off + 2], raw[off + 3]
        ts_us, up_s, can_id = struct.unpack_from('<3I', raw, off + 4)
        if not 1 <= ch <= 4 or flags > 0x0F or dlc > 15 or can_id > 0x1FFFFFFF:
            note = 'record at byte %d is damaged (channel %d, flags 0x%02x): the rest of the sector is dropped' \
                   % (off, ch, flags)
            break
        frames.append(Frame(seq, ch, flags, dlc, ts_us, up_s, can_id, bytes(raw[off + REC_HDR:off + total])))
        off += total
    return frames, note


class Capture:
    def __init__(self, path):
        self.path = path
        self.meta = {}
        self.sectors = 0       # sectors in the file
        self.bad = 0           # of those, skipped
        self.seqs = []         # sequence numbers of the good ones
        self.frames = []
        self.boots = 0         # restarts of the box seen inside the log
        self.wall_off = None   # add to Frame.t for Unix time; None = the box had no clock

    def meta_get(self, name, default=None):
        """A value of the capture's JSON line (the box's own values may sit one level down)."""
        if name in self.meta:
            return self.meta[name]
        for v in self.meta.values():
            if isinstance(v, dict) and name in v:
                return v[name]
        return default

    def wall(self, f):
        return f.t + self.wall_off if self.wall_off is not None else f.t


def load_capture(path, quiet=False):
    with open(path, 'rb') as fh:
        blob = fh.read()
    cap = Capture(path)
    sectors = []
    if blob.startswith(CONTAINER_MAGIC):
        end = blob.find(b'\n', len(CONTAINER_MAGIC))
        if end < 0:
            raise SystemExit('%s: the line of capture details is missing' % path)
        try:
            cap.meta = json.loads(blob[len(CONTAINER_MAGIC):end].decode('utf-8'))
        except ValueError:
            warn('%s: the capture details are not valid JSON: ignored' % path)
        if not isinstance(cap.meta, dict):
            cap.meta = {}
        off = end + 1
        while off + 4 + SECTOR <= len(blob):
            sectors.append((struct.unpack_from('<I', blob, off)[0], blob[off + 4:off + 4 + SECTOR]))
            off += 4 + SECTOR
        if off != len(blob) and not quiet:
            warn('%s: %d bytes left over at the end (a cut-off download?)' % (path, len(blob) - off))
    elif len(blob) >= SECTOR and len(blob) % SECTOR == 0 and \
            any(blob[o:o + 4] == b'OLG1' for o in range(0, len(blob), SECTOR)):
        # a raw read-out of the log flash (SWD): sectors in flash order, erased ones in between
        for o in range(0, len(blob), SECTOR):
            if blob[o:o + 4] == b'OLG1':
                sectors.append((None, blob[o:o + SECTOR]))
    elif blob.startswith(STATS_MAGIC):
        raise SystemExit('%s is an ID map, not a capture: only "ids" reads it' % path)
    else:
        raise SystemExit('%s is not a capture file (it should start with NLC1)' % path)

    cap.sectors = len(sectors)
    good = {}
    for want, raw in sectors:
        frames, note = parse_sector(raw, want)
        if frames is None:
            cap.bad += 1
            if not quiet:
                warn('%s: sector %s %s: skipped' % (path, want if want is not None else '?', note))
            continue
        seq = frames[0].seq if frames else struct.unpack_from('<I', raw, 4)[0]
        if note and not quiet:
            warn('%s: sector %d: %s' % (path, seq, note))
        if seq in good and not quiet:
            warn('%s: sector %d is in the file twice: the later one is used' % (path, seq))
        good[seq] = frames
    cap.seqs = sorted(good)
    for seq in cap.seqs:
        cap.frames.extend(good[seq])
    assign_times(cap)
    return cap


def assign_times(cap):
    """Give every frame one time line, in seconds of the box's uptime.

    A record has two clocks: the box's uptime in whole seconds (read when the frame was written), and
    the CAN controller's own microsecond counter (each of the 4 controllers has its own, it starts
    again when the controller does, and wraps after 71 minutes). So: per channel, the microsecond
    counter gives the spacing of the frames, and the uptime seconds pin that to the box's clock.
    Inside a channel the spacing is exact. Between channels it is as good as the pinning: a few tens
    of milliseconds for a channel with frames at every part of a second, up to half a second for a
    channel whose logged frames all come at the same moment of each second (or that has only a few).
    """
    frames = cap.frames
    base, prev_up, boot = 0, None, 0
    for f in frames:                                # the box restarted: its uptime starts again
        if prev_up is not None and f.up_s + 2 < prev_up:
            base += prev_up + 1
            boot += 1
        prev_up = f.up_s
        f.boot, f.up_adj = boot, f.up_s + base
    cap.boots = boot

    for ch in (1, 2, 3, 4):
        seg, u, lo, hi = [], 0.0, 0.0, 0.0          # lo / hi: bounds on (box time - counter time)
        last = None

        def close():
            if seg:
                off = (lo + hi) / 2 if lo <= hi else hi
                for g, gu in seg:
                    g.t = gu + off
            del seg[:]

        for f in frames:
            if f.ch != ch:
                continue
            fresh = last is None or f.boot != last.boot or f.up_adj - last.up_adj > 10 or \
                f.up_adj - seg[0][0].up_adj > 600
            if not fresh:
                u += ((f.ts_us - last.ts_us) & 0xFFFFFFFF) / 1e6
                c = f.up_adj + 1 - u                # the frame arrived before this second ended
                if c < hi - 1.2 or c > hi + 1.7:
                    fresh = True                    # the counter jumped: the controller restarted
            if fresh:
                close()
                u = 0.0
                c = f.up_adj + 1
                lo, hi = c - 1, c
            else:
                lo, hi = max(lo, c - 1), min(hi, c)
            seg.append((f, u))
            last = f
        close()

    frames.sort(key=lambda f: f.t)                  # stable: equal times keep the log's order
    unix, up = cap.meta_get('unix', 0), cap.meta_get('up', 0)
    if isinstance(unix, (int, float)) and isinstance(up, (int, float)) and unix > 1600000000:
        cap.wall_off = unix - up - base             # "unix" and "up" were read together at the freeze


class IdRow:
    """One line of an ID map: from an NLR1 block or counted from a capture's frames."""

    def __init__(self, ch, key):
        self.ch, self.key = ch, key
        self.count, self.dlc, self.fd, self.brs = 0, 0, False, False
        self.changed = 0
        self.last, self.min, self.max = bytearray(8), bytearray(b'\xff' * 8), bytearray(8)
        self.n = 8             # how many of the first 8 bytes exist

    id = property(lambda s: s.key & 0x1FFFFFFF)
    ext = property(lambda s: bool(s.key & 0x80000000))


class IdMap:
    def __init__(self):
        self.rows = []
        self.dropped = 0
        self.frames = [0] * 4
        self.errors = None     # per channel; None when made from a capture (the log has no errors)
        self.from_log = False


def parse_stats(blob):
    if len(blob) < STATS_HDR or blob[:4] != STATS_MAGIC:
        raise SystemExit('not an ID map (it should start with NLR1)')
    ids, dropped = struct.unpack_from('<2I', blob, 4)
    m = IdMap()
    m.dropped = dropped
    m.frames = list(struct.unpack_from('<4I', blob, 12))
    m.errors = list(struct.unpack_from('<4I', blob, 28))
    if len(blob) < STATS_HDR + ids * STATS_REC:
        warn('the ID map is cut off: %d of %d IDs' % ((len(blob) - STATS_HDR) // STATS_REC, ids))
        ids = (len(blob) - STATS_HDR) // STATS_REC
    for i in range(ids):
        o = STATS_HDR + i * STATS_REC
        ch, flags, dlc, changed, key, count = struct.unpack_from('<4B2I', blob, o)
        r = IdRow(ch, key)
        r.count, r.dlc, r.changed = count, dlc, changed
        r.fd, r.brs = bool(flags & STATS_FD), bool(flags & STATS_BRS)
        r.last, r.min, r.max = blob[o + 12:o + 20], blob[o + 20:o + 28], blob[o + 28:o + 36]
        r.n = min(8, dlc_len(dlc, r.fd))
        m.rows.append(r)
    m.rows.sort(key=lambda r: (r.ch, r.key))
    return m


def idmap_from_frames(frames):
    """The same table counted from a capture. Counts are LOGGED frames, fewer than the car sent."""
    m = IdMap()
    m.from_log = True
    rows = {}
    for f in frames:
        m.frames[f.ch - 1] += 1
        r = rows.get(f.key)
        d = f.data[:8]
        if r is None:
            r = rows[f.key] = IdRow(f.ch, f.key[1])
            r.n = 0
        else:
            for i in range(min(len(d), r.n)):
                if d[i] != r.last[i]:
                    r.changed |= 1 << i
        for i, b in enumerate(d):
            r.last[i] = b
            r.min[i] = min(r.min[i], b)
            r.max[i] = max(r.max[i], b)
        r.n = max(r.n, len(d))
        r.count += 1
        r.dlc, r.fd, r.brs = f.dlc, r.fd or f.fd, r.brs or f.brs
    m.rows = sorted(rows.values(), key=lambda r: (r.ch, r.key))
    return m


# ---- small helpers ------------------------------------------------------------------------------

def id_text(can_id, ext):
    return ('%08X' if ext else '%03X') % can_id


def key_text(key):
    return 'CAN%d 0x%s' % (key[0], id_text(key[1] & 0x1FFFFFFF, bool(key[1] & 0x80000000)))


def hexs(data):
    return ' '.join('%02X' % b for b in data)


def rate_text(nominal, data):
    def k(v):
        return '%gM' % (v / 1e6) if v >= 1000000 else '%gk' % (v / 1e3)
    return '%s / %s' % (k(nominal), k(data))


def utc(t):
    return time.strftime('%Y-%m-%d %H:%M:%S', time.gmtime(t)) + ' UTC'


def pick(frames, args):
    """The frames --ch and --id ask for."""
    ch, can_id = getattr(args, 'ch', None), getattr(args, 'id', None)
    out = [f for f in frames if (ch is None or f.ch == ch) and (can_id is None or f.id == can_id)]
    return out


def open_out(args):
    return open(args.out, 'w', newline='') if getattr(args, 'out', None) else sys.stdout


def by_key(frames):
    d = {}
    for f in frames:
        d.setdefault(f.key, []).append(f)
    return d


# ---- info / ids ---------------------------------------------------------------------------------

def cmd_info(args, out=sys.stdout):
    cap = load_capture(args.file)
    p = lambda s='': print(s, file=out)
    p('%s' % os.path.basename(cap.path))
    n = cap.meta_get('capture')
    if n is not None:
        p('  capture        %s' % n)
    if cap.meta_get('fw'):
        p('  firmware       %s' % cap.meta_get('fw'))
    unix = cap.meta_get('unix', 0)
    if cap.wall_off is not None:
        p('  frozen at      %s (box uptime %d s)' % (utc(unix), cap.meta_get('up', 0)))
    elif cap.meta:
        p('  frozen at      box uptime %s s (the box had no clock yet: times below are uptime)' % cap.meta_get('up', '?'))
    want = cap.meta_get('sectors')
    line = '  sectors        %d read' % (cap.sectors - cap.bad)
    if cap.bad:
        line += ', %d skipped as damaged' % cap.bad
    if isinstance(want, int) and want != cap.sectors:
        line += ' (the box froze %d: the rest was never written or the upload is not finished)' % want
    p(line)
    if cap.seqs:
        missing = cap.seqs[-1] - cap.seqs[0] + 1 - len(cap.seqs)
        p('  sequence       %d to %d%s' % (cap.seqs[0], cap.seqs[-1],
                                           ', %d missing in between' % missing if missing else ''))
    fr = cap.frames
    p('  frames         %d' % len(fr))
    if fr:
        t0, t1 = fr[0].t, fr[-1].t
        if cap.wall_off is not None:
            p('  time span      %.1f s: %s to %s' % (t1 - t0, utc(cap.wall(fr[0])), utc(cap.wall(fr[-1]))))
        else:
            p('  time span      %.1f s: box uptime %.1f to %.1f s' % (t1 - t0, t0, t1))
        if cap.boots:
            p('  restarts       the box restarted %d time(s) inside this log' % cap.boots)
    rates, fixed = cap.meta_get('rates'), cap.meta_get('fixed')
    p()
    p('  channel        frames    IDs   FD frames  extended  bit rate at the freeze')
    for ch in (1, 2, 3, 4):
        cf = [f for f in fr if f.ch == ch]
        rt = ''
        if isinstance(rates, list) and len(rates) == 4 and isinstance(rates[ch - 1], int):
            i = rates[ch - 1]
            rt = rate_text(*RATES[i]) if 0 <= i < len(RATES) else 'rate %d (not in this script)' % i
            if isinstance(fixed, list) and len(fixed) == 4:
                rt += ' (set in /admin)' if fixed[ch - 1] else ' (detected, or still searching if no frames)'
        p('  CAN%d %-8s %7d %6d %11d %9d  %s' % (ch, CH_NAMES[ch], len(cf), len(set(f.key for f in cf)),
                                                 sum(1 for f in cf if f.fd), sum(1 for f in cf if f.ext), rt))
    p()
    p('  The log keeps a changed frame at most every %d ms per ID and an unchanged one once a second,'
      % CHANGED_GAP_MS)
    p('  so these are fewer frames than the car sent.')


def cmd_ids(args, out=sys.stdout):
    with open(args.file, 'rb') as fh:
        head = fh.read(4)
    if head == STATS_MAGIC:
        with open(args.file, 'rb') as fh:
            m = parse_stats(fh.read())
    else:
        m = idmap_from_frames(load_capture(args.file).frames)
    p = lambda s='': print(s, file=out)
    for ch in (1, 2, 3, 4):
        line = 'CAN%d %-8s %d frames' % (ch, CH_NAMES[ch], m.frames[ch - 1])
        if m.errors is not None:
            line += ', %d bus errors' % m.errors[ch - 1]
        line += ', %d IDs' % sum(1 for r in m.rows if r.ch == ch)
        p(line)
    if m.dropped:
        p('%d frames belonged to IDs that did not fit the box\'s table (640 IDs)' % m.dropped)
    if m.from_log:
        p('(counted from the log: "count" is logged frames, not every frame the car sent)')
    p()
    p('ch   ID        count      len  type    changed   last / min / max of the first 8 bytes')
    for r in m.rows:
        if (args.ch is not None and r.ch != args.ch) or (args.id is not None and r.id != args.id):
            continue
        if args.changed and not r.changed:
            continue
        kind = ('FD' + ('+BRS' if r.brs else '')) if r.fd else 'CAN'
        chg = ''.join(str(i) if r.changed >> i & 1 else '.' for i in range(8))
        n = r.n
        p('%d    %-9s %-10d %-4d %-7s %s  %s' % (r.ch, id_text(r.id, r.ext), r.count, dlc_len(r.dlc, r.fd), kind,
                                                chg, hexs(r.last[:n])))
        if r.changed:
            p('%s%s' % (' ' * 47, hexs(r.min[:n])))
            p('%s%s' % (' ' * 47, hexs(r.max[:n])))
    p()
    p('changed: the digit n is shown when byte n (0 = the first) ever changed.')


# ---- dump / csv / candump / savvycan ------------------------------------------------------------

def cmd_dump(args, out=None):
    cap = load_capture(args.file)
    out = out or open_out(args)
    frames = pick(cap.frames, args)
    if args.limit:
        frames = frames[:args.limit]
    t0 = cap.frames[0].t if cap.frames else 0.0
    for f in frames:
        kind = 'FD' + ('+BRS' if f.brs else '') if f.fd else ('RTR' if f.rtr else 'CAN')
        print('%12.6f  CAN%d  %-8s  %-6s [%2d]  %s' % (f.t - t0, f.ch, id_text(f.id, f.ext), kind, len(f.data),
                                                       hexs(f.data)), file=out)


def cmd_csv(args, out=None):
    cap = load_capture(args.file)
    out = out or open_out(args)
    print('time_s,unix_s,channel,id_hex,extended,fd,brs,rtr,dlc,length,data_hex,box_uptime_s,controller_us,sector',
          file=out)
    t0 = cap.frames[0].t if cap.frames else 0.0
    for f in pick(cap.frames, args):
        print('%.6f,%s,%d,%s,%d,%d,%d,%d,%d,%d,%s,%d,%d,%d' % (
            f.t - t0, '%.6f' % cap.wall(f) if cap.wall_off is not None else '', f.ch, id_text(f.id, f.ext),
            f.ext, f.fd, f.brs, f.rtr, f.dlc, len(f.data), f.data.hex().upper(), f.up_s, f.ts_us, f.seq), file=out)


def candump_line(t, f, plain=False):
    """One line in the can-utils log format (candump -l / canplayer).

    123#DATA for classic frames, 123##<flags>DATA for CAN FD (flags: 1 = bit rate switch), 123#R for
    a remote frame; an extended ID is written with 8 digits. plain: CAN FD frames as 123#DATA too.
    """
    ident = id_text(f.id, f.ext)
    if f.rtr:
        body = '#R'
    elif f.fd and not plain:
        body = '##%X%s' % (1 if f.brs else 0, f.data.hex().upper())
    else:
        body = '#' + f.data.hex().upper()
    return '(%.6f) can%d %s%s' % (t, f.ch, ident, body)


def candump_savvy_line(t, f):
    """One line in candump's screen form, "(time) can1 334 [24] D8 8A ...", for SavvyCAN.

    SavvyCAN's candump reader (isCanDumpFile / loadCanDumpFile in its framefileio.cpp) takes this
    form with any length up to 64 and with no data at all. In the compact 123#DATA form it skips
    an empty frame ("123#"), reads the wrong ID from a "##" line, and its file check refuses more
    than 8 bytes. It has no way to say "remote frame" or "extended" here: a remote frame is written
    as an empty one, and SavvyCAN takes any ID above 7FF as extended.
    """
    data = b'' if f.rtr else f.data
    line = '(%.6f) can%d %s [%d]' % (t, f.ch, id_text(f.id, f.ext), len(data))
    return line + ''.join(' %02X' % b for b in data)


def cmd_candump(args, out=None):
    cap = load_capture(args.file)
    out = out or open_out(args)
    savvy = getattr(args, 'savvy', False)
    if savvy and args.plain:
        raise SystemExit('candump: --savvy and --plain are two different formats, give one of them')
    rtr = low_ext = 0
    for f in pick(cap.frames, args):
        if savvy:
            rtr += f.rtr
            low_ext += f.ext and f.id <= 0x7FF
            print(candump_savvy_line(cap.wall(f), f), file=out)
        else:
            print(candump_line(cap.wall(f), f, args.plain), file=out)
    if rtr:
        warn('%d remote frames are written as frames with no data: this format cannot mark them.' % rtr)
    if low_ext:
        warn('%d frames have an extended ID of 7FF or less: SavvyCAN will show those as standard IDs.' % low_ext)


# SavvyCAN's own CSV (its "GVRET Logs" file type), as its framefileio.cpp writes and reads it:
# time in microseconds, ID as 8 hex digits, true/false, Rx, bus, length, then always 8 byte
# columns, each followed by a comma. SavvyCAN's writer never gives a length above 8, its reader
# keeps only the first 8 bytes, and its file check refuses a file whose first row says more than 8.
# So a longer CAN FD frame is cut to its first 8 bytes here, and LEN says 8.
SAVVY_HEADER = 'Time Stamp,ID,Extended,Dir,Bus,LEN,D1,D2,D3,D4,D5,D6,D7,D8'


def savvy_line(t_us, f):
    data = list(f.data[:8])
    return '%d,%08X,%s,Rx,%d,%d,%s,' % (t_us, f.id, 'true' if f.ext else 'false', f.ch, len(data),
                                        ','.join('%02X' % b for b in data + [0] * (8 - len(data))))


def cmd_savvycan(args, out=None):
    cap = load_capture(args.file)
    out = out or open_out(args)
    print(SAVVY_HEADER, file=out)
    t0 = cap.frames[0].t if cap.frames else 0.0
    long_fd = 0
    for f in pick(cap.frames, args):
        long_fd += len(f.data) > 8
        print(savvy_line(int(round((f.t - t0) * 1e6)), f), file=out)
    if long_fd:
        warn('%d CAN FD frames have more than 8 bytes: this format holds only the first 8, the rest is cut. '
             'For all the bytes, load the file from "candump --savvy" in SavvyCAN instead.' % long_fd)


# ---- changes: one ID over time ------------------------------------------------------------------

def byte_columns(frames):
    """Per byte position: the list of (frame index, value) for the frames long enough to have it."""
    n = max((len(f.data) for f in frames), default=0)
    return [[f.data[i] for f in frames if len(f.data) > i] for i in range(n)]


def describe_byte(vals):
    """(kind, text) for one byte position. kind: const / busy / few / range."""
    distinct = sorted(set(vals))
    changes = sum(1 for a, b in zip(vals, vals[1:]) if a != b)
    if len(distinct) == 1:
        return 'const', 'always %02X' % distinct[0]
    if len(vals) > 4 and changes >= 0.9 * (len(vals) - 1) and len(distinct) > 4:
        return 'busy', 'changes in almost every logged frame (%d values, %02X..%02X): a counter, a checksum ' \
                       'or a fast value' % (len(distinct), distinct[0], distinct[-1])
    if len(distinct) <= 8:
        counts = ', '.join('%02X x%d' % (v, vals.count(v)) for v in distinct)
        return 'few', '%d values, changed %d times: %s  (a switch, a state or flags)' % (len(distinct), changes, counts)
    return 'range', '%d values from %02X to %02X (%d to %d), changed %d times  (a measured value?)' \
                    % (len(distinct), distinct[0], distinct[-1], distinct[0], distinct[-1], changes)


def cmd_changes(args, out=sys.stdout):
    cap = load_capture(args.file)
    p = lambda s='': print(s, file=out)
    if args.id is None:
        raise SystemExit('changes needs --id (and --ch if the ID is on more than one channel)')
    frames = pick(cap.frames, args)
    chans = sorted(set(f.ch for f in frames))
    if not frames:
        raise SystemExit('no frames with ID 0x%X%s in this capture' % (args.id, ' on CAN%d' % args.ch if args.ch else ''))
    if len(chans) > 1:
        raise SystemExit('ID 0x%X is on channels %s: add --ch' % (args.id, ', '.join(map(str, chans))))
    t0 = cap.frames[0].t
    span = frames[-1].t - frames[0].t
    p('%s: %d logged frames over %.1f s, %d data bytes' % (key_text(frames[0].key), len(frames), span,
                                                         max(len(f.data) for f in frames)))
    cols = byte_columns(frames)
    kinds = []
    p()
    for i, vals in enumerate(cols):
        kind, text = describe_byte(vals)
        kinds.append(kind)
        p('  byte %-2d  %s' % (i, text))
        if kind in ('few', 'range'):
            bits = []
            for b in range(8):
                flips = sum(1 for a, c in zip(vals, vals[1:]) if (a ^ c) >> b & 1)
                if flips:
                    bits.append('bit %d x%d' % (b, flips))
            p('           flipped: %s' % ', '.join(bits))
    p()
    watch = [i for i, k in enumerate(kinds) if k != 'const' and (args.all or k != 'busy')]
    if not watch:
        p('  Nothing to show over time: every byte is constant%s.' % ('' if args.all else ' or busy (try --all)'))
        return
    p('  Over time (a line each time byte %s changed; * marks the changed bytes; time in s from the start'
      % ', '.join(map(str, watch)))
    p('  of the capture):')
    prev, shown = None, 0
    for f in frames:
        d = f.data
        if prev is None:
            marks = set()
            show = True
        else:
            marks = set(i for i in range(max(len(d), len(prev))) if i >= len(d) or i >= len(prev) or d[i] != prev[i])
            show = any(i in marks for i in watch)
        if show:
            if shown >= args.limit:
                p('  ... more than %d lines: use --limit N for more' % args.limit)
                break
            p('  %10.3f  %s' % (f.t - t0, ''.join('%02X%s' % (b, '*' if i in marks else ' ') for i, b in enumerate(d))))
            shown += 1
        prev = d
    p()
    p('  Bit 0 is the lowest bit of a byte (value 1), bit 7 the highest (value 128).')


# ---- diff: two captures -------------------------------------------------------------------------

def cmd_diff(args, out=sys.stdout):
    a, b = load_capture(args.a), load_capture(args.b)
    p = lambda s='': print(s, file=out)
    ka, kb = by_key(pick(a.frames, args)), by_key(pick(b.frames, args))
    na, nb = os.path.basename(args.a), os.path.basename(args.b)
    p('A = %s (%d frames, %d IDs)' % (na, sum(map(len, ka.values())), len(ka)))
    p('B = %s (%d frames, %d IDs)' % (nb, sum(map(len, kb.values())), len(kb)))
    steady, sets, lens = [], [], []
    for key in sorted(set(ka) & set(kb)):
        ca, cb = byte_columns(ka[key]), byte_columns(kb[key])
        if len(ca) != len(cb):
            lens.append('%s: %d bytes in A, %d in B' % (key_text(key), len(ca), len(cb)))
        for i in range(min(len(ca), len(cb))):
            sa, sb = set(ca[i]), set(cb[i])
            if sa == sb:
                continue
            if len(sa) == 1 and len(sb) == 1:
                va, vb = min(sa), min(sb)
                x = va ^ vb
                bits = ', '.join('bit %d' % n for n in range(8) if x >> n & 1)
                steady.append('%s byte %-2d  A always %02X   B always %02X   (%s)' % (key_text(key), i, va, vb, bits))
                continue
            busy = describe_byte(ca[i])[0] == 'busy' or describe_byte(cb[i])[0] == 'busy'
            if (busy or len(sa) > 16 or len(sb) > 16) and not args.all:
                continue
            only_a, only_b = sorted(sa - sb), sorted(sb - sa)

            def lst(v):
                return ' '.join('%02X' % x for x in v[:12]) + (' ...' if len(v) > 12 else '') if v else '-'
            sets.append(('%s byte %-2d  only in A: %s   only in B: %s%s' % (
                key_text(key), i, lst(only_a), lst(only_b), '   (no value in common)' if not (sa & sb) else ''),
                bool(sa & sb)))
    p()
    p('Bytes with one value in A and another in B (the best candidates):')
    for s in steady or ['  none']:
        p('  ' + s.strip())
    p()
    p('Bytes that took different values (those with no value in common first):')
    for s, _ in sorted(sets, key=lambda e: e[1]) or [('none', 0)]:
        p('  ' + s)
    if lens:
        p()
        p('IDs whose length differs:')
        for s in lens:
            p('  ' + s)
    for name, only, other in (('A', sorted(set(ka) - set(kb)), ka), ('B', sorted(set(kb) - set(ka)), kb)):
        p()
        p('IDs only in %s:' % name)
        for key in only:
            p('  %s (%d frames)' % (key_text(key), len(other[key])))
        if not only:
            p('  none')
    if not args.all:
        p()
        p('Counters, checksums and fast values are left out (--all shows them).')


# ---- find: a known value ------------------------------------------------------------------------

AUTO_SCALES = [1, 0.5, 0.4, 0.25, 0.1, 0.01, 0.001]


def find_fields(frames, value, scales, offset, tol, min_share):
    """Fields that read `value` in at least min_share of an ID's frames.

    Returns {(key, first byte, kind, scale): (share, raw low, raw high, how many frames)}.
    kind: 'u8', 'u16le' (low byte first) or 'u16be' (high byte first).
    """
    found = {}
    for key, fl in by_key(frames).items():
        n = max(len(f.data) for f in fl)
        for i in range(n):
            for kind in ('u8', 'u16le', 'u16be'):
                width = 1 if kind == 'u8' else 2
                raws = []
                for f in fl:
                    d = f.data
                    if len(d) < i + width:
                        continue
                    if kind == 'u8':
                        raws.append(d[i])
                    elif kind == 'u16le':
                        raws.append(d[i] | d[i + 1] << 8)
                    else:
                        raws.append(d[i] << 8 | d[i + 1])
                if not raws:
                    continue
                for s in scales:
                    t = tol if tol is not None else abs(s) / 2
                    hits = [r for r in raws if abs(r * s + offset - value) <= t + 1e-9]
                    # a 16-bit hit whose raw value fits one byte is the 8-bit hit next to a zero byte
                    if not hits or (width == 2 and max(hits) < 256):
                        continue
                    share = len(hits) / len(raws)
                    if share >= min_share:
                        found[(key, i, kind, s)] = (share, min(raws), max(raws), len(raws))
    return found


def cmd_find(args, out=sys.stdout):
    p = lambda s='': print(s, file=out)
    scales = [args.scale] if args.scale is not None else AUTO_SCALES
    files = [(args.file, args.value)] + [(f, float(v)) for f, v in (args.also or [])]
    result = None
    for path, value in files:
        cap = load_capture(path)
        found = find_fields(pick(cap.frames, args), value, scales, args.offset, args.tol, args.share)
        p('%s: value %g: %d fields match' % (os.path.basename(path), value, len(found)))
        if result is None:
            result = found
        else:                                       # keep the fields that matched in every file
            result = {k: (min(v[0], found[k][0]), min(v[1], found[k][1]), max(v[2], found[k][2]), v[3])
                      for k, v in result.items() if k in found}
    names = {'u8': 'byte %d', 'u16le': 'bytes %d-%d, low byte first', 'u16be': 'bytes %d-%d, high byte first'}
    p()
    if len(files) > 1:
        p('%d fields match in all %d files:' % (len(result), len(files)))
    rows = sorted(result.items(), key=lambda e: (-e[1][0], e[1][1] == e[1][2], e[0]))
    for (key, i, kind, s), (share, lo, hi, n) in rows:
        where = names[kind] % ((i,) if kind == 'u8' else (i, i + 1))
        moved = 'steady' if lo == hi else 'raw %d..%d' % (lo, hi)
        p('  %-18s %-30s x %-5g %3d%% of %d frames  %s' % (key_text(key), where, s, round(share * 100), n, moved))
    if not rows:
        p('  nothing: try --scale, --tol or a lower --share')
    p()
    p('value = raw x scale%s. A steady byte that happens to hold the number shows up too: capture again at'
      % (' + %g' % args.offset if args.offset else ''))
    p('another value and give both: find A --value 78 --also B 64')


# ---- self-test ----------------------------------------------------------------------------------

class DlogMirror:
    """ol_disclog.c in Python: writes log sectors the way the firmware does (for the self-test)."""

    def __init__(self, nsect):
        self.nsect = nsect
        self.flash = bytearray(b'\xff' * (nsect * SECTOR))
        self.kept = [[] for _ in range(nsect)]      # the frames in each sector, for checking
        self.open_sector(0, 1)                      # ol_dlog_mount() on an erased flash

    def open_sector(self, s, seq):
        self.flash[s * SECTOR:(s + 1) * SECTOR] = b'\xff' * SECTOR
        struct.pack_into('<4I', self.flash, s * SECTOR, DLOG_MAGIC, seq, ~seq & 0xFFFFFFFF, 0)
        self.cur, self.seq, self.off = s, seq, DLOG_HDR
        self.kept[s] = []

    def append(self, f):
        total = REC_HDR + len(f.data)
        if self.off + total > SECTOR:
            self.open_sector((self.cur + 1) % self.nsect, self.seq + 1)
        rec = struct.pack('<4B3I', total, f.ch, f.flags, f.dlc, f.ts_us, f.up_s, f.id) + f.data
        o = self.cur * SECTOR + self.off
        self.flash[o:o + total] = rec
        self.off += total
        self.kept[self.cur].append(f)

    def sectors(self):
        """[(seq, 4096 bytes)] oldest first, as the box uploads them."""
        out = []
        for s in range(self.nsect):
            raw = bytes(self.flash[s * SECTOR:(s + 1) * SECTOR])
            if raw[:4] == b'OLG1':
                out.append((struct.unpack_from('<I', raw, 4)[0], raw, self.kept[s]))
        return sorted(out)


def container(meta, sectors):
    blob = CONTAINER_MAGIC + json.dumps(meta, separators=(',', ':')).encode() + b'\n'
    for seq, raw in sectors:
        blob += struct.pack('<I', seq) + raw
    return blob


def synth_frames(gear, soc, seconds=20, door_at=5.0):
    """A made-up car: [(true time in us, Frame)]. Each channel's controller counter starts elsewhere
    (CAN1's wraps during the run) and every frame is written 2 ms after it arrived."""
    ts_off = {1: 0xFFFFFFFF - 3000000, 2: 123456789, 3: 5000, 4: 4000000000}
    up0 = 1000                                      # the box has been up 1000 s
    ev = []

    def add(t_us, ch, can_id, flags, dlc, data):
        ev.append((t_us, len(ev), ch, can_id, flags, dlc, bytes(data)))

    for ms in range(0, seconds * 1000, 10):
        t = ms * 1000
        speed = min(ms // 4, 3000)                  # 0.01 km/h steps, 16 bits, low byte first
        d = [ms // 10 & 0xFF, speed & 0xFF, speed >> 8, 0, 0, 0, 0x5A, 0]
        d[7] = d[0] ^ d[1] ^ d[2] ^ d[6]
        add(t + 100, 1, 0x100, 0, 8, d)
        if ms % 100 == 0:                           # CAN FD + BRS, 12 bytes: battery % x 10, high byte first
            raw = int(round(soc * 10))
            add(t + 300, 1, 0x2A0, F_FD | F_BRS, 9, [1, 2, 3, 4, raw >> 8, raw & 0xFF, 0, 0, 0, 0, 0, 9])
            door = 0x08 if t >= door_at * 1e6 else 0     # body: gear in byte 1, a door in bit 3 of byte 0
            add(t + 500, 3, 0x3C0, 0, 4, [0x40 | door, gear, 0, 0xEE])
        if ms % 200 == 0:                           # 64 changing bytes: fills sectors
            add(t + 700, 4, 0x7F0, F_FD, 15, [(ms // 200 + k) & 0xFF for k in range(64)])
        if ms % 500 == 0:                           # extended ID, steady: battery % in one byte
            add(t + 900, 2, 0x18DAF110, F_EXT, 8, [0x10, 0x20, int(soc), 0, 0, 0, 0, 0])
    add(2000000 + 50, 3, 0x555, F_RTR, 2, [])       # a remote frame: no data
    add(3000000 + 60, 2, 0x001, 0, 0, [])           # an empty frame
    ev.sort()
    out = []
    for t_us, _, ch, can_id, flags, dlc, data in ev:
        f = Frame(0, ch, flags, dlc, (t_us + ts_off[ch]) & 0xFFFFFFFF, up0 + (t_us + 2000) // 1000000, can_id, data)
        out.append((t_us, f))
    return out


def py_filter(events):
    """The log filter of lr_frame() (lightres.c), enough for the self-test when no C compiler is there."""
    state, out = {}, []
    for t_us, f in events:
        now = t_us // 1000
        st = state.get(f.key)
        if st is None:
            keep = True
        elif st[0] != f.data:
            keep = now - st[1] >= CHANGED_GAP_MS
        else:
            keep = now - st[1] >= REPEAT_MS
        state[f.key] = (f.data, now if keep else st[1])
        if keep:
            out.append((t_us, f))
    return out


def c_harness(tmp):
    """Build fw/tools/lightres_selftest.c with the firmware's own ol_disclog.c and lightres.c.
    Returns the program's path, or None if there is no C compiler or the sources are not there."""
    here = os.path.dirname(os.path.abspath(__file__))
    repo = os.path.dirname(os.path.dirname(here))
    logic = os.path.join(repo, 'light', 'firmware', 'src', 'logic')
    lres = os.path.join(repo, 'fw', 'lib', 'lightres')
    src = [os.path.join(here, 'lightres_selftest.c'), os.path.join(logic, 'ol_disclog.c'),
           os.path.join(lres, 'lightres.c')]
    cc = next((shutil.which(c) for c in (os.environ.get('CC'), 'cc', 'gcc', 'clang') if c and shutil.which(c)), None)
    if cc is None or not all(os.path.exists(s) for s in src):
        return None
    exe = os.path.join(tmp, 'lightres_selftest')
    cmd = [cc, '-std=c99', '-O1', '-Wall', '-Wextra', '-Werror', '-I' + logic, '-I' + os.path.join(lres, 'include')] \
        + src + ['-o', exe]
    r = subprocess.run(cmd, stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
    if r.returncode != 0:
        raise SystemExit('selftest: the C harness did not build:\n' + r.stdout.decode(errors='replace'))
    return exe


def run_c(exe, tmp, events, nsect, name):
    """Feed the frames to the firmware's code. Returns (sectors, stats block, indexes logged)."""
    lines = ['%d %d %d %d %d %d %d %s' % (t_us // 1000, f.ch, f.flags, f.dlc, f.ts_us, f.up_s, f.id,
                                          f.data.hex() or '-') for t_us, f in events]
    base = os.path.join(tmp, name)
    r = subprocess.run([exe, str(nsect), base + '.sectors', base + '.nlr', base + '.logged'],
                       input=('\n'.join(lines) + '\n').encode(), stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
    if r.returncode != 0:
        raise SystemExit('selftest: the C harness failed: ' + r.stdout.decode(errors='replace'))
    with open(base + '.sectors', 'rb') as fh:
        blob = fh.read()
    sectors = [(struct.unpack_from('<I', blob, o)[0], blob[o + 4:o + 4 + SECTOR])
               for o in range(0, len(blob), 4 + SECTOR)]
    with open(base + '.nlr', 'rb') as fh:
        stats = fh.read()
    with open(base + '.logged') as fh:
        logged = [int(x) for x in fh.read().split()]
    return sectors, stats, logged


def selftest():
    import io

    def check(cond, what):
        if not cond:
            raise SystemExit('selftest FAILED: ' + what)

    def text(fn, **kw):
        ns = argparse.Namespace(ch=None, id=None, out=None, limit=0, all=False, plain=False, savvy=False, changed=False,
                                scale=None, offset=0.0, tol=None, share=0.8, also=None)
        for k, v in kw.items():
            setattr(ns, k, v)
        buf = io.StringIO()
        fn(ns, out=buf)
        return buf.getvalue()

    with tempfile.TemporaryDirectory() as tmp:
        exe = c_harness(tmp)
        paths = {}
        for name, gear, soc, nsect in (('park', 1, 78, 64), ('reverse', 2, 64, 64), ('wrap', 1, 78, 4)):
            events = synth_frames(gear, soc)
            if exe:
                # the firmware's own filter and log writer decide and write the bytes
                c_sectors, c_stats, logged_idx = run_c(exe, tmp, events, nsect, name)
                logged = [events[i] for i in logged_idx]
                check(logged == py_filter(events), name + ': the firmware filter logged other frames than expected')
            else:
                logged, c_sectors, c_stats = py_filter(events), None, None
            mirror = DlogMirror(nsect)
            for _, f in logged:
                mirror.append(f)
            m_sectors = mirror.sectors()
            if c_sectors is not None:
                check([(s, r) for s, r, _ in m_sectors] == c_sectors,
                      name + ': sectors written by the firmware code differ from this script\'s idea of the format')
            if name == 'wrap':
                check(mirror.seq > nsect, 'wrap: the log did not wrap')
            expect = [f for _, _, kept in m_sectors for f in kept]
            true_t = {id(f): t for t, f in logged}

            meta = {'capture': 7, 'unix': 1796000000, 'up': 1021, 'seq': mirror.seq, 'sectors': len(m_sectors),
                    'rates': [0, 0, 2, 5], 'fixed': [0, 0, 0, 1], 'fw': 'selftest'}
            path = paths[name] = os.path.join(tmp, name + '.nlc')
            with open(path, 'wb') as fh:
                fh.write(container(meta, [(s, r) for s, r, _ in m_sectors]))
            cap = load_capture(path)
            check(cap.bad == 0 and len(cap.frames) == len(expect), name + ': %d frames decoded, %d written'
                  % (len(cap.frames), len(expect)))
            # every frame comes back as written (compare per channel: sorting by time may interleave)
            for ch in (1, 2, 3, 4):
                got, want = [f for f in cap.frames if f.ch == ch], [f for f in expect if f.ch == ch]
                check(len(got) == len(want) and all(g.same(w) for g, w in zip(got, want)),
                      name + ': CAN%d frames differ from what was written' % ch)
                # times: 1000 s of uptime + the true time. CAN1 has frames at every part of a second, so
                # it is pinned within 30 ms; a channel whose frames come once a second can be half a second off
                for g, w in zip(got, want):
                    err = abs(g.t - (1000 + true_t[id(w)] / 1e6))
                    check(err < (0.03 if ch == 1 else 0.51), name + ': CAN%d time off by %.3f s' % (ch, err))
            first = next(f for f in cap.frames if f.ch == 1)
            want = next(f for f in expect if f.ch == 1)
            check(abs(cap.wall(first) - (1796000000 - 21 + true_t[id(want)] / 1e6)) < 0.03,
                  name + ': wall clock time is wrong')
            kinds = set((f.key, f.fd, f.brs, f.rtr, len(f.data)) for f in cap.frames)
            if name != 'wrap':
                for want in (((1, 0x100), False, False, False, 8), ((1, 0x2A0), True, True, False, 12),
                             ((2, 0x98DAF110), False, False, False, 8), ((3, 0x555), False, False, True, 0),
                             ((2, 0x001), False, False, False, 0), ((4, 0x7F0), True, False, False, 64)):
                    check(want in kinds, name + ': frame kind %r missing' % (want,))

            # the ID map block: from the firmware's lr_stats() if we have it
            if c_stats is not None:
                m = parse_stats(c_stats)
                full = idmap_from_frames([f for _, f in events])
                check(m.frames == full.frames and m.dropped == 0, name + ': ID map frame counts differ')
                check(len(m.rows) == len(full.rows), name + ': the ID map block has other IDs')
                for r, w in zip(m.rows, full.rows):
                    # w.n: the block has no "remote frame" flag, so only the frames know such an ID has no data
                    check((r.ch, r.key, r.count, r.dlc, r.fd, r.brs, r.changed, bytes(r.last[:w.n]),
                           bytes(r.min[:w.n]), bytes(r.max[:w.n])) ==
                          (w.ch, w.key, w.count, w.dlc, w.fd, w.brs, w.changed, bytes(w.last[:w.n]),
                           bytes(w.min[:w.n]), bytes(w.max[:w.n])), name + ': the ID map block reads differently')
                with open(os.path.join(tmp, name + '.nlr'), 'wb') as fh:
                    fh.write(c_stats)
                check('18DAF110' in text(cmd_ids, file=os.path.join(tmp, name + '.nlr')), 'ids from an ID map file')

        park, rev = paths['park'], paths['reverse']
        # the commands, on the made-up car
        info = text(cmd_info, file=park)
        check('capture        7' in info and '250k / 2M' in info and '500k / 1M (set in /admin)' in info, 'info')
        ids = text(cmd_ids, file=park)
        check('18DAF110' in ids and 'FD+BRS' in ids, 'ids')
        dump = text(cmd_dump, file=park, ch=3, id=0x3C0)
        check('CAN3  3C0' in dump and '40 01 00 EE' in dump and '48 01 00 EE' in dump, 'dump')
        check(text(cmd_csv, file=park).splitlines()[0].startswith('time_s,unix_s,channel,id_hex'), 'csv')
        cd = text(cmd_candump, file=park).splitlines()
        check(any(l.endswith('can2 18DAF110#10204E0000000000') for l in cd), 'candump: extended frame')
        check(any(' can1 2A0##101020304030C' in l for l in cd), 'candump: CAN FD frame')
        check(any(l.endswith('can3 555#R') for l in cd) and any(l.endswith('can2 001#') for l in cd), 'candump: RTR')
        check(all(l.startswith('(1795999') for l in cd), 'candump: Unix times')
        check(any(' can1 2A0#01020304030C' in l for l in text(cmd_candump, file=park, plain=True).splitlines()),
              'candump --plain')
        sv = text(cmd_savvycan, file=park, ch=2).splitlines()
        check(sv[0] == SAVVY_HEADER and sv[0].upper()[23] == 'D', 'savvycan header')
        check(any(l.endswith(',18DAF110,true,Rx,2,8,10,20,4E,00,00,00,00,00,') for l in sv), 'savvycan line')
        check(any(l.endswith(',00000001,false,Rx,2,0,00,00,00,00,00,00,00,00,') for l in sv), 'savvycan: empty frame')
        # SavvyCAN's file check refuses a length above 8 and its own writer always gives 8 byte columns,
        # so the 12-byte and 64-byte CAN FD frames must come out as LEN 8 with their first 8 bytes
        sv = text(cmd_savvycan, file=park).splitlines()
        rows = [l.split(',') for l in sv[1:]]
        check(all(len(r) == 15 and r[14] == '' and int(r[5]) <= 8 for r in rows), 'savvycan: 8 byte columns, LEN <= 8')
        check(any(l.endswith(',000002A0,false,Rx,1,8,01,02,03,04,03,0C,00,00,') for l in sv), 'savvycan: CAN FD frame cut to 8')
        check(any(r[1] == '000007F0' and r[5] == '8' for r in rows), 'savvycan: 64-byte frame cut to 8')
        # candump --savvy: the "[length] bytes" form, which SavvyCAN reads with up to 64 bytes and with none
        cs = text(cmd_candump, file=park, savvy=True).splitlines()
        check(len(cs) == len(cd), 'candump --savvy: every frame')
        for l in cs:
            tok = l.split(' ')
            check(len(tok) >= 4 and tok[0].startswith('(1795999') and tok[0].endswith(')') and
                  tok[3] == '[%d]' % (len(tok) - 4) and '#' not in l, 'candump --savvy: line form')
        check(any(' can1 2A0 [12] 01 02 03 04 03 0C 00 00 00 00 00 09' in l for l in cs), 'candump --savvy: CAN FD frame')
        check(any(' can4 7F0 [64] ' in l for l in cs), 'candump --savvy: 64 bytes')
        check(any(l.endswith(' can2 001 [0]') for l in cs) and any(l.endswith(' can3 555 [0]') for l in cs),
              'candump --savvy: empty and remote frames')
        check(any(l.endswith(' can2 18DAF110 [8] 10 20 4E 00 00 00 00 00') for l in cs), 'candump --savvy: extended frame')
        ch = text(cmd_changes, file=park, ch=3, id=0x3C0, limit=100)
        check('byte 0   2 values, changed 1 times: 40 x' in ch and 'flipped: bit 3 x1' in ch, 'changes: the door bit')
        check('byte 1   always 01' in ch and '48*01 00 EE' in ch, 'changes: time line')
        ch = text(cmd_changes, file=park, ch=1, id=0x100, limit=100)
        check('byte 0   changes in almost every logged frame' in ch, 'changes: the counter')
        df = text(cmd_diff, a=park, b=rev)
        check('CAN3 0x3C0 byte 1   A always 01   B always 02   (bit 0, bit 1)' in df, 'diff: the gear byte')
        check('CAN2 0x18DAF110 byte 2   A always 4E   B always 40' in df, 'diff: the battery byte')
        fd = text(cmd_find, file=park, value=78.0)
        check('CAN2 0x18DAF110    byte 2 ' in fd and 'bytes 4-5, high byte first' in fd, 'find')
        both = text(cmd_find, file=park, value=78.0, also=[[rev, '64']])
        rows = [l for l in both.splitlines() if l.startswith('  CAN')]
        check(len(rows) == 2 and 'CAN1 0x2A0' in both and 'CAN2 0x18DAF110' in both, 'find --also: %d rows' % len(rows))

        # a damaged sector is skipped, the rest still reads
        with open(park, 'rb') as fh:
            blob = bytearray(fh.read())
        first = blob.index(b'\n', 5) + 1
        whole = len(load_capture(park).frames)
        blob[first + 4 + 8] ^= 0xFF                 # the first sector's ~seq
        bad = os.path.join(tmp, 'bad.nlc')
        with open(bad, 'wb') as fh:
            fh.write(blob)
        cap = load_capture(bad, quiet=True)
        check(cap.bad == 1 and 0 < len(cap.frames) < whole, 'a damaged sector is not skipped')

    if exe:
        print('selftest ok (log sectors and the ID map came from the firmware\'s own C code: ol_disclog.c, lightres.c)')
    else:
        print('selftest ok (no C compiler found: the log sectors came from this script\'s own copy of the format, '
              'not from the firmware code)')


# ---- command line -------------------------------------------------------------------------------

def num(s):
    return int(s, 0)


def main():
    ap = argparse.ArgumentParser(description='Nova Light research captures and ID maps (docs/light-research.md)')
    sub = ap.add_subparsers(dest='cmd')

    def add(name, helptext, files=('file',), out=False):
        sp = sub.add_parser(name, help=helptext)
        for f in files:
            sp.add_argument(f)
        sp.add_argument('--ch', type=int, choices=[1, 2, 3, 4], help='only this channel')
        sp.add_argument('--id', type=num, help='only this CAN ID (0x123)')
        if out:
            sp.add_argument('-o', '--out', help='write to this file instead of the screen')
        return sp

    add('info', 'what is in a capture: time span, frames and IDs per channel, bit rates')
    sp = add('ids', 'the ID map: from a capture, or from an ID map (NLR1) file')
    sp.add_argument('--changed', action='store_true', help='only IDs whose data changed')
    sp = add('dump', 'the frames as text', out=True)
    sp.add_argument('--limit', type=int, default=0, help='stop after this many frames')
    add('csv', 'the frames as CSV, every field', out=True)
    sp = add('candump', 'can-utils candump log (can1..can4)', out=True)
    sp.add_argument('--plain', action='store_true',
                    help='write CAN FD frames as ID#data, for tools that do not know the ## of CAN FD')
    sp.add_argument('--savvy', action='store_true',
                    help='for SavvyCAN (file type "Candump/Kayak"): "ID [length] bytes", every byte of CAN FD frames')
    add('savvycan', 'SavvyCAN CSV (file type "GVRET Logs"): only the first 8 bytes of a frame', out=True)
    sp = add('changes', 'how each byte and bit of one ID changes over time')
    sp.add_argument('--all', action='store_true', help='also show lines when only counters / checksums changed')
    sp.add_argument('--limit', type=int, default=100, help='lines of the time list (100)')
    sp = add('diff', 'what differs between two captures', files=('a', 'b'))
    sp.add_argument('--all', action='store_true', help='also counters, checksums and fast values')
    sp = add('find', 'where a known value sits (8 and 16 bit fields, both byte orders)')
    sp.add_argument('--value', type=float, required=True, help='the value the car showed, e.g. 78')
    sp.add_argument('--scale', type=float, help='value = raw x scale (default: tries %s)'
                    % ', '.join('%g' % s for s in AUTO_SCALES))
    sp.add_argument('--offset', type=float, default=0.0, help='value = raw x scale + offset')
    sp.add_argument('--tol', type=float, help='how far off still counts (default: half a step)')
    sp.add_argument('--share', type=float, default=0.8, help='part of an ID\'s frames that must match (0.8)')
    sp.add_argument('--also', nargs=2, action='append', metavar=('FILE', 'VALUE'),
                    help='another capture and the value it had: only fields matching in all are shown')
    sub.add_parser('selftest', help='check this script against a made-up capture')

    args = ap.parse_args()
    cmds = {'info': cmd_info, 'ids': cmd_ids, 'dump': cmd_dump, 'csv': cmd_csv, 'candump': cmd_candump,
            'savvycan': cmd_savvycan, 'changes': cmd_changes, 'diff': cmd_diff, 'find': cmd_find}
    if args.cmd == 'selftest':
        selftest()
    elif args.cmd in cmds:
        try:
            cmds[args.cmd](args)
        except BrokenPipeError:
            pass
        except OSError as e:
            raise SystemExit(str(e))
    else:
        ap.print_help()


if __name__ == '__main__':
    main()
