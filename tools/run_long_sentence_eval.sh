#!/usr/bin/env bash
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
OUT="$(mktemp -d)"
trap 'rm -rf "$OUT"' EXIT

CORE_FILES=(
  "$ROOT"/app/src/main/java/com/minime/ime/{AppStrings,BigramLm,BuildFlags,Dict,NeuralReranker,PinyinEngine,Syllables,T9Corrector,UserLexicon}.java
)
if [ -f "$ROOT/app/src/main/java/com/minime/ime/CharTrigramLm.java" ]; then
  CORE_FILES+=("$ROOT/app/src/main/java/com/minime/ime/CharTrigramLm.java")
fi
javac -encoding UTF-8 -d "$OUT" "${CORE_FILES[@]}" "$ROOT/tools/LongSentenceEval.java"

NATIVE_OPT=""
if [ -n "${MINIIME_NATIVE_LIB_DIR:-}" ]; then
  NATIVE_OPT="-Djava.library.path=$MINIIME_NATIVE_LIB_DIR"
fi

DICT="$ROOT/app/src/main/assets/dict.bin"
BG="$ROOT/app/src/main/assets/bigram.bgq"
NN="$ROOT/app/src/main/assets/reranker-4m.safetensors"
CLM="$ROOT/app/src/main/assets/charlm.bin"
if [ ! -f "$CLM" ]; then CLM="none"; fi

for GOLD in \
  "$ROOT/tools/eval/gold_modern_dev.tsv" \
  "$ROOT/tools/eval/gold_modern_test.tsv" \
  "$ROOT/tools/eval/gold_everyday.tsv"; do
  echo "=== $(basename "$GOLD") ==="
  echo -n "  [1] Baseline (dict+bigram):            "
  java -Xmx192m -cp "$OUT" LongSentenceEval "$GOLD" "$DICT" "$BG" none none 20
  echo -n "  [2] Prod Baseline (+native 4M NN):     "
  java -Xmx192m $NATIVE_OPT -cp "$OUT" LongSentenceEval "$GOLD" "$DICT" "$BG" "$NN" none 20
  if [ "$CLM" != "none" ]; then
    echo -n "  [3] AI-Off + CharTrigramLm:            "
    java -Xmx192m -cp "$OUT" LongSentenceEval "$GOLD" "$DICT" "$BG" none "$CLM" 20
    echo -n "  [4] Full Prod (+native 4M NN + CharLM):"
    java -Xmx192m $NATIVE_OPT -cp "$OUT" LongSentenceEval "$GOLD" "$DICT" "$BG" "$NN" "$CLM" 20
  fi
done
