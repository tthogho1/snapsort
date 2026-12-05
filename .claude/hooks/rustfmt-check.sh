#!/bin/bash
# Rust ファイル編集後に rustfmt でフォーマットを検査するフック
# 差分があれば exit 2 でフィードバックを Claude に渡す（ファイルは書き換えない）

INPUT=$(cat)

# 編集されたファイルパスを取り出す
FILE_PATH=$(echo "$INPUT" | jq -r '.tool_input.file_path // empty')

# .rs ファイルでなければ何もしない
if [[ ! "$FILE_PATH" =~ \.rs$ ]] || [[ ! -f "$FILE_PATH" ]]; then
    exit 0
fi

# rustfmt が無ければ何もしない
command -v rustfmt >/dev/null 2>&1 || exit 0

FMT_OUTPUT=$(rustfmt --edition 2021 --color never --check "$FILE_PATH" 2>&1)
if [ $? -ne 0 ]; then
    echo "[rustfmt-check] Formatting issues in $FILE_PATH (run: rustfmt --edition 2021 $FILE_PATH):" >&2
    echo "$FMT_OUTPUT" | head -50 >&2
    exit 2
fi

exit 0
