#!/usr/bin/env bash
# Build MiniIME without Gradle:
#   lock private assets -> aapt2 -> javac -> R8 (obfuscate+shrink + archive mapping)
#   -> NDK (hidden JNI + RegisterNatives + cert check + asset keystream) -> zipalign -> apksigner.
#
# Requires (set via env or edit below):
#   ANDROID_JAR     path to platforms/android-XX/android.jar
#   BUILD_TOOLS     path to a build-tools dir containing aapt2, d8/R8, zipalign, apksigner
set -euo pipefail
if [ -n "${JAVA_HOME:-}" ]; then
  export PATH="$JAVA_HOME/bin:$PATH"
fi

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
ANDROID_JAR="${ANDROID_JAR:-/tmp/sdk_platform/android-34/android.jar}"
BUILD_TOOLS="${BUILD_TOOLS:-/tmp/sdk_bt/android-14}"
OUT="${OUT:-$ROOT/build}"
APK="${APK_OUT:-$ROOT/MiniIME.apk}"
APP="$ROOT/app/src/main"
PG_CONF="$ROOT/app/proguard-rules.pro"
PKG="com.minime.ime"
MIN_SDK=21
TARGET_SDK=34
VERSION_NAME="$(sed -n 's/.*android:versionName="\([^"]*\)".*/\1/p' "$APP/AndroidManifest.xml" | head -1)"
MAPPING_ARCHIVE="${MAPPING_OUT:-$(dirname "$APK")/mapping-${VERSION_NAME:-unknown}.txt}"

rm -rf "$OUT"
mkdir -p "$OUT/res" "$OUT/classes" "$OUT/dex" "$OUT/gen"
mkdir -p "$OUT/notices/licenses"
cp "$ROOT/NOTICE" "$OUT/notices/NOTICE.txt"
cp "$ROOT/tools/lexicon/licenses/"* "$OUT/notices/licenses/"

# Ephemeral per-build 128-bit key shared strictly between locked assets and libminime_lm.so.
NDK_DIR="${ANDROID_NDK_HOME:-${NDK_HOME:-}}"
if [ -z "$NDK_DIR" ] && [ -d "$HOME/Library/Android/sdk/ndk" ]; then
  NDK_DIR="$(ls -d "$HOME/Library/Android/sdk/ndk"/* 2>/dev/null | sort -V | tail -1 || true)"
fi
ASSET_DIR="$APP/assets"
ASSET_KEY_DEFS=()
if [ "${DISABLE_ASSET_LOCK:-0}" != "1" ] && [ -n "$NDK_DIR" ] && [ -f "$ROOT/tools/lock_assets.py" ]; then
  echo "[0/7] lock private assets (MNB1/MNB2 zero-bloat)"
  if [ -n "${ASSET_KEY_HEX:-}" ] && [ "${#ASSET_KEY_HEX}" -eq 32 ]; then
    K0_HEX="${ASSET_KEY_HEX:0:16}"
    K1_HEX="${ASSET_KEY_HEX:16:16}"
  else
    KEY_PAIR="$(python3 -c 'import os; b=os.urandom(16); print(b[:8].hex(), b[8:].hex())')"
    K0_HEX="${KEY_PAIR%% *}"
    K1_HEX="${KEY_PAIR##* }"
  fi
  python3 "$ROOT/tools/lock_assets.py" "$APP/assets" "$OUT/assets_locked" "$K0_HEX" "$K1_HEX"
  ASSET_DIR="$OUT/assets_locked"
  K0_MASKED="$(python3 -c "print(f'0x{(int(\"$K0_HEX\",16)^0xA55A5AA5A55A5AA5):016x}ULL')")"
  K1_MASKED="$(python3 -c "print(f'0x{(int(\"$K1_HEX\",16)^0x3C3CC3C33C3CC3C3):016x}ULL')")"
  ASSET_KEY_DEFS=("-DMINIIME_ASSET_K0=$K0_MASKED" "-DMINIIME_ASSET_K1=$K1_MASKED")
fi

echo "[1/7] aapt2 compile"
"$BUILD_TOOLS/aapt2" compile --dir "$APP/res" -o "$OUT/res/resources.zip"

echo "[2/7] aapt2 link"
"$BUILD_TOOLS/aapt2" link \
  -o "$OUT/base.apk" \
  -I "$ANDROID_JAR" \
  --manifest "$APP/AndroidManifest.xml" \
  -A "$ASSET_DIR" \
  -A "$OUT/notices" \
  --java "$OUT/gen" \
  --min-sdk-version "$MIN_SDK" \
  --target-sdk-version "$TARGET_SDK" \
  --auto-add-overlay \
  "$OUT/res/resources.zip"

echo "[3/7] javac"
find "$APP/java" "$OUT/gen" -name '*.java' > "$OUT/sources.txt"
# Java 8's compiler symbols include LambdaMetafactory; the platform stub does
# not. R8/D8 below desugars lambdas/method references for the API 21 minimum.
javac --release 8 -encoding UTF-8 \
  -classpath "$ANDROID_JAR" \
  -d "$OUT/classes" @"$OUT/sources.txt"

echo "[4/7] R8 shrink & obfuscate"
find "$OUT/classes" -name '*.class' > "$OUT/classes.txt"
if [ "${DISABLE_R8:-0}" != "1" ] && [ -f "$BUILD_TOOLS/lib/d8.jar" ] && [ -f "$PG_CONF" ]; then
  java -cp "$BUILD_TOOLS/lib/d8.jar" com.android.tools.r8.R8 \
    --release \
    --min-api "$MIN_SDK" \
    --lib "$ANDROID_JAR" \
    --pg-conf "$PG_CONF" \
    --pg-map-output "$OUT/mapping.txt" \
    --output "$OUT/dex" \
    @"$OUT/classes.txt"
  cp "$OUT/mapping.txt" "$MAPPING_ARCHIVE"
  echo "  R8 classes.dex: $(wc -c < "$OUT/dex/classes.dex") bytes (mapping archived -> $MAPPING_ARCHIVE)"
else
  echo "  (R8 disabled/unavailable; falling back to d8)"
  "$BUILD_TOOLS/d8" --release --lib "$ANDROID_JAR" --min-api "$MIN_SDK" \
    --output "$OUT/dex" @"$OUT/classes.txt"
fi

echo "[5/7] native JNI (minime_lm: hidden symbols + RegisterNatives + cert check + asset keystream)"
CERT_DEF=()
if [ -n "${RELEASE_KEYSTORE:-}" ]; then
  KS="$RELEASE_KEYSTORE"
  KS_PASS="${RELEASE_KS_PASS:?Set RELEASE_KS_PASS when RELEASE_KEYSTORE is set}"
  ALIAS_FLAG=()
  if [ -n "${RELEASE_KEY_ALIAS:-}" ]; then
    ALIAS_FLAG=(-alias "$RELEASE_KEY_ALIAS")
  fi
  CERT_HEX="$(keytool -list -v -keystore "$KS" -storepass "$KS_PASS" "${ALIAS_FLAG[@]}" 2>/dev/null \
    | awk '/SHA256:/ {gsub(":", "", $2); print tolower($2); exit}')"
  if [ "${#CERT_HEX}" -eq 64 ]; then
    CERT_BYTES="$(python3 -c '
h = "'"$CERT_HEX"'"
print(",".join(f"0x{(int(h[i:i+2],16)^0x5A):02x}u" for i in range(0, 64, 2)))
')"
    CERT_DEF=("-DMINIIME_CERT_BYTES=$CERT_BYTES")
    echo "  embedded release cert tamper check (SHA-256 ${CERT_HEX:0:12}...)"
  else
    echo "error: failed to extract SHA-256 from RELEASE_KEYSTORE" >&2
    exit 1
  fi
fi

if [ -n "$NDK_DIR" ] && [ -f "$APP/jni/minime_lm.c" ]; then
  TOOLCHAIN="$(ls -d "$NDK_DIR/toolchains/llvm/prebuilt"/*/bin 2>/dev/null | head -1)"
  mkdir -p "$OUT/native/lib/arm64-v8a" "$OUT/native/lib/armeabi-v7a" "$OUT/native/lib/x86_64"
  COMMON_CFLAGS=(-O3 -shared -fPIC -fvisibility=hidden -Wall -Wextra -Wl,-z,max-page-size=16384 -Wl,--exclude-libs,ALL -s)
  "$TOOLCHAIN/aarch64-linux-android21-clang" "${COMMON_CFLAGS[@]}" "${CERT_DEF[@]}" "${ASSET_KEY_DEFS[@]}" \
    "$APP/jni/minime_lm.c" -lm -o "$OUT/native/lib/arm64-v8a/libminime_lm.so"
  "$TOOLCHAIN/armv7a-linux-androideabi21-clang" "${COMMON_CFLAGS[@]}" -mfpu=neon "${CERT_DEF[@]}" "${ASSET_KEY_DEFS[@]}" \
    "$APP/jni/minime_lm.c" -lm -o "$OUT/native/lib/armeabi-v7a/libminime_lm.so"
  "$TOOLCHAIN/x86_64-linux-android21-clang" "${COMMON_CFLAGS[@]}" "${CERT_DEF[@]}" "${ASSET_KEY_DEFS[@]}" \
    "$APP/jni/minime_lm.c" -lm -o "$OUT/native/lib/x86_64/libminime_lm.so"
  ls -lh "$OUT/native/lib"/*/libminime_lm.so
else
  echo "  (NDK not found; building without native .so, NeuralReranker will use pure-Java fallback)"
fi

echo "[6/7] package"
cp "$OUT/base.apk" "$OUT/unsigned.apk"
(cd "$OUT/dex" && zip -q "$OUT/unsigned.apk" classes.dex)
if [ -d "$OUT/native/lib" ]; then
  # Store native libraries uncompressed so zipalign -p aligns them for direct mmap loading.
  (cd "$OUT/native" && zip -q -0 -r "$OUT/unsigned.apk" lib)
fi

echo "[7/7] align + sign"
if "$BUILD_TOOLS/zipalign" -f -P 16 4 "$OUT/unsigned.apk" "$OUT/aligned.apk" 2>/dev/null; then
  "$BUILD_TOOLS/zipalign" -c -P 16 4 "$OUT/aligned.apk"
else
  echo "warn: zipalign does not support -P 16; falling back to -p 4" >&2
  "$BUILD_TOOLS/zipalign" -f -p 4 "$OUT/unsigned.apk" "$OUT/aligned.apk"
fi
if [ -n "${RELEASE_KEYSTORE:-}" ]; then
  KS="$RELEASE_KEYSTORE"
  KS_PASS="${RELEASE_KS_PASS:?Set RELEASE_KS_PASS when RELEASE_KEYSTORE is set}"
  KEY_PASS="${RELEASE_KEY_PASS:-$KS_PASS}"
  ALIAS_ARGS=()
  if [ -n "${RELEASE_KEY_ALIAS:-}" ]; then
    ALIAS_ARGS=(--ks-key-alias "$RELEASE_KEY_ALIAS")
  fi
  "$BUILD_TOOLS/apksigner" sign --ks "$KS" "${ALIAS_ARGS[@]}" \
    --ks-pass "pass:$KS_PASS" --key-pass "pass:$KEY_PASS" \
    --out "$APK" "$OUT/aligned.apk"
else
  KS="${DEBUG_KEYSTORE:-$HOME/.android/debug.keystore}"
  mkdir -p "$(dirname "$KS")"
  if [ ! -f "$KS" ]; then
    keytool -genkeypair -keystore "$KS" -alias androiddebugkey -keyalg RSA -keysize 2048 \
      -validity 10000 -storepass android -keypass android \
      -dname "CN=Android Debug, O=Android, C=US" >/dev/null 2>&1
  fi
  echo "warn: RELEASE_KEYSTORE unset; signing with local debug keystore ($KS) — NOT for public release" >&2
  "$BUILD_TOOLS/apksigner" sign --ks "$KS" --ks-key-alias androiddebugkey \
    --ks-pass pass:android --key-pass pass:android \
    --out "$APK" "$OUT/aligned.apk"
fi
"$BUILD_TOOLS/apksigner" verify --print-certs "$APK" | head -5

echo
echo "built: $APK  ($(du -h "$APK" | cut -f1))"
