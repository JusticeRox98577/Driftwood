#!/usr/bin/env python3
"""Build and run the host tests for the pure logic layer, then the Python mirror.

    python tests/run_tests.py                 # uses $CC, else cc / gcc / clang / cl from PATH
    python tests/run_tests.py --cc clang      # pick a compiler
    python tests/run_tests.py --python-only   # only tests/test_state_machine.py

Builds into tests/build/: ol_tests (the C unit tests) and sm_trace (used by
test_state_machine.py to compare the C state machine with its Python mirror).
Standard library only. With MSVC, run it from a Developer Command Prompt so
cl.exe, INCLUDE and LIB are set.
"""
import argparse
import glob
import os
import shutil
import subprocess
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(HERE)
LOGIC = os.path.join(ROOT, "src", "logic")
BUILD = os.path.join(HERE, "build")
EXE = ".exe" if os.name == "nt" else ""

GCC_FLAGS = ["-std=c99", "-O1", "-g", "-Wall", "-Wextra", "-Wpedantic", "-Wshadow", "-Werror"]
MSVC_FLAGS = ["/nologo", "/W4", "/WX", "/std:c11", "/Zi", "/wd4996"]


def find_cc(arg):
    for c in [arg, os.environ.get("CC"), "cc", "gcc", "clang", "cl"]:
        if c and shutil.which(c):
            return shutil.which(c)
    return None


def is_msvc(cc):
    return os.path.basename(cc).lower() in ("cl", "cl.exe")


def compile_exe(cc, sources, out, extra):
    if is_msvc(cc):
        cmd = [cc] + MSVC_FLAGS + extra + ["/I" + LOGIC, "/I" + HERE] + sources + ["/Fe:" + out, "/Fo:" + BUILD + os.sep]
    else:
        cmd = [cc] + GCC_FLAGS + extra + ["-I" + LOGIC, "-I" + HERE] + sources + ["-o", out]
    print("+", " ".join(os.path.basename(c) if c.endswith(".c") else c for c in cmd))
    subprocess.run(cmd, check=True, cwd=BUILD)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--cc")
    ap.add_argument("--cflags", default="", help="extra compiler flags, space separated")
    ap.add_argument("--python-only", action="store_true")
    args = ap.parse_args()

    os.makedirs(BUILD, exist_ok=True)
    ok = True
    if not args.python_only:
        cc = find_cc(args.cc)
        if not cc:
            print("No C compiler found (set CC or use --cc). Running the Python mirror only.")
        else:
            logic = sorted(glob.glob(os.path.join(LOGIC, "*.c")))
            tests = sorted(glob.glob(os.path.join(HERE, "test_*.c")))
            extra = args.cflags.split()
            compile_exe(cc, logic + tests, os.path.join(BUILD, "ol_tests" + EXE), extra)
            compile_exe(cc, logic + [os.path.join(HERE, "sm_trace.c")], os.path.join(BUILD, "sm_trace" + EXE), extra)
            r = subprocess.run([os.path.join(BUILD, "ol_tests" + EXE)])
            ok = ok and r.returncode == 0
            # The owner-only dev TX build (driftwood/docs/light-tx-dev.md): the same tests with
            # CONFIG_OL_LIGHT_TX, plus the transmit-window tests in test_mcp.c.
            tx_flag = ["/DCONFIG_OL_LIGHT_TX=1"] if is_msvc(cc) else ["-DCONFIG_OL_LIGHT_TX=1"]
            compile_exe(cc, logic + tests, os.path.join(BUILD, "ol_tests_tx" + EXE), extra + tx_flag)
            print("(dev TX build)")
            r = subprocess.run([os.path.join(BUILD, "ol_tests_tx" + EXE)])
            ok = ok and r.returncode == 0
    r = subprocess.run([sys.executable, os.path.join(HERE, "test_state_machine.py")])
    ok = ok and r.returncode == 0
    r = subprocess.run([sys.executable, os.path.join(HERE, "test_data_budget.py")])
    ok = ok and r.returncode == 0
    print("ALL TESTS PASSED" if ok else "TESTS FAILED")
    return 0 if ok else 1


if __name__ == "__main__":
    sys.exit(main())
