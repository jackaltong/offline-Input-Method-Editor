#!/usr/bin/env python3
"""Build the offline pinyin dictionary (dict.bin) used by MiniIME.

Inputs (openly licensed; fetched at build time, see NOTICE):
  cedict_ts.u8        CC-CEDICT, CC BY-SA 4.0            word -> pinyin (correct polyphones)
  phrase pinyin.txt   mozillazg/phrase-pinyin-data, MIT  extra word -> pinyin
  jieba dict.txt      fxsjy/jieba, MIT                   word -> frequency

Output (little endian):
  magic "MIME1" | int32 count | [u8 keyLen, key, u8 wordLen, word, int32 freq]*

key  = ascii pinyin without tones, syllables concatenated ("nihao")
freq = jieba corpus frequency, unknown words get a floor value
"""
import os
import re
import struct
import sys
import unicodedata
from update_dict import merge, write

HERE = os.path.dirname(os.path.abspath(__file__))
OUT = os.path.join(HERE, "..", "app", "src", "main", "assets", "dict.bin")

NUM_TONE = re.compile(r"[1-5]")
CJK = re.compile(r"^[\u4e00-\u9fff]+$")
TONE_MAP = {
    "ā": "a", "á": "a", "ǎ": "a", "à": "a",
    "ē": "e", "é": "e", "ě": "e", "è": "e",
    "ī": "i", "í": "i", "ǐ": "i", "ì": "i",
    "ō": "o", "ó": "o", "ǒ": "o", "ò": "o",
    "ū": "u", "ú": "u", "ǔ": "u", "ù": "u",
    "ǖ": "v", "ǘ": "v", "ǚ": "v", "ǜ": "v", "ü": "v",
    "ń": "n", "ň": "n", "ǹ": "n", "ḿ": "m",
}


def normalize_syllable(s):
    s = NUM_TONE.sub("", s)
    # CC-CEDICT writes ü as "u:" ; keep it as v so lü/nü do not collide with lu/nu
    s = s.replace("u:", "v").replace("U:", "v")
    out = []
    for ch in s:
        if ch in TONE_MAP:
            out.append(TONE_MAP[ch])
        else:
            d = unicodedata.normalize("NFD", ch)
            out.append("".join(c for c in d if unicodedata.category(c) != "Mn"))
    return re.sub(r"[^a-z]", "", "".join(out).lower())


def build_key(pinyin_field):
    sylls = [normalize_syllable(x) for x in pinyin_field.split()]
    sylls = [s for s in sylls if s]
    if not sylls or len(sylls) > 10:
        return None
    return "".join(sylls)


def load_cedict(path, table, read_pref):
    with open(path, encoding="utf-8") as f:
        for line in f:
            if line.startswith("#") or not line.strip():
                continue
            m = re.match(r"^(\S+)\s+(\S+)\s+\[([^\]]+)\]\s*(/.*/)?", line)
            if not m:
                continue
            simp = m.group(2)
            if not CJK.match(simp):
                continue
            key = build_key(m.group(3))
            if not key:
                continue
            definition = (m.group(4) or "").lower()
            # CC-CEDICT repeats a character for rare readings ("variant of",
            # "used in names"); those must not shadow the everyday reading
            weak = ("variant of" in definition or "used in names" in definition
                    or "surname " in definition)
            rank = 0 if weak else 1
            slot = table.setdefault(simp, {})
            if rank == 1 and any(v == 1 for v in slot.values()):
                rank = 0  # only the first strong reading keeps full weight
            if rank > slot.get(key, -1):
                slot[key] = rank
            bump_char_readings(simp, m.group(3), read_pref, 1 if len(simp) > 1 else 3)


def load_phrase_pinyin(path, table, read_pref):
    with open(path, encoding="utf-8") as f:
        for line in f:
            line = line.strip()
            if not line or line.startswith("#") or ": " not in line:
                continue
            word, py = line.split(": ", 1)
            word = word.strip()
            if not CJK.match(word):
                continue
            key = build_key(py)
            if key:
                table.setdefault(word, {}).setdefault(key, 1)
                bump_char_readings(word, py, read_pref, 1)


def load_char_readings(path):
    """char -> ordered list of tone-less readings (file order, deduplicated)."""
    table = {}
    with open(path, encoding="utf-8") as f:
        for line in f:
            if line.startswith("#") or not line.strip():
                continue
            m = re.match(r"^U\+([0-9A-Fa-f]{4,6}):\s*([^#]+)", line)
            if not m:
                continue
            ch = chr(int(m.group(1), 16))
            seen = []
            for x in m.group(2).split(","):
                r = normalize_syllable(x)
                if r and r not in seen:
                    seen.append(r)
            if seen:
                table[ch] = seen
    return table


def bump_char_readings(word, pinyin_field, read_pref, weight):
    """Counts which reading each character actually takes inside real words."""
    sylls = [normalize_syllable(x) for x in pinyin_field.split()]
    sylls = [x for x in sylls if x]
    if len(sylls) != len(word):
        return
    for ch, syl in zip(word, sylls):
        read_pref.setdefault(ch, {})
        read_pref[ch][syl] = read_pref[ch].get(syl, 0) + weight


def compose_key(word, chars, read_pref):
    """Builds a pinyin key for a word that has no curated reading.

    Each character takes the reading it most often carries inside the curated
    corpus, which resolves most polyphones (行 hang in 行业-heavy corpora) far
    better than blindly taking the first reading from the character table.
    """
    parts = []
    for ch in word:
        pref = read_pref.get(ch) or {}
        readings = chars.get(ch) or []
        if pref:
            best = max(pref.items(), key=lambda kv: (kv[1], -readings.index(kv[0])
                                                     if kv[0] in readings else -99))[0]
        elif len(readings) == 1:
            best = readings[0]
        else:
            return None
        parts.append(best)
    if not parts or len(parts) > 10:
        return None
    return "".join(parts)


def load_jieba_freq(path):
    freq = {}
    with open(path, encoding="utf-8") as f:
        for line in f:
            parts = line.split()
            if len(parts) < 2:
                continue
            try:
                n = int(parts[1])
            except ValueError:
                continue
            freq[parts[0]] = max(freq.get(parts[0], 0), n)
    return freq


def main():
    cedict = sys.argv[1] if len(sys.argv) > 1 else "/tmp/cedict.u8"
    phrase = sys.argv[2] if len(sys.argv) > 2 else "/tmp/phrase.txt"
    jieba = sys.argv[3] if len(sys.argv) > 3 else "/tmp/jieba_dict.txt"
    limit = int(sys.argv[4]) if len(sys.argv) > 4 else 400000
    chars_path = sys.argv[5] if len(sys.argv) > 5 else "/tmp/chars.txt"

    table = {}
    read_pref = {}
    load_cedict(cedict, table, read_pref)
    load_phrase_pinyin(phrase, table, read_pref)
    freq = load_jieba_freq(jieba)
    chars = load_char_readings(chars_path)

    # jieba carries 350k modern words (colloquial, workplace, slang) that a
    # dictionary corpus like CC-CEDICT simply does not have. Compose their
    # readings from the character table with corpus-based polyphone resolution.
    added = 0
    for w, n in freq.items():
        if n < 1 or w in table or not CJK.match(w) or len(w) > 8:
            continue
        key = compose_key(w, chars, read_pref)
        if key:
            table.setdefault(w, {}).setdefault(key, 1)
            added += 1
    print("pinyin entries: %d, jieba entries: %d, composed: %d" % (len(table), len(freq), added))

    # Preserve curated alternative readings; lower-confidence readings get a
    # smaller weight, rather than disappearing from the dictionary entirely.
    rows = []
    for w, variants in table.items():
        base = freq.get(w, 2)
        for k, rank in variants.items():
            rows.append((w, k, max(1, int(base * (1.0 if rank else 0.2)))))
    rows.sort(key=lambda r: (-r[2], len(r[0])))
    rows = rows[:limit]

    os.makedirs(os.path.dirname(OUT), exist_ok=True)
    written = write(OUT, merge(rows))

    size = os.path.getsize(OUT)
    print("wrote %s: %d words, %.2f MB" % (OUT, written, size / 1e6))
    print("sample:", rows[:6])


if __name__ == "__main__":
    main()
