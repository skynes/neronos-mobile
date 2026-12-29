# SPDX-License-Identifier: Apache-2.0
"""Pin, verify or export only the Neron-Android inputs of the NeronOS client."""

import argparse
import hashlib
import json
from pathlib import Path
import re
import subprocess

ROOT = Path(__file__).resolve().parents[1]
LOCK = ROOT / 'gradle/neron-android.lock.json'
TREES = ('app/src/main/java', 'app/src/main/res', 'app/src/neronos/java')
REPLACED = 'app/src/main/java/com/f2p/neron/classes/capabilities/NeronOSCapabilityAdapter.java'


def inputs(source):
    """Normalize text checkouts on Windows, never binary assets."""
    source = source.resolve(strict=True)
    data = {}

    def collect(path):
        name = path.relative_to(source).as_posix()
        if path.is_symlink() or path.resolve() != path:
            raise ValueError(f'Linked input: {name}')
        if path.is_dir():
            for child in sorted(path.iterdir()):
                if child.name != '.DS_Store':
                    collect(child)
        elif name != REPLACED:
            if path.suffix not in ('.java', '.xml', '.webp', '.png'):
                raise ValueError(f'Unexpected shared input: {name}')
            raw = path.read_bytes()
            data[name] = raw if path.suffix in ('.png', '.webp') else raw.replace(b'\r\n', b'\n')

    for relative in TREES:
        path = source / relative
        if not path.is_dir():
            raise ValueError(f'Missing shared input: {relative}')
        collect(path)
    return data


def hashes(data):
    return {name: hashlib.sha256(raw).hexdigest() for name, raw in data.items()}


def read_lock(lock=LOCK):
    expected = json.loads(lock.read_text(encoding='utf-8'))
    if expected['schema'] != 1 or not re.fullmatch('[a-f0-9]{40}', expected['baseRevision']):
        raise ValueError('Invalid shared client lock')
    return expected


def verify(source, lock=LOCK):
    expected = read_lock(lock)
    data = inputs(source)
    actual = hashes(data)
    pinned = expected['files']
    if actual != pinned:
        changed = sorted(k for k in actual.keys() | pinned.keys() if actual.get(k) != pinned.get(k))
        raise ValueError(f'Neron-Android differs from lock ({len(changed)}): {", ".join(changed[:5])}')
    return data


def export(source, dest, lock=LOCK):
    write_export(verify(source, lock), dest)


def restore(sources, dest, lock=LOCK):
    pinned = read_lock(lock)['files']
    matched = {}
    for source in sources:
        for name, raw in inputs(source).items():
            if hashlib.sha256(raw).hexdigest() == pinned.get(name):
                matched[name] = raw
    missing = sorted(pinned.keys() - matched.keys())
    if missing:
        raise ValueError('No matching locked inputs: ' + ', '.join(missing[:5]))
    write_export(matched, dest)
    verify(dest, lock)


def write_export(data, dest):
    dest.mkdir(parents=True, exist_ok=False)
    for directory in TREES:
        (dest / directory).mkdir(parents=True)
    for name, raw in data.items():
        path = dest / name
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_bytes(raw)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('action', choices=('pin', 'verify', 'export', 'restore'))
    parser.add_argument('source', type=Path)
    parser.add_argument('--fallback', type=Path, action='append', default=[])
    parser.add_argument('--dest', type=Path)
    args = parser.parse_args()
    try:
        if args.fallback and args.action != 'restore':
            parser.error('--fallback is only for restore')
        if args.action == 'pin':
            revision = subprocess.check_output(['git', 'rev-parse', '--verify', 'HEAD'],
                                               cwd=args.source, text=True).strip()
            state = {'schema': 1, 'baseRevision': revision, 'files': hashes(inputs(args.source))}
            LOCK.write_text(json.dumps(state, indent=2, sort_keys=True) + '\n', encoding='utf-8', newline='\n')
        elif args.action in ('export', 'restore'):
            if not args.dest:
                parser.error('export/restore requires --dest')
            if args.action == 'restore':
                restore([args.source, *args.fallback], args.dest)
            else:
                export(args.source, args.dest)
        else:
            verify(args.source)
    except (ValueError, OSError, KeyError) as error:
        parser.error(str(error))
