#!/bin/bash
# MemSentinel LSPosed 模块构建脚本
set -e

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
APPDIR="$ROOT/app_lsp"
SDK="${ANDROID_SDK_ROOT:-/home/user/sdk}"
BT="${BUILD_TOOLS:-$SDK/bt/android-14}"
AJAR="${ANDROID_JAR:-$SDK/pf2/android-13/android.jar}"
JAVA_HOME="${JAVA_HOME:-/home/user/jdk17}"
XPOSED="${XPOSED_JAR:-/home/user/api82.jar}"
export PATH="$JAVA_HOME/bin:$BT:$PATH"

OUT="${OUT_DIR:-$ROOT}"
mkdir -p "$OUT"
cd "$APPDIR"

VER=$(grep -o 'android:versionName="[^"]*"' AndroidManifest.xml | head -1 | cut -d'"' -f2)
MIN=$(grep -o 'android:minSdkVersion="[0-9]*"' AndroidManifest.xml | head -1 | cut -d'"' -f2)
TGT=$(grep -o 'android:targetSdkVersion="[0-9]*"' AndroidManifest.xml | head -1 | cut -d'"' -f2)

rm -rf build gen classes dexout res.zip base.apk
mkdir -p build gen classes dexout

echo "== aapt2 compile =="
"$BT/aapt2" compile --dir res -o res.zip

echo "== aapt2 link =="
"$BT/aapt2" link -o build/base.apk \
  -I "$AJAR" \
  --manifest AndroidManifest.xml \
  --java gen \
  --min-sdk-version "$MIN" --target-sdk-version "$TGT" \
  res.zip

echo "== javac =="
find src gen -name "*.java" > build/sources.txt
"$JAVA_HOME/bin/javac" -encoding UTF-8 -source 8 -target 8 \
  -bootclasspath "$AJAR" -cp "$XPOSED" \
  -d classes @build/sources.txt

echo "== d8 =="
find classes -name "*.class" > build/classes.txt
"$BT/d8" --min-api "$MIN" --lib "$AJAR" --lib "$XPOSED" --output dexout @build/classes.txt

echo "== package =="
cp build/base.apk build/unsigned.apk
( cd dexout && zip -q -j ../build/unsigned.apk classes.dex )
# 关键：LSPosed 通过 assets/xposed_init 找入口类。
# aapt2 link 只打包 res 与 manifest，不会带 assets，漏掉这一步模块就永远加载不进来
# （表现为模块能勾选、能显示已启用，但钩子一个都不生效）。
( cd "$APPDIR" && zip -q -r build/unsigned.apk assets )
# 新版 LSPosed 也认 META-INF/xposed/java_init.list，一并写上，两种约定都满足
mkdir -p build/xd/META-INF/xposed
cp assets/xposed_init build/xd/META-INF/xposed/java_init.list
( cd build/xd && zip -q -r ../unsigned.apk META-INF )
unzip -l build/unsigned.apk | grep -E "xposed_init|java_init.list" || {
  echo "错误：APK 内缺少 xposed_init，模块将无法被 LSPosed 加载"; exit 1; }
"$BT/zipalign" -f -p 4 build/unsigned.apk build/aligned.apk

echo "== sign =="
KS="${KEYSTORE:-$ROOT/app/debug.keystore}"
if [ ! -f "$KS" ]; then
  echo "未找到签名库，生成临时调试签名（仅本地测试用）"
  keytool -genkeypair -v -keystore "$KS" -alias dbg \
    -keyalg RSA -keysize 2048 -validity 10950 \
    -storepass android -keypass android \
    -dname "CN=MemSentinel, OU=Dev, O=Community, L=Unknown, C=CN" >/dev/null 2>&1
fi
"$BT/apksigner" sign --ks "$KS" --ks-pass pass:android --key-pass pass:android \
  --v1-signing-enabled true --v2-signing-enabled true \
  --out "$OUT/MemSentinel_LSPatch_v$VER.apk" build/aligned.apk

ls -lh "$OUT/MemSentinel_LSPatch_v$VER.apk"
