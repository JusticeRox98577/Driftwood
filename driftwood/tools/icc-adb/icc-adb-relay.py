#!/usr/bin/env python3
"""ADB to the Fisker Ocean's ICC through Nova's reverse bridge.

The ICC refuses incoming connections on Wi-Fi, but it can connect out. Nova (Settings, ADB on this car,
"Reverse bridge to a computer") connects to this computer on port 7001 and joins that connection to the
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
"""
import argparse
import socket
import sys
import threading
import time

ADB_PORT = 15555
WAIT_S = 30
HOLD = 20       # refused connections kept open at once, see car_listener
cars: "list[socket.socket]" = []        # the car's waiting connections, oldest first
ready = threading.Condition()


def keepalive(s):
    """A car that drives off or sleeps never says goodbye: notice within about half a minute."""
    s.setsockopt(socket.SOL_SOCKET, socket.SO_KEEPALIVE, 1)
    for name, value in (("TCP_KEEPIDLE", 15), ("TCP_KEEPALIVE", 15), ("TCP_KEEPINTVL", 5), ("TCP_KEEPCNT", 3)):
        opt = getattr(socket, name, None)       # TCP_KEEPALIVE is the Mac's name for TCP_KEEPIDLE
        if opt is not None:
            try:
                s.setsockopt(socket.IPPROTO_TCP, opt, value)
            except OSError:
                pass


def close(s):
    # shutdown first: it wakes the other thread's recv on this socket, close alone doesn't
    try:
        s.shutdown(socket.SHUT_RDWR)
    except OSError:
        pass
    s.close()


def pipe(a, b):
    try:
        while True:
            d = a.recv(65536)
            if not d:
                break
            b.sendall(d)
    except OSError:
        pass
    close(a)
    close(b)


def alive(s):
    """Whether the car still holds this connection (it hasn't closed it, and keepalive hasn't given up on it)."""
    try:
        s.setblocking(False)
        return s.recv(1, socket.MSG_PEEK) != b""
    except BlockingIOError:
        return True
    except OSError:
        return False
    finally:
        try:
            s.setblocking(True)
        except OSError:
            pass


def take_car(timeout):
    """The car's newest live connection, or None after [timeout] seconds. Dead ones are dropped."""
    until = time.monotonic() + timeout
    with ready:
        while True:
            while cars:
                c = cars.pop()
                if alive(c):
                    return c
                close(c)
            left = until - time.monotonic()
            if left <= 0:
                return None
            ready.wait(left)


def car_listener(srv, car, port):
    refused = set()
    held = []       # refused connections, oldest first
    while True:
        c, (ip, _) = srv.accept()
        if ip != car:
            # Kept open, never read and never joined to adb: Nova connects again the moment a connection closes, so
            # closing at once would keep a car that isn't let in yet connecting thousands of times a second.
            keepalive(c)
            held.append(c)
            if len(held) > HOLD:
                close(held.pop(0))
            if ip not in refused and len(refused) < 50:
                refused.add(ip)
                print(f"refused a connection from {ip}. If that is your car, start this again with: {port} {ip}")
            continue
        keepalive(c)
        print(f"car connected from {ip}")
        with ready:
            for old in [o for o in cars if not alive(o)]:
                cars.remove(old)
                close(old)
            cars.append(c)
            ready.notify()


def listen(host, port, what):
    srv = socket.socket()
    srv.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
    try:
        srv.bind((host, port))
    except PermissionError:
        sys.exit(f"Can't use port {port} ({what}): ports below 1024 need sudo.")
    except OSError as e:
        sys.exit(f"Can't use port {port} ({what}): {e.strerror}. Is this script or another server already running?")
    srv.listen(8)
    return srv


def main():
    ap = argparse.ArgumentParser(description="ADB to the ICC through the reverse bridge")
    ap.add_argument("port", nargs="?", type=int, default=7001, help="the port the car connects to (80 or 443; default 7001)")
    ap.add_argument("car", nargs="?", help="the car's address on this network; nobody else is let in")
    a = ap.parse_args()
    # both ports first, here, so a port that can't be used stops the script with its reason
    car_srv = listen("0.0.0.0", a.port, "for the car")
    srv = listen("127.0.0.1", ADB_PORT, "for adb")
    threading.Thread(target=car_listener, args=(car_srv, a.car, a.port), daemon=True).start()
    if a.car:
        print(f"Waiting for the car ({a.car}) on port {a.port}. Then: adb connect 127.0.0.1:{ADB_PORT}")
    else:
        print(f"No car address given, so nobody is let in yet. Turn on the reverse bridge in Nova: this shows the car's "
              f"address when it tries port {a.port}.")
    while True:
        adb, _ = srv.accept()
        c = take_car(WAIT_S)
        if c is None:
            print("adb connected, but the car hasn't connected: turn on the reverse bridge in Nova")
            adb.close()
            continue
        print("adb session joined to the car")
        threading.Thread(target=pipe, args=(adb, c), daemon=True).start()
        threading.Thread(target=pipe, args=(c, adb), daemon=True).start()


if __name__ == "__main__":
    try:
        main()
    except KeyboardInterrupt:
        sys.exit(0)
