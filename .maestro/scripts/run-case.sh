#!/usr/bin/env bash
# 1 ケースずつ「端末の準備 → maestro 実行」を行う runner 用ラッパー。
#
# 使い方: run-case.sh <ケースID>...        例: run-case.sh ST-SET-011 ST-BATCH-001
# 環境変数（未設定なら infra/terraform の output から取る。アカウント ID 等はリポジトリに書かない）:
#   REGION       ← terraform output aws_region
#   BUCKET       ← terraform output bucket
#   BASE_PREFIX  ← terraform output base_prefix（実行ごとのサブプレフィックスを付けてもよい）
#   POOL_ID      ← terraform output identity_pool_id
#   BAD_POOL_ID  未設定なら "<REGION>:00000000-0000-0000-0000-000000000000"（形式は正しく実在しない ID）
#   STORAGE_ROOT 任意。フォルダ選択画面の内部ストレージのルート名（正規表現）。AVD の系統で変わる場合に指定
#   ANDROID_SERIAL 既定 emulator-5554
# 出力: .maestro/reports/<ケースID>.xml（JUnit）、.maestro/evidence/<ケースID>/（スクリーンショット・ログ）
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
  "$here/prepare-case.sh" "$id"
  mkdir -p ".maestro/evidence/$id"
  maestro --device "$ANDROID_SERIAL" test "$flow" "${env_args[@]}" \
    --format junit --output ".maestro/reports/$id.xml" \
    --test-output-dir ".maestro/evidence/$id" || status=1
  # カメラのケース: 撮影したファイルの確認（仕様書の adb shell ls）と後始末。確認した枚数はケースごとに固定
  case "$id" in
    ST-CAM-004|ST-CAM-005|ST-CAM-011|ST-CAM-013|ST-CAM-017|ST-CAM-022) snaps=1 ;;
    ST-CAM-016|ST-CAM-008|ST-CAM-023) snaps=2 ;;
    ST-CAM-006) snaps=3 ;;
    ST-CAM-*) snaps=0 ;;
    *) snaps= ;;
  esac
  if [ -n "$snaps" ]; then
    "$here/snap-files.sh" expect "$snaps" || status=1
  fi
done
exit $status
