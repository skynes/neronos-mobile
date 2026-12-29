import shutil
import subprocess
from zipfile import ZipFile

import prepare_paddle_ocr as paddle


def main():
    paddle.main()
    root = paddle.ROOT / 'ncnn'
    distribution = 'ncnn-20261020-android-vulkan-shared'
    runtime = paddle.fetch('ncnn.zip', f'https://github.com/Tencent/ncnn/releases/download/20261020/{distribution}.zip',
                           '1b01048590564bae1c3d2d2a2b37ff101d50ad86c2cd2dc862bce7087905444d')
    converter = paddle.fetch('pnnx.zip', 'https://github.com/pnnx/pnnx/releases/download/20261020/pnnx-20261020-windows.zip',
                             'e4f91348a399a0060a6e7dd323d40427e1cbdcab67469cf1904b5d09b23606c5')
    paddle.fetch('ncnn/assets/licenses/ncnn.txt', 'https://raw.githubusercontent.com/Tencent/ncnn/20261020/LICENSE.txt',
                 '7c974bac98848df46be1af5bdaa3c3c9c01f6082a90f55caeb7f60c6208aa255')
    with ZipFile(runtime) as archive:
        prefix = distribution + '/arm64-v8a/'
        for name in archive.namelist():
            if name.startswith(prefix + 'include/') or name == prefix + 'lib/libncnn.so':
                archive.extract(name, root)
    with ZipFile(converter) as archive:
        executable = archive.extract('pnnx-20261020-windows/pnnx.exe', root)
    shutil.copyfile(paddle.ROOT / 'assets/paddle/rec.onnx', root / 'rec.onnx')
    subprocess.run([executable, 'rec.onnx', 'inputshape=[1,3,48,320]', 'inputshape2=[1,3,48,640]', 'fp16=0'],
                   cwd=root, check=True)
    target = root / 'assets/paddle'
    target.mkdir(parents=True, exist_ok=True)
    for name in ('rec.ncnn.param', 'rec.ncnn.bin'):
        shutil.copyfile(root / name, target / name)


if __name__ == '__main__':
    main()
