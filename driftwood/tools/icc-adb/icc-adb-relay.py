#!/usr/bin/env python3
"""ADB to the Fisker Ocean's ICC through Driftwood's reverse bridge.

The ICC refuses incoming connections on Wi-Fi, but it can connect out. Driftwood (Settings, Commands, "Reverse bridge
to a computer") connects to this computer on the car port and, once the first bytes come, joins that connection to the
car's own adbd. This script pairs it with your adb:

    sudo python3 icc-adb-relay.py 443 192.168.43.20
                                      (leave it running. 443: the car only connects out to web ports such as 443,
                                       and ports below 1024 need sudo. Without a number: 7001. Then the car's address:
                                       if you don't know it, leave it out, and this prints who tried to connect)
    adb connect 127.0.0.1:15555       (in another window)
    adb -s 127.0.0.1:15555 shell id

The car's port is open to the whole network, so only connections from the car's address are taken: anyone else there
could pose as the car to your adb. adb's side (15555) is on 127.0.0.1, so nobody else on the network can use it.
(15555, not 5555: adb takes whatever answers on 5555 to 5585 on this computer for an Android emulator.)

Why it is more than a pipe (2026-12-15): the ICC's adbd exits a few seconds after ANY of its TCP connections closes, and
init then kills every adb link to it (CoastPlay's, Driftwood's own, this bridge). A plain pipe closes the car link each
time adb drops its socket (`adb disconnect`, `adb connect` again, `adb kill-server`, an offline device being retried), so
adbd restarted under the next session: "device", the first command works, the next one "offline" / "error: closed".
So the relay keeps ONE car link (one adbd connection) for as long as the car keeps it, and adb clients come and go on
top of it: the relay answers a new client's hello with adbd's own (kept from the first), gives every stream an id of
its own on the car side, and closes a departed client's streams with CLSE instead of closing the link. The car link is
only closed when it is really dead (TCP error, keepalive), when the car closes it, or half a minute after the
last adb client left (a disconnect and connect or a kill-server fits in that; anyone at this computer could use the link
meanwhile). When the car's side ends, the adb client is closed too, so adb sees "offline" and connects again cleanly.
--plain gives the old one-pipe-per-session behaviour.

Also: one car link at a time (spare car connections wait, only the newest is kept, dead ones are dropped before use),
TCP keepalive and TCP_NODELAY on every socket, timestamped log lines.
"""
import argparse
import socket
import struct
import sys
import threading
import time

CNXN, AUTH, OPEN, OKAY, WRTE, CLSE, STLS = (0x4E584E43, 0x48545541, 0x4E45504F, 0x59414B4F, 0x45545257,
                                            0x45534C43, 0x534C5453)
NAMES = {CNXN: "CNXN", AUTH: "AUTH", OPEN: "OPEN", OKAY: "OKAY", WRTE: "WRTE", CLSE: "CLSE", STLS: "STLS"}
MAX_BODY = 16 * 1024 * 1024
MAX_DATA = 256 * 1024    # the largest packet adbd may send: a later client with an older adb takes it too
SPARE_WAIT = 30          # s an adb client waits for the car's spare connection
HELLO_WAIT = 25          # s for adbd's hello through the car (Driftwood waits up to 15 s for adbd itself)
IO_TIMEOUT = 5           # s per recv/send slice; idle links just loop
SEND_STALL = 120         # s a send may stall before the peer counts as gone
IDLE_CLOSE = 30          # s a car link is kept without an adb client: enough for adb to come straight back
ADB_PORT = 15555         # outside the ports adb scans for emulators and connects to by itself (5555 to 5585)
HOLD = 20                # refused connections kept open at once, see Relay.car_loop


def log(msg):
    print(time.strftime("%H:%M:%S ") + msg, flush=True)


def tune(s):
    """TCP_NODELAY (adb is small request/answer packets) and keepalive (~30 s idle, 10 s apart, 6 tries)."""
    try:
        s.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
        s.setsockopt(socket.SOL_SOCKET, socket.SO_KEEPALIVE, 1)
        if hasattr(socket, "SIO_KEEPALIVE_VALS"):                     # Windows
            s.ioctl(socket.SIO_KEEPALIVE_VALS, (1, 30_000, 10_000))
        else:
            for name, v in (("TCP_KEEPIDLE", 30), ("TCP_KEEPINTVL", 10), ("TCP_KEEPCNT", 6)):
                if hasattr(socket, name):
                    s.setsockopt(socket.IPPROTO_TCP, getattr(socket, name), v)
            if sys.platform == "darwin":
                s.setsockopt(socket.IPPROTO_TCP, 0x10, 30)               # TCP_KEEPALIVE (idle) on macOS
    except OSError:
        pass
    s.settimeout(IO_TIMEOUT)


def close(s):
    if s is None:
        return
    try:
        s.shutdown(socket.SHUT_RDWR)
    except OSError:
        pass
    try:
        s.close()
    except OSError:
        pass


def alive(s):
    """Whether a socket that should be quiet (a spare, a waiting client) is still open: a peek without waiting."""
    try:
        s.setblocking(False)
        try:
            return s.recv(1, socket.MSG_PEEK) != b""
        except (BlockingIOError, InterruptedError):
            return True
        finally:
            s.settimeout(IO_TIMEOUT)
    except OSError:
        return False


class Gone(Exception):
    pass


def recv_exact(s, n, stop=lambda: False, first_deadline=None):
    """n bytes; socket time-outs between slices are waited out unless [stop] says the link is no longer wanted."""
    buf = bytearray()
    while len(buf) < n:
        try:
            d = s.recv(n - len(buf))
        except socket.timeout:
            if stop():
                raise Gone("stopped")
            if first_deadline is not None and time.time() > first_deadline:
                raise Gone("no answer in time")
            continue
        except OSError as e:
            raise Gone(f"{type(e).__name__}: {e}")
        if not d:
            raise Gone("closed by the other side")
        buf += d
    return bytes(buf)


def send_all(s, data):
    """sendall with stalls waited out up to SEND_STALL (backpressure: the reader stops until the writer drains)."""
    view = memoryview(data)
    stalled = None
    while view:
        try:
            n = s.send(view)
            view = view[n:]
            stalled = None
        except socket.timeout:
            stalled = stalled or time.time()
            if time.time() - stalled > SEND_STALL:
                raise Gone(f"send stalled {SEND_STALL}s")
        except OSError as e:
            raise Gone(f"{type(e).__name__}: {e}")


def read_packet(s, stop=lambda: False, deadline=None):
    h = recv_exact(s, 24, stop, deadline)
    cmd, a0, a1, n, _chk, magic = struct.unpack("<6I", h)
    if magic != (cmd ^ 0xFFFFFFFF) or n > MAX_BODY:
        raise Gone(f"not an adb packet (0x{cmd:08x}): the link is out of step")
    return cmd, a0, a1, recv_exact(s, n, stop) if n else b""


def packet(cmd, a0, a1, body=b""):
    return struct.pack("<6I", cmd, a0, a1, len(body), sum(body) & 0xFFFFFFFF, cmd ^ 0xFFFFFFFF) + body


# ------------------------------------------------------------------------------------------------ spares from the car

class Spares:
    """Car connections waiting for adb (Driftwood keeps one ready). Newest first; dead ones are dropped."""

    def __init__(self):
        self.lock = threading.Condition()
        self.items = []

    def add(self, s, addr):
        with self.lock:
            old = self.items
            self.items = [(s, addr)]
            self.lock.notify_all()
        for o, _ in old:                     # never joined to adbd yet: closing them doesn't touch the car's adbd
            close(o)
        log(f"car connected from {addr} (spare ready{', replaced ' + str(len(old)) + ' older' if old else ''})")

    def take(self, timeout, still_wanted):
        end = time.time() + timeout
        with self.lock:
            while True:
                while self.items:
                    s, addr = self.items.pop(0)
                    if alive(s):
                        return s, addr
                    log(f"spare from {addr} was already closed: dropped")
                    close(s)
                left = end - time.time()
                if left <= 0 or not still_wanted():
                    return None, None
                self.lock.wait(min(left, 1.0))


# ------------------------------------------------------------------------------------------------ the kept car link

class CarLink:
    """One car connection joined to adbd, kept across adb clients. Stream ids on the car side are the relay's own."""

    def __init__(self, sock, addr, client_hello, adbd_hello):
        self.sock, self.addr = sock, addr
        self.client_hello = client_hello        # the first client's CNXN body (for the log only)
        self.adbd_hello = adbd_hello            # adbd's CNXN packet, replayed to every later client
        self.wlock = threading.Lock()
        self.lock = threading.Lock()
        self.client = None                      # the attached adb client (Client)
        self.next_id = 1
        self.dead = False
        self.since = self.left_at = time.time()  # left_at: since when no client is attached
        self.rx = self.tx = 0

    def send(self, data):
        with self.wlock:
            send_all(self.sock, data)
            self.tx += len(data)

    def new_id(self):
        with self.lock:
            i = self.next_id
            self.next_id = (self.next_id % 0x7FFFFFF0) + 1
            return i

    def attach(self, client):
        with self.lock:
            old, self.client = self.client, client
        if old is not None:
            self.detach(old, "a newer adb client came")

    def detach(self, client, why):
        """Closes [client]'s streams on adbd (CLSE) and its socket; the car link stays."""
        with self.lock:
            if self.client is client:
                self.left_at = time.time()          # first: run() may ask unwanted() between the two
                self.client = None
        if client.closed:
            return
        client.closed = True
        close(client.sock)
        n = 0
        for ours, remote in list(client.remote.items()):
            if remote and ours not in client.ended:
                try:
                    self.send(packet(CLSE, ours, remote))
                    n += 1
                except Gone:
                    break
        log(f"adb client {client.no} left ({why}); closed its {n} open stream(s) on the car"
            f"{'' if self.dead else '; car link kept'}")

    def unwanted(self):
        return self.dead or (self.client is None and time.time() - self.left_at > IDLE_CLOSE)

    def run(self):
        """Car to client. Packets for streams no client owns any more are answered with CLSE and dropped."""
        why = "?"
        try:
            while True:
                cmd, a0, a1, body = read_packet(self.sock, self.unwanted)
                if self.unwanted():                 # also while the car talks (an app on a port adb reverse left open)
                    raise Gone("stopped")
                self.rx += 24 + len(body)
                c = self.client
                if cmd == OPEN:                     # adbd opens a stream (adb reverse): to the client as is
                    if c is None:
                        self.send(packet(CLSE, 0, a0))
                        continue
                    try:
                        c.send(packet(cmd, a0, a1, body))
                    except Gone as e:               # the client went, not the car: the link stays
                        self.detach(c, f"send to adb failed: {e}")
                    continue
                if cmd in (OKAY, WRTE, CLSE):
                    theirs = c.local.get(a1) if c else None
                    if theirs is None:              # a departed client's stream
                        if cmd != CLSE:
                            self.send(packet(CLSE, a1, a0))
                        continue
                    if cmd == OKAY:
                        c.remote[a1] = a0
                    if cmd == CLSE:
                        c.ended.add(a1)
                    try:
                        c.send(packet(cmd, a0, theirs, body))
                    except Gone as e:
                        self.detach(c, f"send to adb failed: {e}")
                    continue
                if c is not None:                   # anything else (a second CNXN, AUTH): pass on
                    try:
                        c.send(packet(cmd, a0, a1, body))
                    except Gone as e:
                        self.detach(c, f"send to adb failed: {e}")
        except Gone as e:
            why = str(e)
            if why == "stopped" and not self.dead:
                why = f"no adb client for {IDLE_CLOSE} s"
        self.end(why)

    def end(self, why):
        if self.dead:
            return
        self.dead = True
        close(self.sock)
        log(f"car link from {self.addr} ended after {time.time() - self.since:.0f}s "
            f"(car->pc {self.rx} B, pc->car {self.tx} B): {why}")
        c = self.client
        if c is not None:
            with self.lock:
                self.client = None
            c.closed = True
            close(c.sock)                           # adb sees offline and connects again; the next takes a new spare
            log(f"adb client {c.no} closed so adb reconnects cleanly")


class Client:
    count = 0

    def __init__(self, sock):
        Client.count += 1
        self.no = Client.count
        self.sock = sock
        self.wlock = threading.Lock()
        self.closed = False
        self.ids = {}         # client's stream id -> ours
        self.local = {}       # ours -> client's stream id
        self.remote = {}      # ours -> adbd's id
        self.ended = set()    # ours, closed by adbd

    def send(self, data):
        with self.wlock:
            send_all(self.sock, data)

    def ours(self, link, theirs):
        i = self.ids.get(theirs)
        if i is None:
            i = link.new_id()
            self.ids[theirs] = i
            self.local[i] = theirs
        return i


# ------------------------------------------------------------------------------------------------ the relay

def listen(host, port, what):
    srv = socket.socket()
    srv.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
    try:
        srv.bind((host, port))
    except PermissionError:
        sys.exit(f"Can't use port {port} ({what}): ports below 1024 need sudo.")
    except OSError as e:
        sys.exit(f"Can't use port {port} ({what}): {e.strerror}. Is this script or another server already running?")
    srv.listen(16)
    return srv


class Relay:
    def __init__(self, car_port, adb_port=ADB_PORT, plain=False, host="0.0.0.0", car=None):
        self.car_port, self.adb_port, self.plain, self.host = car_port, adb_port, plain, host
        self.car = car                          # the car's address; nobody else is let in (None: nobody at all)
        self.spares = Spares()
        self.link = None
        self.link_lock = threading.Lock()       # one link being made at a time

    def start(self):
        # both ports first, here, so a port that can't be used stops the script with its reason
        self.car_srv = listen(self.host, self.car_port, "for the car")
        self.adb_srv = listen("127.0.0.1", self.adb_port, "for adb")
        threading.Thread(target=self.car_loop, daemon=True).start()
        threading.Thread(target=self.adb_loop, daemon=True).start()
        if self.car:
            log(f"Waiting for the car ({self.car}) on port {self.car_port}. Then: adb connect 127.0.0.1:{self.adb_port}"
                f"{' (plain pipes)' if self.plain else ''}")
        else:
            log(f"No car address given, so nobody is let in yet. Turn on the reverse bridge in Driftwood: this shows the "
                f"car's address when it tries port {self.car_port}.")

    def car_loop(self):
        refused = set()
        held = []                               # refused connections, oldest first
        while True:
            try:
                c, (ip, _) = self.car_srv.accept()
            except OSError:
                return
            tune(c)
            if ip != self.car:
                # Kept open, never read and never joined to adb: Driftwood connects again the moment a connection
                # closes, so closing at once would keep a car that isn't let in yet connecting over and over.
                held.append(c)
                if len(held) > HOLD:
                    close(held.pop(0))
                if ip not in refused and len(refused) < 50:
                    refused.add(ip)
                    log(f"refused a connection from {ip}. If that is your car, start this again with: {self.car_port} {ip}")
                continue
            self.spares.add(c, ip)

    def adb_loop(self):
        while True:
            try:
                a, _ = self.adb_srv.accept()
            except OSError:
                return
            tune(a)
            threading.Thread(target=self.serve_plain if self.plain else self.serve, args=(a,), daemon=True).start()

    # ---- kept link

    def serve(self, a):
        client = Client(a)
        try:
            cmd, a0, a1, body = read_packet(a, deadline=time.time() + 15)
        except Gone as e:
            log(f"adb client {client.no}: no hello ({e})")
            close(a)
            return
        if cmd != CNXN:
            log(f"adb client {client.no}: first packet {NAMES.get(cmd, hex(cmd))}, not CNXN: closed")
            close(a)
            return
        hello = packet(cmd, a0, min(a1, MAX_DATA), body)
        with self.link_lock:
            link = self.link
            if link is None or link.dead:
                link = self.open_link(client, hello, body)
                if link is None:
                    close(a)
                    return
                self.link = link
            else:
                if not alive(a):
                    log(f"adb client {client.no} left before it was joined")
                    close(a)
                    return
                try:
                    client.send(link.adbd_hello)
                except Gone:
                    close(a)
                    return
                log(f"adb client {client.no} joined the kept car link from {link.addr} (adbd's hello replayed)")
            link.attach(client)
        self.client_to_car(link, client)

    def open_link(self, client, hello, body):
        s, addr = self.spares.take(SPARE_WAIT, lambda: alive(client.sock))
        if s is None:
            log(f"adb client {client.no}: the car hasn't connected (or adb gave up): turn on the reverse bridge "
                f"in Driftwood")
            return None
        try:
            send_all(s, hello)
            deadline = time.time() + HELLO_WAIT
            while True:
                cmd, a0, a1, rbody = read_packet(s, deadline=deadline)
                if cmd == CNXN:
                    break
                if cmd == AUTH:
                    raise Gone("adbd asks for a key (AUTH): use --plain and allow the key on the car's screen")
                if cmd == STLS:
                    raise Gone("adbd wants TLS: use --plain")
        except Gone as e:
            log(f"car link from {addr}: no hello from adbd ({e}); closed")
            close(s)
            return None
        reply = packet(cmd, a0, a1, rbody)
        try:
            client.send(reply)
        except Gone:
            pass                                       # the link is still good for the next client
        link = CarLink(s, addr, body, reply)
        name = rbody.split(b";")[0].decode("ascii", "replace")
        log(f"adb client {client.no} joined to the car from {addr} ({name}, maxdata {a1}); car link kept from now on")
        threading.Thread(target=link.run, daemon=True).start()
        return link

    def client_to_car(self, link, c):
        why = "?"
        try:
            while not c.closed and not link.dead:
                cmd, a0, a1, body = read_packet(c.sock, lambda: c.closed or link.dead)
                if cmd in (OPEN, OKAY, WRTE, CLSE):
                    if a0:                           # 0: it refuses a stream adbd opened (adb reverse): as it is
                        a0 = c.ours(link, a0)        # the client's own stream id -> ours, unique on the link
                        if cmd == CLSE:
                            c.ended.add(a0)
                        if cmd == OKAY:
                            c.remote.setdefault(a0, a1)  # a stream adbd opened
                elif cmd == CNXN:                    # a second hello on the same socket: answer it ourselves
                    c.send(link.adbd_hello)
                    continue
                try:
                    link.send(packet(cmd, a0, a1, body))
                except Gone as e:
                    link.end(f"send to the car failed: {e}")
                    break
        except Gone as e:
            why = str(e)
        link.detach(c, why)                          # closes it also when the link ended while it was joining

    # ---- plain pipes (the old behaviour, with logging and keepalive)

    def serve_plain(self, a):
        s, addr = self.spares.take(SPARE_WAIT, lambda: alive(a))
        if s is None:
            log("adb connected, but the car hasn't connected: turn on the reverse bridge in Driftwood")
            close(a)
            return
        log(f"adb session joined to the car from {addr} (plain)")
        done = threading.Event()

        def pipe(x, y, name):
            n = 0
            why = "closed"
            try:
                while not done.is_set():
                    try:
                        d = x.recv(65536)
                    except socket.timeout:
                        continue
                    if not d:
                        break
                    send_all(y, d)
                    n += len(d)
            except (OSError, Gone) as e:
                why = str(e)
            if not done.is_set():
                done.set()
                log(f"plain session ended: {name} {why} ({n} B)")
            close(x)
            close(y)

        threading.Thread(target=pipe, args=(a, s, "adb->car"), daemon=True).start()
        threading.Thread(target=pipe, args=(s, a, "car->adb"), daemon=True).start()


def arguments(argv=None):
    p = argparse.ArgumentParser(description="ADB to the ICC through Driftwood's reverse bridge")
    p.add_argument("port", nargs="?", type=int, default=7001, help="the port the car connects to (80 or 443; default 7001)")
    p.add_argument("car", nargs="?", help="the car's address on this network; nobody else is let in")
    p.add_argument("--plain", action="store_true", help="one pipe per adb session, without the kept car link")
    return p.parse_args(argv)


def main():
    args = arguments()
    Relay(args.port, plain=args.plain, car=args.car).start()
    try:
        while True:
            time.sleep(3600)
    except KeyboardInterrupt:
        pass


if __name__ == "__main__":
    main()
