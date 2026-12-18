#!/usr/bin/env python3
"""Build MiniIME's compact offline character trigram LM (CTL2 format).

Zero external dependencies (pure Python stdlib). Trained exclusively on clean,
zero-ShareAlike modern Simplified Chinese corpora already attributed in NOTICE:
  - OPUS-OpenSubtitles zh_cn (CC BY 4.0)
  - HuggingFaceFW/fineweb-2 cmn_Hani Simplified subset (ODC-By 1.0)

Binary layout (little-endian, CTL2):
  char[4]   "CTL2"
  i32       version (= 2)
  i32       vocabSize V (<= 4096; 0=<s>, 1=</s>, 2=<unk>, 3..V-1=top chars)
  i32       nBi  (number of bigram edges)
  i32       nCtx (number of unique trigram (a,b) contexts)
  i32       nTri (number of trigram edges)
  i32       scale (= 20; quantized byte q represents logP = -q / scale)
  u16[V]    vocab UTF-16 code units (0, 1, 2 for special tokens; BMP char otherwise)
  f32[V]    unigram fallback log-score = log(0.16 * (C(c)+0.5) / (N + 0.5*V))
  i32[V+1]  biRowOff (CSR row pointers per left char a)
  u16[nBi]  biNext   (sorted ascending per row)
  u8[nBi]   biQuant  (-round(log(0.4 * C(a,b)/C(a)) * scale), clamped 0..255)
  i32[nCtx] triCtxKeys (sorted ascending packed (a << 12) | b)
  i32[nCtx+1] triRowOff (CSR row pointers per (a,b) context)
  u16[nTri] triNext  (sorted ascending per context)
  u8[nTri]  triQuant (-round(log(C(a,b,c)/C(a,b)) * scale), clamped 0..255)

All BOS/EOS transitions are counted properly (uni[BOS] = weighted clause count,
double-BOS padding [BOS, BOS, c_0, ..., c_{L-1}, EOS]) and <unk> buckets are
accumulated cleanly.
"""
import argparse
import gzip
import math
import os
import struct
from collections import Counter, defaultdict
from pathlib import Path

BOS, EOS, UNK = 0, 1, 2
SCALE = 20


def quantize_logp(logp: float) -> int:
    q = int(round(-logp * SCALE))
    return 0 if q < 0 else (255 if q > 255 else q)


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("--corpus", action="append", required=True,
                    help="path[:weight], e.g. train_spoken.txt:1 train_web.txt:2")
    ap.add_argument("--out", required=True)
    ap.add_argument("--max-chars", type=int, default=4000)
    ap.add_argument("--min-bi", type=int, default=3)
    ap.add_argument("--min-tri", type=int, default=5)
    ap.add_argument("--max-bi", type=int, default=160000)
    ap.add_argument("--max-tri", type=int, default=260000)
    args = ap.parse_args()

    # Pass 1: character frequency for vocabulary selection
    char_counts = Counter()
    clause_count_weighted = 0
    inputs = []
    for spec in args.corpus:
        if ":" in spec:
            p, w = spec.rsplit(":", 1)
            weight = int(w)
        else:
            p, weight = spec, 1
        inputs.append((p, weight))
        with open(p, "r", encoding="utf-8") as f:
            for line in f:
                s = line.strip()
                if not s:
                    continue
                clause_count_weighted += weight
                for ch in s:
                    char_counts[ch] += weight

    assert args.max_chars <= 4096, "CTL2 uses 12-bit char IDs (max 4096)"
    top_chars = [ch for ch, _ in char_counts.most_common(args.max_chars - 3) if ord(ch) <= 0xFFFF]
    V = 3 + len(top_chars)
    cid = {ch: 3 + i for i, ch in enumerate(top_chars)}

    # Pass 2: exact ID-mapped unigram, bigram, trigram counts (with proper BOS, EOS, and UNK accumulation)
    uni = [0] * V
    bi = Counter()
    tri = Counter()
    total_tokens = 0

    for p, weight in inputs:
        with open(p, "r", encoding="utf-8") as f:
            for line in f:
                s = line.strip()
                if not s:
                    continue
                ids = [cid.get(ch, UNK) for ch in s]
                # Double BOS so both P(c0 | BOS, BOS) and P(c1 | BOS, c0) are well-defined!
                # Also uni[BOS] counts sentences so P(c0 | BOS) = C(BOS, c0) / uni[BOS] is exact.
                uni[BOS] += weight
                uni[EOS] += weight
                for x in ids:
                    uni[x] += weight
                total_tokens += weight * (len(ids) + 1)  # chars + EOS

                # Bigrams: (BOS, c0), (c0, c1), ..., (c_{L-1}, EOS)
                prev = BOS
                for x in ids:
                    bi[(prev, x)] += weight
                    prev = x
                bi[(prev, EOS)] += weight

                # Trigrams: (BOS, BOS, c0), (BOS, c0, c1), ..., (c_{L-2}, c_{L-1}, EOS)
                a, b = BOS, BOS
                for x in ids:
                    tri[(a, b, x)] += weight
                    a, b = b, x
                tri[(a, b, EOS)] += weight

    # Also record bi[(BOS, BOS)] = uni[BOS] so denominator of tri[(BOS, BOS, c0)] is exact!
    bi_den = dict(bi)
    bi_den[(BOS, BOS)] = uni[BOS]

    # Prune & cap bigrams
    bi_items = [(k, c) for k, c in bi.items() if c >= args.min_bi]
    if len(bi_items) > args.max_bi:
        bi_items.sort(key=lambda kv: -kv[1])
        bi_items = bi_items[:args.max_bi]

    # Build bigram CSR
    bi_rows = [[] for _ in range(V)]
    for (a, b), c in bi_items:
        den = max(1, uni[a])
        # Stupid-Backoff bigram factor 0.4 included directly in quantized score
        logp = math.log(0.4 * c / den)
        bi_rows[a].append((b, quantize_logp(logp)))
    for row in bi_rows:
        row.sort(key=lambda x: x[0])

    bi_row_off = [0]
    bi_next = []
    bi_quant = bytearray()
    for row in bi_rows:
        for b, q in row:
            bi_next.append(b)
            bi_quant.append(q)
        bi_row_off.append(len(bi_next))

    # Prune & cap trigrams
    tri_items = [(k, c) for k, c in tri.items() if c >= args.min_tri]
    if len(tri_items) > args.max_tri:
        tri_items.sort(key=lambda kv: -kv[1])
        tri_items = tri_items[:args.max_tri]

    # Build trigram CSR grouped by packed ctxKey = (a << 12) | b
    tri_by_ctx = defaultdict(list)
    for (a, b, c), cnt in tri_items:
        den = max(cnt, bi_den.get((a, b), cnt))
        logp = math.log(cnt / den)
        tri_by_ctx[(a << 12) | b].append((c, quantize_logp(logp)))

    ctx_keys = sorted(tri_by_ctx.keys())
    tri_row_off = [0]
    tri_next = []
    tri_quant = bytearray()
    for ck in ctx_keys:
        row = tri_by_ctx[ck]
        row.sort(key=lambda x: x[0])
        for c, q in row:
            tri_next.append(c)
            tri_quant.append(q)
        tri_row_off.append(len(tri_next))

    # Unigram backoff log-score: log(0.16 * (C(c) + 0.5) / (N + 0.5 * V))
    alpha = 0.5
    denom_uni = total_tokens + alpha * V
    uni_logp = [math.log(0.16 * (uni[i] + alpha) / denom_uni) for i in range(V)]

    # Vocab UTF-16 code units
    vocab_u16 = [0, 1, 2] + [ord(ch) for ch in top_chars]

    out_path = Path(args.out)
    out_path.parent.mkdir(parents=True, exist_ok=True)
    buf = bytearray()
    buf += b"CTL2"
    buf += struct.pack("<iiiiii", 2, V, len(bi_next), len(ctx_keys), len(tri_next), SCALE)
    buf += struct.pack(f"<{V}H", *vocab_u16)
    buf += struct.pack(f"<{V}f", *uni_logp)
    buf += struct.pack(f"<{V + 1}i", *bi_row_off)
    buf += struct.pack(f"<{len(bi_next)}H", *bi_next)
    buf += bi_quant
    buf += struct.pack(f"<{len(ctx_keys)}i", *ctx_keys)
    buf += struct.pack(f"<{len(ctx_keys) + 1}i", *tri_row_off)
    buf += struct.pack(f"<{len(tri_next)}H", *tri_next)
    buf += tri_quant
    out_path.write_bytes(buf)

    gz_size = len(gzip.compress(bytes(buf), compresslevel=9))
    ram_bytes = (
        V * 6
        + (V + 1) * 4 + len(bi_next) * 3
        + len(ctx_keys) * 8 + 4 + len(tri_next) * 3
        + 65536 * 2  # char->id lookup short[65536] = 128 KB O(1) zero-boxing!
    )
    print(
        f"CTL2 built: V={V} bi={len(bi_next):,} ctx={len(ctx_keys):,} tri={len(tri_next):,} "
        f"| raw={len(buf):,} B ({len(buf)/1024/1024:.2f} MB) "
        f"| gzip9={gz_size:,} B ({gz_size/1024:.0f} KB) "
        f"| est_RAM={ram_bytes/1024/1024:.2f} MB"
    )


if __name__ == "__main__":
    main()
