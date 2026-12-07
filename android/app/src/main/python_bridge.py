"""Adapt Android model completions to the shared protocol rules."""
from dataclasses import asdict
import json
from pathlib import Path

from audio_mvp.model import AppError
from audio_mvp.protocol import FIELDS, FORM_TITLE, STATUS_LABELS, check_draft, set_field_value
from audio_mvp.protocol_inference import DEFAULT_PROFILE, build_protocol
from audio_mvp.protocol_review import review_protocol

QUESTIONNAIRE = Path(__file__).with_name('protocol-questionnaire.json')
SESSION_FORMAT = 'medical-protocol-android'
SESSION_VERSION = 1


def _draft_report(draft, questionnaire):
    return {'draft': draft, 'title': FORM_TITLE, 'review': asdict(review_protocol(draft, questionnaire)),
            'fields': [asdict(field) for field in FIELDS], 'status_labels': STATUS_LABELS}


def save_session(transcript, text, draft_json):
    draft = json.loads(draft_json)
    return json.dumps({'format': SESSION_FORMAT, 'version': SESSION_VERSION,
                       'transcript': transcript, 'text': text, 'draft': draft}, ensure_ascii=False, indent=2)


def edit_field(draft_json, key, value, questionnaire=QUESTIONNAIRE):
    draft = json.loads(draft_json)
    try:
        set_field_value(draft, key, value)
    except AppError as error:
        return json.dumps({'error': str(error)}, ensure_ascii=False)
    item = draft['fields'][key]
    if item['value']:
        item.pop('manual_clear', None)
    else:
        item['manual_clear'] = True
    return json.dumps(_draft_report(draft, questionnaire), ensure_ascii=False)


def _reject_json_constant(token):
    raise ValueError(f'Недопустимая константа JSON: {token}')


def open_session(session_json, questionnaire=QUESTIONNAIRE):
    try:
        data = json.loads(session_json, parse_constant=_reject_json_constant)
        if (not isinstance(data, dict) or data.get('format') != SESSION_FORMAT
                or type(data.get('version')) is not int or data['version'] != SESSION_VERSION
                or not all(isinstance(data.get(key), str) for key in ('transcript', 'text'))):
            raise ValueError('Некорректный формат сеанса')
        draft = data['draft']
        if draft is not None:
            check_draft(draft, verify_values=True)
            for item in draft['fields'].values():
                if 'manual_clear' in item and (item['manual_clear'] is not True or item['status'] != 'missing'):
                    raise ValueError('Некорректная пометка ручной правки')
    except (KeyError, ValueError, TypeError, RecursionError) as error:
        raise AppError('Файл повреждён или имеет неизвестный формат.') from error
    return json.dumps({'transcript': data['transcript'], 'text': data['text'],
                       'report': _draft_report(draft, questionnaire) if draft is not None else None},
                      ensure_ascii=False)


def generate(verified_text, engine, profile=DEFAULT_PROFILE):
    def complete(prompt, text, schema):
        properties = schema['properties']['items']['items']['properties']
        response = json.loads(engine.complete(prompt, text, properties['question']['type'] == 'integer'))
        return response['finish_reason'], response['content']

    try:
        draft = build_protocol(verified_text, complete, engine.blockStarted, QUESTIONNAIRE, profile=profile)
        result = _draft_report(draft, QUESTIONNAIRE)
    except AppError as error:
        result = {'error': str(error)}
    return json.dumps(result, ensure_ascii=False)
