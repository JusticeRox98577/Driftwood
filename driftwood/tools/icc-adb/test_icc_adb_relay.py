#!/usr/bin/env python3
"""Local test of icc-adb-relay.py: a fake ICC adbd (with the ICC's quirk: it restarts a few seconds after any of its
TCP connections closes, dropping every link), a fake Driftwood (its reverse bridge as in LocalAdb.startReverse: one
spare connection, joined to adbd on the first bytes), and adb clients (a small Python one, and the real adb on a
private server port when it is on PATH). Nothing here talks to a car.

    python test_icc_adb_relay.py            (exit 0 = all passed)
"""
import importlib.util
import os
import shutil
import socket
import struct
import subprocess
import sys
import tempfile
import threading
import time

HERE = os.path.dirname(os.path.abspath(__file__))
spec = importlib.util.spec_from_file_location("relay", os.path.join(HERE, "icc-adb-relay.py"))
relay = importlib.util.module_from_spec(spec)
spec.loader.exec_module(relay)
packet, CNXN, OPEN, OKAY, WRTE, CLSE = relay.packet, relay.CNXN, relay.OPEN, relay.OKAY, relay.WRTE, relay.CLSE


def free_port():
    s = socket.socket()
    s.bind(("127.0.0.1", 0))
    p = s.getsockname()[1]
    s.close()
    return p


def read_packet(s, timeout=10):
    s.settimeout(timeout)
    h = b""
    while len(h) < 24:
        d = s.recv(24 - len(h))
        if not d:
            raise EOFError("closed")
        h += d
    cmd, a0, a1, n, _, _ = struct.unpack("<6I", h)
    body = b""
    while len(body) < n:
        d = s.recv(n - len(body))
        if not d:
            raise EOFError("closed")
        body += d
    return cmd, a0, a1, body


class FakeAdbd:
    """adbd without a key; restarts RESTART_AFTER s after any connection closes (the ICC: init kills the group)."""
    RESTART_AFTER = 1.0
    DOWN_FOR = 2.0

    def __init__(self):
        self.port = free_port()
        self.conns = set()
        self.lock = threading.Lock()
        self.restarts = 0
        self.connections = 0
        self.pushed = {}
        self.max_data = []                                 # what each hello allows it to send
        self.refused = []                                  # streams it opened that the client refused (CLSE from id 0)
        self.restart_pending = False
        self.listen()

    def listen(self):
        self.srv = socket.socket()
        self.srv.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
        self.srv.bind(("127.0.0.1", self.port))
        self.srv.listen(8)
        threading.Thread(target=self.accept_loop, args=(self.srv,), daemon=True).start()

    def accept_loop(self, srv):
        while True:
            try:
                c, _ = srv.accept()
            except OSError:
                return
            with self.lock:
                self.conns.add(c)
                self.connections += 1
            threading.Thread(target=self.serve, args=(c,), daemon=True).start()

    def closed(self, c):
        with self.lock:
            if c not in self.conns:
                return                                     # dropped by a restart: no new one
            self.conns.discard(c)
            if self.restart_pending:
                return
            self.restart_pending = True
        threading.Timer(self.RESTART_AFTER, self.restart).start()

    def restart(self):
        with self.lock:
            self.restarts += 1
            conns, self.conns = self.conns, set()
            self.restart_pending = False
        relay.close(self.srv)                              # shutdown too: a close alone leaves accept() on the port
        for c in conns:
            relay.close(c)
        time.sleep(self.DOWN_FOR)
        self.listen()

    def serve(self, c):
        nxt = [1000]
        streams = {}
        try:
            while True:
                cmd, a0, a1, body = read_packet(c, timeout=3600)
                if cmd == CNXN:
                    self.max_data.append(a1)
                    c.sendall(packet(CNXN, 0x01000000, 256 * 1024,
                                     b"device::ro.product.name=titan_fisker_ed;ro.product.model=fake;features=\x00"))
                elif cmd == OPEN:
                    nxt[0] += 1
                    me = nxt[0]
                    svc = body.rstrip(b"\x00").decode()
                    c.sendall(packet(OKAY, me, a0))
                    if svc.startswith("shell:"):
                        out = self.shell(svc[6:]).encode()
                        c.sendall(packet(WRTE, me, a0, out))
                        streams[me] = ("shell", a0, b"")
                    elif svc == "sync:":
                        streams[me] = ("sync", a0, b"")
                    else:
                        c.sendall(packet(CLSE, me, a0))
                elif cmd == OKAY:
                    st = streams.get(a1)
                    if st and st[0] == "shell":
                        c.sendall(packet(CLSE, a1, st[1]))
                        streams.pop(a1, None)
                elif cmd == WRTE:
                    st = streams.get(a1)
                    c.sendall(packet(OKAY, a1, a0))
                    if st and st[0] == "sync":
                        buf = st[2] + body
                        buf = self.sync(c, a1, st[1], buf)
                        streams[a1] = ("sync", st[1], buf)
                elif cmd == CLSE:
                    if a0 == 0:
                        self.refused.append(a1)
                    st = streams.pop(a1, None)
                    if st:
                        c.sendall(packet(CLSE, a1, a0))
        except (EOFError, OSError):
            pass
        relay.close(c)
        self.closed(c)

    def shell(self, cmd):
        if cmd.startswith("echo "):
            return cmd[5:] + "\n"
        if cmd == "getprop ro.product.name":
            return "titan_fisker_ed\n"
        return "ok\n"

    def sync(self, c, me, theirs, buf):
        """The parts of adb's file service that `adb push` uses (STAT, SEND, DATA, DONE, QUIT)."""
        def answer(b):
            c.sendall(packet(WRTE, me, theirs, b))
        while len(buf) >= 8:
            sid, n = buf[:4], struct.unpack("<I", buf[4:8])[0]
            if sid in (b"STAT", b"SEND", b"LST2", b"STA2", b"LIST"):
                if len(buf) < 8 + n:
                    break
                arg, buf = buf[8:8 + n], buf[8 + n:]
                if sid == b"STAT":
                    answer(b"STAT" + struct.pack("<3I", 0, 0, 0))
                elif sid == b"SEND":
                    self.current = arg.decode().rsplit(",", 1)[0]
                    self.pushed[self.current] = bytearray()
                else:
                    answer(b"FAIL" + struct.pack("<I", 3) + b"nop")
            elif sid == b"DATA":
                if len(buf) < 8 + n:
                    break
                self.pushed[self.current] += buf[8:8 + n]
                buf = buf[8 + n:]
            elif sid == b"DONE":
                buf = buf[8:]
                answer(b"OKAY" + struct.pack("<I", 0))
            elif sid == b"QUIT":
                buf = buf[8:]
                c.sendall(packet(CLSE, me, theirs))
            else:
                raise EOFError("bad sync id %r" % sid)
        return buf


class FakeDriftwood:
    """LocalAdb.startReverse: connect out, wait for the first bytes, join to adbd, pipe; a new spare right away."""

    def __init__(self, relay_port, adbd_port):
        self.relay_port, self.adbd_port = relay_port, adbd_port
        self.on = True
        self.links = []
        threading.Thread(target=self.loop, daemon=True).start()

    def loop(self):
        while self.on:
            try:
                pc = socket.create_connection(("127.0.0.1", self.relay_port), 3)
                pc.settimeout(None)
                first = pc.recv(4096)
                if not first or not self.on:
                    pc.close()
                    continue
                up = None
                end = time.time() + 15
                while up is None:
                    try:
                        up = socket.create_connection(("127.0.0.1", self.adbd_port), 2)
                    except OSError:
                        if time.time() > end:
                            break
                        time.sleep(0.5)
                if up is None:
                    pc.close()
                    continue
                up.settimeout(None)
                up.sendall(first)
                self.links.append(pc)
                for a, b in ((pc, up), (up, pc)):
                    threading.Thread(target=self.pipe, args=(a, b), daemon=True).start()
            except OSError:
                time.sleep(0.5)

    @staticmethod
    def pipe(a, b):
        try:
            while True:
                d = a.recv(65536)
                if not d:
                    break
                b.sendall(d)
        except OSError:
            pass
        relay.close(a)
        relay.close(b)

    def drop_links(self):
        """The car side of every joined link goes (Wi-Fi gone, Driftwood restarted)."""
        for s in self.links:
            relay.close(s)
        self.links.clear()


class Client:
    """A minimal adb host: hello, then shell commands, each on a new stream, on one connection."""

    def __init__(self, port):
        self.s = socket.create_connection(("127.0.0.1", port), 5)
        self.s.sendall(packet(CNXN, 0x01000001, 1024 * 1024, b"host::features=shell_v2,cmd\x00"))
        cmd, _, _, body = read_packet(self.s, 60)
        assert cmd == CNXN, hex(cmd)
        assert b"titan_fisker_ed" in body, body
        self.next = 1

    def shell(self, command, timeout=10):
        me = self.next
        self.next += 1
        self.s.sendall(packet(OPEN, me, 0, f"shell:{command}\x00".encode()))
        out = b""
        remote = 0
        while True:
            cmd, a0, a1, body = read_packet(self.s, timeout)
            if a1 != me:
                continue
            if cmd == OKAY:
                remote = a0
            elif cmd == WRTE:
                out += body
                self.s.sendall(packet(OKAY, me, a0))
            elif cmd == CLSE:
                self.s.sendall(packet(CLSE, me, remote))
                return out.decode()

    def open_and_leave(self, command):
        """Opens a stream and goes away without closing it (adb killed mid-command)."""
        self.s.sendall(packet(OPEN, self.next, 0, f"shell:{command}\x00".encode()))
        self.next += 1
        read_packet(self.s, 10)

    def close(self):
        relay.close(self.s)


def setup(plain=False):
    adbd = FakeAdbd()
    car_port, adb_port = free_port(), free_port()
    r = relay.Relay(car_port, adb_port, plain=plain, host="127.0.0.1", car="127.0.0.1")
    r.start()
    dw = FakeDriftwood(car_port, adbd.port)
    time.sleep(0.5)
    return adbd, r, dw, adb_port


failures = []


def check(name, ok, detail=""):
    print(("PASS " if ok else "FAIL ") + name + (f"  ({detail})" if detail else ""), flush=True)
    if not ok:
        failures.append(name)


def test_kept_link():
    adbd, r, dw, port = setup()
    c1 = Client(port)
    check("first command", c1.shell("echo one") == "one\n")
    check("second command, same client", c1.shell("echo two") == "two\n")
    c1.open_and_leave("echo left")
    c1.close()                                           # adb disconnect / kill-server / offline retry
    time.sleep(2.5)                                      # longer than the fake adbd's restart delay
    c2 = Client(port)
    outs = [c2.shell(f"echo n{i}") for i in range(5)]
    check("new client after the old one left: 5 commands", outs == [f"n{i}\n" for i in range(5)], str(outs))
    c2.close()
    for i in range(5):                                   # connect / disconnect churn
        c = Client(port)
        c.shell("echo churn")
        c.close()
    time.sleep(2.5)
    c3 = Client(port)
    check("after 5 connect/disconnect cycles", c3.shell("echo still") == "still\n")
    check("adbd never restarted", adbd.restarts == 0, f"restarts={adbd.restarts}")
    check("one adbd connection for all clients", adbd.connections == 1, f"connections={adbd.connections}")
    c3.close()
    return adbd, r, dw, port


def test_car_drop(adbd, r, dw, port):
    c = Client(port)
    c.shell("echo before")
    dw.drop_links()                                      # the car link goes
    try:
        c.shell("echo after", timeout=5)
        check("adb client closed when the car link goes", False, "still answered")
    except (EOFError, OSError):
        check("adb client closed when the car link goes", True)
    time.sleep(FakeAdbd.RESTART_AFTER + FakeAdbd.DOWN_FOR + 0.5)  # the fake adbd restarts on that close, as the ICC's
    c2 = Client(port)
    check("reconnect on a new spare after the car link went", c2.shell("echo again") == "again\n")
    c2.close()


def wait_for(cond, timeout=5):
    end = time.time() + timeout
    while not cond() and time.time() < end:
        time.sleep(0.05)
    return cond()


def test_protocol_edges():
    adbd, r, dw, port = setup()
    c = Client(port)
    check("adbd told a packet size every adb takes", adbd.max_data == [relay.MAX_DATA], str(adbd.max_data))
    c.s.sendall(packet(CLSE, 0, 77))                     # adb refuses a stream adbd opened (adb reverse)
    check("a refused stream reaches adbd as a refusal", wait_for(lambda: adbd.refused == [77]), str(adbd.refused))

    # adbd opens a stream just as the adb client goes: only the client is dropped
    class Dead:
        no, closed, remote, ended = 99, False, {}, set()
        sock = None

        def send(self, _):
            raise relay.Gone("gone")
    link = r.link
    c.close()
    wait_for(lambda: link.client is None)
    link.client = Dead()
    with adbd.lock:
        car = next(iter(adbd.conns))
    car.sendall(packet(OPEN, 78, 0, b"tcp:1\x00"))
    wait_for(lambda: link.client is None)
    check("the car link outlives a client that is gone", not link.dead and link.client is None)


def test_idle_link_closes():
    relay.IO_TIMEOUT, relay.IDLE_CLOSE, old = 0.2, 1, (relay.IO_TIMEOUT, relay.IDLE_CLOSE)
    try:
        adbd, r, dw, port = setup()
        c = Client(port)
        time.sleep(1.5)
        check("a link with an adb client stays", not r.link.dead and c.shell("echo in") == "in\n")
        first = r.link
        c.close()
        check("a link without one closes after a while", wait_for(lambda: first.dead))
        time.sleep(FakeAdbd.RESTART_AFTER + FakeAdbd.DOWN_FOR + 0.5)
        c = Client(port)                                 # adb connect later: a new link, on the spare
        check("adb connects again after that", c.shell("echo back") == "back\n" and r.link is not first)

        # an app in the car keeps knocking on a port left by adb reverse: that isn't an adb client
        busy = r.link
        with adbd.lock:
            car = next(iter(adbd.conns))
        c.close()
        end = time.time() + 5
        try:
            while not busy.dead and time.time() < end:
                car.sendall(packet(OPEN, 79, 0, b"tcp:1\x00"))
                time.sleep(0.05)
        except OSError:
            pass                                         # closed under it: what we wait for
        check("a link only the car talks on closes too", busy.dead)
    finally:
        relay.IO_TIMEOUT, relay.IDLE_CLOSE = old


def test_leaving_after_a_long_session():
    """IDLE_CLOSE starts when the client leaves: at no moment does a link just left look unused for longer."""
    adbd, r, dw, port = setup()
    c = Client(port)
    c.shell("echo in")
    seen = []

    class Watched(relay.CarLink):                        # asks as run() may, between any two steps of detach()
        def __setattr__(self, name, value):
            super().__setattr__(name, value)
            if name in ("client", "left_at"):
                seen.append(self.unwanted())
    link = r.link
    link.left_at = 0                                     # no client since long ago, before this one
    link.__class__ = Watched
    c.close()
    wait_for(lambda: link.client is None and len(seen) >= 2)
    check("a link just left after a long session isn't closed at once", seen == [False, False] and not link.dead,
          str(seen))


def test_defaults():
    port = relay.ADB_PORT
    check("adb's port is outside the ones adb claims by itself", not 5555 <= port <= 5585, str(port))
    text = open(os.path.join(HERE, "icc-adb-relay.py"), encoding="utf-8").read()
    check("the instructions say that port", f"adb connect 127.0.0.1:{port}" in text and "127.0.0.1:5555" not in text)
    a = relay.arguments(["443", "192.0.2.10"])
    check("the car's port, then its address", (a.port, a.car, a.plain) == (443, "192.0.2.10", False), str(a))
    check("without an address nobody is let in", relay.arguments([]).car is None)
    check("the car link ends soon after the last adb client", 5 <= relay.IDLE_CLOSE <= 60, f"{relay.IDLE_CLOSE} s")


def test_only_the_car():
    for car in (None, "192.0.2.10"):
        r = relay.Relay(free_port(), free_port(), host="127.0.0.1", car=car)
        r.start()
        s = socket.create_connection(("127.0.0.1", r.car_port), 3)
        s.settimeout(0.7)
        try:
            got = s.recv(1)
        except socket.timeout:
            got = "open"
        check(f"another address isn't taken for the car ({car}), nor closed at once", got == "open" and not r.spares.items)
        s.close()
    r = relay.Relay(free_port(), free_port(), host="127.0.0.1", car="127.0.0.1")
    r.start()
    s = socket.create_connection(("127.0.0.1", r.car_port), 3)
    check("the car's own is", wait_for(lambda: len(r.spares.items) == 1))
    s.close()


def test_plain_shows_bug():
    adbd, r, dw, port = setup(plain=True)
    c1 = Client(port)
    c1.shell("echo one")
    c1.close()
    time.sleep(0.2)
    c2 = Client(port)
    first = c2.shell("echo a")
    time.sleep(FakeAdbd.RESTART_AFTER + 0.5)
    try:
        second = c2.shell("echo b", timeout=3)
    except (EOFError, OSError) as e:
        second = f"<{type(e).__name__}>"
    check("plain pipes show the failure (1st command ok, 2nd dead)",
          first == "a\n" and second != "b\n" and adbd.restarts >= 1, f"first={first!r} second={second!r}")
    c2.close()


def test_real_adb():
    adb = shutil.which("adb")
    if not adb:
        print("SKIP real adb (not on PATH)")
        return
    adbd, r, dw, port = setup()
    sp = str(free_port())                                # a private adb server: the user's own server is untouched
    env = dict(os.environ, ADB_MDNS="0", ADB_MDNS_AUTO_CONNECT="0")
    serial = f"127.0.0.1:{port}"

    def run(*a, timeout=60):
        p = subprocess.run([adb, "-P", sp] + list(a), capture_output=True, text=True, timeout=timeout, env=env)
        return (p.stdout + p.stderr).strip()

    try:
        run("start-server")
        print("  ", run("connect", serial))
        outs = [run("-s", serial, "shell", f"echo real{i}") for i in range(3)]
        check("real adb: 3 shell commands", outs == ["real0", "real1", "real2"], str(outs))
        blob = os.urandom(5 * 1024 * 1024)
        with tempfile.NamedTemporaryFile(delete=False) as f:
            f.write(blob)
        out = run("-s", serial, "push", f.name, "/data/local/tmp/t.bin", timeout=120)
        os.unlink(f.name)
        check("real adb: 5MB push", bytes(adbd.pushed.get("/data/local/tmp/t.bin", b"")) == blob, out[-120:])
        run("disconnect", serial)
        time.sleep(2.5)
        print("  ", run("connect", serial))
        outs = [run("-s", serial, "shell", f"echo again{i}") for i in range(3)]
        check("real adb: disconnect + connect, 3 more commands", outs == ["again0", "again1", "again2"], str(outs))
        run("kill-server")
        time.sleep(2.5)
        run("start-server")
        print("  ", run("connect", serial))
        check("real adb: after kill-server", run("-s", serial, "shell", "echo k") == "k")
        check("real adb: adbd never restarted", adbd.restarts == 0,
              f"restarts={adbd.restarts} connections={adbd.connections}")
    finally:
        run("kill-server")


if __name__ == "__main__":
    state = test_kept_link()
    test_car_drop(*state)
    test_defaults()
    test_only_the_car()
    test_protocol_edges()
    test_idle_link_closes()
    test_leaving_after_a_long_session()
    test_plain_shows_bug()
    test_real_adb()
    print("ALL PASSED" if not failures else f"FAILED: {failures}")
    sys.exit(1 if failures else 0)
