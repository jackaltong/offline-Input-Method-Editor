#!/usr/bin/env python3
"""Apply maintained clean-room phrases and open-lexicon expansions to MIME1."""
import argparse
import pathlib
import re
import struct

SUPPLEMENT = pathlib.Path(__file__).with_name("colloquial.tsv")
EXPANSION = pathlib.Path(__file__).with_name("lexicon") / "expanded.tsv"
INPUT_EDITING = pathlib.Path(__file__).with_name("lexicon") / "input-and-editing.tsv"
BIGRAM_SUPPLEMENT = pathlib.Path(__file__).with_name("lexicon") / "bigram-supplement.tsv"
FINANCIAL = pathlib.Path(__file__).with_name("lexicon") / "financial-supplement.tsv"
FINANCIAL_VOCABULARY = pathlib.Path(__file__).with_name("lexicon") / "financial-vocabulary.tsv"
FINANCIAL_RANKING = pathlib.Path(__file__).with_name("lexicon") / "financial-ranking.tsv"
FINANCIAL_READINGS = pathlib.Path(__file__).with_name("lexicon") / "financial-reading-corrections.tsv"
FREQUENCIES = pathlib.Path(__file__).with_name("lexicon") / "wordfreq.tsv"
FINEWEB_MULTI_FREQ = pathlib.Path(__file__).with_name("lexicon") / "fineweb-wordfreq-multi.tsv"
FINEWEB_NEWWORDS = pathlib.Path(__file__).with_name("lexicon") / "fineweb-newwords.tsv"
EDITORIAL_RANKING = pathlib.Path(__file__).with_name("lexicon") / "editorial-ranking.tsv"
CONVERSATION_REFERENCE = pathlib.Path(__file__).with_name("lexicon") / "conversation-ranking.tsv"
EVERYDAY_LIFE = pathlib.Path(__file__).with_name("lexicon") / "everyday-life.tsv"
COLLOQUIAL_PATTERNS = pathlib.Path(__file__).with_name("lexicon") / "colloquial-patterns.tsv"
POLYPHONIC_CORRECTIONS = pathlib.Path(__file__).with_name("lexicon") / "polyphonic-corrections.tsv"


def apply_editorial_ranking(records):
    if not EDITORIAL_RANKING.exists():
        return records
    for line in EDITORIAL_RANKING.read_text(encoding="utf-8").splitlines():
        if not line or line.startswith("#"):
            continue
        word, key, operation, weight, *_ = line.split("\t")
        if operation not in ("floor", "cap") or not 0 < int(weight) <= 1000000:
            raise ValueError(f"Invalid editorial ranking rule: {line}")
        if (word, key) not in records:
            continue
        old = records[word, key]
        records[word, key] = max(old, int(weight)) if operation == "floor" else min(old, int(weight))
    return records


def apply_conversation_ranking(records, frequencies=None):
    if not CONVERSATION_REFERENCE.exists():
        return records
    freqs = frequencies or {}
    for line in CONVERSATION_REFERENCE.read_text(encoding="utf-8").splitlines():
        if not line or line.startswith("#"):
            continue
        word, key, operation, weight, *_ = line.split("\t")
        if (operation not in ("floor", "cap") or not key.isascii() or not key.isalpha()
                or not key.islower() or not 0 < int(weight) <= 1000000):
            raise ValueError(f"Invalid conversation ranking rule: {line}")
        w = int(weight)
        if operation == "floor":
            records[word, key] = max(records.get((word, key), 0), freqs.get(word, 0), w)
        elif (word, key) in records:
            records[word, key] = min(records[word, key], w)
    return records


def _apply_floor_table(path, records, frequencies=None):
    if not path.exists():
        return records
    freqs = frequencies or {}
    for line in path.read_text(encoding="utf-8").splitlines():
        if not line or line.startswith("#"):
            continue
        word, key, op, weight, *_ = line.split("\t")
        if op != "floor" or not key.isascii() or not key.isalpha() or not key.islower():
            raise ValueError(f"invalid floor rule in {path.name}: {line}")
        floor = int(weight)
        if not 0 < floor <= 1000000:
            raise ValueError(f"invalid weight in {path.name}: {weight}")
        records[word, key] = max(records.get((word, key), 0), freqs.get(word, 0), floor)
    return records


def apply_everyday_life(records, frequencies=None):
    return _apply_floor_table(EVERYDAY_LIFE, records, frequencies)


def apply_colloquial_patterns(records, frequencies=None):
    return _apply_floor_table(COLLOQUIAL_PATTERNS, records, frequencies)


def apply_polyphonic_corrections(records, frequencies):
    if not POLYPHONIC_CORRECTIONS.exists():
        return records
    max_by_word = {}
    for (w, _), f in records.items():
        if f > max_by_word.get(w, 0):
            max_by_word[w] = f
    adds = []
    removes = []
    for line in POLYPHONIC_CORRECTIONS.read_text(encoding="utf-8").splitlines():
        if not line or line.startswith("#"):
            continue
        word, key, op, *_ = line.split("\t")
        if op not in ("add", "remove") or not key.isascii() or not key.isalpha() or not key.islower():
            raise ValueError(f"invalid polyphonic correction: {line}")
        if op == "add":
            adds.append((word, key))
        else:
            removes.append((word, key))
    for word, key in adds:
        w = max(records.get((word, key), 0), max_by_word.get(word, 0), frequencies.get(word, 0), 32)
        records[word, key] = w
    for word, key in removes:
        records.pop((word, key), None)
    return records


def corpus_frequencies():
    freqs = {word: int(weight) for word, weight in
             (line.split("\t") for line in FREQUENCIES.read_text(encoding="utf-8").splitlines()
              if line and not line.startswith("#"))}
    # Blend modern 2022-2024 multi-character corpus frequencies (FineWeb-2 ODC-By 1.0 +
    # OPUS-OpenSubtitles CC BY 4.0) while preserving calibrated single-character token ranks.
    # Include both jieba-segmented multi-char counts and mined modern new-word counts so words
    # with tiny 2018 wordfreq counts (e.g. 抖音=170, 短视频=3, 颜值=182) are properly updated.
    modern_multi = {}
    if FINEWEB_MULTI_FREQ.exists():
        for line in FINEWEB_MULTI_FREQ.read_text(encoding="utf-8").splitlines():
            if not line or line.startswith("#"):
                continue
            word, weight = line.split("\t")[:2]
            if len(word) >= 2:
                modern_multi[word] = max(modern_multi.get(word, 0), int(weight))
    # Only use FINEWEB_NEWWORDS to refresh words already attested in wordfreq/fineweb-multi
    # (capped conservatively); unattested mined n-grams (web-novel names, substring fragments)
    # must never inject raw 1000..4000 weights into the calibrated 1e8 frequency table.
    if FINEWEB_NEWWORDS.exists():
        for line in FINEWEB_NEWWORDS.read_text(encoding="utf-8").splitlines():
            if not line or line.startswith("#"):
                continue
            parts = line.split("\t")
            if len(parts) >= 3 and len(parts[0]) >= 2:
                word, weight = parts[0], int(parts[2])
                if word in freqs:
                    modern_multi[word] = max(modern_multi.get(word, 0), weight)
    for word, fw in modern_multi.items():
        old = freqs.get(word, 0)
        if old == 0:
            freqs[word] = fw
        elif old < 500:
            freqs[word] = max(old, fw)
        else:
            freqs[word] = int(round(old * 0.4 + fw * 0.6))
    return freqs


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
    for source in [SUPPLEMENT, EXPANSION, INPUT_EDITING, BIGRAM_SUPPLEMENT, FINANCIAL, FINEWEB_NEWWORDS]:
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

TITLE_ZHANG_SUFFIXES = (
    "局长", "省长", "市长", "县长", "区长", "镇长", "村长", "乡长", "部长", "厅长",
    "处长", "科长", "司长", "院长", "校长", "园长", "馆长", "站长", "厂长", "店长",
    "行长", "社长", "会长", "队长", "班长", "组长", "排长", "连长", "营长", "团长",
    "旅长", "师长", "军长", "首长", "总长", "所长", "车长", "船长", "机长", "警长",
    "探长", "狱长", "族长", "酋长", "家长", "学长", "检察长", "理事长", "秘书长",
    "董事长", "委员长", "议长", "州长", "郡长", "道长", "保长",
)

PLACE_DI_SUFFIXES = (
    "基地", "土地", "产地", "盆地", "湿地", "耕地", "林地", "草地", "营地", "阵地",
    "圣地", "胜地", "墓地", "场地", "工地", "绿地", "空地", "平地", "高地", "洼地",
    "谷地", "荒地", "雪地", "沙地", "山地", "陆地", "内地", "外地", "本地", "当地",
    "异地", "故地", "绝地", "死地", "险地", "要地", "重地", "宝地", "福地", "用地",
    "根据地", "发源地", "目的地", "所在地", "居住地", "出生地", "聚集地", "栖息地",
    "殖民地", "自留地", "之地", "田地", "园地", "原地", "坡地", "海地", "极地",
    "腹地", "领地", "属地", "封地", "驻地", "战地", "禁地", "盆地", "谷地", "湿地",
)

LITERARY_JI_WORDS = (
    "给予", "供给", "补给", "自给", "配给", "给付", "给养", "给水", "给事中",
    "家给人足", "自给自足", "日给", "俸给", "廪给", "仰给", "取给", "周给", "资给", "赡给",
)

LITERARY_LIAO_WORDS = (
    "明了", "了了", "一了百了", "不了了之", "没完没了",
)

LITERARY_ZHUO_WORDS = (
    "执着", "沉着", "附着", "粘着", "色素沉着",
)

# Explicit black-gray / adult SEO spam phrases mined from raw web crawls to purge completely.
SPAM_BLACKLIST_PREFIXES = (
    "包养网", "包养价", "包养故", "包养感", "包养金", "包养妹", "包养管",
    "包养软", "包养女", "包养条", "包养包", "短期包养", "大肉棒",
)

# Explicit adult / sexual / prostitution / gambling words kept selectable on exact 26-key
# input but capped so they never hijack ambiguous T9 / prefix / fuzzy first-page slots.
SENSITIVE_CAP_WORDS = frozenset({
    "包养", "妓女", "嫖娼", "卖淫", "援交", "裸聊", "约炮", "迷奸", "强奸", "轮奸",
    "乱伦", "淫荡", "肉棒", "阴茎", "阴道", "做爱", "性交", "性交易", "强奸犯",
    "赌场", "博彩", "六合彩", "时时彩", "裸贷", "代孕",
})

# Uncalibrated non-wordfreq substring fragments / transliteration tails that hijack T9 buckets.
BROKEN_FRAGMENT_WORDS = frozenset({
    "个月", "件事", "句话", "场比赛", "家公司", "些东西", "些什么", "年版", "年以来",
    "分之", "率高", "率低", "南省", "委书记", "副书记", "学研究", "日起", "月间",
    "时许", "等国", "斯坦", "姆斯", "格兰", "格尔", "奥斯", "莫斯", "斯卡", "弗兰",
    "伯特", "布莱", "尔夫", "安德", "中有", "人有", "之初", "而成", "最具", "一词",
    "一职", "一书", "各有", "其为", "极高", "较高", "较低", "较小", "将其", "让人",
    "量较", "越高", "较多",
})

# Systematic compositional fragment purification (v1.59.0):
# Caps uncalibrated 3-char sliding-window web fragments (e.g. 能充分, 会丧失, 地看向, 公司将,
# 可以将, 小编将, 让用户, 须提供) that are absent from wordfreq/fineweb-wordfreq-multi and
# curated lists, preventing non-lexical fragments from hijacking 26-key jianpin and T9 buckets.
COMPOSITIONAL_LEAD_CHARS = frozenset("会能应须将把被让给向从对已曾正才就也都又还再却但而或及与并地得的家了着过")
COMPOSITIONAL_TRAIL_CHARS = frozenset("将向把被与及或但而以之为皆")
COMPOSITIONAL_TRAIL_SAFE_2 = frozenset({
    "方向", "走向", "导向", "意向", "动向", "倾向", "取向", "流向", "风向", "去向", "志向", "航向", "靶向",
    "作为", "成为", "认为", "因为", "以为", "行为", "人为", "无为", "修为", "大为", "所为",
    "可以", "所以", "加以", "得以", "予以", "足以", "难以", "借以", "总之", "反之", "言之", "次之",
    "加之", "兼之", "随之", "继之", "参与", "给予", "赋予", "授予", "赠与", "施与", "相与",
    "普及", "涉及", "波及", "触及", "提及", "顾及", "危及", "累及", "祸及", "追及", "谈及",
    "论及", "兼及", "念及", "思及", "计及", "问及", "言及", "惠及", "泽及", "不及", "无及", "有及",
})
COMPOSITIONAL_LEAD_SAFE_2 = frozenset({"运算", "逻辑", "关系", "条件", "结果", "目的", "原因", "一处"})
COMPOSITIONAL_SAFE_PREFIXES = ("地方", "家庭", "家用", "家电", "家具", "家人", "家园", "家长", "家乡", "家装")

# Archaic /训诂 / vulgar single-char secondary readings that accidentally inherited primary freq.
ARCHAIC_POLYPHONIC_CAPS = {
    ("圣", "ku"): 8,
    ("厂", "han"): 8,
    ("追", "dui"): 8,
    ("鸟", "diao"): 12,
    ("六", "lu"): 24,
    ("合", "ge"): 24,
    ("属", "zhu"): 24,
    ("度", "duo"): 24,
    ("弄", "long"): 24,
    ("脚", "jue"): 24,
    ("赚", "zuan"): 16,
}


def _maintained_curated_words():
    words = set()
    for path in (SUPPLEMENT, INPUT_EDITING, EVERYDAY_LIFE, COLLOQUIAL_PATTERNS,
                 CONVERSATION_REFERENCE, EDITORIAL_RANKING):
        if path.exists():
            for line in path.read_text(encoding="utf-8").splitlines():
                if line and not line.startswith("#"):
                    words.add(line.split("\t")[0])
    for path in (FINANCIAL_VOCABULARY, pathlib.Path(__file__).with_name("lexicon") / "acceptance.tsv"):
        if path.exists():
            for line in path.read_text(encoding="utf-8").splitlines():
                if line and not line.startswith("#"):
                    parts = line.split("\t")
                    if len(parts) >= 2:
                        words.add(parts[1])
    if EXPANSION.exists():
        for line in EXPANSION.read_text(encoding="utf-8").splitlines():
            if line and not line.startswith("#") and "\tMiniIME-maintained\t" in line:
                words.add(line.split("\t")[0])
    return words


def _bigram_supplement_words():
    words = set()
    if BIGRAM_SUPPLEMENT.exists():
        for line in BIGRAM_SUPPLEMENT.read_text(encoding="utf-8").splitlines():
            if line and not line.startswith("#"):
                words.add(line.split("\t")[0])
    return words


def _is_gb2312(ch):
    try:
        ch.encode("gb2312")
        return True
    except UnicodeEncodeError:
        return False


def apply_systemic_cleanup(records, frequencies):
    # 0. Purge illegal non-pinyin garbage keys (e.g. 'xx') and black-gray SEO spam entries,
    #    and repair non-final '儿' words mis-keyed with bare 'r' instead of 'er'
    #    (e.g. 儿童医院 rtongyiyuan -> ertongyiyuan, 幼儿教育 yourjiaoyu -> youerjiaoyu).
    repaired_er = {}
    for (word, key), freq in list(records.items()):
        if key == "xx" or any(word.startswith(p) for p in SPAM_BLACKLIST_PREFIXES):
            del records[word, key]
            continue
        if len(word) >= 2 and "儿" in word[:-1]:
            fixed = key
            if (word.startswith("儿") and fixed.startswith("r")
                    and not fixed.startswith(("er", "ra", "re", "ri", "ro", "ru"))):
                fixed = "er" + fixed[1:]
            for pre_ch, pat, rep in (
                ("幼儿", r"your(?!e)", "youer"),
                ("小儿", r"xiaor(?!e)", "xiaoer"),
                ("少儿", r"shaor(?!e)", "shaoer"),
                ("婴儿", r"yingr(?!e)", "yinger"),
                ("孤儿", r"gur(?!e)", "guer"),
                ("女儿", r"nvr(?!e)", "nver"),
                ("年儿", r"nianr(?!e)", "nianer"),
                ("儿", r"(?<!e)rtong", "ertong"),
                ("儿", r"(?<!e)rzi", "erzi"),
            ):
                if pre_ch in word:
                    fixed = re.sub(pat, rep, fixed)
            if fixed != key:
                del records[word, key]
                repaired_er[word, fixed] = max(repaired_er.get((word, fixed), 0), records.get((word, fixed), 0), freq)
    records.update(repaired_er)

    # 1. Cap uncalibrated non-GB2312 mojibake / rare traditional single characters
    #    that are absent from wordfreq.tsv and would otherwise hijack common syllables.
    for (word, key), freq in list(records.items()):
        if (len(word) == 1 and freq > 8 and word not in frequencies
                and not _is_gb2312(word)):
            records[word, key] = 4

    # 1b. Calibrate multi-character entries absent from corpus frequencies (wordfreq + fineweb-multi)
    #     and absent from maintained human supplements so unnormalized THUOCL / web-novel / fragment
    #     counts (e.g. 李慕=1866, 林羽=1688, 墨族=1520, 南省=4000, 年版=2800) never hijack real words.
    curated_words = _maintained_curated_words()
    bg_supp_words = _bigram_supplement_words()
    for (word, key), freq in list(records.items()):
        if (word, key) in ARCHAIC_POLYPHONIC_CAPS:
            records[word, key] = min(freq, ARCHAIC_POLYPHONIC_CAPS[word, key])
            continue
        if word in SENSITIVE_CAP_WORDS:
            records[word, key] = min(freq, 18)
            continue
        if len(word) < 2 or word in curated_words:
            continue
        if word in BROKEN_FRAGMENT_WORDS:
            records[word, key] = min(freq, 16)
            continue
        if word not in frequencies:
            if word in bg_supp_words:
                # Preserve clean-room spoken 2-char combos (这是/这一/有个/我要/很难/两人/多人/号线)
                # at a gentle conversational weight that doesn't crush real nouns.
                records[word, key] = min(freq, 240)
            elif len(word) == 2:
                records[word, key] = min(freq, 26)
            elif (len(word) == 3 and word[2] in COMPOSITIONAL_TRAIL_CHARS
                  and frequencies.get(word[:2], 0) >= 600
                  and word[1:] not in COMPOSITIONAL_TRAIL_SAFE_2):
                records[word, key] = min(freq, 6)
            elif (len(word) == 3 and word[0] in COMPOSITIONAL_LEAD_CHARS
                  and frequencies.get(word[1:], 0) >= 800
                  and word[1:] not in COMPOSITIONAL_LEAD_SAFE_2
                  and not word.startswith(COMPOSITIONAL_SAFE_PREFIXES)):
                records[word, key] = min(freq, 10)
            else:
                records[word, key] = min(freq, 140)

    # 2. Systemic Mandarin polyphonic & erhua reading expansions:
    #    fixes whole morphological families missed by legacy CC-CEDICT/compose_key builds.
    #    Iterate to fixed point (typically 2 passes) so merge() is strictly idempotent.
    for _ in range(4):
        additions = {}

        def add_alt(w, new_k, f):
            if 0 < len(new_k) <= 40 and (w, new_k) not in records:
                additions[w, new_k] = max(additions.get((w, new_k), 0), f)

        for (word, key), freq in records.items():
            if len(word) < 2:
                continue
            # 2a. Banking/org *行 (xing -> hang)
            if any(word.endswith(s) for s in BANK_ORG_SUFFIXES) and key.endswith("xing"):
                add_alt(word, key[:-4] + "hang", freq)
            # 2b. All erhua *儿 words keyed only as *r -> also add standard *er (1,335+ words)
            if word.endswith("儿") and key.endswith("r") and not key.endswith("er"):
                add_alt(word, key[:-1] + "er", freq)
            # 2c. All *便宜* words keyed as bianyi -> also add pianyi
            if "便宜" in word and "bianyi" in key:
                add_alt(word, key.replace("bianyi", "pianyi"), freq)
            # 2d. Official title *长 words keyed as chang -> also add zhang
            if any(word.endswith(s) for s in TITLE_ZHANG_SUFFIXES) and key.endswith("chang"):
                add_alt(word, key[:-5] + "zhang", freq)
            # 2e. Adverbial *地 words (len>=3, non-place) keyed as di -> also add de
            if (len(word) >= 3 and word.endswith("地") and key.endswith("di")
                    and not any(word.endswith(p) for p in PLACE_DI_SUFFIXES)):
                add_alt(word, key[:-2] + "de", freq)
            # 2f. Everyday *给 / 给* / 给了/给我/给你/给他 verbs keyed as ji -> also add gei
            if ("给" in word and not any(word.startswith(x) or word.endswith(x) for x in LITERARY_JI_WORDS)):
                if word.endswith("给") and key.endswith("ji"):
                    add_alt(word, key[:-2] + "gei", freq)
                elif word.startswith("给") and key.startswith("ji"):
                    add_alt(word, "gei" + key[2:], freq)
                for pat, bad_py, good_py in (("给了", "jile", "geile"), ("给我", "jiwo", "geiwo"),
                                             ("给你", "jini", "geini"), ("给他", "jita", "geita"),
                                             ("给她", "jita", "geita")):
                    if pat in word and bad_py in key:
                        add_alt(word, key.replace(bad_py, good_py), freq)
            # 2g. Everyday *了 words keyed as liao -> also add le
            if (word.endswith("了") and key.endswith("liao")
                    and word not in LITERARY_LIAO_WORDS):
                add_alt(word, key[:-4] + "le", freq)
            # 2h. *都是* / *都还* misread with du -> dou
            if "都是" in word and "dushi" in key:
                add_alt(word, key.replace("dushi", "doushi"), freq)
            if "都还" in word and "duhuan" in key:
                add_alt(word, key.replace("duhuan", "douhai"), freq)
            # 2i. All *谁* words support both shui and shei
            if "谁" in word:
                if "shui" in key:
                    add_alt(word, key.replace("shui", "shei"), freq)
                elif "shei" in key:
                    add_alt(word, key.replace("shei", "shui"), freq)
            # 2j. Everyday *着 words keyed as zhuo/zhao -> also add zhe
            if (word.endswith("着") and (key.endswith("zhuo") or key.endswith("zhao"))
                    and word not in LITERARY_ZHUO_WORDS):
                add_alt(word, key[:-4] + "zhe", freq)

        if not additions:
            break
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
    apply_systemic_cleanup(records, frequencies)
    apply_polyphonic_corrections(records, frequencies)
    apply_everyday_life(records, frequencies)
    apply_colloquial_patterns(records, frequencies)
    apply_conversation_ranking(records, frequencies)
    apply_editorial_ranking(records)
    apply_financial(records, frequencies)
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
