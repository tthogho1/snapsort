#!/usr/bin/env bash
# フロー 1 本の実行前に runner が呼ぶ準備。ケース ID から端末の写真セットを決めて置き、
# 機内モードを解除しておく（前のケースの異常終了対策）。
#
# 使い方: prepare-case.sh <ケースID>      例: prepare-case.sh ST-BATCH-005
# 環境変数: ANDROID_SERIAL（既定 emulator-5554）
#
# アプリのデータ消去（clearState）と通知権限の初期化は、各フローの launchApp が行う。
set -euo pipefail

case_id="${1:?usage: prepare-case.sh <CASE_ID>}"
serial="${ANDROID_SERIAL:-emulator-5554}"
here="$(cd "$(dirname "$0")" && pwd)"

case "$case_id" in
  ST-LAUNCH-*|IT-MI-*) dataset=empty ;;   # 写真は使わない
  ST-SET-*)            dataset=empty ;;   # フォルダだけあればよい（送信しない）
  ST-CAM-011)          dataset=sixty ;;   # 60 枚の複製写真（一括処理中の撮影）
  ST-CAM-*)            dataset=empty ;;   # 空のフォルダ（撮影した写真だけが入る）
  ST-BATCH-005|ST-BATCH-015|ST-BATCH-017|ST-BATCH-018) dataset=sixty ;;
  ST-BATCH-006)        dataset=tree ;;
  ST-BATCH-007)        dataset=broken ;;
  ST-BATCH-001|ST-BATCH-008|ST-BATCH-011|ST-BATCH-012|ST-BATCH-014|ST-BATCH-019|ST-BATCH-020|ST-BATCH-021)
                       dataset=three ;;
  *) echo "unknown case id: $case_id" >&2; exit 2 ;;
esac

adb -s "$serial" get-state >/dev/null || { echo "no device: $serial" >&2; exit 3; }
adb -s "$serial" shell pm list packages com.snapsort | grep -q 'package:com.snapsort$' \
  || { echo "com.snapsort is not installed (install the debug build first)" >&2; exit 3; }

# 機内モードを確実に解除（Android 11+）
adb -s "$serial" shell cmd connectivity airplane-mode disable >/dev/null 2>&1 || true

"$here/push-photos.sh" "$dataset"
