#!/usr/bin/env bash
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
OUT="$(mktemp -d)"
trap 'rm -rf "$OUT"' EXIT
javac -encoding UTF-8 -d "$OUT" \
  "$ROOT"/app/src/main/java/com/minime/ime/{AppStrings,BigramLm,BuildFlags,CalculatorEngine,CharTrigramLm,Dict,DictImporter,EditUndoStack,EnglishAutoCap,EnglishFontStyle,ImportedLexicon,IntroFeatureCards,KeyboardLayoutMetrics,KeySoundStore,NeuralReranker,NextWordPredictor,OneHandedLayout,PinyinEngine,ProtectedAssetStore,QuickReplyStore,SkinRedeemStore,Syllables,T9Corrector,UserLexicon,CompletionLexicon,VaultStore}.java \
  "$ROOT/tools/MencPacker.java" \
  "$ROOT/tools/EngineTest.java" "$ROOT/tools/RegressionTest.java" "$ROOT/tools/LexiconTest.java" \
  "$ROOT/tools/CleanComplianceTest.java" "$ROOT/tools/CompletionLexiconTest.java" "$ROOT/tools/T9EditTest.java" \
  "$ROOT/tools/T9CorrectionV2Test.java" "$ROOT/tools/NeuralRerankerTest.java" "$ROOT/tools/NextWordPredictorTest.java" \
  "$ROOT/tools/ConversationRankingTest.java" "$ROOT/tools/VaultStoreTest.java" "$ROOT/tools/QuickReplyStoreTest.java" \
  "$ROOT/tools/RankingTest.java" "$ROOT/tools/CharacterRankingTest.java" "$ROOT/tools/JianpinMixedTest.java" \
  "$ROOT/tools/CompoundRankingTest.java" "$ROOT/tools/EditControlTest.java" "$ROOT/tools/AssetProtectionTest.java" \
  "$ROOT/tools/EnglishAutoCapTest.java" "$ROOT/tools/IntroCardsTest.java" "$ROOT/tools/CalculatorEngineTest.java" \
  "$ROOT/tools/SkinRedeemTest.java" "$ROOT/tools/UserLexiconDecayTest.java" "$ROOT/tools/CharTrigramLmTest.java" \
  "$ROOT/tools/T9CompletionAndRankingTest.java" "$ROOT/tools/OneHandedLayoutTest.java" \
  "$ROOT/tools/KeyboardLayoutMetricsTest.java" \
  "$ROOT/tools/ImportedLexiconTest.java"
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
java -Xmx128m $NATIVE_OPT -cp "$OUT" NextWordPredictorTest \
  "$ROOT/app/src/main/assets/bigram.bgq" "$ROOT/app/src/main/assets/reranker-4m.safetensors" "$ROOT/app/src/main/assets/next_phrases.tsv"
java -Xmx128m $NATIVE_OPT -cp "$OUT" ConversationRankingTest \
  "$ROOT/app/src/main/assets/dict.bin" "$ROOT/app/src/main/assets/bigram.bgq" "$ROOT/app/src/main/assets/reranker-4m.safetensors" \
  "$ROOT/tools/lexicon/conversation-ranking.tsv"
java -Xmx128m $NATIVE_OPT -cp "$OUT" JianpinMixedTest \
  "$ROOT/app/src/main/assets/dict.bin" "$ROOT/app/src/main/assets/bigram.bgq" "$ROOT/app/src/main/assets/reranker-4m.safetensors" \
  "$ROOT/app/src/main/assets/english.tsv"
java -Xmx128m $NATIVE_OPT -cp "$OUT" CompoundRankingTest \
  "$ROOT/app/src/main/assets/dict.bin" "$ROOT/app/src/main/assets/bigram.bgq" "$ROOT/app/src/main/assets/reranker-4m.safetensors"
java -Xmx128m -cp "$OUT" RankingTest "$ROOT/app/src/main/assets/dict.bin"
java -Xmx128m -cp "$OUT" CharacterRankingTest "$ROOT/app/src/main/assets/dict.bin"
java -Xmx128m -cp "$OUT" LexiconTest "$ROOT/app/src/main/assets/dict.bin" "$ROOT/tools/lexicon/acceptance.tsv" \
  "${LEXICON_REPORT:-$OUT/lexicon-results.tsv}"
java -Xmx128m -cp "$OUT" LexiconTest "$ROOT/app/src/main/assets/dict.bin" "$ROOT/tools/lexicon/financial-vocabulary.tsv" \
  "${FINANCIAL_REPORT:-$OUT/financial-results.tsv}" --strict-full-limit
python3 "$ROOT/tools/test_financial_dictionary.py"
python3 "$ROOT/tools/test_language_supplements.py"
java -Xmx128m -cp "$OUT" CleanComplianceTest \
  "$ROOT/app/src/main/assets/dict.bin" "$ROOT/app/src/main/assets/stocks.tsv" \
  "$ROOT/app/src/main/assets/english.tsv" "$ROOT/app/src/main/assets/mixed.tsv"
java -Xmx128m -cp "$OUT" CompletionLexiconTest \
  "$ROOT/app/src/main/assets/english.tsv" "$ROOT/app/src/main/assets/mixed.tsv"
java -Xmx128m -cp "$OUT" VaultStoreTest
java -Xmx128m -cp "$OUT" QuickReplyStoreTest
java -Xmx128m -cp "$OUT" EditControlTest
java -Xmx128m -cp "$OUT" EnglishAutoCapTest "$ROOT/app/src/main/assets/english.tsv"
java -Xmx128m -cp "$OUT" IntroCardsTest
java -Xmx128m -cp "$OUT" CalculatorEngineTest
java -Xmx128m -cp "$OUT" OneHandedLayoutTest
java -Xmx128m -cp "$OUT" KeyboardLayoutMetricsTest
java -Xmx128m -cp "$OUT" SkinRedeemTest "$ROOT"
java -Xmx128m -cp "$OUT" UserLexiconDecayTest "$ROOT/app/src/main/assets/dict.bin"
java -Xmx192m $NATIVE_OPT -cp "$OUT" CharTrigramLmTest \
  "$ROOT/app/src/main/assets/dict.bin" "$ROOT/app/src/main/assets/bigram.bgq" \
  "$ROOT/app/src/main/assets/reranker-4m.safetensors" "$ROOT/app/src/main/assets/charlm.bin"
java -Xmx256m $NATIVE_OPT -cp "$OUT" T9CompletionAndRankingTest \
  "$ROOT/app/src/main/assets/dict.bin" "$ROOT/app/src/main/assets/bigram.bgq" \
  "$ROOT/app/src/main/assets/reranker-4m.safetensors" "$ROOT/app/src/main/assets/charlm.bin" \
  "$ROOT/tools/lexicon/wordfreq.tsv"
java -Xmx512m -cp "$OUT" ImportedLexiconTest \
  "$ROOT/app/src/main/assets/dict.bin" "$ROOT/app/src/main/assets/bigram.bgq"
TEST_MK="0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"
TEST_CERT="fedcba9876543210fedcba9876543210fedcba9876543210fedcba9876543210"
java -cp "$OUT" MencPacker "$ROOT/app/src/main/assets" "$OUT/packed_assets" "$OUT/menc_key_fragments.h" "$TEST_MK" "$TEST_CERT"
if [ -n "${MINIIME_NATIVE_LIB_DIR:-}" ]; then
  MENC_NATIVE_OPT="$NATIVE_OPT"
  JNI_INC_DIR="$(dirname "$MINIIME_NATIVE_LIB_DIR")/jni_inc"
  CC_BIN=""
  if command -v clang >/dev/null 2>&1; then
    CC_BIN="clang"
  elif command -v cc >/dev/null 2>&1; then
    CC_BIN="cc"
  fi
  JNI_INC_ARGS=()
  if [ -d "$JNI_INC_DIR" ]; then
    JNI_INC_ARGS=(-I"$JNI_INC_DIR")
  elif [ -n "${JAVA_HOME:-}" ] && [ -d "$JAVA_HOME/include/linux" ]; then
    JNI_INC_ARGS=(-I"$JAVA_HOME/include" -I"$JAVA_HOME/include/linux")
  elif [ -n "${JAVA_HOME:-}" ] && [ -d "$JAVA_HOME/include/darwin" ]; then
    JNI_INC_ARGS=(-I"$JAVA_HOME/include" -I"$JAVA_HOME/include/darwin")
  fi
  if [ -n "$CC_BIN" ] && [ "${#JNI_INC_ARGS[@]}" -gt 0 ]; then
    mkdir -p "$OUT/menc_native"
    TEST_CERT_BYTES="$(python3 -c '
h = "'"$TEST_CERT"'"
m = 0xA7
print(",".join(f"0x{(int(h[i:i+2],16)^m):02x}u" for i in range(0, 64, 2)))
')"
    LIB_EXT="so"
    if [ "$(uname -s)" = "Darwin" ]; then
      LIB_EXT="dylib"
    fi
    "$CC_BIN" -O3 -shared -fPIC -fvisibility=hidden -Wall -Wextra \
      "${JNI_INC_ARGS[@]}" -I"$OUT" \
      -DMINIIME_HAVE_MENC_FRAGMENTS=1 -DMINIIME_HOST_TEST=1 \
      -DMINIIME_CERT_BYTES="$TEST_CERT_BYTES" -DMINIIME_CERT_MASK=0xA7u \
      "$ROOT/app/src/main/jni/minime_lm.c" -lm -o "$OUT/menc_native/libminime_lm.$LIB_EXT"
    MENC_NATIVE_OPT="-Djava.library.path=$OUT/menc_native"
  fi
  java -Xmx128m $MENC_NATIVE_OPT -cp "$OUT" AssetProtectionTest \
    "$ROOT/app/src/main/assets" "$OUT/packed_assets" "$TEST_MK" "$TEST_CERT"
fi
