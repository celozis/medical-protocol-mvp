"""Prepare Android labeling assets from the desktop prompt, schema, and model catalog."""
import argparse
import json
from pathlib import Path
import shutil
import sys

from setup_model_3b import ARTIFACTS
from setup_android_candidates import model_catalog
from setup_models import LLAMA_VERSION

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT))
from audio_mvp.protocol_inference import INDEX_PROPERTIES, ROW_PROPERTIES, SYSTEM_PROMPT, response_schema


def labeling_grammar(schema):
    """Match the labeling schema in its declared property order."""
    def literal(value):
        return json.dumps(value, ensure_ascii=False)

    def rule(node):
        if 'enum' in node:
            return '(' + ' | '.join(literal(literal(value)) for value in node['enum']) + ')'
        if node == {'type': 'string'}:
            return 'string'
        if node == {'type': 'integer'}:
            return 'index'
        if node['type'] == 'array':
            item = 'item'
            rules.append(f'{item} ::= {rule(node["items"])}')
            return f'"[" ws ({item} (ws "," ws {item})*)? ws "]"'
        if node['type'] == 'object' and node['additionalProperties'] is False:
            if set(node['properties']) != set(node['required']):
                raise ValueError('All labeling properties must be required')
            members = [f'{literal(literal(key))} ws ":" ws {rule(value)}'
                       for key, value in node['properties'].items()]
            return '"{" ws ' + ' ws "," ws '.join(members) + ' ws "}"'
        raise ValueError('Unsupported labeling schema')

    rules = []
    root = rule(schema)
    return '\n'.join([f'root ::= {root}', *rules,
                      r'string ::= "\"" ([^"\\\x00-\x1f] | "\\" (["\\/bfnrt] | "u" [0-9a-fA-F]{4}))* "\""',
                      r'index ::= "0" | [1-9] [0-9]{0,3}',
                      r'ws ::= [ \t\r\n]{0,4}', ''])


def prepare_protocol_python():
    target = ROOT / 'android/app/build/generated/protocol-python'
    core = target / 'audio_mvp'
    adapter = target / 'android_protocol'
    core.mkdir(parents=True, exist_ok=True)
    adapter.mkdir(parents=True, exist_ok=True)
    for name in ('__init__.py', 'model.py', 'protocol.py', 'protocol_inference.py', 'protocol_review.py'):
        shutil.copyfile(ROOT / 'audio_mvp' / name, core / name)
    shutil.copyfile(ROOT / 'android/app/src/main/python_bridge.py', adapter / '__init__.py')
    shutil.copyfile(ROOT / 'configs/protocol-questionnaire.json', adapter / 'protocol-questionnaire.json')


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--llama-source', type=Path, required=True)
    parser.add_argument('--llama-version', default=LLAMA_VERSION)
    parser.add_argument('--cpu-arch', required=True)
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument('--benchmark', action='store_true')
    mode.add_argument('--model-trial', action='store_true')
    parser.add_argument('--lfm3', action='store_true')
    args = parser.parse_args()
    if args.lfm3 and not (args.benchmark or args.model_trial):
        parser.error('--lfm3 requires --benchmark or --model-trial')
    if args.model_trial and not args.lfm3:
        parser.error('--model-trial requires --lfm3')
    destination = ROOT / 'android/app/build/generated/qwen-assets/qwen'
    destination.mkdir(parents=True, exist_ok=True)
    weights = ARTIFACTS[0]
    schema = response_schema(ROW_PROPERTIES)
    catalog = model_catalog()
    candidates = {entry['id']: entry for entry in catalog['llm_candidates']}
    if args.lfm3:
        lfm3 = catalog['lfm3_candidate']
        candidates[lfm3['id']] = lfm3
    candidates['qwen2.5-3b'] = {'file': Path(weights.destination).name, 'size': weights.expected_size,
                                'sha256': weights.expected_sha256, 'template': 'gguf'}
    default = catalog['lfm3_candidate']['id'] if args.model_trial else catalog['llm_default']
    if args.benchmark:
        models = candidates
    else:
        ids = (default, 'qwen2.5-3b') if args.model_trial else (default,)
        models = {model_id: candidates[model_id] for model_id in ids}
    configuration = {'default_model': default, 'models': models,
                     'llama_version': args.llama_version, 'cpu_arch': args.cpu_arch,
                     'system_prompt': SYSTEM_PROMPT, 'schema': schema,
                     'field_ids': ROW_PROPERTIES['field']['enum']}
    (destination / 'config.json').write_text(json.dumps(configuration, ensure_ascii=False, indent=2), encoding='utf-8')
    (destination / 'response.gbnf').write_text(labeling_grammar(schema), encoding='utf-8')
    (destination / 'indexed.gbnf').write_text(labeling_grammar(response_schema(INDEX_PROPERTIES)), encoding='utf-8')
    shutil.copyfile(args.llama_source / 'LICENSE', destination / 'llama.cpp-LICENSE.txt')
    shutil.copyfile(ROOT / 'licenses/Qwen3B-LICENSE.txt', destination / 'Qwen3B-LICENSE.txt')
    prepare_protocol_python()


if __name__ == '__main__':
    main()
