#!/usr/bin/env python3
"""ADB to the Fisker Ocean's ICC through Nova's reverse bridge.

The ICC refuses incoming connections on Wi-Fi, but it can connect out. Nova (Settings, ADB on this car,
"Reverse bridge to a computer") connects to this computer on port 7001 and joins that connection to the
car's own adbd. This script pairs it with your adb:

    sudo python3 icc-adb-relay.py 443 (leave it running; the car only connects out to web ports such as
                                       443, and ports below 1024 need sudo. Without a number: 7001)
    adb connect 127.0.0.1:5555        (in another window)
    adb shell id

Only listens on 7001 for the car; adb's side (5555) is on 127.0.0.1, so nobody else on the network can use it.
"""
import socket
import sys
import threading
import queue

CAR_PORT = int(sys.argv[1]) if len(sys.argv) > 1 else 7001
ADB_PORT = 5555
cars: "queue.Queue[socket.socket]" = queue.Queue()


def pipe(a, b):
    try:
        while True:
            d = a.recv(65536)
            if not d:
                break
            b.sendall(d)
    except OSError:
        pass
    for s in (a, b):
        try:
            s.close()
        except OSError:
            pass


def car_listener():
    srv = socket.socket()
    srv.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
    srv.bind(("0.0.0.0", CAR_PORT))
    srv.listen(8)
    while True:
        c, addr = srv.accept()
        print(f"car connected from {addr[0]}")
        cars.put(c)


def main():
    threading.Thread(target=car_listener, daemon=True).start()
    srv = socket.socket()
    srv.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
    srv.bind(("127.0.0.1", ADB_PORT))
    srv.listen(4)
    print(f"Waiting for the car on port {CAR_PORT}. Then: adb connect 127.0.0.1:{ADB_PORT}")
    while True:
        a, _ = srv.accept()
        try:
            c = cars.get(timeout=30)
        except queue.Empty:
            print("adb connected, but the car hasn't connected: turn on the reverse bridge in Nova")
            a.close()
            continue
        print("adb session joined to the car")
        threading.Thread(target=pipe, args=(a, c), daemon=True).start()
        threading.Thread(target=pipe, args=(c, a), daemon=True).start()


if __name__ == "__main__":
    main()
