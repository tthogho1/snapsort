#!/usr/bin/env bash
# Maestro では adb push ができないため、フロー実行の前に runner が呼ぶ端末側の準備。
#
# 使い方: push-photos.sh <dataset>
#   empty   : snapsort-test / snapsort-test2 を空で作る（写真なし）
#   three   : bus.jpg / people.jpg / plain.png の 3 枚（期待ラベル bus / person / unknown）
#   sixty   : 3 種を名前を変えて 60 枚（copy_001.* 〜。bus / person / plain を 20 枚ずつ）
#   threehundred : 3 種を名前を変えて 300 枚（copy_001.* 〜。bus / person / plain を 100 枚ずつ。ST-LANG-017 用）
#   tree    : three + memo.txt（画像でない）+ sub/（サブフォルダに写真 1 枚）
#   broken  : three + broken.jpg（画像として読めない）
#
# どのデータセットでも、毎回 /sdcard/Pictures/snapsort-test と snapsort-test2 を作り直す
# （前回の内容を持ち越さない）。snapsort-test2 は常に空（ST-SET-005 用）。
#
# 元画像: android/app/src/androidTest/assets/images/{bus,person,empty}.jpg
#   person.jpg → people.jpg、empty.jpg → plain.png（macOS の sips、なければ ImageMagick で PNG へ変換。
#   どちらも無ければ JPEG の中身のまま plain.png という名前で置く）。
# 環境変数: ANDROID_SERIAL（既定 emulator-5554）。
set -euo pipefail

dataset="${1:?usage: push-photos.sh <empty|three|sixty|threehundred|tree|broken>}"
serial="${ANDROID_SERIAL:-emulator-5554}"
adb_() { adb -s "$serial" "$@"; }

root="$(cd "$(dirname "$0")/../.." && pwd)"
img="$root/android/app/src/androidTest/assets/images"
dev1=/sdcard/Pictures/snapsort-test
dev2=/sdcard/Pictures/snapsort-test2

for f in bus.jpg person.jpg empty.jpg; do
  [ -f "$img/$f" ] || { echo "missing test image: $img/$f" >&2; exit 2; }
done

work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT
stage="$work/stage"
mkdir -p "$stage"

# plain.png（物体なし → unknown）を用意する
if command -v sips >/dev/null 2>&1; then
  sips -s format png "$img/empty.jpg" --out "$work/plain.png" >/dev/null
elif command -v convert >/dev/null 2>&1; then
  convert "$img/empty.jpg" "$work/plain.png"
else
  echo "warn: no PNG converter (sips/convert); plain.png keeps JPEG bytes" >&2
  cp "$img/empty.jpg" "$work/plain.png"
fi

add_three() {
  cp "$img/bus.jpg" "$stage/bus.jpg"
  cp "$img/person.jpg" "$stage/people.jpg"
  cp "$work/plain.png" "$stage/plain.png"
}

case "$dataset" in
  empty) ;;
  three) add_three ;;
  sixty)
    for i in $(seq 1 60); do
      n="$(printf '%03d' "$i")"
      case $((i % 3)) in
        1) cp "$img/bus.jpg" "$stage/copy_$n.jpg" ;;
        2) cp "$img/person.jpg" "$stage/copy_$n.jpg" ;;
        0) cp "$work/plain.png" "$stage/copy_$n.png" ;;
      esac
    done
    ;;
  threehundred)
    for i in $(seq 1 300); do
      n="$(printf '%03d' "$i")"
      case $((i % 3)) in
        1) cp "$img/bus.jpg" "$stage/copy_$n.jpg" ;;
        2) cp "$img/person.jpg" "$stage/copy_$n.jpg" ;;
        0) cp "$work/plain.png" "$stage/copy_$n.png" ;;
      esac
    done
    ;;
  tree)
    add_three
    echo "memo (not an image)" > "$stage/memo.txt"
    mkdir -p "$stage/sub"
    cp "$img/bus.jpg" "$stage/sub/sub_bus.jpg"
    ;;
  broken)
    add_three
    echo "this is not an image" > "$stage/broken.jpg"
    ;;
  *) echo "unknown dataset: $dataset" >&2; exit 2 ;;
esac

adb_ get-state >/dev/null
adb_ shell rm -rf "$dev1" "$dev2"
adb_ shell mkdir -p "$dev1" "$dev2"
if [ -n "$(ls -A "$stage")" ]; then
  adb_ push "$stage/." "$dev1/" >/dev/null
fi

# メディアスキャン（フォルダ選択画面に反映させる。失敗しても続行）
for f in "$stage"/*; do
  [ -f "$f" ] || continue
  adb_ shell am broadcast -a android.intent.action.MEDIA_SCANNER_SCAN_FILE \
    -d "file://$dev1/$(basename "$f")" >/dev/null 2>&1 || true
done

echo "pushed dataset '$dataset' to $dev1 ($(adb_ shell "ls $dev1 | wc -l" | tr -d '\r') entries)"
