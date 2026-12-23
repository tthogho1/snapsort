#!/usr/bin/env bash
# O-06 UI language (ST-LANG-*) runner: for each case, "prepare the device -> set the app locale -> run maestro".
# The same job as run-case.sh, except the app language (APP_LOCALE) is decided per case (the spec's
# "English device" / "Japanese device"). run-case.sh hands ST-LANG-* cases over to this script.
#
# Usage: lang-run-case.sh <case ID>...        e.g. lang-run-case.sh ST-LANG-001 ST-LANG-006
#
# Locale per case (docs/tests/system/ui-language.md):
#   en-US (English device) : 001 002 003 007 008 010 011 013 014 015 017 018
#   ja-JP (Japanese device): 004 006 012 016
#   both, run twice        : 005 009   (en-US then ja-JP; the flow branches on the env var APP_LOCALE;
#                                       reports/evidence get the suffix _en-US / _ja-JP)
# Override: APP_LOCALE=<locale> lang-run-case.sh <case ID>   runs the case once with that locale only.
#
# App reset: before every maestro run, reset-app.sh does "adb shell pm clear com.snapsort" and then
#   set-app-locale.sh <locale>. No flow uses launchApp clearState (it runs pm clear, which also wipes the
#   per-app locale). ST-LANG-016 needs a second data clear in the middle, so it is split in two flows:
#   flows/ST-LANG-016.yaml (English half) and parts/ST-LANG-016.part2.yaml (Japanese half), run back to back
#   with a reset in between (reports ST-LANG-016.xml and ST-LANG-016_part2.xml).
# Photo set (prepare-case.sh): 016 uses "sixty" (60 photos), 017 "threehundred" (300 photos, so the run outlasts the trip to Settings); the others "empty".
# Environment (same as run-case.sh; taken from infra/terraform output when unset):
#   REGION / BUCKET / BASE_PREFIX / POOL_ID / BAD_POOL_ID / STORAGE_ROOT / ANDROID_SERIAL
#   ST-LANG-011, 016, 017 type or save the S3 values, so they need REGION / BUCKET / BASE_PREFIX / POOL_ID.
#   For 016 / 017 use a test sub-prefix, e.g. BASE_PREFIX=<base>/st-lang-20261221-1030.
# After 015: SNAP_*.jpg (2 files) are checked and deleted here (snap-files.sh expect 2).
# After 016 / 017: remove the uploaded objects yourself (BUCKET=... BASE_PREFIX=... s3-cleanup.sh delete).
# Output: .maestro/reports/<ID>.xml (JUnit), .maestro/evidence/<ID>/ (screenshots, logs);
#         for 005 / 009: <ID>_en-US.xml, <ID>_ja-JP.xml and .maestro/evidence/<ID>/<locale>/.
# The manual cases ST-LANG-019 to 023 have no flow (unknown IDs are rejected).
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

# Locales to run a case with (space separated)
locales_for() {
  if [ -n "${APP_LOCALE:-}" ]; then echo "$APP_LOCALE"; return; fi
  case "$1" in
    ST-LANG-005|ST-LANG-009) echo "en-US ja-JP" ;;
    ST-LANG-004|ST-LANG-006|ST-LANG-012|ST-LANG-016) echo "ja-JP" ;;
    *) echo "en-US" ;;
  esac
}

# Typed values (ST-LANG-011 types region / bucket / prefix / pool) must not be changed by the soft keyboard.
# The app's FieldInput already sets autoCorrect={false}. Once, "snapsort" ended up as "snap sort of a new"
# while the keyboard covered the next field, so subflows/lang-set-field.yaml hides the keyboard after each
# input and asserts the field text equals the typed value (retrying up to 3 times): a changed value fails
# the case visibly. The emulator's keyboard settings are not touched.

mkdir -p .maestro/reports
status=0
for id in "$@"; do
  flow=".maestro/flows/$id.yaml"
  [ -f "$flow" ] || { echo "no such flow: $flow" >&2; status=1; continue; }
  read -r -a locales <<<"$(locales_for "$id")"
  for loc in "${locales[@]}"; do
    if [ "${#locales[@]}" -gt 1 ]; then
      report=".maestro/reports/${id}_${loc}.xml"; evidence=".maestro/evidence/$id/$loc"
    else
      report=".maestro/reports/$id.xml"; evidence=".maestro/evidence/$id"
    fi
    "$here/prepare-case.sh" "$id" || { status=1; continue; }
    mkdir -p "$evidence"
    # pm clear -> set-app-locale (the flow's launchApp has no clearState; pm clear would wipe the app locale)
    bash "$here/reset-app.sh" "$loc"
    maestro --device "$ANDROID_SERIAL" test "$flow" "${env_args[@]}" -e "APP_LOCALE=$loc" \
      --format junit --output "$report" \
      --test-output-dir "$evidence" || status=1
    # A case that needs a data clear in the middle is split into two flows: the second half lives in
    # .maestro/parts/<ID>.part2.yaml and runs right after a reset (same locale, same photos).
    # Its report is <ID>_part2.xml, its evidence .maestro/evidence/<ID>/part2/. The case passes only if both pass.
    part2=".maestro/parts/$id.part2.yaml"
    if [ -f "$part2" ]; then
      mkdir -p "$evidence/part2"
      bash "$here/reset-app.sh" "$loc"
      maestro --device "$ANDROID_SERIAL" test "$part2" "${env_args[@]}" -e "APP_LOCALE=$loc" \
        --format junit --output "${report%.xml}_part2.xml" \
        --test-output-dir "$evidence/part2" || status=1
    fi
    # ST-LANG-015 takes two photos by hand (one per language)
    if [ "$id" = ST-LANG-015 ]; then
      "$here/snap-files.sh" expect 2 || status=1
    fi
  done
done
# Put the app language back to the default of the other runners
"$here/set-app-locale.sh" ja-JP || true
exit $status
