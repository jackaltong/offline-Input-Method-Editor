#!/usr/bin/env python3
"""Rebuild the reviewed expansion TSV from pinned, openly licensed sources.

Build-only dependency: pypinyin==0.55.0. No runtime network or Python dependency.
Download cache belongs outside the source tree; generated TSV and provenance
are included in releases so ordinary rebuilds only need update_dict.py.
"""
import argparse
import collections
import hashlib
import json
import math
import pathlib
import re
import urllib.request

HERE = pathlib.Path(__file__).resolve().parent
LEXICON = HERE / "lexicon"
THU = "a30ce79d895d01ab5132a5c74c29703ff7efb4cc"
PHRASE = "4afa3226ce53c9138b939e83c3bb294dbe0da511"
ADMIN = "c49d495b40ac73eb1a66f6eeae5f8fd10696f035"
CATEGORIES = ["IT", "caijing", "chengyu", "diming", "medical", "food", "law", "car", "animal"]
CJK = re.compile(r"^[\u3400-\u9fff]{2,12}$")
PINYIN = re.compile(r"^[a-z]+$")

def short_admin_name(name):
    if "自治" in name or name.endswith(("新区", "开发区", "工业园区", "地区", "林区", "矿区")):
        return None
    if name.endswith(("市", "县", "区", "省")) and len(name) > 2:
        return name[:-1]
    return None

def parse_thu_line(line):
    fields = [field.strip() for field in line.split("\t")]
    if len(fields) != 2:
        return None
    try:
        return fields[0], max(0, int(fields[1]))
    except ValueError:
        return None


def sources():
    for category in CATEGORIES:
        yield ("THUOCL_" + category + ".txt",
               f"https://raw.githubusercontent.com/thunlp/THUOCL/{THU}/data/THUOCL_{category}.txt",
               "MIT")
    yield ("phrase.txt", f"https://raw.githubusercontent.com/mozillazg/phrase-pinyin-data/{PHRASE}/pinyin.txt", "MIT")
    for level in ["provinces", "cities", "areas"]:
        yield (level + ".json", f"https://raw.githubusercontent.com/modood/Administrative-divisions-of-China/{ADMIN}/dist/{level}.json", "WTFPL-2.0")
    yield ("THUOCL-LICENSE.txt", f"https://raw.githubusercontent.com/thunlp/THUOCL/{THU}/LICENSE", "MIT")
    yield ("phrase-LICENSE.txt", f"https://raw.githubusercontent.com/mozillazg/phrase-pinyin-data/{PHRASE}/LICENSE", "MIT")
    yield ("admin-LICENSE.txt", f"https://raw.githubusercontent.com/modood/Administrative-divisions-of-China/{ADMIN}/LICENSE", "WTFPL-2.0")
    yield ("pypinyin-LICENSE.txt", "https://raw.githubusercontent.com/mozillazg/python-pinyin/v0.55.0/LICENSE.txt", "MIT")


def prepare(cache):
    cache.mkdir(parents=True, exist_ok=True)
    records = []
    for name, url, license_name in sources():
        path = cache / name
        # Revision is part of the cache key, avoiding stale branch downloads.
        marker = path.with_suffix(path.suffix + ".url")
        if not path.exists() or not marker.exists() or marker.read_text() != url:
            with urllib.request.urlopen(url, timeout=60) as response:
                content = response.read()
            path.write_bytes(content)
            marker.write_text(url)
        content = path.read_bytes()
        records.append(dict(file=name, url=url, license=license_name,
                            sha256=hashlib.sha256(content).hexdigest(), bytes=len(content)))
        if "LICENSE" in name:
            target = LEXICON / "licenses" / name
            target.parent.mkdir(exist_ok=True, parents=True)
            target.write_bytes(content)
    return records


def manual_words():
    category, weight = None, None
    for line in (LEXICON / "common-scenes.txt").read_text().splitlines():
        if not line or line.startswith("#"):
            continue
        if line.startswith("["):
            category, weight = line[1:-1].rsplit(" ", 1)
            weight = int(weight)
            continue
        if category is None:
            raise ValueError("scene header required")
        for word in line.split():
            if not CJK.fullmatch(word):
                raise ValueError("invalid manual term: " + word)
            yield word, category, weight


def overrides():
    result = {}
    for line in (LEXICON / "readings.tsv").read_text().splitlines():
        if not line or line.startswith("#"):
            continue
        word, reading = line.split("\t")
        parts = reading.split()
        if len(word) != len(parts) or any(not PINYIN.fullmatch(s) for s in parts):
            raise ValueError("invalid override: " + line)
        if word in result:
            raise ValueError("duplicate override: " + word)
        result[word] = parts
    return result


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--cache", type=pathlib.Path, default=pathlib.Path("/tmp/minime-lexicon-sources"))
    args = parser.parse_args()
    import pypinyin
    from build_dict import normalize_syllable
    if pypinyin.__version__ != "0.55.0":
        raise ValueError("Use the pinned build dependency pypinyin==0.55.0")
    provenance = prepare(args.cache)
    annotated = {}
    for line in (args.cache / "phrase.txt").read_text().splitlines():
        if line.startswith("#") or ": " not in line:
            continue
        word, py = line.split(": ", 1)
        parts = [normalize_syllable(x) for x in py.split()]
        if len(parts) == len(word) and all(PINYIN.fullmatch(s) for s in parts):
            annotated[word] = parts
    corrected = overrides()
    ordered_corrections = sorted(corrected, key=lambda w: (-len(w), w))

    def reading(word):
        if word in corrected:
            return "".join(corrected[word]), "reviewed"
        parts = annotated.get(word)
        origin = "phrase-pinyin-data"
        if parts is None:
            parts = pypinyin.lazy_pinyin(word, style=pypinyin.Style.NORMAL, errors=lambda s: list(s))
            parts = [s.replace("ü", "v") for s in parts]
            origin = "pypinyin-context"
        parts = list(parts)
        if len(parts) != len(word) or any(not PINYIN.fullmatch(s) for s in parts):
            return None, "unreadable"
        covered = set()
        for special in ordered_corrections:
            at = word.find(special)
            if at >= 0 and not any(i in covered for i in range(at, at + len(special))):
                parts[at:at + len(special)] = corrected[special]
                covered.update(range(at, at + len(special)))
                origin = "reviewed-context"
        return "".join(parts), origin

    entries = {}
    counts = collections.Counter()
    skipped = collections.Counter()

    def add(word, weight, category, source):
        if not CJK.fullmatch(word):
            skipped[category] += 1
            return
        key, origin = reading(word)
        if key is None or len(key) > 40:
            skipped[category] += 1
            return
        counts[category] += 1
        slot = entries.setdefault((word, key), dict(weight=0, categories=set(), sources=set(), reading=origin))
        slot["weight"] = max(slot["weight"], weight)
        slot["categories"].add(category)
        slot["sources"].add(source)

    for category in CATEGORIES:
        path = args.cache / ("THUOCL_" + category + ".txt")
        for line in path.read_text(encoding="utf-8-sig").splitlines():
            parsed = parse_thu_line(line)
            if parsed is None:
                continue
            word, df = parsed
            # Document frequency differs from jieba token frequency. Compress
            # into conservative ranking weights; do not present this as DF.
            weight = max(4, min(400, round(math.log1p(df) * 16)))
            add(word, weight, category, "THUOCL")

    for level, weight in [("provinces", 700), ("cities", 450), ("areas", 160)]:
        for row in json.loads((args.cache / (level + ".json")).read_text()):
            name = row["name"]
            if name in {"市辖区", "县", "省直辖县级行政区划", "自治区直辖县级行政区划"}:
                continue
            add(name, weight, "行政区划", "china-division-2023")
            # Do not invent ethnic/autonomous-region abbreviations. Shorten
            # only the unambiguous single-character 市/县/区/省 suffix.
            short = short_admin_name(name)
            if short:
                add(short, max(80, weight // 2), "行政区划简称", "china-division-2023")
    for word, category, weight in manual_words():
        add(word, weight, category, "MiniIME-maintained")

    output = LEXICON / "expanded.tsv"
    with output.open("w") as f:
        f.write("# word\\tpinyin\\tranking_weight\\tcategories\\tsources\\treading_source\n")
        for (word, key), row in sorted(entries.items()):
            f.write("\t".join([word, key, str(row["weight"]), ",".join(sorted(row["categories"])),
                               ",".join(sorted(row["sources"])), row["reading"]]) + "\n")
    manifest = dict(sources=provenance, pypinyin_version=pypinyin.__version__,
                    entries=len(entries), accepted_by_category=dict(sorted(counts.items())),
                    skipped_by_category=dict(sorted(skipped.items())),
                    output_sha256=hashlib.sha256(output.read_bytes()).hexdigest(),
                    scope="Chinese-only 2–12 characters, at most 40 pinyin keys; administrative names are a 2023 snapshot, not a current legal registry",
                    weighting="THUOCL: clamp(round(log(1+DF)*16),4,400); admin 80–700; maintained scene weights are editorial")
    (LEXICON / "sources.json").write_text(json.dumps(manifest, ensure_ascii=False, indent=2) + "\n")
    print(json.dumps(manifest, ensure_ascii=False, indent=2))


if __name__ == "__main__":
    main()
