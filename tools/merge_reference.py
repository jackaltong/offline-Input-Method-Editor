#!/usr/bin/env python3
"""Merge a word-only reference into MIME1 without trusting its encoding/scores.

Generation: pypinyin==0.55.0, wordfreq==3.1.1.
Normal offline rebuilds use the exported user-reference.tsv via update_dict.py.
"""
import argparse
import collections
import csv
import hashlib
import importlib.metadata
import json
import pathlib
import re
import unicodedata

import update_dict

ROOT = pathlib.Path(__file__).resolve().parents[1]


def sha(path):
    return hashlib.sha256(pathlib.Path(path).read_bytes()).hexdigest()


def read_reference(path):
    counts = collections.Counter()
    with open(path, encoding="utf-8-sig", newline="") as stream:
        reader = csv.DictReader(stream)
        if not reader.fieldnames or "词条" not in reader.fieldnames:
            raise ValueError("Missing 词条 column")
        for row in reader:
            if None in row or any(value is None for value in row.values()):
                raise ValueError(f"Malformed CSV record at line {reader.line_num}")
            # No conversion of traditional/compatibility characters or Wubi codes.
            counts[row["词条"]] += 1
    return counts


def supported_word(word):
    return bool(word) and all("\u3400" <= c <= "\u9fff" or "\uf900" <= c <= "\ufaff" for c in word)


def syllables():
    java = (ROOT / "app/src/main/java/com/minime/ime/Syllables.java").read_text()
    section = java.split("private static final String SYLLABLES =", 1)[1].split(";", 1)[0]
    return set("".join(re.findall(r'"([^"]*)"', section)).split())


def make_annotator(phrase_path):
    import pypinyin
    from build_dict import normalize_syllable
    from expand_dictionary import overrides
    if pypinyin.__version__ != "0.55.0":
        raise ValueError("Use pypinyin==0.55.0")
    phrases = {}
    for line in pathlib.Path(phrase_path).read_text().splitlines():
        if line.startswith("#") or ": " not in line:
            continue
        word, reading = line.split(": ", 1)
        parts = [normalize_syllable(s) for s in reading.split()]
        if len(parts) == len(word) and all(parts):
            phrases[word] = parts
    corrections = overrides()
    for line in (ROOT / "tools/lexicon/reference-readings.tsv").read_text().splitlines():
        if line and not line.startswith("#"):
            word, reading = line.split("\t")
            parts = reading.split()
            if len(parts) != len(word) or any(part not in syllables() for part in parts):
                raise ValueError("Invalid reviewed reading: " + line)
            corrections[word] = parts
    ordered = sorted(corrections, key=lambda w: (-len(w), w))

    def annotate(word):
        if word in corrections:
            return corrections[word], "reviewed"
        if word in phrases:
            return phrases[word], "phrase-pinyin-data"
        parts = [normalize_syllable(s) for s in pypinyin.lazy_pinyin(
            word, style=pypinyin.Style.NORMAL, errors=lambda s: list(s))]
        source = "pypinyin-context"
        # Normalize only for a compatibility character's reading, retaining its
        # original glyph as a distinct dictionary entry and in the audit.
        if len(word) == 1 and not all(parts):
            equivalent = unicodedata.normalize("NFKC", word)
            if equivalent != word:
                parts = [normalize_syllable(s) for s in pypinyin.lazy_pinyin(
                    equivalent, style=pypinyin.Style.NORMAL, errors=lambda s: list(s))]
                source = "pypinyin-compatibility-reading"
        covered = set()
        for special in ordered:
            for hit in re.finditer(re.escape(special), word):
                positions = set(range(hit.start(), hit.end()))
                if not covered.intersection(positions):
                    parts[hit.start():hit.end()] = corrections[special]
                    covered.update(positions)
                    source = "reviewed-context"
        return parts, source
    return annotate


def merge_rows(baseline, reference, annotate, frequencies, valid_syllables):
    existing = {w for w, _, _ in baseline}
    added, audit = [], []
    for word, occurrences in sorted(reference.items()):
        if word in existing:
            audit.append([word, occurrences, "已存在", "", "", "", "", "保留原有全部读音和权重"])
            continue
        reason = ""
        parts, reading_source = ([], "")
        if not supported_word(word):
            reason = "非支持汉字或空词条"
        else:
            parts, reading_source = annotate(word)
            if len(parts) != len(word) or not all(parts):
                reason = "未获得完整拼音"
            elif any(part not in valid_syllables for part in parts):
                reason = "存在当前拼音表不支持的音节"
            elif len("".join(parts)) > 40 or len(word.encode("utf-8")) > 255:
                reason = "超出当前输入长度或存储限制"
        key = "".join(parts)
        if reason:
            audit.append([word, occurrences, "未导入", key, "", reading_source, "", reason])
            continue
        # Never interpret source Wubi scores as frequency or use a nonzero
        # tokenizer estimate for an absent phrase.
        covered = word in frequencies
        weight = max(1, round(frequencies[word] * 100000000)) if covered else 8
        weight_source = "wordfreq-3.1.1-zh-large" if covered else "fallback-8-not-corpus-frequency"
        added.append((word, key, weight, reading_source, weight_source))
        audit.append([word, occurrences, "新增", key, weight, reading_source, weight_source, ""])
    combined = list(baseline) + [(w, k, f) for w, k, f, _, _ in added]
    combined.sort()
    if len({(w, k) for w, k, _ in combined}) != len(combined):
        raise ValueError("Duplicate word/reading records in baseline or output")
    return combined, added, audit


def write_csv(path, header, rows):
    with pathlib.Path(path).open("w", encoding="utf-8-sig", newline="") as stream:
        writer = csv.writer(stream)
        writer.writerow(header)
        writer.writerows(rows)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("reference", type=pathlib.Path)
    parser.add_argument("--baseline", type=pathlib.Path, required=True)
    parser.add_argument("--dictionary", type=pathlib.Path, required=True)
    parser.add_argument("--phrase", type=pathlib.Path, required=True)
    parser.add_argument("--export-prefix", type=pathlib.Path, required=True)
    args = parser.parse_args()
    import wordfreq
    if importlib.metadata.version("wordfreq") != "3.1.1":
        raise ValueError("Use wordfreq==3.1.1")
    baseline = update_dict.read(args.baseline)
    reference = read_reference(args.reference)
    combined, added, audit = merge_rows(
        baseline, reference, make_annotator(args.phrase),
        wordfreq.get_frequency_dict("zh", wordlist="large"), syllables())
    temporary = args.dictionary.with_suffix(".tmp")
    assert update_dict.write(temporary, combined) == len(combined)
    assert update_dict.read(temporary) == combined
    temporary.replace(args.dictionary)
    lexicon = ROOT / "tools/lexicon"
    export = lexicon / "user-reference.tsv"
    export.write_text("# word\tpinyin\tweight\treading_source\tweight_source\n"
                      + "".join("\t".join(map(str, row)) + "\n" for row in added), encoding="utf-8")
    before_words = len({w for w, _, _ in baseline})
    stats = {
        "source_file": args.reference.name.split("_", 1)[-1],
        "source_sha256": sha(args.reference),
        "source_license": "User-provided reference; no license supplied in the CSV",
        "source_columns_used": ["词条"],
        "source_scores": "Ignored; source explicitly says these are not confirmed frequencies",
        "deduplication": "Exact word text; preserve distinct glyphs and all existing readings/weights",
        "input_records": sum(reference.values()), "input_unique_words": len(reference),
        "input_duplicate_records": sum(reference.values()) - len(reference),
        "already_present_words": sum(row[2] == "已存在" for row in audit),
        "added_unique_words": len(added),
        "added_single_characters": sum(len(w) == 1 for w, *_ in added),
        "added_multi_character_words": sum(len(w) > 1 for w, *_ in added),
        "skipped_words": sum(row[2] == "未导入" for row in audit),
        "skip_reasons": dict(collections.Counter(row[-1] for row in audit if row[2] == "未导入")),
        "before_unique_words": before_words, "after_unique_words": before_words + len(added),
        "before_reading_records": len(baseline), "after_reading_records": len(combined),
        "baseline_sha256": sha(args.baseline), "dictionary_sha256": sha(args.dictionary),
        "output_sha256": sha(export),
        "pypinyin_version": "0.55.0",
        "phrase_source": "https://raw.githubusercontent.com/mozillazg/phrase-pinyin-data/4afa3226ce53c9138b939e83c3bb294dbe0da511/pinyin.txt",
        "phrase_sha256": sha(args.phrase),
        "reviewed_readings_sha256": sha(lexicon / "reference-readings.tsv"),
        "reading_sources": dict(collections.Counter(row[3] for row in added)),
        "weight_sources": dict(collections.Counter(row[4] for row in added)),
        "wordfreq_source": "https://pypi.org/project/wordfreq/3.1.1/",
        "wordfreq_data_sha256": sha(pathlib.Path(wordfreq.__file__).parent / "data/large_zh.msgpack.gz"),
        "weighting": "Exact corpus frequency * 1e8 rounded, min 1; absent words use conservative fallback 8",
    }
    (lexicon / "user-reference.json").write_text(json.dumps(stats, ensure_ascii=False, indent=2) + "\n")
    prefix = str(args.export_prefix)
    header = ["词条", "源文件记录数", "处理结果", "拼音", "排序权重", "注音来源", "权重来源", "说明"]
    write_csv(prefix + "-import-audit.csv", header, audit)
    write_csv(prefix + "-added-words.csv", header, [row for row in audit if row[2] == "新增"])
    write_csv(prefix + "-merged-dictionary.csv", ["词条", "拼音", "排序权重"], combined)
    print(json.dumps(stats, ensure_ascii=False, indent=2))


if __name__ == "__main__":
    main()
