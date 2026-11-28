#!/usr/bin/env bash
# PayPay消音 - JVM 単体テストの実行
# MuteLogic など Android API に触れない純粋ロジックだけを kotlinc で
# コンパイルし、JVM 上で実行する。Android SDK は不要。
set -euo pipefail
cd "$(dirname "$0")/.."

export JAVA_HOME="${JAVA_HOME:-$HOME/workspace/tools/jdk-21}"
export PATH="$JAVA_HOME/bin:$PATH"

# Kotlin コンパイラの解決: KOTLINC 環境変数 → この VM の固定配置 → PATH の順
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

OUT_DIR=build/test-classes
mkdir -p "$OUT_DIR"
"$KOTLINC" -nowarn -d "$OUT_DIR" \
  app/src/main/java/jp/mabu/paypaymute/MuteLogic.kt \
  tests/TestMain.kt
java -cp "$OUT_DIR:$STDLIB_JAR" TestMainKt
