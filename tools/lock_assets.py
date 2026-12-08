#!/usr/bin/env python3
"""
Build-time Tier-B asset locker for MiniIME (zero-bloat, bit-exact with minime_lm.c & AssetCodec.java).

Modes:
  - MNB1 (prefix/full stream mask):
      * skins/*.jpg: 100% masked (JPEGs are already compressed -> +8 bytes total).
      * dict.bin, bigram.bgq, reranker-4m.safetensors: first 64 KB (magic header + index/metadata)
        masked so ZIP deflate still compresses the remaining ~99% with negligible APK impact.
  - MNB2 (zlib level-9 compress + 100% mask):
      * english.tsv, next_phrases.tsv, mixed.tsv, stocks.tsv: 100% unreadable on unzip, ~0 KB bloat.
  - Plaintext passthrough:
      * NOTICE.txt, licenses/* (kept readable for open-source attribution compliance).
"""
import os
import shutil
import struct
import sys
import zlib
from pathlib import Path

MASK64 = 0xFFFFFFFFFFFFFFFF
HEAD_LOCK_BYTES = 65536

MNB1_FULL_EXTS = {".jpg", ".jpeg", ".png", ".webp"}
MNB1_HEAD_FILES = {"dict.bin", "bigram.bgq", "reranker-4m.safetensors"}
MNB2_TEXT_FILES = {"english.tsv", "next_phrases.tsv", "mixed.tsv", "stocks.tsv"}


def fnv1a64(rel_path: str) -> int:
    h = 0xCBF29CE484222325
    for ch in rel_path:
        h ^= ord(ch) & 0xFF
        h = (h * 0x100000001B3) & MASK64
    return h


def sm64_next(state: int):
    state = (state + 0x9E3779B97F4A7C15) & MASK64
    z = state
    z = ((z ^ (z >> 30)) * 0xBF58476D1CE4E5B9) & MASK64
    z = ((z ^ (z >> 27)) * 0x94D049BB133111EB) & MASK64
    return state, (z ^ (z >> 31)) & MASK64


def xor_keystream(buf: bytearray, k0: int, k1: int, salt: int) -> None:
    state = (k0 ^ salt ^ ((k1 * 0x9E3779B97F4A7C15) & MASK64)) & MASK64
    n = len(buf)
    i = 0
    while i + 8 <= n:
        state, ks = sm64_next(state)
        buf[i + 0] ^= ks & 0xFF
        buf[i + 1] ^= (ks >> 8) & 0xFF
        buf[i + 2] ^= (ks >> 16) & 0xFF
        buf[i + 3] ^= (ks >> 24) & 0xFF
        buf[i + 4] ^= (ks >> 32) & 0xFF
        buf[i + 5] ^= (ks >> 40) & 0xFF
        buf[i + 6] ^= (ks >> 48) & 0xFF
        buf[i + 7] ^= (ks >> 56) & 0xFF
        i += 8
    if i < n:
        state, ks = sm64_next(state)
        shift = 0
        while i < n:
            buf[i] ^= (ks >> shift) & 0xFF
            i += 1
            shift += 8


def lock_tree(src_dir: Path, dst_dir: Path, k0: int, k1: int) -> None:
    if dst_dir.exists():
        shutil.rmtree(dst_dir)
    dst_dir.mkdir(parents=True, exist_ok=True)
    locked_count = 0
    for root, _, files in os.walk(src_dir):
        root_p = Path(root)
        for name in sorted(files):
            src = root_p / name
            rel = src.relative_to(src_dir).as_posix()
            dst = dst_dir / rel
            dst.parent.mkdir(parents=True, exist_ok=True)
            ext = src.suffix.lower()
            salt = fnv1a64(rel)

            if rel.startswith("licenses/") or rel == "NOTICE.txt":
                shutil.copy2(src, dst)
            elif ext in MNB1_FULL_EXTS:
                raw = bytearray(src.read_bytes())
                xor_keystream(raw, k0, k1, salt)
                dst.write_bytes(b"MNB1" + struct.pack("<I", len(raw)) + bytes(raw))
                locked_count += 1
            elif rel in MNB1_HEAD_FILES:
                raw = src.read_bytes()
                lock_len = min(HEAD_LOCK_BYTES, len(raw))
                head = bytearray(raw[:lock_len])
                xor_keystream(head, k0, k1, salt)
                dst.write_bytes(b"MNB1" + struct.pack("<I", lock_len) + bytes(head) + raw[lock_len:])
                locked_count += 1
            elif rel in MNB2_TEXT_FILES:
                raw = src.read_bytes()
                comp = bytearray(zlib.compress(raw, level=9))
                xor_keystream(comp, k0, k1, salt)
                dst.write_bytes(b"MNB2" + struct.pack("<I", len(raw)) + bytes(comp))
                locked_count += 1
            else:
                shutil.copy2(src, dst)
    print(f"  locked {locked_count} private assets into {dst_dir}")


def main() -> int:
    if len(sys.argv) != 5:
        print("usage: lock_assets.py <src_assets> <dst_assets> <k0_hex> <k1_hex>", file=sys.stderr)
        return 2
    src_dir = Path(sys.argv[1])
    dst_dir = Path(sys.argv[2])
    k0 = int(sys.argv[3], 16) & MASK64
    k1 = int(sys.argv[4], 16) & MASK64
    lock_tree(src_dir, dst_dir, k0, k1)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
