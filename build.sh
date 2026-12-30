#!/usr/bin/env bash
set -euo pipefail

ROOT="$(cd "$(dirname "$0")" && pwd)"
SDK="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
if [[ -z "$SDK" ]]; then
  echo "请设置 ANDROID_HOME 或 ANDROID_SDK_ROOT" >&2
  exit 1
fi

BUILD_TOOLS="$SDK/build-tools/28.0.3"
ANDROID_JAR="$SDK/platforms/android-28/android.jar"
if [[ ! -f "$ANDROID_JAR" ]]; then
  echo "找不到 android.jar：$ANDROID_JAR" >&2
  exit 1
fi
if [[ ! -x "$BUILD_TOOLS/aapt" ]]; then
  echo "找不到 build-tools 28.0.3：$BUILD_TOOLS" >&2
  exit 1
fi

VERSION="$(sed -n 's/.*android:versionName="\([^"]*\)".*/\1/p' "$ROOT/app/src/main/AndroidManifest.xml" | head -n 1)"
if [[ -z "$VERSION" ]]; then
  VERSION="dev"
fi

WORK="$(mktemp -d)"
GEN="$WORK/gen"
OBJ="$WORK/obj"
DEX="$WORK/dex"
OUT="$ROOT/out"
mkdir -p "$GEN" "$OBJ" "$DEX" "$OUT"

APP="$ROOT/app/src/main"
cleanup() { rm -rf "$WORK"; }
trap cleanup EXIT

echo "1/6 编译资源"
"$BUILD_TOOLS/aapt" package -f -m -J "$GEN" -M "$APP/AndroidManifest.xml" -S "$APP/res" -A "$APP/assets" -I "$ANDROID_JAR"

echo "2/6 编译 Java"
mapfile -t SOURCES < <(find "$APP/java" "$GEN" -name '*.java' | sort)
javac -encoding UTF-8 -source 1.8 -target 1.8 -classpath "$ANDROID_JAR" -d "$OBJ" "${SOURCES[@]}"

echo "3/6 生成 dex"
mapfile -t CLASSES < <(find "$OBJ" -name '*.class' | sort)
java -cp "$BUILD_TOOLS/lib/d8.jar" com.android.tools.r8.D8 --lib "$ANDROID_JAR" --output "$DEX" "${CLASSES[@]}"
test -f "$DEX/classes.dex"

echo "4/6 打包 APK"
UNSIGNED="$WORK/unsigned.apk"
"$BUILD_TOOLS/aapt" package -f -M "$APP/AndroidManifest.xml" -S "$APP/res" -A "$APP/assets" -I "$ANDROID_JAR" -F "$UNSIGNED"
(
  cd "$DEX"
  "$BUILD_TOOLS/aapt" add -f "$UNSIGNED" classes.dex
)

echo "5/6 对齐并签名"
ALIGNED="$WORK/aligned.apk"
"$BUILD_TOOLS/zipalign" -f 4 "$UNSIGNED" "$ALIGNED"

KS="$WORK/ci.keystore"
KS_PASS="${TALKER_KS_PASS:-ci-build}"
keytool -genkeypair -keystore "$KS" -alias talker -keyalg RSA -keysize 2048 -validity 10000 \
  -storepass "$KS_PASS" -keypass "$KS_PASS" -dname "CN=Talker CI, OU=Dev, O=Talker, C=CN" >/dev/null

SIGNED="$OUT/talker-$VERSION.apk"
java -jar "$BUILD_TOOLS/lib/apksigner.jar" sign --ks "$KS" --ks-pass "pass:$KS_PASS" --key-pass "pass:$KS_PASS" --out "$SIGNED" "$ALIGNED"
java -jar "$BUILD_TOOLS/lib/apksigner.jar" verify "$SIGNED"

echo "6/6 完成：$SIGNED"
