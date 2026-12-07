"""Prepare pinned GigaAM and onnx-asr preprocessing assets; generated files stay outside Git."""
import argparse
import json
from pathlib import Path
import shutil
import sys
from urllib.request import urlopen, urlretrieve
import zipfile

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / 'scripts'))
from setup_asr_models import install, digest_file
from setup_android_candidates import model_artifact, model_catalog
from setup_models import download, verify

WHEEL_SHA256 = '5e7ceca454609819ea7833f61e2302e0c8f6ece4f8a78b66c5daba53cb51de4a'


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument('--benchmark', action='store_true')
    mode.add_argument('--model-trial', action='store_true')
    args = parser.parse_args()
    catalog = json.loads((ROOT / 'configs/asr-models.json').read_text(encoding='utf-8'))
    android_catalog = model_catalog()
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
    variants = {
        'gigaam-ctc': {'model': 'v3_ctc.int8.onnx', 'vocab': 'v3_vocab.txt'},
        'gigaam-e2e-ctc': {'model': 'v3_e2e_ctc.int8.onnx', 'vocab': 'v3_e2e_ctc_vocab.txt'},
        'gigaam-ctc-rupunct': {'model': 'v3_ctc.int8.onnx', 'vocab': 'v3_vocab.txt',
            'punctuation': ['rupunct_small_int8.onnx', 'rupunct-tokenizer.json', 'rupunct-config.json']},
    }
    default = 'gigaam-e2e-ctc' if args.model_trial else android_catalog['asr_default']
    selected = variants if args.benchmark else {
        name: variants[name] for name in (default, 'gigaam-e2e-ctc')
    }
    base = runtime / 'models/gigaam-v3-onnx'
    sources = {name: base / name for name in ('v3_ctc.int8.onnx', 'v3_vocab.txt', 'LICENSE.txt')}
    for spec in android_catalog['asr_artifacts']:
        artifact = model_artifact(spec)
        name = spec['file']
        if spec['repo'].endswith('rupunct-small-onnx') and name.endswith('.json'):
            name = 'rupunct-' + name
        sources[name] = runtime / artifact.destination
        if any(name in (variant['model'], variant['vocab'], *variant.get('punctuation', []))
               for variant in selected.values()):
            if name in (variants['gigaam-e2e-ctc']['model'], variants['gigaam-e2e-ctc']['vocab']):
                download(artifact, runtime, direct=True)
            else:
                if not sources[name].is_file():
                    parser.error('Run python scripts/setup_android_candidates.py asr first')
                verify(sources[name], artifact)
    selected_files = {'LICENSE.txt'}
    for variant in selected.values():
        selected_files.update((variant['model'], variant['vocab'], *variant.get('punctuation', [])))
    for name in sorted(selected_files):
        shutil.copyfile(sources[name], assets / name)
    for name in sources.keys() - selected_files:
        (assets / name).unlink(missing_ok=True)
    with zipfile.ZipFile(wheel) as archive:
        for src, dest in (
            ('onnx_asr/preprocessors/data/gigaam_v3_conv.onnx', 'gigaam_v3_conv.onnx'),
            ('onnx_asr-0.12.0.dist-info/licenses/LICENSE', 'onnx-asr-LICENSE.txt'),
        ):
            (assets / dest).write_bytes(archive.read(src))
            selected_files.add(dest)
    manifest = {
        'model_id': default,
        'variants': selected,
        'revision': catalog['models']['gigaam-ctc']['revision'],
        'onnx_asr': '0.12.0', 'onnxruntime': '1.23.2',
        'preprocessor': 'gigaam_v3_conv.onnx',
        'files': {name: digest_file(assets / name) for name in sorted(selected_files)},
    }
    (assets / 'manifest.json').write_text(json.dumps(manifest, indent=2), encoding='utf-8')
    print('Android assets prepared:', ', '.join(selected))


if __name__ == '__main__':
    main()
