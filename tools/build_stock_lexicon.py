#!/usr/bin/env python3
"""Build the offline equity-name supplement from archived exchange snapshots.

Dependencies: openpyxl, pypinyin==0.55.0, opencc-python-reimplemented==0.1.7.
Usage: python tools/build_stock_lexicon.py tools/lexicon/stocks/sources

The raw exchange exports are not distributed with this repository. Download them
from the official URLs listed in tools/lexicon/stocks/README.md, place them in
the directory passed on the command line, and verify them against
tools/lexicon/stocks/manifest.json before running this script.

Official short names are the coverage unit; counters are not issuer counts.
"""
import collections
import hashlib
import json
import pathlib
import re
import sys
import unicodedata

import openpyxl
from opencc import OpenCC
from pypinyin import lazy_pinyin, load_phrases_dict

ROOT = pathlib.Path(__file__).resolve().parents[1]
OUT = ROOT / "tools/lexicon/stocks"
CC = OpenCC("t2s")
# Corporate/place readings not reliably inferred from single-character defaults.
READINGS = {
    "长和": "chang he", "长实": "chang shi", "长江": "chang jiang",
    "长城": "chang cheng", "长安": "chang an", "长春": "chang chun",
    "长虹": "chang hong", "长电": "chang dian", "长飞": "chang fei",
    "长亮": "chang liang", "长盈": "chang ying", "长信": "chang xin",
    "长源": "chang yuan", "长园": "chang yuan", "长久": "chang jiu",
    "长缆": "chang lan", "长青": "chang qing", "长盛": "chang sheng",
    "长高": "chang gao", "长华": "chang hua", "长龄": "chang ling",
    "长联": "chang lian", "长药": "chang yao", "长光": "chang guang",
    "长远": "chang yuan", "长润": "chang run",
    "长投": "chang tou", "长运": "chang yun", "长峰": "chang feng",
    "长裕": "chang yu", "步长": "bu chang", "长鸿": "chang hong",
    "长阳": "chang yang", "长进": "chang jin", "长鑫": "chang xin",
    "兴长": "xing chang", "长荣": "chang rong", "长海": "chang hai",
    "长芯": "chang xin", "长鹰": "chang ying", "天长": "tian chang",
    "长风": "chang feng",
    "重庆": "chong qing", "重药": "chong yao", "重汽": "zhong qi",
    "重钢": "chong gang", "重农": "chong nong",
    "重百": "chong bai", "重塑": "chong su",
    "厦门": "xia men", "厦钨": "xia wu", "厦工": "xia gong",
    "厦金": "xia jin", "厦港": "xia gang",
    "银行": "yin hang", "杭州": "hang zhou", "行业": "hang ye",
    "发行": "fa xing", "行健": "xing jian",
    "世联行": "shi lian hang", "张家港行": "zhang jia gang hang",
    "酒行": "jiu hang", "表行": "biao hang", "怡邦行": "yi bang hang",
    "毅兴行": "yi xing hang", "大行": "da hang",
    "乐普": "le pu", "乐心": "le xin", "乐歌": "le ge",
    "乐鑫": "le xin", "乐视": "le shi", "乐通": "le tong",
    "乐惠": "le hui", "乐凯": "le kai", "乐山": "le shan",
    "乐舱": "le cang", "乐华": "le hua", "乐思": "le si",
    "乐氏": "le shi", "乐享": "le xiang", "乐动": "le dong",
    "飞乐": "fei le", "普乐师": "pu le shi",
    "音乐": "yin yue", "六安": "lu an", "东阿": "dong e",
    "会稽山": "kuai ji shan", "柏楚": "bo chu", "柏诚": "bo cheng",
    "柏能": "bo neng", "柏星": "bo xing", "传音": "chuan yin",
    "传智": "chuan zhi", "传化": "chuan hua", "盛": "sheng",
    "藏格": "zang ge", "西藏": "xi zang", "藏冰川": "zang bing chuan",
    "绿": "lv", "朝云": "zhao yun",
    "大参林": "da shen lin", "乾照": "qian zhao", "正乾": "zheng qian",
}
load_phrases_dict({w: [[s] for s in p.split()] for w, p in READINGS.items()})


def rows(path):
    sheet = openpyxl.load_workbook(path, read_only=True, data_only=True).active
    sheet.reset_dimensions()
    return list(sheet.values)


def normalize(word):
    return re.sub(r"\s+", "", unicodedata.normalize("NFKC", word)).replace("－", "-")


def base_name(word):
    word = re.sub(r"^(?:XD|XR|DR|N|C)(?=[*\u3400-\u9fff])", "", word)
    word = re.sub(r"^\*?ST(?=[\u3400-\u9fff])", "", word, flags=re.I)
    word = re.sub(r"-(?:W|SW|S|B|R|WR|SWR|SB|SS|P|Z|T|PF|U|WB|DRS)$", "", word)
    if re.search(r"[\u3400-\u9fff]", word):
        word = re.sub(r"[ABH]$", "", word)
    return word


def spell(word):
    word = CC.convert(normalize(word))
    word = "".join("零一二三四五六七八九"[int(c)] if c.isascii() and c.isdigit() else c for c in word)
    parts = lazy_pinyin(word, errors=lambda s: list(s.lower()))
    return re.sub("[^a-z]", "", "".join(parts)), re.sub("[^a-z]", "", "".join(s[:1] for s in parts))


REQUIRED_SOURCES = ("sse.json", "szse.xlsx", "bse.json", "hkex.xlsx")


def main(source):
    missing = [name for name in REQUIRED_SOURCES if not (source / name).is_file()]
    if missing:
        names = ", ".join(missing)
        sys.exit(
            f"missing exchange snapshot(s) in {source}: {names}\n"
            "The raw exports are not shipped with this repository. Download them from the\n"
            "official URLs in tools/lexicon/stocks/README.md and verify the SHA-256 values\n"
            "recorded in tools/lexicon/stocks/manifest.json before regenerating."
        )
    OUT.mkdir(parents=True, exist_ok=True)
    records = []

    def add(market, code, name, full="", isin="", category=""):
        assert code and name
        records.append(dict(market=market, code=str(code), official_name=name.strip(),
                            full_name=full.strip(), isin=isin or "", category=category))

    data = json.loads((source / "sse.json").read_text())
    assert len(data["result"]) == data["pageHelp"]["total"]
    for r in data["result"]:
        add("SSE", r["A_STOCK_CODE"], r["SEC_NAME_CN"], r["FULL_NAME"])
    for r in rows(source / "szse.xlsx")[1:]:
        if r[4]:
            add("SZSE", r[4], r[5], r[1])
    data = json.loads((source / "bse.json").read_text())
    assert len(data["rows"]) == data["total"]
    for r in data["rows"]:
        add("BSE", r["xxzqdm"], r["xxzqjc"])
    for r in rows(source / "hkex.xlsx")[3:]:
        if r[2] == "股本" and r[3] in ("股本證券(主板)", "股本證券(創業板)", "投資公司", "預託證券"):
            add("HKEX", r[0], r[1], isin=r[5], category=r[3])
    assert len({(r["market"], r["code"]) for r in records}) == len(records)
    entries = {}
    coverage = []
    for r in records:
        canonical = CC.convert(normalize(r["official_name"]))
        variants = {r["official_name"], normalize(r["official_name"]), canonical,
                    base_name(canonical), base_name(normalize(r["official_name"]))}
        if r["full_name"]:
            variants.add(r["full_name"])
        for word in variants:
            if not word:
                continue
            key, initials = spell(word)
            # Long legal names can be selected after the first 40 letters, or
            # by their complete initials; the service's input cap is 40.
            keys = {key[:40]}
            if len(key) > 40:
                keys.add(initials[:40])
            # 柏 has both bai/bo corporate usages. Keep both input aliases;
            # the displayed exchange name is never rewritten.
            if "柏" in word:
                for replacement in ("白", "博"):
                    alternate, short = spell(word.replace("柏", replacement))
                    keys.add(alternate[:40])
                    if len(alternate) > 40:
                        keys.add(short[:40])
            # Also find the official decorated name using its unmarked name.
            if word in (r["official_name"], normalize(r["official_name"]), canonical):
                keys.add(spell(base_name(canonical))[0][:40])
            for k in keys:
                assert re.fullmatch("[a-z]{2,40}", k), (word, k)
                entries[word, k] = 8
        primary = spell(r["official_name"])[0][:40]
        coverage.append((r["market"], r["code"], r["official_name"], primary))
    asset = ROOT / "app/src/main/assets/stocks.tsv"
    asset.write_text("# Official equity names; snapshot 2026-11-20; see tools/lexicon/stocks\n"
                     + "".join(f"{w}\t{k}\t{v}\n" for (w, k), v in sorted(entries.items())))
    (OUT / "coverage.tsv").write_text("market\tcode\tofficial_name\tkey\n" +
                                    "".join("\t".join(r) + "\n" for r in coverage))
    (OUT / "securities.json").write_text(json.dumps(records, ensure_ascii=False, indent=2) + "\n")
    (OUT / "readings.json").write_text(json.dumps(READINGS, ensure_ascii=False, indent=2) + "\n")
    manifest = dict(snapshot_date="2026-11-20", counts=dict(collections.Counter(r["market"] for r in records)),
                    hk_unique_isin=len({r["isin"] for r in records if r["market"] == "HKEX"}),
                    records=len(records), entries=len(entries), words=len({w for w, k in entries}),
                    full_names=sum(bool(r["full_name"]) for r in records),
                    coverage_unit="exchange security/counter; not unique companies",
                    sources={p.name: hashlib.sha256(p.read_bytes()).hexdigest()
                             for p in sorted(source.iterdir()) if p.is_file()},
                    asset_sha256=hashlib.sha256(asset.read_bytes()).hexdigest())
    (OUT / "manifest.json").write_text(json.dumps(manifest, ensure_ascii=False, indent=2) + "\n")
    print(json.dumps(manifest, ensure_ascii=False, indent=2))


if __name__ == "__main__":
    main(pathlib.Path(sys.argv[1]))
