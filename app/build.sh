#!/bin/bash
# MemSentinel 主程序构建脚本（不依赖 Gradle，纯 aapt2 + javac + d8）
# 依赖：Android SDK build-tools、android.jar、JDK 8/17
# 可用环境变量覆盖：ANDROID_SDK_ROOT / BUILD_TOOLS / ANDROID_JAR / JAVA_HOME
set -e

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
APP="$ROOT/app"
SDK="${ANDROID_SDK_ROOT:-/home/user/sdk}"
BT="${BUILD_TOOLS:-$SDK/bt/android-14}"
AJAR="${ANDROID_JAR:-$SDK/pf2/android-13/android.jar}"
JAVA_HOME="${JAVA_HOME:-/home/user/jdk17}"
export PATH="$JAVA_HOME/bin:$BT:$PATH"

OUT="${OUT_DIR:-$ROOT}"
mkdir -p "$OUT"
cd "$APP"

# 版本号从 Manifest 读取，避免脚本与清单不同步
VER=$(grep -o 'android:versionName="[^"]*"' AndroidManifest.xml | head -1 | cut -d'"' -f2)
MIN=$(grep -o 'android:minSdkVersion="[0-9]*"' AndroidManifest.xml | head -1 | cut -d'"' -f2)
TGT=$(grep -o 'android:targetSdkVersion="[0-9]*"' AndroidManifest.xml | head -1 | cut -d'"' -f2)

rm -rf build gen classes dexout res.zip base.apk
mkdir -p build gen classes dexout

echo "== aapt2 compile =="
"$BT/aapt2" compile --dir res -o res.zip

echo "== aapt2 link (min=$MIN target=$TGT) =="
"$BT/aapt2" link -o build/base.apk \
  -I "$AJAR" \
  --manifest AndroidManifest.xml \
  --java gen \
  --min-sdk-version "$MIN" --target-sdk-version "$TGT" \
  res.zip

echo "== javac =="
find src gen -name "*.java" > build/sources.txt
"$JAVA_HOME/bin/javac" -encoding UTF-8 -source 8 -target 8 -bootclasspath "$AJAR" \
  -d classes @build/sources.txt

echo "== d8 =="
find classes -name "*.class" > build/classes.txt
"$BT/d8" --min-api "$MIN" --lib "$AJAR" --output dexout @build/classes.txt

echo "== package =="
cp build/base.apk build/unsigned.apk
( cd dexout && zip -q -j ../build/unsigned.apk classes.dex )
"$BT/zipalign" -f -p 4 build/unsigned.apk build/aligned.apk

echo "== sign =="
KS="${KEYSTORE:-$APP/debug.keystore}"
if [ ! -f "$KS" ]; then
  echo "未找到签名库，生成临时调试签名（仅本地测试用，勿用于发布）"
  keytool -genkeypair -v -keystore "$KS" -alias dbg \
    -keyalg RSA -keysize 2048 -validity 10950 \
    -storepass android -keypass android \
    -dname "CN=MemSentinel, OU=Dev, O=Community, L=Unknown, C=CN" >/dev/null 2>&1
fi
"$BT/apksigner" sign --ks "$KS" --ks-pass pass:android --key-pass pass:android \
  --v1-signing-enabled true --v2-signing-enabled true \
  --out "$OUT/MemSentinel_v$VER.apk" build/aligned.apk

"$BT/apksigner" verify --print-certs "$OUT/MemSentinel_v$VER.apk" | head -3
ls -lh "$OUT/MemSentinel_v$VER.apk"
