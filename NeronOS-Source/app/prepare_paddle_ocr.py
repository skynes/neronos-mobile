import hashlib
import json
from pathlib import Path
from urllib.request import urlopen

import yaml

ROOT = Path(__file__).resolve().parents[1] / '.gradle' / 'paddle-ocr'
DETECTOR = 'https://huggingface.co/PaddlePaddle/PP-OCRv5_mobile_det_onnx/resolve/e6f4fa85f00e168c862bc462aebca69eef9b3d3d/'
MODEL = 'https://huggingface.co/PaddlePaddle/PP-OCRv5_mobile_rec_onnx/resolve/ed152b8b495f84de93cda5709d768548a9127622/'
RUNTIME = 'https://repo.maven.apache.org/maven2/com/microsoft/onnxruntime/onnxruntime-android/1.32.0/onnxruntime-android-1.32.0.aar'


def fetch(name, url, expected):
    target = ROOT / name
    if target.exists() and hashlib.sha256(target.read_bytes()).hexdigest() == expected:
        return target
    with urlopen(url, timeout=90) as response:
        data = response.read(96 * 1024 * 1024)
    if hashlib.sha256(data).hexdigest() != expected:
        raise ValueError(f'Checksum mismatch: {name}')
    target.parent.mkdir(parents=True, exist_ok=True)
    target.write_bytes(data)
    return target


def main():
    notices = 'https://raw.githubusercontent.com/microsoft/onnxruntime/v1.32.0/'
    fetch('assets/licenses/onnxruntime-MIT.txt', notices + 'LICENSE', '2f07c72751aed99790b8a4869cf2311df85a860b22ded05fa22803587a48922c')
    fetch('assets/licenses/onnxruntime-ThirdPartyNotices.txt', notices + 'ThirdPartyNotices.txt', 'd8696258afcf9df7827a5e01d6b6d55ee9b461b4e82020f5f48242deb9cc2270')
    fetch('assets/paddle/det.onnx', DETECTOR + 'inference.onnx', 'a431985659dc921974177a95adcfbb90fd9e51989a5e04d70d0b75f597b6e61d')
    (ROOT / 'assets/licenses/PaddleOCR.txt').write_text('PaddlePaddle PP-OCRv5 mobile recognition and detection, Apache-2.0 (see Apache-2.0.txt)\n' + MODEL + '\n' + DETECTOR, encoding='utf8')
    fetch('runtime.aar', RUNTIME, '8e8dbb412ed4939675a157702f0c1e3621b436a645af7f7244536ac20bfad628')
    fetch('assets/paddle/rec.onnx', MODEL + 'inference.onnx', 'da72dc72ca4dc220df0dfde68c1dedc31c58d3e76a25871122e5056227d50092')
    config = fetch('rec.yml', MODEL + 'inference.yml', '5dfeb2777f6d0db8177d8128a8acfcf6e6276dc4ac73ea3bf0dc06d6a5e85d8e')
    alphabet = yaml.safe_load(config.read_bytes())['PostProcess']['character_dict']
    encoded = json.dumps(['', *alphabet, ' '], ensure_ascii=False, separators=(',', ':'))
    (ROOT / 'assets/paddle/alphabet.json').write_bytes(encoded.encode('utf8'))


if __name__ == '__main__':
    main()
