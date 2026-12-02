#!/usr/bin/env python3
"""Export wordfreq 3.1.1 Chinese estimates for existing dictionary words.

Build-time dependency: pip install wordfreq==3.1.1
The checked-in TSV makes APK builds and dictionary merges work offline.
"""
import hashlib
import importlib.metadata
import json
import pathlib

import wordfreq
import update_dict


def main():
    version = importlib.metadata.version("wordfreq")
    if version != "3.1.1":
        raise RuntimeError(f"Expected wordfreq 3.1.1, found {version}")
    root = pathlib.Path(__file__).resolve().parents[1]
    rows = update_dict.read(root / "app/src/main/assets/dict.bin")
    words = {word for word, _, _ in rows} | {word for word, _, _ in update_dict.supplement()}
    # Use raw dictionary lookups; do not confuse inferred/tokenized estimates
    # for missing phrases with directly observed entries.
    table = wordfreq.get_frequency_dict("zh", wordlist="large")
    covered = sorted(words & table.keys())
    output = root / "tools/lexicon/wordfreq.tsv"
    output.write_text("# wordfreq 3.1.1 zh large; weight=max(1,round(frequency*100000000))\n"
                      + "".join(f"{word}\t{max(1, round(table[word] * 100000000))}\n"
                                for word in covered), encoding="utf-8")
    source = pathlib.Path(wordfreq.__file__).parent / "data/large_zh.msgpack.gz"
    manifest = {
        "source": "https://pypi.org/project/wordfreq/3.1.1/",
        "methodology": "https://github.com/rspeer/wordfreq/blob/master/README.md",
        "snapshot_limit": "Source data through approximately 2021; not live IME selection statistics",
        "version": version,
        "table": "zh / large",
        "source_sha256": hashlib.sha256(source.read_bytes()).hexdigest(),
        "license": "CC-BY-SA-4.0",
        "transform": "max(1, round(raw_frequency * 100000000)); same estimate for all readings",
        "uncovered": "Preserve legacy/editorial weights; not measured by this corpus",
        "covered_words": len(covered),
        "dictionary_words": len(words),
        "output_sha256": hashlib.sha256(output.read_bytes()).hexdigest(),
    }
    output.with_suffix(".json").write_text(json.dumps(manifest, ensure_ascii=False, indent=2) + "\n")
    print(json.dumps(manifest, ensure_ascii=False, indent=2))


if __name__ == "__main__":
    main()
