#!/usr/bin/env python3
"""Prepare the pinned llama.cpp source tree used by the optional Android runtime."""
from __future__ import annotations

import argparse
import os
import shutil
import subprocess
from pathlib import Path

REPOSITORY = "https://github.com/ggml-org/llama.cpp.git"
COMMIT = "ce045362e1b7d8ee0302c3f39da47a4e481c9e09"


def run(*args: str, cwd: Path | None = None) -> str:
    return subprocess.check_output(args, cwd=cwd, text=True).strip()


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--destination", type=Path, default=Path(__file__).resolve().parents[1] / ".local" / "llama.cpp")
    parser.add_argument("--offline", action="store_true")
    args = parser.parse_args()
    destination = args.destination.resolve()
    destination.parent.mkdir(parents=True, exist_ok=True)

    if (destination / "CMakeLists.txt").is_file():
        try:
            current = run("git", "-C", str(destination), "rev-parse", "HEAD")
        except (OSError, subprocess.CalledProcessError):
            current = ""
        if current != COMMIT:
            raise SystemExit(
                f"llama.cpp exists at {destination}, but is not pinned to {COMMIT}; "
                "remove it or pass a clean destination"
            )
        print(destination)
        return 0

    if args.offline:
        raise SystemExit(f"missing pinned llama.cpp source: {destination}")
    subprocess.run(["git", "clone", "--filter=blob:none", REPOSITORY, str(destination)], check=True)
    subprocess.run(["git", "-C", str(destination), "checkout", "--detach", COMMIT], check=True)
    print(destination)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
