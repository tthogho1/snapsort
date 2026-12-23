#!/usr/bin/env bash
# Switches the emulator to a Latin-only input method before a flow (reset-app.sh calls this, so
# run-case.sh / auto-run-case.sh / lang-run-case.sh all benefit).
#
# Why: with the app locale ja-JP, Gboard starts in Japanese (kana) mode, so `inputText: cat` ends up
#   as kana ("かｔ") in the field (ST-AUTO-003). The app is not changed; the test runner fixes the input method.
# How (first one available wins; each step is idempotent and only warns on failure):
#   1. AOSP Latin IME com.android.inputmethod.latin/.LatinIME, if `adb shell ime list -a -s` lists it:
#        ime enable <id>; ime set <id>
#   2. Otherwise (e.g. Google Play images ship only Gboard, whose subtypes cannot be switched from adb
#      alone) we only warn and continue with the current input method.
# Nothing is restored afterwards (the emulator is test-only).
#
# Usage: set-latin-ime.sh        Environment: ANDROID_SERIAL (default emulator-5554)
set -uo pipefail

serial="${ANDROID_SERIAL:-emulator-5554}"
aosp="com.android.inputmethod.latin/.LatinIME"

list="$(adb -s "$serial" shell ime list -a -s 2>/dev/null | tr -d '\r')" || list=""
if echo "$list" | grep -qx "$aosp"; then
  adb -s "$serial" shell ime enable "$aosp" >/dev/null 2>&1 || echo "warning: ime enable $aosp failed" >&2
  adb -s "$serial" shell ime set "$aosp" >/dev/null 2>&1 || echo "warning: ime set $aosp failed" >&2
  echo "input method: $aosp"
else
  echo "warning: $aosp is not installed (ime list -a -s); keeping the current input method." >&2
  echo "warning: with the ja-JP app locale Gboard may type kana for inputText (ST-AUTO-003)." >&2
fi
exit 0
