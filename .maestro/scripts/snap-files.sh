#!/usr/bin/env bash
# 撮影した写真（SNAP_*.jpg）を、端末の対象フォルダで確認・消去する。フロー実行の後に runner が呼ぶ。
# Maestro のフローは端末のファイルを見られないため、仕様書の「adb shell ls で SNAP_ の JPEG が N 枚」はここで確認する。
#
# 使い方:
#   snap-files.sh expect <N>   SNAP_*.jpg がちょうど N 枚・名前がすべて異なる・0 バイトがない ことを確認し、消す
#   snap-files.sh list         一覧を出す
#   snap-files.sh clean        SNAP_*.jpg を消す
# 環境変数: ANDROID_SERIAL（既定 emulator-5554）
set -euo pipefail

mode="${1:?usage: snap-files.sh <expect N|list|clean>}"
serial="${ANDROID_SERIAL:-emulator-5554}"
dir=/sdcard/Pictures/snapsort-test
adb_() { adb -s "$serial" "$@"; }

list() { adb_ shell "ls -l $dir/SNAP_*.jpg 2>/dev/null" | tr -d '\r' || true; }
names() { adb_ shell "ls $dir" | tr -d '\r' | grep -E '^SNAP_[0-9]{8}_[0-9]{6}(_[0-9]+)?\.jpg$' || true; }
clean() { adb_ shell "rm -f $dir/SNAP_*.jpg"; }

case "$mode" in
  list) list ;;
  clean) clean ;;
  expect)
    want="${2:?usage: snap-files.sh expect <N>}"
    n="$(names | wc -l | tr -d ' ')"
    u="$(names | sort -u | wc -l | tr -d ' ')"
    echo "SNAP files: $n (unique $u), expected $want"
    list
    empty="$(adb_ shell "find $dir -name 'SNAP_*.jpg' -size 0" | tr -d '\r' | grep -c . || true)"
    clean
    [ "$n" = "$want" ] && [ "$u" = "$want" ] && [ "$empty" = 0 ] \
      || { echo "NG: SNAP file check failed (count=$n unique=$u empty=$empty)" >&2; exit 1; }
    ;;
  *) echo "unknown mode: $mode" >&2; exit 2 ;;
esac
