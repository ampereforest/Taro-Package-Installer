#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "$0")" && pwd)"
PROJECT_DIR="${PROJECT_DIR:-/run/media/low/Local Disk/Project1}"
SDK_PLATFORM="${ANDROID_JAR:-$PROJECT_DIR/phase3_work/openeuicc/toolchain/sdk/platforms/android-37.0/android.jar}"
BUILD_TOOLS="${BUILD_TOOLS:-$PROJECT_DIR/tools/android-sdk/build-tools-37.0.0}"
KEY_CERT="${TESTKEY_CERT:-$PROJECT_DIR/KEYS/aosp_testkey/testkey.x509.pem}"
KEY_PK8="${TESTKEY_PK8:-$PROJECT_DIR/KEYS/aosp_testkey/testkey.pk8}"

BUILD_DIR="$ROOT_DIR/build"
GEN_DIR="$BUILD_DIR/gen"
OBJ_DIR="$BUILD_DIR/obj"
RES_DIR="$BUILD_DIR/res_flat"
OUT_DIR="$ROOT_DIR/out"

rm -rf "$BUILD_DIR" "$OUT_DIR"
mkdir -p "$GEN_DIR" "$OBJ_DIR" "$RES_DIR" "$OUT_DIR"

echo "[1/5] Compiling resources with aapt2..."
"$BUILD_TOOLS/aapt2" compile --dir "$ROOT_DIR/res" -o "$RES_DIR/resources.zip"

echo "[2/5] Linking APK resources & generating R.java..."
"$BUILD_TOOLS/aapt2" link \
  -I "$SDK_PLATFORM" \
  --manifest "$ROOT_DIR/AndroidManifest.xml" \
  --java "$GEN_DIR" \
  --min-sdk-version 34 \
  --target-sdk-version 37 \
  -o "$BUILD_DIR/base_res.apk" \
  "$RES_DIR/resources.zip"

echo "[3/5] Compiling Java sources with javac..."
mapfile -t JAVA_SRCS < <(find "$ROOT_DIR/src" "$GEN_DIR" -name "*.java" | sort)
javac \
  --release 17 \
  -cp "$SDK_PLATFORM" \
  -d "$OBJ_DIR" \
  "${JAVA_SRCS[@]}"

echo "[4/5] Packaging DEX with d8..."
mapfile -t CLASS_FILES < <(find "$OBJ_DIR" -name "*.class" | sort)
"$BUILD_TOOLS/d8" \
  --min-api 34 \
  --lib "$SDK_PLATFORM" \
  --output "$BUILD_DIR" \
  "${CLASS_FILES[@]}"

cp "$BUILD_DIR/base_res.apk" "$BUILD_DIR/unsigned.apk"
(cd "$BUILD_DIR" && zip -0 -q -j "$BUILD_DIR/unsigned.apk" "$BUILD_DIR/classes.dex")

echo "[5/5] Aligning (16 KB) & signing with AOSP testkey (V1/V2/V3)..."
"$BUILD_TOOLS/zipalign" -f -P 16 4 "$BUILD_DIR/unsigned.apk" "$BUILD_DIR/aligned.apk"
java -Xmx1024M -jar "$BUILD_TOOLS/lib/apksigner.jar" sign \
  --key "$KEY_PK8" \
  --cert "$KEY_CERT" \
  --min-sdk-version 21 \
  --v1-signing-enabled true \
  --v2-signing-enabled true \
  --v3-signing-enabled true \
  --v4-signing-enabled false \
  --out "$OUT_DIR/PackageInstaller.apk" \
  "$BUILD_DIR/aligned.apk"

"$BUILD_TOOLS/zipalign" -c -P 16 4 "$OUT_DIR/PackageInstaller.apk"
java -Xmx1024M -jar "$BUILD_TOOLS/lib/apksigner.jar" verify --min-sdk-version 21 --print-certs --verbose "$OUT_DIR/PackageInstaller.apk" | grep -E "Verified using|certificate SHA-256"
ls -lh "$OUT_DIR/PackageInstaller.apk"
sha256sum "$OUT_DIR/PackageInstaller.apk"
