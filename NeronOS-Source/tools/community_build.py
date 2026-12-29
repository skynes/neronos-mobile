"""Inventory a community A/B build or compare it with a maintainer's rebuild offline."""

import argparse
import base64
import hashlib
import json
from pathlib import Path
import re
import stat
import subprocess
import xml.etree.ElementTree as ET
import zipfile
import zlib


FILES = ('changes.patch', 'manifest.xml', 'NeronClient.apk', 'NeronSystem.apk', 'ota.zip')
REVISION = re.compile('[0-9a-f]{40}')
METADATA = 'META-INF/com/android/metadata'


def require(condition, message):
    if not condition:
        raise ValueError(message)


def digest(stream):
    result = hashlib.sha256()
    for chunk in iter(lambda: stream.read(1024 * 1024), b''):
        result.update(chunk)
    return result.hexdigest()


def file_hash(path):
    with path.open('rb') as stream:
        return digest(stream)


def check_patch(repo, base, commit, expected):
    git = ['git', '--no-pager', '--no-replace-objects', '-C', str(repo.resolve())]
    for revision in (base, commit):
        require(subprocess.check_output([*git, 'cat-file', '-t', revision]).strip() == b'commit',
                'Expected Git commit objects')
    command = [*git, 'diff', '--no-color', '--no-ext-diff', '--no-textconv', '--no-renames',
               '--binary', '--full-index', '--src-prefix=a/', '--dst-prefix=b/', base, commit, '--']
    with subprocess.Popen(command, stdout=subprocess.PIPE) as process:
        actual = digest(process.stdout)
        require(process.wait() == 0 and actual == expected, 'changes.patch differs from Git diff')


def check_directory(directory):
    require(directory.is_dir() and not directory.is_symlink()
            and not getattr(directory, 'is_junction', lambda: False)(), 'Expected a local directory')
    require({path.name for path in directory.iterdir()} == set(FILES),
            'Expected exactly: ' + ', '.join(FILES))
    for name in FILES:
        info = (directory / name).lstat()
        require(stat.S_ISREG(info.st_mode) and info.st_nlink == 1, f'Not a standalone file: {name}')
        require(info.st_size or name == 'changes.patch', f'Empty file: {name}')


def check_manifest(path):
    require(path.stat().st_size <= 16 * 1024 * 1024, 'Manifest too large')
    text = path.read_text(encoding='utf-8')
    require('<!DOCTYPE' not in text, 'Unexpected XML document type')
    root = ET.fromstring(text)
    projects = root.findall('.//project')
    require(root.tag == 'manifest' and projects and not root.findall('.//include')
            and all(REVISION.fullmatch(project.get('revision', '')) for project in projects),
            'Provide a flattened manifest with every project pinned by commit')


def properties(archive, name):
    require(archive.getinfo(name).file_size <= 65536, f'Oversized {name}')
    result = {}
    for line in archive.read(name).decode('utf-8').splitlines():
        key, separator, value = line.partition('=')
        require(key and separator and key not in result, f'Invalid or duplicate field in {name}')
        result[key] = value
    return result


def inventory(path, device):
    with zipfile.ZipFile(path) as archive:
        entries = {}
        total = 0
        limit = (16 if path.name == 'ota.zip' else 2) * 1024 ** 3
        for entry in archive.infolist():
            name = entry.filename
            total += entry.file_size
            require(total <= limit and len(entries) < 50000, f'Archive limits exceeded: {path.name}')
            require(name == entry.orig_filename and name not in entries and not name.startswith('/')
                    and '\\' not in name and '..' not in name.split('/')
                    and not stat.S_ISLNK(entry.external_attr >> 16), f'Ambiguous entry in {path.name}')
            require(entry.compress_type in (zipfile.ZIP_STORED, zipfile.ZIP_DEFLATED)
                    and not entry.flag_bits & 1, f'Unsupported ZIP entry in {path.name}')
            with archive.open(entry) as stream:
                entries[name] = {'bytes': entry.file_size, 'sha256': digest(stream)}
        if path.name != 'ota.zip':
            for name in ('AndroidManifest.xml', 'classes.dex'):
                require(entries[name]['bytes'], f'Missing APK content: {name}')
            return entries

        metadata = properties(archive, METADATA)
        require(metadata.get('pre-device') == device and metadata.get('ota-type') == 'AB'
                and 'pre-build' not in metadata and 'pre-build-incremental' not in metadata,
                'Expected a full A/B OTA for the selected device')
        fields = properties(archive, 'payload_properties.txt')
        payload = entries['payload.bin']
        require(payload['bytes'] and fields['FILE_SIZE'] == str(payload['bytes'])
                and base64.b64decode(fields['FILE_HASH'], validate=True).hex() == payload['sha256'],
                'Payload size or SHA-256 mismatch')
        return entries


def inspect(directory, device, base, commit, repo):
    require(re.fullmatch('[A-Za-z0-9_-]{1,64}', device), 'Invalid codename')
    require(REVISION.fullmatch(base) and REVISION.fullmatch(commit), 'Use full Git commit IDs')
    check_directory(directory)
    check_manifest(directory / 'manifest.xml')
    files = {}
    for name in FILES:
        path = directory / name
        files[name] = {'bytes': path.stat().st_size, 'sha256': file_hash(path)}
        if name == 'changes.patch':
            check_patch(repo, base, commit, files[name]['sha256'])
        if path.suffix in ('.apk', '.zip'):
            files[name]['entries'] = inventory(path, device)
    return {'schema': 1, 'device': device, 'base': base, 'commit': commit, 'files': files}


def encode(report):
    return (json.dumps(report, indent=2, sort_keys=True) + '\n').encode('ascii')


def compare(directory, rebuilt, report, expected):
    require(hashlib.sha256(encode(report)).hexdigest() == expected, 'Inventory SHA-256 mismatch')
    check_directory(rebuilt)
    different = []
    for name in FILES:
        require(not (directory / name).samefile(rebuilt / name), 'Use an independent rebuild')
        actual = file_hash(rebuilt / name)
        if actual != report['files'][name]['sha256']:
            different.append(f'{name} (rebuilt SHA-256: {actual})')
    require(not different, 'Rebuild mismatch: ' + ', '.join(different))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('directory', type=Path)
    parser.add_argument('--device', required=True)
    parser.add_argument('--base', required=True)
    parser.add_argument('--commit', required=True)
    parser.add_argument('--repo', type=Path, required=True, help='Trusted local Git clone containing both commits')
    mode = parser.add_mutually_exclusive_group(required=True)
    mode.add_argument('--out', type=Path, help='Create a new inventory outside the build directory')
    mode.add_argument('--rebuilt', type=Path, help='Compare with a separate, trusted build directory')
    parser.add_argument('--expected-sha256', help='Inventory SHA-256 recorded in the issue')
    args = parser.parse_args()
    if bool(args.rebuilt) != bool(args.expected_sha256):
        parser.error('Use --rebuilt and --expected-sha256 together')
    try:
        report = inspect(args.directory, args.device, args.base, args.commit, args.repo)
        if args.out:
            require(args.out.resolve().parent != args.directory.resolve(), 'Write the report outside the bundle')
            data = encode(report)
            with args.out.open('xb') as output:
                output.write(data)
            print('Inventory only, not verified. SHA-256:', hashlib.sha256(data).hexdigest())
        else:
            compare(args.directory, args.rebuilt, report, args.expected_sha256)
            print('Inventory and rebuild hashes match. Source review and release approval are separate.')
    except (ValueError, OSError, KeyError, ET.ParseError, zipfile.BadZipFile, zlib.error, EOFError,
            subprocess.CalledProcessError) as error:
        parser.exit(1, f'Community build check failed: {error}\n')


if __name__ == '__main__':
    main()
