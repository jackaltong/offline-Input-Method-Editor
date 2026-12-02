#!/usr/bin/env python3
"""Import explicit source pinyin; retain all baseline readings and weights.

Generation requires wordfreq==3.1.1. Rebuilds use pinyin-reference.tsv offline.
Audit rows follow source order and include the original spelling and row ID.
"""
import argparse
import collections
import csv
import importlib.metadata
import json
import pathlib

import update_dict
from merge_reference import ROOT, sha, supported_word, syllables, write_csv

HEADER = ["源文件行号", "记录序号", "词条", "原拼音序列", "规范拼音",
          "处理结果", "排序权重", "权重来源", "说明"]


def read_reference(path):
    with open(path, encoding="utf-8-sig", newline="") as stream:
        reader = csv.DictReader(stream)
        required = {"词条", "拼音序列", "拼音无分隔", "字数", "记录序号"}
        if not required.issubset(reader.fieldnames or []):
            raise ValueError("Missing required source columns")
        for row in reader:
            if None in row or any(v is None for v in row.values()):
                raise ValueError(f"Malformed CSV at line {reader.line_num}")
            yield reader.line_num, row


def merge_rows(baseline, reference, frequencies, valid_syllables):
    records = {(w, k): f for w, k, f in baseline}
    if len(records) != len(baseline):
        raise ValueError("Duplicate baseline reading")
    existing = {}
    for w, _, f in baseline:
        existing[w] = max(existing.get(w, 0), f)
    baseline_pairs = set(records)
    seen = set()
    raw_pairs, raw_words = set(), set()
    added, audit = [], []
    normalized = 0
    for line, row in reference:
        word, original = row["词条"], row["拼音序列"]
        parts = original.split()
        raw_words.add(word)
        raw_pairs.add((word, original))
        reason = ""
        if "".join(parts) != row["拼音无分隔"]:
            reason = "拼音序列与无分隔列不一致"
        elif not row["字数"].isdigit() or len(word) != int(row["字数"]) or len(parts) != len(word):
            reason = "字数或音节数不一致"
        elif not supported_word(word):
            reason = "含非支持汉字、字母、数字或空词条"
        normalized_parts = [{"lue": "lve", "nue": "nve"}.get(p, p) for p in parts]
        key = "".join(normalized_parts)
        changed = parts != normalized_parts
        normalized += int(changed and not reason)
        if not reason and any(p not in valid_syllables for p in normalized_parts):
            reason = "存在当前拼音表不支持的音节"
        if not reason and (not key or len(key) > 40 or len(word.encode("utf-8")) > 255):
            reason = "超出当前输入长度或存储限制"
        status, weight, origin = "未导入", "", ""
        if not reason:
            pair = word, key
            if pair in seen:
                status = "源内重复"
            elif pair in baseline_pairs:
                status = "已有词及读音"
            else:
                if word in existing:
                    status = "已有词补充读音"
                    weight = min(8, existing[word])
                    origin = "conservative-alternate-reading"
                else:
                    status = "新增词条读音"
                    covered = word in frequencies
                    weight = max(1, round(frequencies[word] * 100000000)) if covered else 8
                    origin = "wordfreq-3.1.1-zh-large" if covered else "fallback-8-not-corpus-frequency"
                records[pair] = weight
                added.append((word, key, weight, status, origin))
            seen.add(pair)
            if not weight:
                weight = records[pair]
                origin = "preserved"
            reason = "lue/nue规范为lve/nve" if changed else ""
        audit.append([line, row["记录序号"], word, original, key, status, weight, origin, reason])
    combined = [(w, k, f) for (w, k), f in sorted(records.items())]
    new_words = {w for w, *_ in added if w not in existing}
    statuses = collections.Counter(r[5] for r in audit)
    stats = {
        "input_records": len(audit), "input_unique_words": len(raw_words),
        "input_unique_raw_readings": len(raw_pairs),
        "input_duplicate_raw_records": len(audit) - len(raw_pairs),
        "normalized_spelling_records": normalized,
        "record_results": dict(statuses),
        "added_unique_words": len(new_words),
        "added_single_characters": sum(len(w) == 1 for w in new_words),
        "added_multi_character_words": sum(len(w) > 1 for w in new_words),
        "added_readings_for_new_words": statuses["新增词条读音"],
        "added_readings_for_existing_words": statuses["已有词补充读音"],
        "existing_words_with_added_readings": len({w for w, *_ in added if w in existing}),
        "added_reading_records": len(added),
        "skipped_records": statuses["未导入"],
        "skip_reasons": dict(collections.Counter(r[-1] for r in audit if r[5] == "未导入")),
        "before_unique_words": len(existing), "after_unique_words": len(existing) + len(new_words),
        "before_reading_records": len(baseline), "after_reading_records": len(combined),
        "weight_sources": dict(collections.Counter(r[-1] for r in added)),
    }
    return combined, added, audit, stats


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("reference", type=pathlib.Path)
    parser.add_argument("--baseline", type=pathlib.Path, required=True)
    parser.add_argument("--dictionary", type=pathlib.Path, required=True)
    parser.add_argument("--export-prefix", type=pathlib.Path, required=True)
    args = parser.parse_args()
    import wordfreq
    if importlib.metadata.version("wordfreq") != "3.1.1":
        raise ValueError("Use wordfreq==3.1.1")
    baseline = update_dict.read(args.baseline)
    combined, added, audit, stats = merge_rows(
        baseline, read_reference(args.reference),
        wordfreq.get_frequency_dict("zh", wordlist="large"), syllables())
    temp = args.dictionary.with_suffix(".tmp")
    assert update_dict.write(temp, combined) == len(combined)
    assert update_dict.read(temp) == combined
    temp.replace(args.dictionary)
    export = ROOT / "tools/lexicon/pinyin-reference.tsv"
    export.write_text("# word\tpinyin\tweight\tresult\tweight_source\n" +
                      "".join("\t".join(map(str, r)) + "\n" for r in added), encoding="utf-8")
    stats.update({
        "source_file": args.reference.name.split("_", 1)[-1],
        "source_sha256": sha(args.reference),
        "source_license": "User supplied; no redistribution license supplied",
        "source_columns_used": ["词条", "拼音序列", "拼音无分隔", "字数", "记录序号"],
        "source_scores": "Ignored: unverified scale, not treated as frequency",
        "reading_source": "Explicit source pinyin, no generated readings",
        "normalization": "lue -> lve; nue -> nve; no changes to word glyphs",
        "deduplication": "Exact word + normalized pinyin; count added words separately",
        "weighting": "New words: exact wordfreq estimate * 1e8 rounded min 1, else 8. "
                     "Extra readings of baseline words: min(8, baseline maximum weight). "
                     "All baseline triples unchanged.",
        "baseline_sha256": sha(args.baseline), "dictionary_sha256": sha(args.dictionary),
        "output_sha256": sha(export),
        "wordfreq_source": "https://pypi.org/project/wordfreq/3.1.1/",
        "wordfreq_data_sha256": sha(pathlib.Path(wordfreq.__file__).parent / "data/large_zh.msgpack.gz"),
    })
    export.with_suffix(".json").write_text(json.dumps(stats, ensure_ascii=False, indent=2) + "\n")
    prefix = str(args.export_prefix)
    write_csv(prefix + "-import-audit.csv", HEADER, audit)
    # One row per distinct new word, aggregating all its imported readings.
    new = collections.defaultdict(list)
    for w, k, f, status, _ in added:
        if status == "新增词条读音":
            new[w].append((k, f))
    write_csv(prefix + "-added-words.csv", ["词条", "拼音（分号分隔）", "各读音排序权重"],
              [(w, ";".join(k for k, _ in v), ";".join(str(f) for _, f in v))
               for w, v in sorted(new.items())])
    write_csv(prefix + "-merged-dictionary.csv", ["词条", "拼音", "排序权重"], combined)
    print(json.dumps(stats, ensure_ascii=False, indent=2))


if __name__ == "__main__":
    main()
