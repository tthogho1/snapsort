#!/usr/bin/env bash
# フロー 1 本の実行直前に runner が呼ぶ「アプリの初期化 + 表示言語の固定」。
# run-case.sh / auto-run-case.sh / lang-run-case.sh の 3 つの runner がここを通る。
#
# なぜ runner が行うか: 以前は各フローの launchApp: { clearState: true } がデータを消していたが、
#   clearState は `pm clear` を実行するため、set-app-locale.sh が設定したアプリ単位の言語（per-app locale）も
#   一緒に消え、フローはエミュレータの言語（英語）で動いてしまった。そこで、
#   「pm clear → set-app-locale」の順に runner が行い、フローの launchApp は clearState を持たない。
#
# 使い方: reset-app.sh [locale]       例: reset-app.sh en-US   （既定 ja-JP）
# 環境変数: ANDROID_SERIAL（既定 emulator-5554）
# 備考: pm clear は実行時権限（カメラ・通知など）も取り消す。launchApp は permissions を指定しなければ
#   Maestro が全許可にし、permissions: { all: unset } を指定したフローは「未決定」のまま起動するので、
#   以前の clearState: true と同じ状態になる。
set -euo pipefail

locale="${1:-ja-JP}"
serial="${ANDROID_SERIAL:-emulator-5554}"
here="$(cd "$(dirname "$0")" && pwd)"

out="$(adb -s "$serial" shell pm clear com.snapsort | tr -d '\r')"
echo "pm clear com.snapsort: $out"
echo "$out" | grep -q Success || { echo "pm clear failed (is com.snapsort installed?)" >&2; exit 3; }

# 必ず pm clear の後（pm clear が per-app locale を消すため）
"$here/set-app-locale.sh" "$locale"

# 入力方式を Latin のみにする（ja-JP のアプリ言語で Gboard が日本語モードになり、inputText が仮名になるのを防ぐ。
# set-latin-ime.sh は使えないときも警告だけで続行する）
bash "$here/set-latin-ime.sh" || true
