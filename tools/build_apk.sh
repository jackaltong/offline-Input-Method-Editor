#!/usr/bin/env bash
# Build MiniIME without Gradle: aapt2 -> javac -> d8 -> zipalign -> apksigner.
#
# Requires (set via env or edit below):
#   ANDROID_JAR     path to platforms/android-XX/android.jar
#   BUILD_TOOLS     path to a build-tools dir containing aapt2, d8, zipalign, apksigner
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
PKG="com.minime.ime"
MIN_SDK=21
TARGET_SDK=34

rm -rf "$OUT"
mkdir -p "$OUT/res" "$OUT/classes" "$OUT/dex" "$OUT/gen"
mkdir -p "$OUT/notices/licenses"
cp "$ROOT/NOTICE" "$OUT/notices/NOTICE.txt"
cp "$ROOT/tools/lexicon/licenses/"* "$OUT/notices/licenses/"

echo "[1/6] aapt2 compile"
"$BUILD_TOOLS/aapt2" compile --dir "$APP/res" -o "$OUT/res/resources.zip"

echo "[2/6] aapt2 link"
"$BUILD_TOOLS/aapt2" link \
  -o "$OUT/base.apk" \
  -I "$ANDROID_JAR" \
  --manifest "$APP/AndroidManifest.xml" \
  -A "$APP/assets" \
  -A "$OUT/notices" \
  --java "$OUT/gen" \
  --min-sdk-version "$MIN_SDK" \
  --target-sdk-version "$TARGET_SDK" \
  --auto-add-overlay \
  "$OUT/res/resources.zip"

echo "[3/6] javac"
find "$APP/java" "$OUT/gen" -name '*.java' > "$OUT/sources.txt"
# Java 8's compiler symbols include LambdaMetafactory; the platform stub does
# not. D8 below desugars lambdas/method references for the API 21 minimum.
javac --release 8 -encoding UTF-8 \
  -classpath "$ANDROID_JAR" \
  -d "$OUT/classes" @"$OUT/sources.txt"

echo "[4/7] d8"
find "$OUT/classes" -name '*.class' > "$OUT/classes.txt"
"$BUILD_TOOLS/d8" --release --lib "$ANDROID_JAR" --min-api "$MIN_SDK" \
  --output "$OUT/dex" @"$OUT/classes.txt"

echo "[5/7] native JNI (minime_lm)"
NDK_DIR="${ANDROID_NDK_HOME:-${NDK_HOME:-}}"
if [ -z "$NDK_DIR" ] && [ -d "$HOME/Library/Android/sdk/ndk" ]; then
  NDK_DIR="$(ls -d "$HOME/Library/Android/sdk/ndk"/* 2>/dev/null | sort -V | tail -1 || true)"
fi
if [ -n "$NDK_DIR" ] && [ -f "$APP/jni/minime_lm.c" ]; then
  TOOLCHAIN="$(ls -d "$NDK_DIR/toolchains/llvm/prebuilt"/*/bin 2>/dev/null | head -1)"
  mkdir -p "$OUT/native/lib/arm64-v8a" "$OUT/native/lib/armeabi-v7a" "$OUT/native/lib/x86_64"
  "$TOOLCHAIN/aarch64-linux-android21-clang" -O3 -shared -fPIC -Wall -Wextra \
    -Wl,-z,max-page-size=16384 -s "$APP/jni/minime_lm.c" -lm \
    -o "$OUT/native/lib/arm64-v8a/libminime_lm.so"
  "$TOOLCHAIN/armv7a-linux-androideabi21-clang" -O3 -mfpu=neon -shared -fPIC -Wall -Wextra \
    -Wl,-z,max-page-size=16384 -s "$APP/jni/minime_lm.c" -lm \
    -o "$OUT/native/lib/armeabi-v7a/libminime_lm.so"
  "$TOOLCHAIN/x86_64-linux-android21-clang" -O3 -shared -fPIC -Wall -Wextra \
    -Wl,-z,max-page-size=16384 -s "$APP/jni/minime_lm.c" -lm \
    -o "$OUT/native/lib/x86_64/libminime_lm.so"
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
KS="${MINIME_KEYSTORE:-$ROOT/tools/minime.keystore}"
if [ ! -f "$KS" ]; then
  echo "warn: keystore not found at $KS" >&2
  echo "warn: generating a throwaway DEVELOPMENT key (password minime123)." >&2
  echo "warn: do NOT publish APKs signed with it; a later key change blocks in-place upgrades." >&2
  echo "warn: for releases pass MINIME_KEYSTORE=/path/to/release.keystore (same key every time)." >&2
  keytool -genkeypair -keystore "$KS" -alias minime -keyalg RSA -keysize 2048 \
    -validity 10000 -storepass minime123 -keypass minime123 \
    -dname "CN=MiniIME, OU=Offline, O=MiniIME, L=Beijing, C=CN" >/dev/null 2>&1
fi
"$BUILD_TOOLS/apksigner" sign --ks "$KS" --ks-pass pass:minime123 --key-pass pass:minime123 \
  --out "$APK" "$OUT/aligned.apk"
"$BUILD_TOOLS/apksigner" verify --print-certs "$APK" | head -5

echo
echo "built: $APK  ($(du -h "$APK" | cut -f1))"
