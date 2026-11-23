"""Prepare pinned GigaAM and onnx-asr preprocessing assets; generated files stay outside Git."""
import json
from pathlib import Path
import shutil
import sys
from urllib.request import urlopen, urlretrieve
import zipfile

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / 'scripts'))
from setup_asr_models import install, digest_file

WHEEL_SHA256 = '5e7ceca454609819ea7833f61e2302e0c8f6ece4f8a78b66c5daba53cb51de4a'


def main():
    catalog = json.loads((ROOT / 'configs/asr-models.json').read_text(encoding='utf-8'))
    runtime = ROOT / '.runtime'
    install('gigaam-ctc', catalog, runtime)
    cache = ROOT / 'tmp/onnx-asr-source'
    cache.mkdir(parents=True, exist_ok=True)
    wheel = cache / 'onnx_asr-0.12.0-py3-none-any.whl'
    if not wheel.exists() or digest_file(wheel) != WHEEL_SHA256:
        with urlopen('https://pypi.org/pypi/onnx-asr/0.12.0/json', timeout=60) as response:
            metadata = json.load(response)
        artifact = next(x for x in metadata['urls'] if x['filename'] == wheel.name)
        if artifact['digests']['sha256'] != WHEEL_SHA256:
            raise ValueError('Unexpected onnx-asr wheel hash')
        urlretrieve(artifact['url'], wheel)
    if digest_file(wheel) != WHEEL_SHA256:
        raise ValueError('onnx-asr wheel checksum mismatch')
    assets = ROOT / 'android/app/src/main/assets/generated'
    assets.mkdir(parents=True, exist_ok=True)
    for name in ('v3_ctc.int8.onnx', 'v3_vocab.txt', 'config.json', 'LICENSE.txt'):
        shutil.copyfile(runtime / 'models/gigaam-v3-onnx' / name, assets / name)
    with zipfile.ZipFile(wheel) as archive:
        for src, dest in (
            ('onnx_asr/preprocessors/data/gigaam_v3_conv.onnx', 'gigaam_v3_conv.onnx'),
            ('onnx_asr-0.12.0.dist-info/licenses/LICENSE', 'onnx-asr-LICENSE.txt'),
        ):
            (assets / dest).write_bytes(archive.read(src))
    manifest = {
        'model_id': 'gigaam-ctc',
        'revision': catalog['models']['gigaam-ctc']['revision'],
        'onnx_asr': '0.12.0', 'onnxruntime': '1.23.2',
        'preprocessor': 'gigaam_v3_conv.onnx',
        'files': {p.name: digest_file(p) for p in sorted(assets.iterdir()) if p.name != 'manifest.json'},
    }
    (assets / 'manifest.json').write_text(json.dumps(manifest, indent=2), encoding='utf-8')
    print('Android assets prepared; model SHA256:', manifest['files']['v3_ctc.int8.onnx'])


if __name__ == '__main__':
    main()
