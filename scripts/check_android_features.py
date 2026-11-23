"""Compare the Android ONNX feature extractor with the desktop NumPy implementation.

Run in an environment with onnx-asr==0.12.0, onnxruntime==1.23.2, NumPy and PyAV.
Optional --audio must be a fictional control recording, shared with the device test.
"""
import argparse
import json
from pathlib import Path
import sys
import time

import numpy as np
import onnx_asr
from onnx_asr.preprocessors.numpy_preprocessor import GigaamPreprocessorNumpy
from onnx_asr.preprocessors.preprocessor import OnnxPreprocessor

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT))
from audio_mvp.audio import read_audio


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--audio', type=Path)
    args = parser.parse_args()
    native = GigaamPreprocessorNumpy('gigaam_v3')
    conv = OnnxPreprocessor('gigaam_v3_conv', {'providers': ['CPUExecutionProvider']})
    noise = np.random.default_rng(42).normal(0, .1, (1, 16000)).astype(np.float32)
    cases = {'silence': np.zeros_like(noise), 'noise': noise}
    if args.audio:
        samples = read_audio(args.audio)
        if len(samples) < 320 or len(samples) > 20 * 16000:
            parser.error('Use a control WAV between 20 ms and 20 seconds')
        cases['speech'] = samples[None, :]
    report = {'feature_comparison': {}}
    for name, samples in cases.items():
        sizes = np.array([samples.shape[1]], dtype=np.int64)
        a, na = native(samples, sizes)
        b, nb = conv(samples, sizes)
        assert a.shape == b.shape and np.array_equal(na, nb)
        delta = np.abs(a - b)
        report['feature_comparison'][name] = {
            'shape': list(a.shape), 'max_abs': float(delta.max()), 'mean_abs': float(delta.mean()),
        }
        # Conv STFT and FFT use different arithmetic; this threshold detects a large preprocessing change.
        assert float(delta.mean()) < .001, report
    if args.audio:
        outputs = {}
        for kind, config in [('numpy', {'use_numpy_preprocessors': True}),
                             ('conv', {'use_numpy_preprocessors': False, 'use_conv_preprocessors': True})]:
            begin = time.perf_counter()
            model = onnx_asr.load_model(
                'gigaam-v3-ctc', str(ROOT / '.runtime/models/gigaam-v3-onnx'), quantization='int8',
                providers=['CPUExecutionProvider'], preprocessor_config=config,
            )
            outputs[kind] = {'text': model.recognize(cases['speech'][0], sample_rate=16000),
                             'load_and_asr_seconds': time.perf_counter() - begin}
            del model
        report['desktop_control'] = outputs
        report['transcript_equal'] = outputs['numpy']['text'] == outputs['conv']['text']
        assert report['transcript_equal'], report
    destination = ROOT / 'reports/android/preprocessor-check.json'
    destination.parent.mkdir(parents=True, exist_ok=True)
    destination.write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding='utf-8')
    print(json.dumps(report, ensure_ascii=True, indent=2))


if __name__ == '__main__':
    main()
