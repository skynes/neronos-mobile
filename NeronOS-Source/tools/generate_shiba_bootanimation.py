"""Rebuild the shiba boot animation from the app's Neron logo. Requires Pillow 12.2.0."""

import argparse
import hashlib
import io
from math import cos, exp, pi
from pathlib import Path
import struct
import zipfile
import zlib

from PIL import Image, ImageChops, ImageDraw, ImageFilter


ROOT = Path(__file__).resolve().parents[1]
LOGO = ROOT / 'app/src/neronos/res/drawable-nodpi/neron_dragon.webp'
DEST = ROOT / 'lineage/vendor/neron/bootanimation.zip'
LEDGER = ROOT / 'lineage/bootanimation.sha256'
WIDTH, HEIGHT, FPS = 384, 448, 30
INTRO, LOOP = 36, 90
DESCRIPTION = (f'{WIDTH} {HEIGHT} {FPS}\np 1 0 part0 #000000\np 0 0 part1 #000000\n').encode('ascii')


def smooth(x):
    x = min(1, max(0, x))
    return x * x * (3 - 2 * x)


def wordmark():
    """Draw a small monoline NERON without depending on host fonts."""
    scale = 8
    mask = Image.new('L', (WIDTH * scale, HEIGHT * scale))
    pen = ImageDraw.Draw(mask)

    def points(coords):
        return [((x + 78) * scale, (y + 376) * scale) for x, y in coords]

    def stroke(*coords):
        pen.line(points(coords), fill=255, width=3 * scale, joint='curve')

    for x in (0, 201):
        stroke((x, 34), (x, 0), (x + 27, 34), (x + 27, 0))
    stroke((77, 0), (53, 0), (53, 34), (77, 34))
    stroke((53, 16), (74, 16))
    stroke((102, 34), (102, 0), (118, 0))
    pen.arc(points([(109, 0), (127, 20)]), -90, 90, fill=255, width=3 * scale)
    stroke((102, 19), (118, 19))
    stroke((115, 19), (127, 34))
    pen.ellipse(points([(148, -2), (184, 36)]), outline=255, width=3 * scale)
    return mask.resize((WIDTH, HEIGHT), Image.Resampling.LANCZOS)


def artwork():
    with Image.open(LOGO) as logo:
        # Isolate the cyan and violet enamel from the launcher tile's dark backing.
        rgb = Image.new('RGB', logo.size)
        rgb.paste(logo, mask=logo.getchannel('A'))
        _, g, b = rgb.split()
        light = ImageChops.lighter(g, b)
        mask = light.point(lambda v: round(255 * smooth((v - 56) / 70)))
        rgb = Image.composite(rgb, Image.new('RGB', logo.size), mask)
    mark = Image.new('RGB', (WIDTH, HEIGHT))
    mark.paste(rgb.resize((320, 320), Image.Resampling.LANCZOS), (42, 20))
    return mark


def frames():
    mark, title = artwork(), wordmark()
    # One light follows the crest down to the eye, then the highlights breathe.
    projection = Image.new('L', mark.size)
    projection.putdata([min(255, (3 * x + 2 * y) // 7)
                        for y in range(HEIGHT) for x in range(WIDTH)])
    eye = Image.new('L', mark.size)
    ImageDraw.Draw(eye).ellipse((255, 174, 267, 186), fill=255)
    glow = eye.filter(ImageFilter.GaussianBlur(9)).point(lambda v: min(255, v * 4))
    shine = ImageChops.screen(mark, mark.filter(ImageFilter.GaussianBlur(5)))
    shine.paste((254, 124, 254), mask=glow)
    black = Image.new('RGB', mark.size)
    for i in range(INTRO + LOOP):
        if i < INTRO:
            t = (i + 1) / INTRO
            front = 380 * t - 25
            reveal = projection.point(lambda d: round(255 * smooth((front - d + 64) / 105)))
            beam = projection.point(lambda d: round(245 * exp(-((front - d) / 32) ** 2)))
            frame = Image.composite(Image.composite(shine, mark, beam), black, reveal)
            letters = title.point(lambda v: round(v * smooth((t - .35) / .60)))
        else:
            phase = (i - INTRO) / LOOP
            pulse = (1 - cos(2 * pi * phase)) / 2
            frame = Image.blend(mark, shine, .48 * pulse)
            letters = title
        frame.paste((218, 231, 255), mask=letters)
        yield f'part0/{i:05}.png' if i < INTRO else f'part1/{i - INTRO:05}.png', frame


def png(frame):
    # RGB8, no filters, metadata or timestamps. Use Python zlib instead of the
    # platform-specific zlib variant bundled in the Pillow wheel.
    def chunk(kind, data):
        return struct.pack('>I', len(data)) + kind + data + struct.pack('>I', zlib.crc32(kind + data))
    data = frame.tobytes()
    stride = WIDTH * 3
    rows = b''.join(b'\x00' + data[i:i + stride] for i in range(0, len(data), stride))
    header = struct.pack('>IIBBBBB', WIDTH, HEIGHT, 8, 2, 0, 0, 0)
    return (b'\x89PNG\r\n\x1a\n' + chunk(b'IHDR', header) +
            chunk(b'IDAT', zlib.compress(rows, 6)) + chunk(b'IEND', b''))


def generate(preview=None):
    output = io.BytesIO()
    samples = (7, 15, 23, INTRO, INTRO + LOOP // 2, INTRO + LOOP - 1)
    if preview:
        sheet = Image.new('RGB', (WIDTH * 3, HEIGHT * 2))
    with zipfile.ZipFile(output, 'w') as archive:
        def add(name, data):
            entry = zipfile.ZipInfo(name)
            entry.create_system = 3
            entry.external_attr = 0o100644 << 16
            archive.writestr(entry, data)
        add('desc.txt', DESCRIPTION)
        for i, (name, frame) in enumerate(frames()):
            add(name, png(frame))
            if preview and i in samples:
                index = samples.index(i)
                sheet.paste(frame, (WIDTH * (index % 3), HEIGHT * (index // 3)))
    if preview:
        sheet.save(preview)
    return output.getvalue()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--check', action='store_true', help='compare with the checked-in ZIP without replacing it')
    parser.add_argument('--preview', type=Path, help='also save six representative frames in a PNG')
    args = parser.parse_args()
    data = generate(args.preview)
    # Packaging on a machine without Pillow can still detect a stale logo or generator.
    generator = Path(__file__).read_bytes().replace(b'\r\n', b'\n')
    ledger = (f'{hashlib.sha256(data).hexdigest()}  {DEST.relative_to(ROOT).as_posix()}\n'
              f'{hashlib.sha256(LOGO.read_bytes()).hexdigest()}  {LOGO.relative_to(ROOT).as_posix()}\n'
              f'{hashlib.sha256(generator).hexdigest()}  tools/generate_shiba_bootanimation.py\n').encode('ascii')
    if args.check:
        if DEST.read_bytes() != data or LEDGER.read_bytes().replace(b'\r\n', b'\n') != ledger:
            parser.exit(1, f'Animation differs from {DEST.name}\n')
    else:
        DEST.write_bytes(data)
        LEDGER.write_bytes(ledger)
    print(hashlib.sha256(data).hexdigest(), DEST.name)


if __name__ == '__main__':
    main()
