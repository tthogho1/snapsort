#!/usr/bin/env bash
# 自動撮影（ST-AUTO-*）用の runner。run-case.sh / prepare-case.sh の作法に合わせ、
# 「端末の準備 → maestro 実行 → 撮影した写真の枚数確認と後始末」を 1 ケースずつ行う。
# （run-case.sh / prepare-case.sh は ST-AUTO を知らないため、このスクリプトで代わりに行う。）
#
# 使い方: auto-run-case.sh <ケースID>...        例: auto-run-case.sh ST-AUTO-008 ST-AUTO-009
# 環境変数: run-case.sh と同じ（REGION / BUCKET / BASE_PREFIX / POOL_ID / BAD_POOL_ID / STORAGE_ROOT / ANDROID_SERIAL / APP_LOCALE）。
#   未設定なら infra/terraform の output から取る。しきい値の保存に設定の検証を通す必要があるため、
#   S3 の値が要るケース（005/008/009/011/012/015/017/019/021）でも、全ケースへ同じ値を渡す。
# アプリの初期化: 各フローの直前に reset-app.sh（adb shell pm clear com.snapsort → set-app-locale.sh）を行う。
#   フローの launchApp は clearState を使わない（pm clear がアプリ単位の言語を消すため）。
# 出力: .maestro/reports/<ケースID>.xml（JUnit）、.maestro/evidence/<ケースID>/（スクリーンショット・ログ）
# 写真の枚数: フローは端末のファイルを見られないため、フローの後に snap-files.sh expect <N> で確認し、消す。
#   仕様書の「写真の枚数を数える」のうち、フロー中の途中の枚数は、メッセージの有無で代えている（各フローの冒頭に注記）。
# S3 の後始末（ST-AUTO-019/021）: BUCKET=... BASE_PREFIX=... s3-cleanup.sh delete を実行者が行う。
set -euo pipefail

root="$(cd "$(dirname "$0")/../.." && pwd)"
here="$root/.maestro/scripts"
cd "$root"

tf() { terraform -chdir=infra/terraform output -raw "$1"; }
: "${REGION:=$(tf aws_region)}"
: "${BUCKET:=$(tf bucket)}"
: "${BASE_PREFIX:=$(tf base_prefix)}"
: "${POOL_ID:=$(tf identity_pool_id)}"
: "${BAD_POOL_ID:=${REGION}:00000000-0000-0000-0000-000000000000}"
: "${ANDROID_SERIAL:=emulator-5554}"
export ANDROID_SERIAL

env_args=(-e "REGION=$REGION" -e "BUCKET=$BUCKET" -e "BASE_PREFIX=$BASE_PREFIX"
          -e "POOL_ID=$POOL_ID" -e "BAD_POOL_ID=$BAD_POOL_ID")
[ -n "${STORAGE_ROOT:-}" ] && env_args+=(-e "STORAGE_ROOT=$STORAGE_ROOT")

mkdir -p .maestro/reports
status=0
for id in "$@"; do
  flow=".maestro/flows/$id.yaml"
  [ -f "$flow" ] || { echo "no such flow: $flow" >&2; status=1; continue; }

  # ケースごとの写真セットと、フロー後に確認する SNAP_*.jpg の枚数
  case "$id" in
    ST-AUTO-021) dataset=sixty; snaps=1 ;;
    ST-AUTO-008|ST-AUTO-009|ST-AUTO-012) dataset=empty; snaps=1 ;;
    ST-AUTO-014|ST-AUTO-015|ST-AUTO-019) dataset=empty; snaps=2 ;;
    ST-AUTO-017) dataset=empty; snaps=3 ;;
    ST-AUTO-001|ST-AUTO-002|ST-AUTO-003|ST-AUTO-004|ST-AUTO-005|ST-AUTO-006|ST-AUTO-007|ST-AUTO-011|ST-AUTO-016|ST-AUTO-024)
      dataset=empty; snaps=0 ;;
    *) echo "unknown case id: $id" >&2; status=1; continue ;;
  esac

  adb -s "$ANDROID_SERIAL" get-state >/dev/null || { echo "no device: $ANDROID_SERIAL" >&2; exit 3; }
  adb -s "$ANDROID_SERIAL" shell pm list packages com.snapsort | grep -q 'package:com.snapsort$' \
    || { echo "com.snapsort is not installed (install the debug build first)" >&2; exit 3; }
  adb -s "$ANDROID_SERIAL" shell cmd connectivity airplane-mode disable >/dev/null 2>&1 || true
  "$here/push-photos.sh" "$dataset"

  mkdir -p ".maestro/evidence/$id"
  # アプリのデータ消去（pm clear）→ 表示言語の固定の順（フローの launchApp は clearState を持たない）
  bash "$here/reset-app.sh" "${APP_LOCALE:-ja-JP}"
  maestro --device "$ANDROID_SERIAL" test "$flow" "${env_args[@]}" \
    --format junit --output ".maestro/reports/$id.xml" \
    --test-output-dir ".maestro/evidence/$id" || status=1
  "$here/snap-files.sh" expect "$snaps" || status=1
done
exit $status
