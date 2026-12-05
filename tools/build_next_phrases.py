#!/usr/bin/env python3
"""
Builds app/src/main/assets/next_phrases.tsv deterministically from:
  1. tools/lexicon/next-phrases-v1-cc0.tsv  (MiniIME-原创联想词表-v1.tsv, CC0 1.0 Universal, 679 triggers)
  2. tools/lexicon/next-phrases-anchors.tsv (Project-authored short/everyday anchors, 123 triggers)

Output format: UTF-8 TSV, `trigger\tcand1|cand2|...`, ordered from highest to lowest editorial priority.
"""
import collections
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
V1_PATH = ROOT / "tools/lexicon/next-phrases-v1-cc0.tsv"
ANCHORS_PATH = ROOT / "tools/lexicon/next-phrases-anchors.tsv"
OUT_PATH = ROOT / "app/src/main/assets/next_phrases.tsv"


def load_v1(path: Path) -> dict[str, list[str]]:
    grouped: dict[str, list[tuple[int, int, str]]] = collections.defaultdict(list)
    for idx, line in enumerate(path.read_text("utf-8").splitlines()):
        s = line.strip()
        if not s or s.startswith("#"):
            continue
        parts = line.split("\t")
        if len(parts) != 3:
            raise ValueError(f"Invalid 3-column TSV row at line {idx + 1}: {line!r}")
        trig, cand, prio = parts[0].strip(), parts[1].strip(), int(parts[2].strip())
        if not trig or not cand:
            raise ValueError(f"Empty field at line {idx + 1}")
        grouped[trig].append((-prio, idx, cand))
    out: dict[str, list[str]] = {}
    for trig, items in grouped.items():
        items.sort()
        seen = set()
        cands = []
        for _, _, c in items:
            if c not in seen:
                seen.add(c)
                cands.append(c)
        out[trig] = cands
    return out


def load_anchors(path: Path) -> dict[str, list[str]]:
    out: dict[str, list[str]] = {}
    for line in path.read_text("utf-8").splitlines():
        s = line.strip()
        if not s or s.startswith("#"):
            continue
        k, v = line.split("\t", 1)
        k = k.strip()
        items = [x.strip() for x in v.split("|") if x.strip()]
        if k and items:
            out[k] = items
    return out


def normalize_for_dedup(cand: str) -> str:
    return cand.lstrip("，,")


def merge_tables(v1: dict[str, list[str]], anchors: dict[str, list[str]]) -> dict[str, list[str]]:
    merged: dict[str, list[str]] = {}
    all_keys = list(v1.keys()) + [k for k in anchors.keys() if k not in v1]
    for k in all_keys:
        v1_list = v1.get(k, [])
        an_list = anchors.get(k, [])
        if v1_list and not an_list:
            merged[k] = list(v1_list)
        elif an_list and not v1_list:
            merged[k] = list(an_list)
        else:
            # Overlap (11 triggers): preserve v1's editorial order first (including "我真的" exact 7 items),
            # then append non-redundant everyday continuations from anchors.
            combined = list(v1_list)
            seen_norm = {normalize_for_dedup(c) for c in combined}
            for c in an_list:
                nc = normalize_for_dedup(c)
                if nc not in seen_norm:
                    seen_norm.add(nc)
                    combined.append(c)
            merged[k] = combined
    return merged


def main() -> None:
    v1 = load_v1(V1_PATH)
    anchors = load_anchors(ANCHORS_PATH)
    merged = merge_tables(v1, anchors)

    lines = [
        "# MiniIME offline next-word / next-phrase continuations (v1.39.1)",
        "# Built deterministically by tools/build_next_phrases.py from:",
        "#   - tools/lexicon/next-phrases-v1-cc0.tsv (CC0 1.0 Universal, 679 triggers / 2,855 mappings)",
        "#   - tools/lexicon/next-phrases-anchors.tsv (Project-authored short anchors, 123 triggers)",
        "# Format: trigger<TAB>cand1|cand2|... (ordered by editorial priority)",
    ]
    total_mappings = 0
    for trig, cands in merged.items():
        total_mappings += len(cands)
        lines.append(f"{trig}\t{'|'.join(cands)}")
    OUT_PATH.write_text("\n".join(lines) + "\n", encoding="utf-8")
    print(
        f"Built {OUT_PATH.name}: {len(merged)} triggers "
        f"(v1={len(v1)}, anchors={len(anchors)}, overlap={len(set(v1) & set(anchors))}), "
        f"{total_mappings} mappings, {OUT_PATH.stat().st_size} bytes"
    )


if __name__ == "__main__":
    main()
