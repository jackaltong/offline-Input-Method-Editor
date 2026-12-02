#!/usr/bin/env bash
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
OUT="$(mktemp -d)"
trap 'rm -rf "$OUT"' EXIT
javac -encoding UTF-8 -d "$OUT" \
  "$ROOT"/app/src/main/java/com/minime/ime/{BigramLm,Dict,NeuralReranker,PinyinEngine,Syllables,T9Corrector,UserLexicon,CompletionLexicon,VaultStore}.java \
  "$ROOT/tools/EngineTest.java" "$ROOT/tools/RegressionTest.java" "$ROOT/tools/LexiconTest.java" \
  "$ROOT/tools/ImportedLexiconTest.java" "$ROOT/tools/CompletionLexiconTest.java" "$ROOT/tools/T9EditTest.java" \
  "$ROOT/tools/T9CorrectionV2Test.java" "$ROOT/tools/NeuralRerankerTest.java" \
  "$ROOT/tools/ConversationRankingTest.java" "$ROOT/tools/VaultStoreTest.java" \
  "$ROOT/tools/RankingTest.java" "$ROOT/tools/CharacterRankingTest.java" "$ROOT/tools/StockLexiconTest.java"
java -cp "$OUT" EngineTest "$ROOT/app/src/main/assets/dict.bin"
java -cp "$OUT" RegressionTest "$ROOT/app/src/main/assets/dict.bin"
java -Xmx128m -cp "$OUT" T9EditTest "$ROOT/app/src/main/assets/dict.bin"
java -Xmx128m -cp "$OUT" T9CorrectionV2Test "$ROOT/app/src/main/assets/dict.bin" "$ROOT/app/src/main/assets/bigram.bgq"
NATIVE_OPT=""
if [ -n "${MINIIME_NATIVE_LIB_DIR:-}" ]; then
  NATIVE_OPT="-Djava.library.path=$MINIIME_NATIVE_LIB_DIR"
fi
java -Xmx128m $NATIVE_OPT -cp "$OUT" NeuralRerankerTest \
  "$ROOT/app/src/main/assets/dict.bin" "$ROOT/app/src/main/assets/bigram.bgq" "$ROOT/app/src/main/assets/reranker-4m.safetensors"
java -Xmx128m $NATIVE_OPT -cp "$OUT" ConversationRankingTest \
  "$ROOT/app/src/main/assets/dict.bin" "$ROOT/app/src/main/assets/bigram.bgq" "$ROOT/app/src/main/assets/reranker-4m.safetensors" \
  "$ROOT/tools/lexicon/conversation-ranking.tsv"
java -Xmx128m -cp "$OUT" RankingTest "$ROOT/app/src/main/assets/dict.bin"
java -Xmx128m -cp "$OUT" CharacterRankingTest "$ROOT/app/src/main/assets/dict.bin"
java -Xmx128m -cp "$OUT" LexiconTest "$ROOT/app/src/main/assets/dict.bin" "$ROOT/tools/lexicon/acceptance.tsv" \
  "${LEXICON_REPORT:-$OUT/lexicon-results.tsv}"
java -Xmx128m -cp "$OUT" LexiconTest "$ROOT/app/src/main/assets/dict.bin" "$ROOT/tools/lexicon/financial-vocabulary.tsv" \
  "${FINANCIAL_REPORT:-$OUT/financial-results.tsv}" --strict-full-limit
python3 "$ROOT/tools/test_financial_dictionary.py"
java -Xmx128m -cp "$OUT" ImportedLexiconTest "$ROOT/app/src/main/assets/dict.bin" \
  "$ROOT/tools/lexicon/user-reference.tsv" "$ROOT/tools/lexicon/pinyin-reference.tsv" \
  "$ROOT/tools/lexicon/cn-corpus-ranking.tsv" "$ROOT/tools/lexicon/conversation-ranking.tsv" \
  "$ROOT/tools/lexicon/everyday-life.tsv" "$ROOT/tools/lexicon/financial-ranking.tsv"
java -Xmx128m -cp "$OUT" CompletionLexiconTest \
  "$ROOT/app/src/main/assets/english.tsv" "$ROOT/app/src/main/assets/mixed.tsv"
java -Xmx128m -cp "$OUT" StockLexiconTest \
  "$ROOT/app/src/main/assets/stocks.tsv" "$ROOT/tools/lexicon/stocks/coverage.tsv"
java -Xmx128m -cp "$OUT" VaultStoreTest
