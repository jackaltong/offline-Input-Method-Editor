#!/usr/bin/env python3
"""Build reproducible ranking references from the pinned modern cn-corpus XLS.

Build-only dependencies: xlrd==2.0.2, pypinyin==0.55.0.
No corpus download or pronunciation library is used by the Android app.
"""
import argparse
import collections
import hashlib
import importlib.metadata
import json
from pathlib import Path

import xlrd
from pypinyin import lazy_pinyin
import update_dict

REVISION = "3b4b7dd98307324082850619bedea15709a5ece6"
SOURCES = {
    "现代汉语语料库词频表.xls": "63def93c7681840b699e8ad8b946b5070020ba69e98a06ab4025224f20ccb50e",
    "现代汉语语料库字频表.xls": "9bd5a97c013793c6a1b7501243939259564e0a6816e1de83a4918d14137b9aea",
}


def modern_rows(path):
    expected = SOURCES[path.name]
    if hashlib.sha256(path.read_bytes()).hexdigest() != expected:
        raise ValueError(f"Unexpected source bytes: {path}")
    sheet = xlrd.open_workbook(path).sheet_by_index(0)
    assert sheet.cell_value(6, 2) == "出现次数"
    for i in range(7, sheet.nrows):
        word, count, percent = sheet.row_values(i)[1:4]
        if not word or not all("\u3400" <= c <= "\u9fff" for c in word):
            continue
        yield word, int(count), float(percent)


def build(baseline, directory, output):
    for package, expected in [("pypinyin", "0.55.0"), ("xlrd", "2.0.2")]:
        if importlib.metadata.version(package) != expected:
            raise RuntimeError(f"Expected {package}=={expected}")
    rows = update_dict.read(baseline)
    known = {(w, k): f for w, k, f in rows}
    character_max = collections.defaultdict(int)
    for w, k, f in rows:
        if len(w) == 1:
            character_max[w] = max(character_max[w], f)
    support = collections.defaultdict(collections.Counter)
    floors = {}
    accepted = {}
    for filename in SOURCES:
        accepted[filename] = 0
        for word, count, percent in modern_rows(directory / filename):
            py = [p.replace("lue", "lve").replace("nue", "nve") for p in lazy_pinyin(word)]
            pair = (word, "".join(py))
            # Use context readings only when corroborated by the existing
            # dictionary. Do not create pronunciations or corpus words here.
            if pair not in known or len(py) != len(word):
                continue
            accepted[filename] += 1
            if filename == "现代汉语语料库词频表.xls":
                for char, reading in zip(word, py):
                    if (char, reading) in known:
                        support[char][reading] += count
            # Modern corpus is a secondary floor for very weak entries.
            # Keep established multi-source frequencies; character percent and
            # word percent have different denominators and are not added.
            target = max(1, round(percent * 1_000_000 * .25))
            if known[pair] < 32 and target > known[pair]:
                floors[pair] = max(floors.get(pair, 0), target)
    caps = {}
    evidence = []
    for char, counts in sorted(support.items()):
        if len(counts) < 2:
            continue
        dominant = max(counts.values())
        if dominant < 500:
            continue
        base = character_max[char]
        for reading, count in sorted(counts.items()):
            ratio = count / dominant
            if count < 50 or ratio >= .2:
                continue
            # This is an inferred pronunciation prior, not a measured
            # per-reading character frequency. Preserve unsupported readings.
            target = max(1, round(base * max(.01, ratio)))
            if known[char, reading] > target:
                caps[char, reading] = target
                evidence.append({"character": char, "reading": reading,
                                 "support_count": count, "dominant_count": dominant,
                                 "old_weight": known[char, reading], "cap": target})
    lines = ["# word\\tpinyin\\toperation\\tweight\\treason; ranking priors, not raw occurrence counts"]
    for (w, k), weight in sorted(floors.items()):
        lines.append(f"{w}\t{k}\tfloor\t{weight}\tmodern-corpus-quarter-frequency")
    for (w, k), weight in sorted(caps.items()):
        lines.append(f"{w}\t{k}\tcap\t{weight}\tinferred-minority-reading")
    output.write_text("\n".join(lines) + "\n", encoding="utf-8")
    manifest = {
        "repository": "https://github.com/bedlate/cn-corpus",
        "revision": REVISION,
        "upstream_as_stated_by_readme": "http://www.aihanyu.org/cncorpus/Resources.aspx",
        "license": "No explicit license in pinned repository; reference provided by user; no open license asserted",
        "source_sha256": SOURCES,
        "baseline_sha256": hashlib.sha256(baseline.read_bytes()).hexdigest(),
        "baseline_version": "1.17.1",
        "scope": "Modern corpus only; sheet states 20 million characters, word count >50, character count >5; not mobile chat statistics",
        "reading_method": "pypinyin 0.55.0 contextual reading, corroborated against existing word/pinyin pairs",
        "frequency_method": "For baseline weights <32 only, floor=max(1,round(percent*1e6*0.25)); existing stronger estimates preserved",
        "minority_method": "Known readings with >=50 supporting word occurrences, dominant >=500, ratio<0.2; cap=max(1,round(max baseline character weight * max(0.01,ratio))); unsupported readings unchanged",
        "accepted_rows": accepted,
        "floor_pairs": len(floors), "cap_pairs": len(caps),
        "reading_evidence": evidence,
        "output_sha256": hashlib.sha256(output.read_bytes()).hexdigest(),
    }
    output.with_suffix(".json").write_text(json.dumps(manifest, ensure_ascii=False, indent=2) + "\n")
    print(json.dumps({k: manifest[k] for k in ["accepted_rows", "floor_pairs", "cap_pairs"]}, ensure_ascii=False))


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--baseline", type=Path, required=True, help="Unmodified 1.17.1 dict.bin")
    parser.add_argument("--sources", type=Path, required=True)
    parser.add_argument("--output", type=Path, default=Path(__file__).with_name("lexicon") / "cn-corpus-ranking.tsv")
    args = parser.parse_args()
    build(args.baseline, args.sources, args.output)
