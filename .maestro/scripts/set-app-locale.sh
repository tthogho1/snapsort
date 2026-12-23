#!/usr/bin/env bash
# Pins the app's language (Android 13+ per-app language) before a flow, so its expected text
# does not depend on the emulator's language (O-06). The flows written before O-06 check
# Japanese text, so the default is ja-JP. The language setting saved in the app is Auto after
# data clear, which follows this locale. Call this AFTER `pm clear` (pm clear wipes the per-app
# locale): the runners do both through reset-app.sh. Flows must not use launchApp clearState.
#
# Usage: set-app-locale.sh [locale]       e.g. set-app-locale.sh en-US
# Environment: ANDROID_SERIAL (default emulator-5554)
set -euo pipefail

locale="${1:-ja-JP}"
serial="${ANDROID_SERIAL:-emulator-5554}"

# The per-app language exists from Android 13 (API 33). Older devices keep the device language:
# warn instead of stopping the run.
sdk="$(adb -s "$serial" shell getprop ro.build.version.sdk | tr -d '\r')"
if [ "${sdk:-0}" -lt 33 ]; then
  echo "warning: API $sdk has no per-app language; the app follows the device language" >&2
  exit 0
fi
adb -s "$serial" shell cmd locale set-app-locales com.snapsort --locales "$locale"
