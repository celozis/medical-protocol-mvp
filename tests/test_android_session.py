import json
import unittest

from android.app.src.main import python_bridge as android
from audio_mvp.model import AppError
from audio_mvp.protocol import make_draft
from audio_mvp.protocol_review import QUESTIONNAIRE


class AndroidSessionTests(unittest.TestCase):
    def test_saved_session_restores_texts_and_draft_from_the_previous_text(self):
        source = "Ваш вес? Семьдесят восемь килограммов. Есть ли аллергия?"
        draft = make_draft(source, [(source, [
            {"field": "weight", "question": "Ваш вес?", "answer": "Семьдесят восемь килограммов."},
            {"field": "allergies", "question": "Есть ли аллергия?", "answer": ""},
        ])])
        edited = json.loads(android.edit_field(json.dumps(draft), "complaints", "Болит плечо.", QUESTIONNAIRE))
        transcript = "ваш вес семьдесят восемь килограммов есть ли аллергия"
        verified = source + "\nУчебное уточнение."

        saved = android.save_session(transcript, verified, json.dumps(edited["draft"]))
        opened = json.loads(android.open_session(saved, QUESTIONNAIRE))

        self.assertEqual(opened["transcript"], transcript)
        self.assertEqual(opened["text"], verified)
        restored = opened["report"]["draft"]
        self.assertEqual(restored["source_text"], source)
        self.assertEqual(restored["fields"]["weight"], {"value": "78", "status": "filled", "evidence": [
            {"question": "Ваш вес?", "answer": "Семьдесят восемь килограммов."},
        ]})
        self.assertEqual(restored["fields"]["allergies"]["status"], "unanswered")
        self.assertEqual(restored["fields"]["complaints"], {
            "value": "Болит плечо.", "status": "edited", "evidence": [],
        })

    def test_open_rejects_corrupt_or_unsupported_session(self):
        draft = make_draft("Учебный осмотр.", [])
        saved = android.save_session("учебный осмотр", "Учебный осмотр.", json.dumps(draft))
        unsupported = {**json.loads(saved), "version": 999}
        wrong_text_type = {**json.loads(saved), "transcript": ["учебный осмотр"]}
        non_json_number = {**json.loads(saved), "extra": float("nan")}
        draft["fields"]["weight"] = {"value": "78", "status": "filled", "evidence": [
            {"question": "", "answer": "Семьдесят восемь килограммов."},
        ]}
        wrong_quote = {**json.loads(saved), "draft": draft}

        for reason, invalid in {"syntax": saved[:-1], "version": json.dumps(unsupported),
                                "text type": json.dumps(wrong_text_type), "quote": json.dumps(wrong_quote),
                                "non-JSON number": json.dumps(non_json_number)}.items():
            with self.subTest(reason=reason), self.assertRaises(AppError):
                android.open_session(invalid, QUESTIONNAIRE)

    def test_open_rejects_an_automatic_value_that_disagrees_with_its_quote(self):
        source = "Ваш вес? Семьдесят восемь килограммов."
        draft = make_draft(source, [(source, [
            {"field": "weight", "question": "Ваш вес?", "answer": "Семьдесят восемь килограммов."},
        ])])
        draft["fields"]["weight"]["value"] = "175"
        saved = android.save_session(source, source, json.dumps(draft))

        with self.assertRaises(AppError):
            android.open_session(saved, QUESTIONNAIRE)

    def test_saved_session_keeps_a_field_cleared_by_hand_and_its_quote(self):
        source = "Ваш вес? Семьдесят восемь килограммов."
        draft = make_draft(source, [(source, [
            {"field": "weight", "question": "Ваш вес?", "answer": "Семьдесят восемь килограммов."},
        ])])
        edited = json.loads(android.edit_field(json.dumps(draft), "weight", "", QUESTIONNAIRE))
        saved = android.save_session(source, source, json.dumps(edited["draft"]))
        reopened = json.loads(android.open_session(saved, QUESTIONNAIRE))["report"]

        self.assertEqual(reopened["draft"]["fields"]["weight"], {
            "value": "", "status": "missing", "manual_clear": True, "evidence": [
                {"question": "Ваш вес?", "answer": "Семьдесят восемь килограммов."},
            ],
        })
