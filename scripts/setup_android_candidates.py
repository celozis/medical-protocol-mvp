"""Fetch verified Android comparison weights into the local runtime."""
import argparse
from concurrent.futures import ThreadPoolExecutor
import json
from pathlib import Path

from setup_models import Artifact, download

ROOT = Path(__file__).resolve().parents[1]


def model_catalog():
    return json.loads((ROOT / "configs/android-models.json").read_text(encoding="utf-8"))


def model_artifact(spec):
    repo, revision, filename = spec["repo"], spec["revision"], spec["file"]
    directory = "models" if filename.endswith(".gguf") else f"models/{repo.split('/')[1]}"
    return Artifact(filename, f"https://huggingface.co/{repo}/resolve/{revision}/{filename}",
                    f"{directory}/{filename}", revision, expected_size=spec["size"],
                    expected_sha256=spec.get("sha256"), expected_git_blob=spec.get("git_blob"))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("models", nargs="*", help="Model IDs, asr or llm. Default: both groups.")
    args = parser.parse_args()
    catalog = model_catalog()
    choices = {item["id"]: [item] for item in catalog["llm_candidates"]}
    optional = catalog["lfm3_candidate"]
    choices[optional["id"]] = [optional]
    choices.update(asr=catalog["asr_artifacts"], llm=catalog["llm_candidates"])
    specs = {}
    for name in args.models or ["asr", "llm"]:
        if name not in choices:
            parser.error(f"Unknown model: {name}")
        specs.update((item["file"], item) for item in choices[name])
    # Config.json and tokenizer.json are auxiliary artifacts verified by Git blob hash.
    with ThreadPoolExecutor(max_workers=4) as executor:
        list(executor.map(lambda spec: download(model_artifact(spec), ROOT / ".runtime", direct=True),
                          specs.values()))


if __name__ == "__main__":
    main()
