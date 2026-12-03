#!/usr/bin/env bash
# =============================================================
# iQOO GT 独立 APK —— 命令行手工打包（无需 Gradle / Android Studio）
# 依赖：JDK 11+、Android SDK build-tools 34、platform android-34
# 产物：build/iqoo_gt_app_v1.0.0.apk（已 zipalign + debug 签名）
# =============================================================
set -euo pipefail

HERE="$(cd "$(dirname "$0")" && pwd)"
APP="$HERE/app/src/main"
BUILD="$HERE/build"

ANDROID_HOME="${ANDROID_HOME:-/home/user/.android-sdk}"
BT="$ANDROID_HOME/build-tools/34.0.0"
ANDROID_JAR="$ANDROID_HOME/platforms/android-34/android.jar"
VERSION_NAME="1.0.0"
VERSION_CODE="10000"
OUT="$HERE/iqoo_gt_app_v${VERSION_NAME}.apk"

for t in "$BT/aapt2" "$BT/d8" "$BT/zipalign" "$BT/apksigner"; do
  [ -x "$t" ] || { echo "缺少构建工具：$t"; exit 1; }
done
for t in javac keytool java; do
  command -v "$t" >/dev/null 2>&1 || { echo "缺少 JDK 工具：$t"; exit 1; }
done
[ -f "$ANDROID_JAR" ] || { echo "缺少 android.jar：$ANDROID_JAR"; exit 1; }
export PATH="$BT:$PATH"

rm -rf "$BUILD"
mkdir -p "$BUILD/gen" "$BUILD/classes" "$BUILD/dex"

echo "==> 1/6 编译资源"
"$BT/aapt2" compile --dir "$APP/res" -o "$BUILD/res.zip"

echo "==> 2/6 链接资源 + 打包 assets/Manifest"
"$BT/aapt2" link \
  -I "$ANDROID_JAR" \
  --manifest "$APP/AndroidManifest.xml" \
  -A "$APP/assets" \
  --java "$BUILD/gen" \
  -o "$BUILD/base.apk" \
  "$BUILD/res.zip"

echo "==> 3/6 编译 Java"
JAVA_FILES=$(find "$APP/java" "$BUILD/gen" -name '*.java')
javac -source 11 -target 11 -encoding UTF-8 \
  -cp "$ANDROID_JAR" -d "$BUILD/classes" $JAVA_FILES

echo "==> 4/8 转 dex"
"$BT/d8" --lib "$ANDROID_JAR" --output "$BUILD/dex" \
  $(find "$BUILD/classes" -name '*.class')

echo "==> 5/6 塞入 dex + 对齐"
( cd "$BUILD/dex" && zip -u -q "$BUILD/base.apk" classes.dex )
"$BT/zipalign" -f 4 "$BUILD/base.apk" "$BUILD/aligned.apk"

echo "==> 6/6 签名"
KS="$HERE/debug.keystore"
if [ ! -f "$KS" ]; then
  keytool -genkeypair -v -keystore "$KS" -alias androiddebugkey \
    -keyalg RSA -keysize 2048 -validity 10000 \
    -storepass android -keypass android \
    -dname "CN=Android Debug,O=Android,C=US" >/dev/null 2>&1
fi
"$BT/apksigner" sign --ks "$KS" --ks-pass pass:android \
  --key-pass pass:android --out "$OUT" "$BUILD/aligned.apk"

echo "==> 完成：$OUT"
"$BT/apksigner" verify --print-certs "$OUT" >/dev/null && echo "签名校验通过"
ls -lh "$OUT"
