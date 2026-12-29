#!/usr/bin/env python3
"""Verify 16 KiB ELF LOAD alignment for every APK native library."""
from __future__ import annotations

import argparse
from pathlib import Path
import os
import subprocess
import sys
import tempfile
import zipfile


def find_readelf() -> Path:
    sdk = Path(os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT")
               or Path(os.environ.get("LOCALAPPDATA", "")) / "Android/Sdk")
    candidates = sorted(sdk.glob("ndk/*/toolchains/llvm/prebuilt/windows-x86_64/bin/llvm-readelf.exe"))
    if not candidates:
        raise FileNotFoundError("Android NDK llvm-readelf.exe not found")
    return candidates[-1]


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("apk", type=Path)
    parser.add_argument("--readelf", type=Path)
    args = parser.parse_args()
    readelf = args.readelf or find_readelf()
    failures = []
    with zipfile.ZipFile(args.apk) as archive, tempfile.TemporaryDirectory(prefix="neron-elf-") as temp:
        for name in archive.namelist():
            if not (name.startswith("lib/") and name.endswith(".so")):
                continue
            target = Path(temp) / Path(name).name
            target.write_bytes(archive.read(name))
            result = subprocess.run([str(readelf), "-l", str(target)], text=True,
                                    stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
            aligns = []
            for line in result.stdout.splitlines():
                if "LOAD" not in line: continue
                fields = line.split()
                try: aligns.append(int(fields[-1], 16))
                except (IndexError, ValueError): pass
            if not aligns or min(aligns) < 0x4000:
                failures.append(f"{name}: LOAD alignments={aligns}")
    if failures:
        for failure in failures: print(f"16KiB ELF acceptance: FAIL: {failure}", file=sys.stderr)
        return 1
    print("16KiB ELF acceptance: PASS")
    return 0


if __name__ == "__main__": raise SystemExit(main())
