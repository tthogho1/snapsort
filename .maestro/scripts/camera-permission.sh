#!/usr/bin/env bash
# カメラ権限の状態を adb で作る（フローの外で権限を変えたいとき用）。
# 通常のフローは launchApp の permissions（既定の全許可 / all: unset）で足りるため、runner は使わなくてよい。
#
# 使い方: camera-permission.sh <grant|revoke|status>
# 環境変数: ANDROID_SERIAL（既定 emulator-5554）
set -euo pipefail
serial="${ANDROID_SERIAL:-emulator-5554}"
pkg=com.snapsort
perm=android.permission.CAMERA

case "${1:?usage: camera-permission.sh <grant|revoke|status>}" in
  grant)  adb -s "$serial" shell pm grant "$pkg" "$perm" ;;
  revoke) adb -s "$serial" shell pm revoke "$pkg" "$perm" ;;
  status) adb -s "$serial" shell dumpsys package "$pkg" | grep -E "$perm" ;;
  *) echo "mode must be grant, revoke or status" >&2; exit 2 ;;
esac
