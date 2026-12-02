#!/usr/bin/env python3
"""Apply maintained phrases and the bundled open-lexicon expansion to MIME1."""
import argparse
import pathlib
import struct

SUPPLEMENT = pathlib.Path(__file__).with_name("colloquial.tsv")
EXPANSION = pathlib.Path(__file__).with_name("lexicon") / "expanded.tsv"
INPUT_EDITING = pathlib.Path(__file__).with_name("lexicon") / "input-and-editing.tsv"
FINANCIAL = pathlib.Path(__file__).with_name("lexicon") / "financial-supplement.tsv"
FINANCIAL_VOCABULARY = pathlib.Path(__file__).with_name("lexicon") / "financial-vocabulary.tsv"
FINANCIAL_RANKING = pathlib.Path(__file__).with_name("lexicon") / "financial-ranking.tsv"
FINANCIAL_READINGS = pathlib.Path(__file__).with_name("lexicon") / "financial-reading-corrections.tsv"
FREQUENCIES = pathlib.Path(__file__).with_name("lexicon") / "wordfreq.tsv"
USER_REFERENCE = pathlib.Path(__file__).with_name("lexicon") / "user-reference.tsv"
PINYIN_REFERENCE = pathlib.Path(__file__).with_name("lexicon") / "pinyin-reference.tsv"
RANKING_REFERENCE = pathlib.Path(__file__).with_name("lexicon") / "cn-corpus-ranking.tsv"
CONVERSATION_REFERENCE = pathlib.Path(__file__).with_name("lexicon") / "conversation-ranking.tsv"
EVERYDAY_LIFE = pathlib.Path(__file__).with_name("lexicon") / "everyday-life.tsv"


def ranking_rules():
    for source in [RANKING_REFERENCE, CONVERSATION_REFERENCE]:
        for line in source.read_text(encoding="utf-8").splitlines():
            if not line or line.startswith("#"):
                continue
            word, key, operation, weight, *_ = line.split("\t")
            if operation not in ("floor", "cap") or not 0 < int(weight) <= 1000000:
                raise ValueError("Invalid corpus ranking rule")
            yield word, key, operation, int(weight)


def apply_everyday_life(records):
    if not EVERYDAY_LIFE.exists():
        return records
    for line in EVERYDAY_LIFE.read_text(encoding="utf-8").splitlines():
        if not line or line.startswith("#"):
            continue
        word, key, op, weight, *_ = line.split("\t")
        if op != "floor" or not key.isascii() or not key.isalpha() or not key.islower():
            raise ValueError(f"invalid everyday-life rule: {line}")
        floor = int(weight)
        if not 0 < floor <= 1000000:
            raise ValueError(f"invalid everyday-life weight: {weight}")
        records[word, key] = max(records.get((word, key), 0), floor)
    return records


def apply_ranking(records):
    for word, key, operation, weight in ranking_rules():
        if (word, key) not in records:
            continue
        old = records[word, key]
        records[word, key] = max(old, weight) if operation == "floor" else min(old, weight)
    return records


def corpus_frequencies():
    return {word: int(weight) for word, weight in
            (line.split("\t") for line in FREQUENCIES.read_text(encoding="utf-8").splitlines()
             if line and not line.startswith("#"))}

def financial_rows():
    seen = set()
    for line in FINANCIAL_VOCABULARY.read_text(encoding="utf-8").splitlines():
        if not line or line.startswith("#"):
            continue
        category, word, key, limit = line.split("\t")
        if (word in seen or not key.isascii() or not key.isalpha() or not key.islower()
                or len(key) > 40 or not 0 < int(limit) <= 40):
            raise ValueError("Invalid financial vocabulary row: " + line)
        seen.add(word)
        yield category, word, key, int(limit)


def apply_financial(records, frequencies):
    reviewed = {(word, key) for _, word, key, _ in financial_rows()}
    for word, key in reviewed:
        # Fill missing pairs without raising every existing finance word.
        records.setdefault((word, key), frequencies.get(word, 32))
    for line in FINANCIAL_READINGS.read_text(encoding="utf-8").splitlines():
        if not line or line.startswith("#"):
            continue
        word, wrong, correct, _ = line.split("\t")
        if (word, correct) not in reviewed or wrong == correct:
            raise ValueError("Invalid financial reading correction")
        records.pop((word, wrong), None)
    for line in FINANCIAL_RANKING.read_text(encoding="utf-8").splitlines():
        if not line or line.startswith("#"):
            continue
        word, key, operation, floor, _ = line.split("\t")
        if (word, key) not in reviewed or operation != "floor" or not 0 < int(floor) <= 64:
            raise ValueError("Invalid financial ranking rule")
        records[word, key] = max(records[word, key], int(floor))
    return records


def supplement():
    merged = {}
    for source in [SUPPLEMENT, EXPANSION, INPUT_EDITING, USER_REFERENCE, FINANCIAL]:
        if not source.exists():
            raise FileNotFoundError(source)
        for line in source.read_text(encoding="utf-8").splitlines():
            if not line or line.startswith("#"):
                continue
            word, key, weight = line.split("\t")[:3]
            if not key.isascii() or not key.isalpha() or not key.islower():
                raise ValueError(f"invalid pinyin: {key}")
            freq = int(weight)
            if freq <= 0 or freq > 1000000:
                raise ValueError(f"invalid weight: {freq}")
            merged[word, key] = max(merged.get((word, key), 0), freq)
    for (word, key), weight in sorted(merged.items()):
        yield word, key, weight


BANK_ORG_SUFFIXES = (
    "银行", "央行", "支行", "分行", "总行", "商行", "代理行", "托管行", "清算行",
    "开户行", "发卡行", "收单行", "承兑行", "议付行", "保兑行", "汇出行", "典当行", "电器行", "车行",
)


def _is_gb2312(ch):
    try:
        ch.encode("gb2312")
        return True
    except UnicodeEncodeError:
        return False


def apply_systemic_cleanup(records, frequencies, protected_pairs):
    # 1. Cap uncalibrated non-GB2312 mojibake / rare traditional single characters
    #    that are absent from wordfreq.tsv and would otherwise hijack common syllables.
    for (word, key), freq in list(records.items()):
        if (len(word) == 1 and freq > 8 and word not in frequencies
                and (word, key) not in protected_pairs and not _is_gb2312(word)):
            records[word, key] = 4

    # 2. Add missing 'hang' readings for banking/organization words whose only
    #    imported reading mistakenly used 'xing' (e.g. 代理行/dailixing -> dailihang).
    additions = {}
    for (word, key), freq in records.items():
        if len(word) >= 2 and any(word.endswith(s) for s in BANK_ORG_SUFFIXES) and key.endswith("xing"):
            fixed_key = key[:-4] + "hang"
            if (word, fixed_key) not in records:
                additions[word, fixed_key] = max(additions.get((word, fixed_key), 0), freq)
    records.update(additions)
    return records


def merge(rows):
    records = {(word, key): freq for word, key, freq in rows}
    for word, key, freq in supplement():
        records[word, key] = max(records.get((word, key), 0), freq)
    # Calibrate baseline: corpus estimates must not be overwritten by legacy Jieba or
    # editorial supplement weights. Uncovered words keep their labeled fallback.
    frequencies = corpus_frequencies()
    records = {(word, key): frequencies.get(word, freq)
               for (word, key), freq in records.items()}
    # These are absent-baseline pairs with fixed reviewed import weights.
    # Apply after corpus calibration so alternate readings keep their low cap.
    protected = set()
    for line in USER_REFERENCE.read_text(encoding="utf-8").splitlines():
        if line.strip() and not line.startswith("#"):
            parts = line.split("\t")
            if len(parts) >= 2:
                protected.add((parts[0], parts[1]))
    with PINYIN_REFERENCE.open(encoding="utf-8") as stream:
        for line in stream:
            if not line.strip() or line.startswith("#"):
                continue
            word, key, weight = line.rstrip("\n").split("\t")[:3]
            if not key.isascii() or not key.isalpha() or not key.islower() or not 0 < int(weight) <= 1000000:
                raise ValueError("Invalid pinyin-reference row")
            records[word, key] = int(weight)
            protected.add((word, key))
    apply_systemic_cleanup(records, frequencies, protected)
    apply_everyday_life(records)
    # Financial review can introduce new pairs, so ranking runs last to make its
    # floors reach them as well. This keeps a full-dictionary rebuild a fixed
    # point of merge(); it does not change the committed dict.bin.
    apply_financial(records, frequencies)
    apply_ranking(records)
    return [(w, k, f) for (w, k), f in sorted(records.items())]


def read(path):
    rows = []
    with open(path, "rb") as f:
        if f.read(5) != b"MIME1":
            raise ValueError("bad dictionary magic")
        count, = struct.unpack("<i", f.read(4))
        for _ in range(count):
            key = f.read(f.read(1)[0]).decode("ascii")
            word = f.read(f.read(1)[0]).decode("utf-8")
            freq, = struct.unpack("<i", f.read(4))
            rows.append((word, key, freq))
        if f.read(1):
            raise ValueError("trailing dictionary data")
    return rows


def write(path, rows):
    # Filter before writing the header so its count always matches the payload.
    encoded = [(w.encode("utf-8"), k.encode("ascii"), f) for w, k, f in rows]
    encoded = [(w, k, f) for w, k, f in encoded if 0 < len(w) <= 255 and 0 < len(k) <= 255]
    with open(path, "wb") as f:
        f.write(b"MIME1" + struct.pack("<i", len(encoded)))
        for word, key, freq in encoded:
            f.write(bytes([len(key)]) + key + bytes([len(word)]) + word + struct.pack("<i", freq))
    return len(encoded)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("dictionary", type=pathlib.Path)
    args = parser.parse_args()
    rows = merge(read(args.dictionary))
    temp = args.dictionary.with_suffix(".tmp")
    count = write(temp, rows)
    temp.replace(args.dictionary)
    print(f"{count} records: {args.dictionary}")
