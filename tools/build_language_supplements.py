#!/usr/bin/env python3
"""Build mixed Chinese and English supplements from the previously skipped rows.

Offline runtime needs only the generated TSVs. Generation uses spylls==0.1.7,
wordfreq==3.1.1 and the checksummed SCOWL/Hunspell en_US files.
"""
import argparse
import collections
import csv
import hashlib
import importlib.metadata
import json
import pathlib
import re

from merge_reference import supported_word, syllables, write_csv
import update_dict

ROOT = pathlib.Path(__file__).resolve().parents[1]
DIGITS = dict(zip("0123456789", "ling yi er san si wu liu qi ba jiu".split()))


def digest(path):
    return hashlib.sha256(pathlib.Path(path).read_bytes()).hexdigest()


def mixed_key(word, source_parts, valid):
    if len(word) != len(source_parts):
        raise ValueError("Character/reading count mismatch")
    parts = []
    for char, part in zip(word, source_parts):
        if supported_word(char):
            part = {"lue": "lve", "nue": "nve"}.get(part, part)
            if part not in valid:
                raise ValueError("Unsupported Chinese syllable: " + part)
        elif char.isascii() and char.isalpha():
            if part != char.lower():
                raise ValueError("Literal letter mismatch")
        elif char in DIGITS:
            if part != char:
                raise ValueError("Literal digit mismatch")
            part = DIGITS[char]
        else:
            raise ValueError("Unsupported mixed character")
        parts.append(part)
    key = "".join(parts)
    if len(key) > 40:
        raise ValueError("Mixed key exceeds input limit")
    return key


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("source", type=pathlib.Path)
    parser.add_argument("--spelling", type=pathlib.Path, required=True)
    parser.add_argument("--export-prefix", type=pathlib.Path, required=True)
    args = parser.parse_args()
    from spylls.hunspell import Dictionary
    from wordfreq import get_frequency_dict
    assert importlib.metadata.version("spylls") == "0.1.7"
    assert importlib.metadata.version("wordfreq") == "3.1.1"
    spelling = Dictionary.from_files(str(args.spelling))
    en_freq = get_frequency_dict("en", wordlist="large")
    zh_freq = get_frequency_dict("zh", wordlist="large")
    existing = {w for w, _, _ in update_dict.read(ROOT / "app/src/main/assets/dict.bin")}
    mixed, english, audit = {}, {}, []
    valid = syllables()
    with args.source.open(encoding="utf-8-sig", newline="") as stream:
        for line, row in enumerate(csv.DictReader(stream), 2):
            word = row["词条"]
            if supported_word(word):
                continue
            key, status, reason = "", "", ""
            if re.search("[\u3400-\u9fff\uf900-\ufaff]", word):
                key = mixed_key(word, row["拼音序列"].split(), valid)
                if word in existing:
                    raise ValueError("Unexpected baseline mixed word: " + word)
                weight = max(1, round(zh_freq[word] * 1e8)) if word in zh_freq else 8
                mixed[word, key] = weight
                status = "新增汉字混合词"
            elif re.fullmatch("[A-Za-z]+", word):
                key = word.lower()
                if spelling.lookup(key):
                    status = "英文大小写去重" if key in english else "新增英文词"
                    english[key] = max(1, round(en_freq.get(key, 0) * 1e8))
                else:
                    status = "忽略"
                    reason = "小写拼写未通过英文词典校验（缩写、专名、噪声或未覆盖词）"
            else:
                status, reason = "忽略", "不含汉字的数字或字母数字组合"
            audit.append([line, word, row["拼音序列"], key, status, reason])
    seeds = [w for w in ("a", "i") if w not in english]
    for w in seeds:
        english[w] = max(1, round(en_freq.get(w, 0) * 1e8))
    assets = ROOT / "app/src/main/assets"
    for name, rows in [
        ("mixed", [(w, k, f) for (w, k), f in sorted(mixed.items())]),
        ("english", [("I" if w == "i" else w, w, f) for w, f in sorted(english.items())])
    ]:
        (assets / (name + ".tsv")).write_text("# word\tinput_key\tweight\n" +
            "".join("\t".join(map(str, r)) + "\n" for r in rows), encoding="utf-8")
        write_csv(str(args.export_prefix) + "-" + name + ".csv",
                  ["词条", "输入编码", "排序权重"], rows)
    write_csv(str(args.export_prefix) + "-language-audit.csv",
              ["源行号", "词条", "源拼音", "输入编码", "处理结果", "说明"], audit)
    stats = {
        "source_sha256": digest(args.source),
        "reviewed_source_rows": len(audit),
        "results": dict(collections.Counter(r[4] for r in audit)),
        "mixed_unique_words": len({w for w, _ in mixed}),
        "mixed_reading_records": len(mixed),
        "english_words_from_source": len(english) - len(seeds),
        "english_seed_words": seeds, "english_total_words": len(english),
        "chinese_baseline_words": len(existing),
        "chinese_and_mixed_words": len(existing) + len({w for w, _ in mixed}),
        "chinese_dictionary_sha256": digest(assets / "dict.bin"),
        "mixed_sha256": digest(assets / "mixed.tsv"),
        "english_sha256": digest(assets / "english.tsv"),
        "spelling_source": "https://github.com/LibreOffice/dictionaries/tree/master/en",
        "spelling_version": "SCOWL en_US 2020.12.07 / 5ef55f9",
        "spelling_dic_sha256": digest(args.spelling.with_suffix(".dic")),
        "spelling_aff_sha256": digest(args.spelling.with_suffix(".aff")),
        "spelling_readme_sha256": digest(args.spelling.parent / "README_en_US.txt"),
        "spelling_filter": "Lowercase lookup using spylls 0.1.7; conservative US spelling subset",
        "weights": "wordfreq 3.1.1 exact English/Chinese frequency * 1e8, rounded min 1; "
                   "absent mixed terms fallback 8; source raw scores ignored",
        "mixed_encoding": "Source Han pinyin + literal lowercase letters + digit-by-digit Mandarin names",
        "source_license": "User-provided source, no redistribution license stated",
    }
    (ROOT / "tools/lexicon/language-supplements.json").write_text(
        json.dumps(stats, ensure_ascii=False, indent=2) + "\n")
    print(json.dumps(stats, ensure_ascii=False, indent=2))


if __name__ == "__main__":
    main()
