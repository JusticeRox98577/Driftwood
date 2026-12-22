#!/usr/bin/env python3
"""Nova Box stream test, computer side: sends H.264 video to Nova's Stream test on the ICC and measures
how long a touch takes to come back as a changed picture.

The ICC can only connect out to ports 80 and 443, so this listens on port 80 (sudo on a Mac). Nova
connects to it, the script encodes frames with ffmpeg (x264, zero latency: one frame in, one frame out)
and sends one frame per message. A tap on the car flashes a white square into the next frame and tags
that frame with the tap's number, so the car can time tap -> picture on its own clock.

    sudo python3 stream_server.py             test picture (moving bar, flash on tap)
    sudo python3 stream_server.py --screen --allow <the car's address>
                                              this Mac's screen instead (for the feel; taps not timed)
    options: --port 80 --fps 30 --bitrate 6M --size 1080x1920 --allow <the car's address>

Anyone on the network can connect to this port, so your screen is only sent to the address you give with --allow (the
test picture prints the car's when it connects); nobody else is let in then.

Needs ffmpeg with libx264 (brew install ffmpeg).
"""
import argparse
import os
import select
import socket
import struct
import subprocess
import sys
import threading
import time

AUD = b"\x00\x00\x00\x01\x09"
IDLE_S = 0.004      # ffmpeg writes a small frame in one go: this long without more of it, and the frame is complete


def frames(w, h, fps, state):
    """Raw yuv420p test frames: dark grey, a bar moving down, a white square while a tap is fresh."""
    bg, bar, white = b"\x28" * w, b"\xc8" * w, b"\xeb"
    sq = min(w, h) * 3 // 8
    x0, y0 = (w - sq) // 2, (h - sq) // 2
    uv = b"\x80" * ((w // 2) * (h // 2))
    n, bar_h, step = 0, 120, max(1, h // (fps * 2))
    while True:
        top = (n * step) % (h - bar_h)
        rows = [bg] * h
        for r in range(top, top + bar_h):
            rows[r] = bar
        if n < state["flash_until"]:
            for r in range(y0, y0 + sq):
                rows[r] = rows[r][:x0] + white * sq + rows[r][x0 + sq:]
        yield b"".join(rows) + uv + uv
        n += 1


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--port", type=int, default=80)
    ap.add_argument("--fps", type=int, default=30)
    ap.add_argument("--bitrate", default="6M")
    ap.add_argument("--size", default="1080x1920")
    ap.add_argument("--screen", action="store_true")
    ap.add_argument("--allow", metavar="ADDRESS", help="only let this address in (the car's); needed with --screen")
    a = ap.parse_args()
    if a.screen and not a.allow:
        ap.error("--screen sends your screen to whoever connects: add --allow <the car's address> "
                 "(run the test picture first, it prints it)")
    w, h = (int(v) for v in a.size.split("x"))

    srv = socket.socket()
    srv.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
    srv.bind(("0.0.0.0", a.port))
    srv.listen(1)
    print(f"Waiting for the car on port {a.port} (Nova: Settings > ADB on this car > Stream test)")
    while True:
        conn, addr = srv.accept()
        if a.allow and addr[0] != a.allow:
            print(f"Refused {addr[0]} (only {a.allow} is let in)")
            conn.close()
            continue
        print(f"Car connected from {addr[0]}")
        try:
            serve(conn, a, w, h)
        except (BrokenPipeError, ConnectionResetError, OSError) as e:
            print(f"Disconnected: {e}")
        finally:
            conn.close()


def serve(conn, a, w, h):
    conn.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
    conn.settimeout(5)                   # a car that left without a word: give up on sending to it
    x264 = ["-c:v", "libx264", "-preset", "ultrafast", "-tune", "zerolatency", "-profile:v", "baseline",
            "-g", str(a.fps * 2), "-b:v", a.bitrate, "-maxrate", a.bitrate, "-bufsize", a.bitrate,
            "-x264-params", "aud=1:repeat-headers=1", "-f", "h264", "-"]
    if a.screen:
        src = ["-f", "avfoundation", "-framerate", str(a.fps), "-capture_cursor", "1", "-i", "1:none",
               "-vf", f"scale={w}:-2,pad={w}:{h}:(ow-iw)/2:(oh-ih)/2", "-pix_fmt", "yuv420p"]
    else:
        src = ["-f", "rawvideo", "-pix_fmt", "yuv420p", "-s", f"{w}x{h}", "-r", str(a.fps), "-i", "-"]
    ff = subprocess.Popen(["ffmpeg", "-loglevel", "error", *src, *x264],
                          stdin=None if a.screen else subprocess.PIPE, stdout=subprocess.PIPE)
    state = {"flash_until": 0, "frame_in": 0, "tags": {}, "pending": 0, "alive": True}
    lock = threading.Lock()

    def touches():                       # car -> here: 1 byte type, u32 tap number
        buf = b""
        while state["alive"]:
            try:
                d = conn.recv(64)
            except socket.timeout:       # no tap for a while
                continue
            except OSError:
                break
            if not d:
                break
            buf += d
            while len(buf) >= 5:
                kind, tap = struct.unpack(">BI", buf[:5])
                buf = buf[5:]
                if kind == 1:
                    with lock:
                        state["pending"] = tap
                        state["flash_until"] = state["frame_in"] + 6
                    print(f"tap {tap}")
        state["alive"] = False
        ff.kill()                        # wakes the loop below, which waits for ffmpeg

    def feed():                          # test picture -> ffmpeg at the frame rate
        gen = frames(w, h, a.fps, state)
        t, dt = time.monotonic(), 1.0 / a.fps
        while state["alive"]:
            with lock:
                n = state["frame_in"]
                if state["pending"]:
                    state["tags"][n] = state["pending"]
                    state["pending"] = 0
                    state["flash_until"] = max(state["flash_until"], n + 6)
                state["frame_in"] = n + 1
            try:
                ff.stdin.write(next(gen))
                ff.stdin.flush()
            except (BrokenPipeError, ValueError, OSError):
                break
            t += dt
            now = time.monotonic()
            if t < now - dt:
                t = now                  # fell behind (a stall): go on from here, no burst of late frames
            time.sleep(max(0.0, t - now))

    # ffmpeg -> car: split at access unit delimiters; access unit k is input frame k (zerolatency).
    k, sent = 0, 0

    def send(au):
        nonlocal k, sent
        with lock:
            tag = state["tags"].pop(k, 0)
        conn.sendall(struct.pack(">III", len(au), k, tag) + au)
        k += 1
        sent += len(au)

    try:
        conn.sendall(b"NVST" + struct.pack(">HHB", w, h, a.fps))
        threading.Thread(target=touches, daemon=True).start()
        if not a.screen:
            threading.Thread(target=feed, daemon=True).start()
        out, buf, t0 = ff.stdout.fileno(), b"", time.monotonic()
        while state["alive"]:
            # The next frame's delimiter only comes a frame time later: a frame is sent as soon as ffmpeg goes quiet,
            # or every tap would look one frame slower than it is. Not with --screen: its frames are big enough for ffmpeg
            # to write them in parts, a busy computer can pause between two of those, and taps aren't timed there.
            if buf and not a.screen and not select.select([out], [], [], IDLE_S)[0]:
                send(buf)
                buf = b""
            d = os.read(out, 65536)
            if not d:
                break
            buf += d
            while True:
                i = buf.find(AUD, 1)
                if i < 0:
                    break
                au, buf = buf[:i], buf[i:]
                send(au)
            if time.monotonic() - t0 >= 5:
                print(f"{k} frames, {sent * 8 / 5 / 1e6:.1f} Mbit/s")
                t0, sent = time.monotonic(), 0
    finally:
        state["alive"] = False
        ff.kill()
        ff.wait()


if __name__ == "__main__":
    try:
        main()
    except KeyboardInterrupt:
        sys.exit(0)
