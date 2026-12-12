#!/usr/bin/env bash
# 検証用バケットの、テスト実行用プレフィックス配下のオブジェクトを一覧／削除する（運用者の権限の AWS CLI）。
# フローは S3 を確認・削除しない（送信するだけ）。S3 の確認と後始末は runner がこのスクリプトで行う。
#
# 使い方:
#   BUCKET=... BASE_PREFIX=... s3-cleanup.sh list   [RUN_SUBPREFIX]
#   BUCKET=... BASE_PREFIX=... s3-cleanup.sh delete [RUN_SUBPREFIX]
#
# 対象は s3://$BUCKET/$BASE_PREFIX/[$RUN_SUBPREFIX/]。RUN_SUBPREFIX を省くとベースフォルダ全体。
# 実行ごとのサブプレフィックスを使う場合は、フローへ -e BASE_PREFIX="<base>/<run>" と渡し
# （ベースフォルダの形式に反しない: 先頭末尾の「/」なし）、ここでは BASE_PREFIX=<base> と RUN_SUBPREFIX=<run> を渡す。
# ST-BATCH-014 は別の接頭辞 not-allowed への書き込みが拒否されることを確認するので、
# 確認時は NOT_ALLOWED=1 を付けると s3://$BUCKET/not-allowed/ も一覧する（削除はしない）。
# 値はすべて環境変数／引数で受け取る。アカウント ID・実際の値をこのファイルに書かない。
set -euo pipefail

mode="${1:?usage: s3-cleanup.sh <list|delete> [RUN_SUBPREFIX]}"
sub="${2:-${RUN_SUBPREFIX:-}}"
: "${BUCKET:?BUCKET is required}"
: "${BASE_PREFIX:?BASE_PREFIX is required}"

# 安全確認: 空・先頭末尾の「/」・「..」を拒否（バケット全体や上位を消さない）
for v in "$BASE_PREFIX" "$sub"; do
  case "$v" in
    /*|*/|*..*) echo "refusing unsafe prefix: '$v'" >&2; exit 2 ;;
  esac
done

target="s3://$BUCKET/$BASE_PREFIX/"
[ -n "$sub" ] && target="${target}${sub}/"

case "$mode" in
  list)
    aws s3 ls "$target" --recursive || true
    if [ "${NOT_ALLOWED:-0}" = 1 ]; then
      echo "--- s3://$BUCKET/not-allowed/ (must be empty)"
      aws s3 ls "s3://$BUCKET/not-allowed/" --recursive || true
    fi
    ;;
  delete)
    echo "deleting $target"
    aws s3 rm "$target" --recursive
    ;;
  *) echo "mode must be list or delete" >&2; exit 2 ;;
esac
