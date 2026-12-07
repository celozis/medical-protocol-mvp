"""Run the Android model comparison with fictional fixtures and save local reports."""
import argparse
from contextlib import contextmanager
from difflib import SequenceMatcher
import json
from pathlib import Path
import re
import subprocess
import sys
import time
from uuid import uuid4

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT))
from audio_mvp.metrics import word_errors, words

APP = "ru.medprotocol.probe"


class Device:
    def __init__(self, adb, model_trial=False):
        self.adb = str(adb)
        self.app = APP + ".modeltrial" if model_trial else APP
        self.runner = self.app + ".test/" + APP + ".DraftControlRunner"

    def call(self, *args, timeout=45):
        command = subprocess.run([self.adb, *map(str, args)], capture_output=True, timeout=timeout)
        if command.returncode:
            raise RuntimeError(command.stderr.decode("utf-8", errors="replace").strip() or
                               f"adb {args[0]} failed ({command.returncode})")
        return command.stdout

    def shell(self, *args):
        return self.call("shell", *args).decode("utf-8", errors="replace").strip()

    def stage_fixture(self, file):
        remote = "/data/local/tmp/wkr-fixture-" + uuid4().hex
        self.call("push", file, remote, timeout=120)
        try:
            self.shell("run-as", self.app, "cp", remote, "files/" + file.name)
        finally:
            self.shell("rm", "-f", remote)

    def run(self, timeout=450, **options):
        args = [item for key, value in options.items() if value for item in ("-e", key, value)]
        try:
            output = self.call("shell", "am", "instrument", "-w", "-r", *args, self.runner, timeout=timeout)
        except subprocess.TimeoutExpired:
            self.shell("am", "force-stop", self.app)
            raise RuntimeError(f"Instrumentation exceeded {timeout} seconds") from None
        log = output.decode("utf-8", errors="replace").replace("\r", "")
        if "INSTRUMENTATION_CODE: -1" not in log:
            raise RuntimeError(log.rsplit("INSTRUMENTATION_RESULT:", 1)[-1].strip())

    @contextmanager
    def offline(self, enabled):
        if not enabled:
            yield
            return
        airplane = self.shell("settings", "get", "global", "airplane_mode_on")
        wifi = self.shell("settings", "get", "global", "wifi_on")
        try:
            if airplane != "1":
                self.shell("cmd", "connectivity", "airplane-mode", "enable")
            if self.shell("settings", "get", "global", "wifi_on") != "0":
                self.shell("svc", "wifi", "disable")
            for _ in range(10):
                if self.shell("settings", "get", "global", "airplane_mode_on") == "1" and \
                        self.shell("settings", "get", "global", "wifi_on") == "0":
                    break
                time.sleep(1)
            else:
                raise RuntimeError("The phone did not enter offline mode")
            yield
        finally:
            if airplane == "0":
                self.shell("cmd", "connectivity", "airplane-mode", "disable")
            if wifi in ("0", "1") and self.shell("settings", "get", "global", "wifi_on") != wifi:
                self.shell("svc", "wifi", "enable" if wifi == "1" else "disable")


def punctuation(text):
    index = -1
    marks = set()
    for token in re.findall(r"\w+|[.?!,]", text):
        if token in ".?!,":
            if index >= 0:
                marks.add((index, token))
        else:
            index += 1
    return marks


def punctuation_scores(reference, result, turns):
    matcher = SequenceMatcher(a=words(reference), b=words(result), autojunk=False)
    matched = {block.b + i: block.a + i for block in matcher.get_matching_blocks() for i in range(block.size)}
    expected, actual = punctuation(reference), punctuation(result)
    correct = {(matched.get(index), mark) for index, mark in actual} & expected
    f1 = {}
    for mark in ".,?":
        size = sum(x[1] == mark for x in expected) + sum(x[1] == mark for x in actual)
        f1[mark] = 2 * sum(x[1] == mark for x in correct) / size if size else None
    boundaries, offset = set(), 0
    for _, text in turns[:-1]:
        offset += len(words(text))
        boundaries.add(offset - 1)
    detected = {matched.get(index) for index, mark in actual if mark in ".!?"}
    return {"f1": f1, "turn_boundary_hits": len(boundaries & detected), "turn_boundaries": len(boundaries)}


def score(report, fixture):
    recognition = report.get("recognition")
    result = {}
    if recognition:
        reference = "\n".join(text for _, text in fixture["turns"])
        result["asr"] = word_errors(reference, recognition["transcript"])
        result["punctuation"] = punctuation_scores(reference, recognition["text"], fixture["turns"])
        result["negative_word_count_delta"] = {
            word: words(recognition["text"]).count(word) - words(reference).count(word)
            for word in ("нет", "не")}
    if "draft" in report:
        draft = report["draft"]
        expected = fixture["fields"]
        fields = draft["fields"]
        filled = {key for key, cell in fields.items() if cell["value"]}
        correct = {key for key, value in expected.items() if words(fields[key]["value"]) in
                   [words(variant) for variant in (value if isinstance(value, list) else [value])]}
        invalid_statuses = sorted(key for key, status in fixture.get("statuses", {}).items()
                                  if fields[key]["status"] != status)
        missing_evidence = sorted(key for key, quotes in fixture.get("evidence", {}).items()
                                  if not all(any(words(quote) == words(row[side])
                                                 for row in fields[key]["evidence"] for side in ("question", "answer"))
                                             for quote in quotes))
        source = draft["source_text"]
        ungrounded = sorted(key for key in filled if not fields[key]["evidence"] or any(
            (row["question"] and row["question"] not in source) or (row["answer"] and row["answer"] not in source)
            for row in fields[key]["evidence"]) or not any(row["answer"] for row in fields[key]["evidence"]))
        errors = (filled - correct) | (set(expected) - correct) | set(invalid_statuses) | set(ungrounded) | set(missing_evidence)
        result["draft"] = {
            "correct": sorted(correct), "missing": sorted(set(expected) - filled),
            "false_filled": sorted(filled - correct), "wrong_status": invalid_statuses,
            "ungrounded": ungrounded, "missing_evidence": missing_evidence,
            "critical": sorted(errors.intersection(fixture["critical"])),
            "precision": len(correct) / len(filled) if filled else 0,
            "recall": len(correct) / len(expected),
        }
    return result


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--adb", type=Path, default=ROOT / "tmp/android-tools/platform-tools/adb.exe")
    parser.add_argument("--fixtures", type=Path, default=ROOT / "tmp/android-model-benchmark")
    parser.add_argument("--out", type=Path, default=ROOT / "reports/android/model-comparison")
    parser.add_argument("--mode", choices=("asr", "draft", "full", "import", "session"), required=True)
    parser.add_argument("--fixture", action="append")
    parser.add_argument("--asr", action="append")
    parser.add_argument("--llm", action="append")
    parser.add_argument("--profile", choices=("legacy", "compact", "quotes"), action="append")
    parser.add_argument("--input", choices=("verified", "recognition"), default="recognition")
    parser.add_argument("--weights", type=Path)
    parser.add_argument("--staged-weights", help="Already uploaded file below /data/local/tmp")
    parser.add_argument("--repeat", type=int, default=1)
    parser.add_argument("--timeout", type=int, default=450, help="Maximum seconds per model run")
    parser.add_argument("--offline", action="store_true")
    parser.add_argument("--model-trial", action="store_true", help="Target the separately installed model trial APK")
    parser.add_argument("--preload", choices=("ready",), help="Finish background loading before timing draft generation")
    args = parser.parse_args()
    if args.mode == "session" and not args.model_trial:
        parser.error("--mode session requires --model-trial")
    if args.preload and (not args.model_trial or args.mode not in ("draft", "full", "session")):
        parser.error("--preload requires --model-trial and draft, full or session mode")
    device = Device(args.adb, args.model_trial)
    if args.mode == "import":
        if len(args.llm or []) != 1 or bool(args.weights) == bool(args.staged_weights):
            parser.error("Provide one --llm and either --weights or --staged-weights")
        filename = "wkr-benchmark-incoming-" + uuid4().hex + ".gguf"
        remote = args.staged_weights or "/data/local/tmp/" + filename
        if not re.fullmatch(r"/data/local/tmp/[A-Za-z0-9._-]+\.gguf", remote):
            parser.error("Invalid staged weights path")
        if args.weights:
            device.call("push", args.weights, remote, timeout=240)
        try:
            device.shell("run-as", device.app, "cp", remote, "files/" + filename)
            device.run(mode="import", llm=args.llm[0], weights=filename)
            print("Verified and imported " + args.llm[0])
        finally:
            device.shell("run-as", device.app, "rm", "-f", "files/" + filename)
            if args.weights:
                device.shell("rm", "-f", remote)
        return

    references = json.loads((ROOT / "data/references/android-control-dialogues.json").read_text(encoding="utf-8"))
    fixtures = args.fixture or (["draft-control"] if args.mode == "session" else list(references))
    if not all(re.fullmatch(r"[A-Za-z0-9][A-Za-z0-9_-]{0,59}", item) for item in fixtures):
        parser.error("Invalid fixture ID")
    if args.repeat < 1 or args.timeout < 1:
        parser.error("Repeat count and timeout must be positive")
    args.out.mkdir(parents=True, exist_ok=True)
    for fixture in fixtures:
        if args.mode in ("full", "asr"):
            device.stage_fixture(args.fixtures / (fixture + ".wav"))
        if args.mode == "draft" or (args.mode == "full" and args.input == "verified"):
            device.stage_fixture(args.fixtures / (fixture + "-verified.txt"))
    configs = [(asr, llm, profile) for asr in (args.asr or [None]) for llm in (args.llm or [None])
               for profile in (args.profile or [None])]
    failures = 0
    with device.offline(args.offline):
        for repeat in range(args.repeat):
            for fixture in fixtures:
                for asr, llm, profile in (configs if repeat % 2 == 0 else reversed(configs)):
                    stamp = time.time_ns()
                    name = f"benchmark-{stamp}"
                    started = time.monotonic()
                    try:
                        device.run(timeout=args.timeout, mode=args.mode, fixture=fixture, asr=asr, llm=llm, profile=profile,
                                   input=args.input, report=name, preload=args.preload)
                        raw = device.call("exec-out", "run-as", device.app, "cat", "files/" + name + ".json")
                        report = json.loads(raw)
                        if fixture in references:
                            report["score"] = score(report, references[fixture])
                    except (OSError, subprocess.SubprocessError, ValueError, RuntimeError) as error:
                        failures += 1
                        report = {"error": str(error), "attempt_ms": round((time.monotonic() - started) * 1000)}
                    report["configuration"] = {"mode": args.mode, "fixture": fixture, "asr": asr,
                                               "llm": llm, "profile": profile, "repeat": repeat + 1,
                                               "preload": args.preload}
                    (args.out / (name + ".json")).write_text(json.dumps(report, ensure_ascii=False, indent=2),
                                                          encoding="utf-8")
                    print(json.dumps({"report": name, **report["configuration"],
                                      "elapsed_ms": report.get("elapsed_ms"), "error": report.get("error")},
                                     ensure_ascii=False), flush=True)
    return bool(failures)


if __name__ == "__main__":
    sys.exit(main())
