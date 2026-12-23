#!/usr/bin/env bash
# Build MiniIME without Gradle:
#   Plan-1 MENC v1 asset packaging (open-licensed plaintext + SHA-256 manifest,
#   proprietary AES-256-GCM + HKDF + cert-bound + C-layer MK fragments)
#   -> aapt2 -> javac -> R8 (obfuscate+shrink + archive mapping)
#   -> NDK (hidden JNI + RegisterNatives + cert check + MK fragments) -> zipalign -> apksigner.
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
EDITION="${EDITION:-lite}"
if [ "$EDITION" != "lite" ] && [ "$EDITION" != "pro" ]; then
  echo "error: EDITION must be 'lite' or 'pro' (got '$EDITION')" >&2
  exit 2
fi
APP="$ROOT/app/src/main"
PG_CONF="$ROOT/app/proguard-rules.pro"
MIN_SDK=21
TARGET_SDK=34
VERSION_NAME="$(sed -n 's/.*android:versionName="\([^"]*\)".*/\1/p' "$APP/AndroidManifest.xml" | head -1)"
if [ "$EDITION" = "pro" ]; then
  PKG="com.minime.ime.pro"
  IS_PRO_FLAG="true"
  APK="${APK_OUT:-$ROOT/MiniIME-pro.apk}"
  MAPPING_ARCHIVE="${MAPPING_OUT:-$(dirname "$APK")/mapping-${VERSION_NAME:-unknown}-pro.txt}"
  PRO_MODEL="${PRO_MODEL:-$ROOT/models/reranker-12m.safetensors}"
  if [ ! -f "$PRO_MODEL" ]; then
    echo "error: Pro model not found at $PRO_MODEL" >&2
    exit 2
  fi
else
  PKG="com.minime.ime"
  IS_PRO_FLAG="false"
  APK="${APK_OUT:-$ROOT/MiniIME.apk}"
  MAPPING_ARCHIVE="${MAPPING_OUT:-$(dirname "$APK")/mapping-${VERSION_NAME:-unknown}-lite.txt}"
fi

rm -rf "$OUT"
mkdir -p "$OUT/res" "$OUT/classes" "$OUT/dex" "$OUT/gen" "$OUT/packer_classes"
mkdir -p "$OUT/notices/licenses"
cp "$ROOT/NOTICE" "$OUT/notices/NOTICE.txt"
cp "$ROOT/tools/lexicon/licenses/"* "$OUT/notices/licenses/"

# Resolve signing keystore upfront so BOTH MENC HKDF certificate binding and native
# tamper verification match the exact keystore signing this APK (works seamlessly for
# both official release builds and local open-source fork debug builds).
IS_RELEASE_SIGN=0
if [ -n "${RELEASE_KEYSTORE:-}" ]; then
  IS_RELEASE_SIGN=1
  KS="$RELEASE_KEYSTORE"
  KS_PASS="${RELEASE_KS_PASS:?Set RELEASE_KS_PASS when RELEASE_KEYSTORE is set}"
  KEY_PASS="${RELEASE_KEY_PASS:-$KS_PASS}"
  KEYTOOL_ALIAS_ARGS=()
  APKSIGNER_ALIAS_ARGS=()
  if [ -n "${RELEASE_KEY_ALIAS:-}" ]; then
    KEYTOOL_ALIAS_ARGS=(-alias "$RELEASE_KEY_ALIAS")
    APKSIGNER_ALIAS_ARGS=(--ks-key-alias "$RELEASE_KEY_ALIAS")
  fi
else
  KS="${DEBUG_KEYSTORE:-$HOME/.android/debug.keystore}"
  KS_PASS="android"
  KEY_PASS="android"
  KEYTOOL_ALIAS_ARGS=(-alias androiddebugkey)
  APKSIGNER_ALIAS_ARGS=(--ks-key-alias androiddebugkey)
  mkdir -p "$(dirname "$KS")"
  if [ ! -f "$KS" ]; then
    keytool -genkeypair -keystore "$KS" -alias androiddebugkey -keyalg RSA -keysize 2048 \
      -validity 10000 -storepass android -keypass android \
      -dname "CN=Android Debug, O=Android, C=US" >/dev/null 2>&1
  fi
fi

CERT_HEX="$(keytool -list -v -keystore "$KS" -storepass "$KS_PASS" "${KEYTOOL_ALIAS_ARGS[@]}" 2>/dev/null \
  | awk '/SHA256:/ {gsub(":", "", $2); print tolower($2); exit}')"
if [ "${#CERT_HEX}" -ne 64 ]; then
  echo "error: failed to extract 64-hex SHA-256 from keystore ($KS)" >&2
  exit 1
fi

CERT_DEF=()
if [ "$IS_RELEASE_SIGN" -eq 1 ]; then
  CERT_MASK_HEX="$(python3 -c 'import secrets; print(f"0x{secrets.randbelow(254)+1:02x}")')"
  CERT_BYTES="$(python3 -c '
h = "'"$CERT_HEX"'"
m = int("'"$CERT_MASK_HEX"'", 16)
print(",".join(f"0x{(int(h[i:i+2],16)^m):02x}u" for i in range(0, 64, 2)))
')"
  CERT_DEF=("-DMINIIME_CERT_BYTES=$CERT_BYTES" "-DMINIIME_CERT_MASK=${CERT_MASK_HEX}u")
fi

NDK_DIR="${ANDROID_NDK_HOME:-${NDK_HOME:-}}"
if [ -z "$NDK_DIR" ] && [ -d "$HOME/Library/Android/sdk/ndk" ]; then
  NDK_DIR="$(ls -d "$HOME/Library/Android/sdk/ndk"/* 2>/dev/null | sort -V | tail -1 || true)"
fi

ASSET_SRC="$APP/assets"
if [ "$EDITION" = "pro" ]; then
  mkdir -p "$OUT/assets_pro_src"
  cp -R "$APP/assets/." "$OUT/assets_pro_src/"
  cp "$PRO_MODEL" "$OUT/assets_pro_src/reranker-4m.safetensors"
  ASSET_SRC="$OUT/assets_pro_src"
fi
ASSET_DIR="$ASSET_SRC"
MENC_CFLAGS=()
if [ "${DISABLE_ASSET_LOCK:-0}" != "1" ] && [ -n "$NDK_DIR" ] && [ -f "$ROOT/tools/MencPacker.java" ]; then
  echo "[0/7] pack assets ($EDITION, MENC-Seal v2: open plaintext + native-only 3-factor AES-256-GCM)"
  javac -encoding UTF-8 -d "$OUT/packer_classes" \
    "$APP/java/com/minime/ime/BuildFlags.java" \
    "$APP/java/com/minime/ime/AppStrings.java" \
    "$APP/java/com/minime/ime/NeuralReranker.java" \
    "$APP/java/com/minime/ime/ProtectedAssetStore.java" \
    "$ROOT/tools/MencPacker.java"
  MK_ARG="${MINIME_ASSET_MK_HEX:-random}"
  java -cp "$OUT/packer_classes" MencPacker \
    "$ASSET_SRC" "$OUT/assets_packed" "$OUT/menc_key_fragments.h" "$MK_ARG" "$CERT_HEX"
  ASSET_DIR="$OUT/assets_packed"
  MENC_CFLAGS=("-I$OUT" "-DMINIIME_HAVE_MENC_FRAGMENTS=1")
fi

echo "[1/7] aapt2 compile"
"$BUILD_TOOLS/aapt2" compile --dir "$APP/res" -o "$OUT/res/resources.zip"
EXTRA_LINK_ARGS=()
if [ "$EDITION" = "pro" ]; then
  mkdir -p "$OUT/res_pro/values"
  cat > "$OUT/res_pro/values/strings.xml" <<'EOF'
<?xml version="1.0" encoding="utf-8"?>
<resources>
    <string name="app_name">MiniIME Pro</string>
    <string name="import_dict_label">导入到 MiniIME Pro 词库</string>
</resources>
EOF
  "$BUILD_TOOLS/aapt2" compile --dir "$OUT/res_pro" -o "$OUT/res/resources_pro.zip"
  EXTRA_LINK_ARGS=(--rename-manifest-package "$PKG" -R "$OUT/res/resources_pro.zip")
fi

echo "[2/7] aapt2 link ($EDITION -> $PKG)"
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
  "${EXTRA_LINK_ARGS[@]}" \
  "$OUT/res/resources.zip"

echo "[3/7] javac"
mkdir -p "$OUT/gen/com/minime/ime"
REQ_INTEGRITY="false"
if [ "$IS_RELEASE_SIGN" -eq 1 ] && [ -n "$NDK_DIR" ]; then
  REQ_INTEGRITY="true"
fi
cat > "$OUT/gen/com/minime/ime/BuildFlags.java" <<EOF
package com.minime.ime;
final class BuildFlags {
    static final boolean REQUIRE_NATIVE_INTEGRITY = $REQ_INTEGRITY;
    static final boolean IS_PRO = $IS_PRO_FLAG;
    private BuildFlags() {}
}
EOF
find "$APP/java" -name '*.java' ! -name 'BuildFlags.java' > "$OUT/sources.txt"
find "$OUT/gen" -name '*.java' >> "$OUT/sources.txt"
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

echo "[5/7] native JNI (minime_lm: hidden symbols + RegisterNatives + MENC-Seal v2 + cert guard)"
if [ "$IS_RELEASE_SIGN" -eq 1 ]; then
  echo "  cert binding & anti-repackaging guard: SHA-256 ${CERT_HEX:0:12}... (fail-closed .so)"
fi

if [ -n "$NDK_DIR" ] && [ -f "$APP/jni/minime_lm.c" ]; then
  TOOLCHAIN="$(ls -d "$NDK_DIR/toolchains/llvm/prebuilt"/*/bin 2>/dev/null | head -1)"
  mkdir -p "$OUT/native/lib/arm64-v8a" "$OUT/native/lib/armeabi-v7a" "$OUT/native/lib/x86_64"
  COMMON_CFLAGS=(-O3 -shared -fPIC -fvisibility=hidden -ffunction-sections -fdata-sections -Wall -Wextra -Wl,--gc-sections -Wl,-z,relro -Wl,-z,now -Wl,-z,max-page-size=16384 -Wl,--exclude-libs,ALL -s)
  if [ "$EDITION" = "pro" ]; then
    COMMON_CFLAGS+=(-DMINIIME_PKG_PRO=1)
  fi
  "$TOOLCHAIN/aarch64-linux-android21-clang" "${COMMON_CFLAGS[@]}" "${CERT_DEF[@]}" "${MENC_CFLAGS[@]}" \
    "$APP/jni/minime_lm.c" -lm -o "$OUT/native/lib/arm64-v8a/libminime_lm.so"
  "$TOOLCHAIN/armv7a-linux-androideabi21-clang" "${COMMON_CFLAGS[@]}" -mfpu=neon "${CERT_DEF[@]}" "${MENC_CFLAGS[@]}" \
    "$APP/jni/minime_lm.c" -lm -o "$OUT/native/lib/armeabi-v7a/libminime_lm.so"
  "$TOOLCHAIN/x86_64-linux-android21-clang" "${COMMON_CFLAGS[@]}" "${CERT_DEF[@]}" "${MENC_CFLAGS[@]}" \
    "$APP/jni/minime_lm.c" -lm -o "$OUT/native/lib/x86_64/libminime_lm.so"
  ls -lh "$OUT/native/lib"/*/libminime_lm.so
else
  echo "  (NDK not found; building without native .so, NeuralReranker will use pure-Java fallback)"
fi

echo "[6/7] package"
cp "$OUT/base.apk" "$OUT/unsigned.apk"
(cd "$OUT/dex" && zip -q "$OUT/unsigned.apk" classes.dex)
if [ -d "$OUT/native/lib" ]; then
  (cd "$OUT/native" && zip -q -0 -r "$OUT/unsigned.apk" lib)
fi

echo "[7/7] align + sign"
if "$BUILD_TOOLS/zipalign" -f -P 16 4 "$OUT/unsigned.apk" "$OUT/aligned.apk" 2>/dev/null; then
  "$BUILD_TOOLS/zipalign" -c -P 16 4 "$OUT/aligned.apk"
else
  echo "warn: zipalign does not support -P 16; falling back to -p 4" >&2
  "$BUILD_TOOLS/zipalign" -f -p 4 "$OUT/unsigned.apk" "$OUT/aligned.apk"
fi
if [ "$IS_RELEASE_SIGN" -ne 1 ]; then
  echo "warn: RELEASE_KEYSTORE unset; signing with local debug keystore ($KS) — NOT for public release" >&2
fi
"$BUILD_TOOLS/apksigner" sign --ks "$KS" "${APKSIGNER_ALIAS_ARGS[@]}" \
  --ks-pass "pass:$KS_PASS" --key-pass "pass:$KEY_PASS" \
  --out "$APK" "$OUT/aligned.apk"
"$BUILD_TOOLS/apksigner" verify --print-certs "$APK" | head -5

echo
echo "built: $APK  ($(du -h "$APK" | cut -f1))"
