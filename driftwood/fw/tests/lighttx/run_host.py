#!/usr/bin/env python3
"""Run the fw/tests/lighttx suite with a plain C compiler (no Zephyr), as CI's twister run does on
native_sim. Builds into fw/tests/lighttx/build/.

    python3 fw/tests/lighttx/run_host.py [--cc clang]
"""
import argparse
import os
import shutil
import subprocess
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
FW = os.path.dirname(os.path.dirname(HERE))
REPO = os.path.dirname(FW)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--cc")
    args = ap.parse_args()
    cc = next((shutil.which(c) for c in (args.cc, os.environ.get("CC"), "cc", "gcc", "clang") if c and shutil.which(c)), None)
    if cc is None:
        print("no C compiler")
        return 1
    build = os.path.join(HERE, "build")
    os.makedirs(build, exist_ok=True)
    lib = os.path.join(FW, "lib")
    src = [os.path.join(HERE, "src", "main.c"), os.path.join(HERE, "host", "ztest_host.c"),
           os.path.join(lib, "lighttx", "ltx.c"), os.path.join(lib, "lightci", "light_ci.c"),
           os.path.join(lib, "novacmd", "novacmd.c"), os.path.join(lib, "novacmd", "sha512.c"),
           os.path.join(lib, "monocypher", "monocypher.c")]
    inc = [os.path.join(HERE, "host"), os.path.join(lib, "lighttx", "include"), os.path.join(lib, "lightci", "include"),
           os.path.join(lib, "novacmd", "include"), os.path.join(lib, "monocypher"),
           os.path.join(REPO, "light", "firmware", "src", "logic")]
    exe = os.path.join(build, "lighttx_host")
    cmd = [cc, "-std=c99", "-O1", "-g", "-Wall", "-Wextra", "-Werror", "-DCONFIG_OL_LIGHT_TX=1"] + \
        ["-I" + i for i in inc] + src + ["-o", exe]
    subprocess.run(cmd, check=True)
    return subprocess.run([exe]).returncode


if __name__ == "__main__":
    sys.exit(main())
