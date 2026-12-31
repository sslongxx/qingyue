#!/usr/bin/env bash
#
# 版本号一致性检查（CI 用）：AndroidManifest.xml / build.sh / README.md / CHANGELOG.md
# 四处必须指向同一个 versionName，manifest 与 build.sh 的 versionCode 必须一致。
#
set -euo pipefail
HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"

fail() {
  echo "❌ $*" >&2
  exit 1
}

MAN_CODE="$(sed -n 's/.*android:versionCode="\([0-9][0-9]*\)".*/\1/p' "$HERE/AndroidManifest.xml" | head -n1)"
MAN_NAME="$(sed -n 's/.*android:versionName="\([^"]*\)".*/\1/p' "$HERE/AndroidManifest.xml" | head -n1)"
BUILD_CODE="$(sed -n 's/^VERSION_CODE=\([0-9][0-9]*\).*/\1/p' "$HERE/build.sh" | head -n1)"
BUILD_NAME="$(sed -n 's/^VERSION_NAME="\([^"]*\)".*/\1/p' "$HERE/build.sh" | head -n1)"
README_NAME="$(sed -n 's/^| 最新版本 | v\([^ |]*\) |.*/\1/p' "$HERE/README.md" | head -n1)"
CHANGELOG_NAME="$(sed -n 's/^## v\([^ ]*\).*/\1/p' "$HERE/CHANGELOG.md" | head -n1)"

[ -n "$MAN_CODE" ] || fail "AndroidManifest.xml 缺少 versionCode"
[ -n "$MAN_NAME" ] || fail "AndroidManifest.xml 缺少 versionName"
[ -n "$BUILD_CODE" ] || fail "build.sh 缺少 VERSION_CODE"
[ -n "$BUILD_NAME" ] || fail "build.sh 缺少 VERSION_NAME"
[ -n "$README_NAME" ] || fail "README.md 缺少「最新版本」"
[ -n "$CHANGELOG_NAME" ] || fail "CHANGELOG.md 缺少最新版本标题"

[ "$MAN_CODE" = "$BUILD_CODE" ] || fail "versionCode 不一致：AndroidManifest=$MAN_CODE, build.sh=$BUILD_CODE"
[ "$MAN_NAME" = "$BUILD_NAME" ] || fail "versionName 不一致：AndroidManifest=$MAN_NAME, build.sh=$BUILD_NAME"
[ "$README_NAME" = "$MAN_NAME" ] || fail "README 最新版本 v$README_NAME 与 v$MAN_NAME 不一致"
[ "$CHANGELOG_NAME" = "$MAN_NAME" ] || fail "CHANGELOG 顶部版本 v$CHANGELOG_NAME 与 v$MAN_NAME 不一致"

echo "✅ 版本号一致：v$MAN_NAME (versionCode $MAN_CODE)"
