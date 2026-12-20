#!/usr/bin/env python3
"""Build MiniIME's ultra-compact Chinese POS 3-gram grammar transition model (POS1 format).

Trained exclusively on clean, open-commercial Chinese corpora (OPUS-OpenSubtitles CC BY 4.0 +
SkyPile-150B Skywork Community License) tagged offline with MIT-licensed jieba.posseg.

Binary layout (little-endian, POS1):
  char[4]   "POS1"
  i32       version (= 1)
  i32       numTags (= 18)
  i32       lexSize (top words sorted by UTF-8 byte order)
  i32       textBytes
  f32[T]    uniLogP
  f32[T*T]  biLogP
  f32[T^3]  triLogP (smoothed interpolated P(c | a, b))
  i32[L+1]  wordOff
  u8[text]  wordData (UTF-8)
  u8[L]     wordTag
"""
import argparse
import gzip
import math
import struct
import time
from collections import Counter, defaultdict
from pathlib import Path

import jieba
import jieba.posseg as pseg

BOS, EOS, UNK = 0, 1, 2
NUM_TAGS = 18

# 18-tag coarse Chinese syntactic tagset
TAG_NAMES = [
    "BOS", "EOS", "UNK",
    "N",   # 3: common noun
    "NR",  # 4: proper noun (person/place/org)
    "T",   # 5: time noun
    "V",   # 6: action/general verb
    "VM",  # 7: modal/auxiliary verb
    "VC",  # 8: copula/existential verb
    "A",   # 9: adjective / stative
    "D",   # 10: adverb
    "R",   # 11: personal/demonstrative pronoun
    "RQ",  # 12: interrogative pronoun
    "P",   # 13: preposition / coverb
    "C",   # 14: conjunction
    "U",   # 15: structural/aspect particle
    "Y",   # 16: sentence-final modal particle
    "M",   # 17: numeral / classifier
]

MODAL_VERBS = frozenset({
    "能", "能够", "会", "不会", "要", "不要", "想", "不想", "应该", "应当", "可以",
    "必须", "可能", "愿意", "敢", "肯", "打算", "准备", "需要", "值得", "得以", "只好",
})
COPULA_VERBS = frozenset({"是", "不是", "有", "没有", "没", "在", "不在", "成为", "作为", "属于", "叫做"})
INTERR_PRONS = frozenset({"哪", "哪里", "哪儿", "哪个", "哪些", "谁", "什么", "啥", "怎么", "怎样", "怎么样", "为什么", "几", "几点", "多少", "多么"})
TIME_WORDS = frozenset({
    "今晚", "今天", "明天", "昨天", "后天", "前天", "明早", "明晚", "今早", "昨晚",
    "今年", "去年", "明年", "前年", "后年", "早上", "上午", "中午", "下午", "晚上",
    "凌晨", "半夜", "周末", "下周", "上周", "本周", "月底", "年底", "最近", "刚才",
    "现在", "目前", "以前", "以后", "一会儿", "待会", "等会", "平时", "每天", "天天",
})
MODAL_PARTICLES = frozenset({"吗", "呢", "吧", "啊", "呀", "啦", "嘛", "呐", "哦", "喔", "哇", "呗", "咯", "耶", "哟", "呦", "么"})
STRUCT_PARTICLES = frozenset({"的", "得", "地", "了", "着", "过", "之", "所", "们"})


HUMAN_NOUNS = frozenset({"青年", "少年", "中年", "老年", "儿童", "孩子", "小孩", "大人", "老人", "男人", "女人", "男生", "女生", "朋友", "同学", "同事", "老板", "老师", "医生", "学生", "客户", "用户"})

def map_tag(word: str, flag: str) -> int:
    if word in HUMAN_NOUNS:
        return 3   # N
    if word in MODAL_PARTICLES:
        return 16  # Y
    if word in STRUCT_PARTICLES:
        return 15  # U
    if word in INTERR_PRONS:
        return 12  # RQ
    if word in TIME_WORDS:
        return 5   # T
    if word in MODAL_VERBS:
        return 7   # VM
    if word in COPULA_VERBS:
        return 8   # VC
    if not flag:
        return UNK
    f0 = flag[0]
    if flag.startswith(("nr", "ns", "nt", "nz")):
        return 4 if flag != "nz" else 3
    if f0 == "t":
        return 5   # T
    if f0 == "n" or f0 in ("s", "f"):
        return 3   # N
    if f0 == "v":
        return 6   # V
    if f0 in ("a", "b", "z"):
        return 9   # A
    if f0 == "d":
        return 10  # D
    if f0 == "r":
        return 11  # R
    if f0 == "p":
        return 13  # P
    if f0 == "c":
        return 14  # C
    if f0 == "u":
        return 15  # U
    if f0 in ("y", "e", "o"):
        return 16  # Y
    if f0 in ("m", "q"):
        return 17  # M
    return UNK


def load_dict_top_words(dict_path: Path, max_words: int):
    best = {}
    with open(dict_path, "rb") as f:
        assert f.read(5) == b"MIME1"
        count, = struct.unpack("<i", f.read(4))
        for _ in range(count):
            key = f.read(f.read(1)[0]).decode("ascii")
            word = f.read(f.read(1)[0]).decode("utf-8")
            freq, = struct.unpack("<i", f.read(4))
            if freq > best.get(word, 0):
                best[word] = freq
    items = sorted(best.items(), key=lambda kv: (-kv[1], kv[0]))[:max_words]
    return [w for w, _ in items]


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--corpus", required=True, help="Clean line-per-sentence Chinese corpus")
    ap.add_argument("--dict", required=True, help="Path to dict.bin")
    ap.add_argument("--out", required=True, help="Output poslm.bin path")
    ap.add_argument("--max-sents", type=int, default=250000)
    ap.add_argument("--max-lex", type=int, default=22000)
    args = ap.parse_args()

    t0 = time.time()
    jieba.initialize()

    uni = [0.0] * NUM_TAGS
    bi = [[0.0] * NUM_TAGS for _ in range(NUM_TAGS)]
    tri = [[[0.0] * NUM_TAGS for _ in range(NUM_TAGS)] for _ in range(NUM_TAGS)]
    word_tag_votes = defaultdict(Counter)

    # Read balanced subset (alternating/shuffling if corpus has spoken first then web)
    with open(args.corpus, "r", encoding="utf-8", errors="ignore") as f:
        all_lines = [line.strip() for line in f if len(line.strip()) >= 3]
    if len(all_lines) > args.max_sents:
        # Take half from first half (spoken) and half from second half (web)
        half = args.max_sents // 2
        mid = len(all_lines) // 2
        selected = all_lines[:half] + all_lines[mid:mid + half]
    else:
        selected = all_lines

    n_sents = 0
    for s in selected:
        seq = []
        for pair in pseg.cut(s, HMM=False):
            w = pair.word
            if not w or not ("\u4e00" <= w[0] <= "\u9fff"):
                continue
            t = map_tag(w, pair.flag)
            seq.append(t)
            word_tag_votes[w][t] += 1
        if len(seq) < 2:
            continue
        n_sents += 1
        a, b = BOS, BOS
        uni[BOS] += 1.0
        for t in seq:
            uni[t] += 1.0
            bi[b][t] += 1.0
            tri[a][b][t] += 1.0
            a, b = b, t
        uni[EOS] += 1.0
        bi[b][EOS] += 1.0
        tri[a][b][EOS] += 1.0

    print(f"POS tagged {n_sents:,} sentences in {time.time() - t0:.1f}s", flush=True)

    # Smoothed interpolated probabilities:
    # P1(c), P2(c|b) = 0.85*MLE2 + 0.15*P1(c), P3(c|a,b) = 0.70*MLE3 + 0.25*P2(c|b) + 0.05*P1(c)
    total_uni = sum(uni[i] for i in range(1, NUM_TAGS)) + NUM_TAGS
    p1 = [(uni[i] + 1.0) / total_uni for i in range(NUM_TAGS)]
    p1[BOS] = 1e-6

    p2 = [[0.0] * NUM_TAGS for _ in range(NUM_TAGS)]
    for b in range(NUM_TAGS):
        row_sum = sum(bi[b])
        for c in range(NUM_TAGS):
            mle2 = (bi[b][c] + 0.5) / (row_sum + 0.5 * NUM_TAGS) if row_sum > 0 else p1[c]
            p2[b][c] = 0.88 * mle2 + 0.12 * p1[c]

    p3 = [[[0.0] * NUM_TAGS for _ in range(NUM_TAGS)] for _ in range(NUM_TAGS)]
    for a in range(NUM_TAGS):
        for b in range(NUM_TAGS):
            row_sum = sum(tri[a][b])
            for c in range(NUM_TAGS):
                if row_sum >= 5.0:
                    mle3 = (tri[a][b][c] + 0.25) / (row_sum + 0.25 * NUM_TAGS)
                    p3[a][b][c] = 0.72 * mle3 + 0.23 * p2[b][c] + 0.05 * p1[c]
                else:
                    p3[a][b][c] = 0.90 * p2[b][c] + 0.10 * p1[c]

    uni_logp = [math.log(max(1e-7, p1[i])) for i in range(NUM_TAGS)]
    bi_logp = [math.log(max(1e-7, p2[b][c])) for b in range(NUM_TAGS) for c in range(NUM_TAGS)]
    tri_logp = [
        math.log(max(1e-7, p3[a][b][c]))
        for a in range(NUM_TAGS) for b in range(NUM_TAGS) for c in range(NUM_TAGS)
    ]

    # Build compact lexicon from top dict.bin words, preferring empirical corpus POS vote,
    # falling back to jieba's static POS tag.
    top_words = load_dict_top_words(Path(args.dict), args.max_lex)
    lex_map = {}
    for w in top_words:
        if w in word_tag_votes:
            tag = word_tag_votes[w].most_common(1)[0][0]
        else:
            # Fallback to static jieba pseg
            pairs = list(pseg.cut(w, HMM=False))
            tag = map_tag(w, pairs[0].flag) if len(pairs) == 1 else map_tag(w, pairs[-1].flag if pairs else "")
        if tag != UNK:
            lex_map[w] = tag
    # Ensure explicit closed-class anchors are always present
    for w in list(TIME_WORDS) + list(MODAL_VERBS) + list(COPULA_VERBS) + list(INTERR_PRONS) + list(MODAL_PARTICLES) + list(STRUCT_PARTICLES):
        lex_map[w] = map_tag(w, "")

    # Sort strictly by UTF-8 byte order for binary search in PosLm.java
    sorted_items = sorted(((w.encode("utf-8"), t) for w, t in lex_map.items()), key=lambda x: x[0])
    word_off = [0]
    word_data = bytearray()
    word_tags = bytearray()
    for wb, t in sorted_items:
        word_data.extend(wb)
        word_off.append(len(word_data))
        word_tags.append(t)

    buf = bytearray()
    buf += b"POS1"
    buf += struct.pack("<iiii", 1, NUM_TAGS, len(sorted_items), len(word_data))
    buf += struct.pack(f"<{NUM_TAGS}f", *uni_logp)
    buf += struct.pack(f"<{NUM_TAGS * NUM_TAGS}f", *bi_logp)
    buf += struct.pack(f"<{NUM_TAGS ** 3}f", *tri_logp)
    buf += struct.pack(f"<{len(word_off)}i", *word_off)
    buf += word_data
    buf += word_tags

    out_path = Path(args.out)
    out_path.parent.mkdir(parents=True, exist_ok=True)
    out_path.write_bytes(buf)
    gz_len = len(gzip.compress(bytes(buf), compresslevel=9))
    print(
        f"POS1 built: tags={NUM_TAGS} lex={len(sorted_items):,} | raw={len(buf):,} B ({len(buf)/1024:.1f} KB) "
        f"| gzip9={gz_len:,} B ({gz_len/1024:.1f} KB)",
        flush=True,
    )

    # Sanity probe
    def score_seq(ws):
        a, b, s = BOS, BOS, 0.0
        for w in ws:
            t = lex_map.get(w, UNK)
            s += tri_logp[(a * NUM_TAGS + b) * NUM_TAGS + t]
            a, b = b, t
        s += tri_logp[(a * NUM_TAGS + b) * NUM_TAGS + EOS]
        return s / (len(ws) + 1.0)

    probes = [
        ["今晚", "请", "你", "吃饭"],
        ["今晚", "去", "哪", "吃饭"],
        ["今晚", "去年", "出发"],
        ["今晚", "青年", "吃饭"],
        ["就", "完全", "能", "充分"],
        ["今晚", "去", "拿", "出发"],
        ["明天", "去", "上班"],
        ["我", "喜欢", "你"],
        ["我", "吃饭", "了"],
    ]
    print("\nPOS grammar sanity probe:")
    for ws in probes:
        tags_str = "+".join(TAG_NAMES[lex_map.get(w, UNK)] for w in ws)
        print(f"  {''.join(ws):10s} [{tags_str:18s}] score={score_seq(ws):.3f}")


if __name__ == "__main__":
    main()
