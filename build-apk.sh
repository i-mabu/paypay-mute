#!/usr/bin/env bash
# ============================================================
# PayPay消音 - オフラインビルド (Gradle/AGP を使わない手動パイプライン)
#
#   aapt2 (リソース + マニフェスト) → kotlinc → javac (R クラス)
#   → D8 (単体 R8) → zipalign → apksigner
#
# 依存ライブラリは kotlin-stdlib のみ。UI はプラットフォーム View のため
# AAR の解決は不要で、ネットワークも R8 jar の初回取得時以外は使わない。
#
# 使い方:
#   ./build-apk.sh           単体テスト → ビルド → デバッグ署名
#                            → dist/paypay-mute.apk
#   ./build-apk.sh release   単体テスト → ビルド → リリース署名
#                            → dist/paypay-mute-release.apk
#     リリース署名は環境変数で指定する (スクリプト内に秘密情報は書かない):
#       RELEASE_KEYSTORE / RELEASE_KEYSTORE_PASS / RELEASE_KEY_ALIAS
#       RELEASE_KEY_PASS (省略時は RELEASE_KEYSTORE_PASS と同じ)
#
# 前提: JDK 17+ / Kotlin 2.0.21 / Android SDK (platform 34, build-tools 34.0.0)
# ============================================================
set -euo pipefail
cd "$(dirname "$0")"
export LANG="${LANG:-C.UTF-8}" LC_ALL="${LC_ALL:-C.UTF-8}"

PACKAGE_NAME="jp.mabu.paypaymute"
MIN_SDK=26
TARGET_SDK=34

# ----- ツールの解決 -----
export JAVA_HOME="${JAVA_HOME:-$HOME/workspace/tools/jdk-21}"
export PATH="$JAVA_HOME/bin:$PATH" # D8 などが java を PATH から探すため
SDK_ROOT="${ANDROID_SDK_ROOT:-${ANDROID_HOME:-$HOME/workspace/tools/android/sdk}}"
BUILD_TOOLS="$SDK_ROOT/build-tools/34.0.0"
ANDROID_JAR="$SDK_ROOT/platforms/android-34/android.jar"
[ -f "$ANDROID_JAR" ] || { echo "android.jar が見つかりません: $ANDROID_JAR" >&2; exit 1; }
[ -x "$BUILD_TOOLS/aapt2" ] || { echo "aapt2 が見つかりません: $BUILD_TOOLS" >&2; exit 1; }
JAVAC="$JAVA_HOME/bin/javac"
KEYTOOL="$JAVA_HOME/bin/keytool"
command -v "$JAVAC" >/dev/null 2>&1 || JAVAC=javac
command -v "$KEYTOOL" >/dev/null 2>&1 || KEYTOOL=keytool

KOTLINC="${KOTLINC:-}"
if [ -z "$KOTLINC" ]; then
  if [ -x "$HOME/workspace/tools/kotlin/bin/kotlinc" ]; then
    KOTLINC="$HOME/workspace/tools/kotlin/bin/kotlinc"
  else
    KOTLINC="$(command -v kotlinc)"
  fi
fi
KOTLIN_HOME_DIR="$(cd "$(dirname "$KOTLINC")/.." && pwd)"
STDLIB_JAR="$KOTLIN_HOME_DIR/lib/kotlin-stdlib.jar"
[ -f "$STDLIB_JAR" ] || { echo "kotlin-stdlib.jar が見つかりません: $STDLIB_JAR" >&2; exit 1; }

# ----- ビルドモード -----
MODE="${1:-debug}"
case "$MODE" in
  debug|release) ;;
  *) echo "使い方: $0 [debug|release]" >&2; exit 1 ;;
esac

echo "[1/7] 単体テスト"
./tests/run-tests.sh

echo "[2/7] ツール確認 (D8 用の単体 R8)"
R8_JAR="tools/r8-8.7.18.jar"
if [ ! -f "$R8_JAR" ]; then
  mkdir -p tools
  echo "  R8 8.7.18 を取得します"
  curl -sfL -o "$R8_JAR" "https://dl.google.com/dl/android/maven2/com/android/tools/r8/8.7.18/r8-8.7.18.jar"
fi

BUILD_DIR=build/manual
rm -rf "$BUILD_DIR"
mkdir -p "$BUILD_DIR/gen" "$BUILD_DIR/classes" "$BUILD_DIR/dex" "$BUILD_DIR/libres"

echo "[3/7] aapt2 compile + link"
"$BUILD_TOOLS/aapt2" compile --dir app/src/main/res -o "$BUILD_DIR/libres/app.zip"
# 手動リンクではマニフェストに package 属性が要るため、一時コピーへ注入して使う
sed "s|<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\"|<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\" package=\"$PACKAGE_NAME\"|" \
  app/src/main/AndroidManifest.xml > "$BUILD_DIR/AndroidManifest.xml"
"$BUILD_TOOLS/aapt2" link -o "$BUILD_DIR/app-unsigned.apk" -I "$ANDROID_JAR" \
  --manifest "$BUILD_DIR/AndroidManifest.xml" "$BUILD_DIR/libres/app.zip" \
  --java "$BUILD_DIR/gen" --auto-add-overlay \
  --min-sdk-version "$MIN_SDK" --target-sdk-version "$TARGET_SDK"

echo "[4/7] kotlinc"
# shellcheck disable=SC2046
"$KOTLINC" -nowarn -jvm-target 17 -cp "$ANDROID_JAR" -d "$BUILD_DIR/classes" \
  $(find app/src/main/java -name '*.kt') $(find "$BUILD_DIR/gen" -name '*.java')

echo "[5/7] javac (aapt2 が生成した R クラス)"
# shellcheck disable=SC2046
"$JAVAC" --release 17 -encoding UTF-8 -cp "$ANDROID_JAR" -d "$BUILD_DIR/classes" \
  $(find "$BUILD_DIR/gen" -name '*.java')

echo "[6/7] D8 (単体 R8 8.7.18)"
# shellcheck disable=SC2046
java -Xmx2g -cp "$R8_JAR" com.android.tools.r8.D8 \
  --min-api "$MIN_SDK" --lib "$ANDROID_JAR" --output "$BUILD_DIR/dex" \
  $(find "$BUILD_DIR/classes" -name '*.class') "$STDLIB_JAR"
ls "$BUILD_DIR/dex"

echo "[7/7] パッケージ + zipalign + 署名 ($MODE)"
cp "$BUILD_DIR/app-unsigned.apk" "$BUILD_DIR/app-with-dex.apk"
( cd "$BUILD_DIR/dex" && zip -q -uj ../app-with-dex.apk classes*.dex )
"$BUILD_TOOLS/zipalign" -f -p 4 "$BUILD_DIR/app-with-dex.apk" "$BUILD_DIR/app-aligned.apk"

if [ "$MODE" = "release" ]; then
  KEYSTORE="${RELEASE_KEYSTORE:-}"
  [ -n "$KEYSTORE" ] || { echo "リリース署名には環境変数 RELEASE_KEYSTORE が必要です" >&2; exit 1; }
  [ -f "$KEYSTORE" ] || { echo "キーストアが見つかりません: $KEYSTORE" >&2; exit 1; }
  KEYSTORE_PASS="${RELEASE_KEYSTORE_PASS:-}"
  [ -n "$KEYSTORE_PASS" ] || { echo "環境変数 RELEASE_KEYSTORE_PASS が必要です" >&2; exit 1; }
  KEY_PASS="${RELEASE_KEY_PASS:-$KEYSTORE_PASS}"
  KEY_ALIAS="${RELEASE_KEY_ALIAS:-}"
  OUT_APK="dist/paypay-mute-release.apk"
else
  KEYSTORE="debug.keystore"
  KEYSTORE_PASS="android"
  KEY_PASS="android"
  KEY_ALIAS="androiddebugkey"
  if [ ! -f "$KEYSTORE" ]; then
    "$KEYTOOL" -genkeypair -keystore "$KEYSTORE" -storepass android -keypass android \
      -alias androiddebugkey -keyalg RSA -keysize 2048 -validity 10000 \
      -dname "CN=Android Debug,O=PayPayMute,C=JP" >/dev/null 2>&1
  fi
  OUT_APK="dist/paypay-mute.apk"
fi

echo "署名キーストア: $KEYSTORE"
ALIAS_ARGS=()
[ -n "$KEY_ALIAS" ] && ALIAS_ARGS=(--ks-key-alias "$KEY_ALIAS")
"$BUILD_TOOLS/apksigner" sign --ks "$KEYSTORE" \
  --ks-pass "pass:$KEYSTORE_PASS" --key-pass "pass:$KEY_PASS" "${ALIAS_ARGS[@]}" \
  --out "$BUILD_DIR/paypay-mute.apk" "$BUILD_DIR/app-aligned.apk"
"$BUILD_TOOLS/apksigner" verify --print-certs "$BUILD_DIR/paypay-mute.apk" | head -3
mkdir -p dist
cp "$BUILD_DIR/paypay-mute.apk" "$OUT_APK"
echo "OK: $OUT_APK"
