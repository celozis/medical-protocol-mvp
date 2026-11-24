"""Adapt Android model completions to the shared protocol rules."""
from dataclasses import asdict
import json
from pathlib import Path

from audio_mvp.model import AppError
from audio_mvp.protocol import FIELDS, FORM_TITLE, STATUS_LABELS
from audio_mvp.protocol_inference import build_protocol
from audio_mvp.protocol_review import review_protocol

QUESTIONNAIRE = Path(__file__).with_name('protocol-questionnaire.json')


def generate(verified_text, engine):
    def complete(prompt, text, schema):
        properties = schema['properties']['items']['items']['properties']
        response = json.loads(engine.complete(prompt, text, properties['question']['type'] == 'integer'))
        return response['finish_reason'], response['content']

    try:
        draft = build_protocol(verified_text, complete, engine.blockStarted, QUESTIONNAIRE)
        review = review_protocol(draft, QUESTIONNAIRE)
        result = {'draft': draft, 'title': FORM_TITLE, 'review': asdict(review),
                  'fields': [asdict(field) for field in FIELDS], 'status_labels': STATUS_LABELS}
    except AppError as error:
        result = {'error': str(error)}
    return json.dumps(result, ensure_ascii=False)
