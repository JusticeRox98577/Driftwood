#!/usr/bin/env python3
"""The bootloader's waiting loop on a PC, with simulated time (test_wait.c). Needs a C compiler, no Zephyr.

    python3 fw/boot/tests/run_host.py [--cc clang]
"""
import argparse
import os
import shutil
import subprocess
import sys
import tempfile

HERE = os.path.dirname(os.path.abspath(__file__))
LIB = os.path.join(os.path.dirname(os.path.dirname(HERE)), 'lib')


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('--cc')
    args = ap.parse_args()
    cc = next((shutil.which(c) for c in (args.cc, os.environ.get('CC'), 'cc', 'gcc', 'clang') if c and shutil.which(c)), None)
    if cc is None:
        sys.exit('no C compiler')
    with tempfile.TemporaryDirectory() as build:
        exe = os.path.join(build, 'test_wait')
        inc = [os.path.join(HERE, 'host'), os.path.join(HERE, '..', 'src'), os.path.join(LIB, 'novaboot', 'include'),
               os.path.join(LIB, 'monocypher')]
        src = [os.path.join(HERE, 'test_wait.c'), os.path.join(LIB, 'novaboot', 'novaboot.c'),
               os.path.join(LIB, 'monocypher', 'monocypher.c')]
        built = subprocess.run([cc, '-std=gnu11', '-O1', '-g', '-Wall', '-Wextra', '-Werror'] + ['-I' + i for i in inc] +
                               src + ['-o', exe])
        return built.returncode or subprocess.run([exe]).returncode


if __name__ == '__main__':
    sys.exit(main())
