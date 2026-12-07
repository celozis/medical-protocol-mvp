import json
import unittest

from audio_mvp.protocol_inference import COMPACT_INDEX_PROMPT, INDEX_PROMPT, SYSTEM_PROMPT, build_protocol
from audio_mvp.model import AppError


class ProtocolGenerationTests(unittest.TestCase):
    def test_verified_text_yields_only_supported_values_and_flags_conflicts(self):
        # The long unbroken first line exercises the existing quote-based prompt.
        text = ("Учебная запись " * 32 + "\nМасса тела семьдесят восемь килограммов. "
                "Давление 120 на 80. Давление 140 на 90. Есть ли аллергия?")

        def complete(prompt, submitted_text, schema):
            self.assertEqual(submitted_text, text)
            return "stop", json.dumps({"items": [
                {"field": "weight", "question": "", "answer": "Масса тела семьдесят восемь килограммов."},
                {"field": "pressure", "question": "", "answer": "Давление 120 на 80."},
                {"field": "pressure", "question": "", "answer": "Давление 140 на 90."},
                {"field": "height", "question": "", "answer": "Рост 175 см."},
                {"field": "allergies", "question": "Есть ли аллергия?", "answer": ""},
            ]})

        result = build_protocol(text, complete)
        self.assertEqual(result["source_text"], text)
        self.assertEqual(len(result["fields"]), 33)
        self.assertEqual(result["fields"]["weight"]["value"], "78")
        self.assertEqual(result["fields"]["weight"]["evidence"][0]["answer"],
                         "Масса тела семьдесят восемь килограммов.")
        self.assertEqual(result["fields"]["pressure"]["status"], "review")
        self.assertEqual(result["fields"]["pressure"]["value"], "")
        self.assertEqual(result["fields"]["height"]["value"], "")
        self.assertEqual(result["fields"]["allergies"]["status"], "unanswered")

    def test_numbered_reply_resolves_to_words_in_the_verified_text(self):
        text = "Ваш вес? Семьдесят восемь килограммов. Есть ли аллергия?"

        def complete(prompt, submitted_text, schema):
            self.assertEqual(submitted_text, "1 Ваш вес?\n2 Семьдесят восемь килограммов.\n3 Есть ли аллергия?")
            return "stop", '{"items":[{"field":"weight","question":1,"answer":2},{"field":"allergies","question":3,"answer":0}]}'

        fields = build_protocol(text, complete)["fields"]
        self.assertEqual(fields["weight"], {"value": "78", "status": "filled", "evidence": [
            {"question": "Ваш вес?", "answer": "Семьдесят восемь килограммов."}]})
        self.assertEqual(fields["allergies"]["status"], "unanswered")

    def test_compact_prompt_keeps_sources_from_partially_punctuated_text(self):
        text = "Здравствуйте. Что вас беспокоит кашляю вечером. Есть ли аллергия на лекарства?"

        def complete(prompt, submitted_text, schema):
            self.assertEqual(prompt, COMPACT_INDEX_PROMPT)
            self.assertLess(len(prompt), len(INDEX_PROMPT))
            self.assertEqual(submitted_text, "1 Здравствуйте.\n2 Что вас беспокоит\n"
                             "3 кашляю вечером.\n4 Есть ли аллергия на лекарства?")
            return "stop", '{"items":[{"field":"complaints","question":2,"answer":3},' \
                           '{"field":"allergies","question":4,"answer":0}]}'

        draft = build_protocol(text, complete, profile="compact")
        self.assertEqual(draft["fields"]["complaints"]["value"], "кашляю вечером.")
        self.assertEqual(draft["fields"]["allergies"]["status"], "unanswered")

    def test_incomplete_or_invalid_response_does_not_produce_a_draft(self):
        text = "Ваш вес? Семьдесят восемь килограммов."
        for finish, reply in [("length", '{"items":[]}'), ("stop", '{"items":['),
                              ("stop", '{"items":[{"field":"weight","question":1,"answer":3}]}')]:
            with self.subTest(finish=finish, reply=reply):
                with self.assertRaises(AppError):
                    build_protocol(text, lambda *_: (finish, reply))

    def test_quotes_profile_keeps_a_multisentence_answer_and_checks_the_source(self):
        answer = "Не помню точно. По-моему, на учебный препарат."
        question = "Есть ли у вас аллергия?"
        text = f"{question} {answer} Какой у вас рост? Сто семьдесят сантиметров."

        def complete(prompt, submitted_text, schema):
            self.assertEqual(prompt, SYSTEM_PROMPT)
            self.assertEqual(submitted_text, text)
            properties = schema["properties"]["items"]["items"]["properties"]
            self.assertEqual(properties["question"]["type"], "string")
            self.assertEqual(properties["answer"]["type"], "string")
            return "stop", json.dumps({"items": [
                {"field": "allergies", "question": question, "answer": answer},
                {"field": "height", "question": "Какой у вас рост?", "answer": "Сто восемьдесят сантиметров."},
            ]})

        fields = build_protocol(text, complete, profile="quotes")["fields"]
        self.assertEqual(fields["allergies"]["evidence"], [{"question": question, "answer": answer}])
        self.assertEqual(fields["height"]["value"], "")
        self.assertEqual(fields["height"]["evidence"], [])

    def test_quotes_profile_rejects_incomplete_generation(self):
        with self.assertRaises(AppError):
            build_protocol("Есть ли аллергия? Нет.", lambda *_: ("length", '{"items":[]}'), profile="quotes")

    def test_other_explicit_pressure_reading_is_not_lost_when_model_picks_one(self):
        first = "Давление сто двадцать на восемьдесят."
        second = "Повторное давление сто сорок на девяносто."
        reply = '{"items":[{"field":"pressure","question":0,"answer":2}]}'

        pressure = build_protocol(f"{first} {second}", lambda *_: ("stop", reply))["fields"]["pressure"]

        self.assertEqual(pressure["status"], "review")
        self.assertEqual(pressure["value"], "")
        self.assertEqual({item["answer"] for item in pressure["evidence"]}, {first, second})

    def test_pressure_question_does_not_create_a_reading(self):
        text = "Давление 120/80? Артериальное давление 140/90."
        reply = '{"items":[{"field":"pressure","question":0,"answer":2}]}'

        pressure = build_protocol(text, lambda *_: ("stop", reply))["fields"]["pressure"]

        self.assertEqual(pressure["value"], "140/90")
        self.assertEqual(pressure["evidence"], [{"question": "", "answer": "Артериальное давление 140/90."}])
