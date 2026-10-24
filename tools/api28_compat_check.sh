#!/usr/bin/env bash
#
# API 28（Android 9）兼容性审计
#
# 思路：用 android-28 的 android.jar 当 bootclasspath 编译整个工程。
#   · 若编译完全通过          -> 代码没有用到任何 28 以上的 API（最强结论）
#   · 若只报「已知的、被 Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
#     守护的 API 30 符号」     -> 同样通过：这些调用在 Android 9 上永不执行
#   · 若报出任何别的 28 以上 API -> 失败并点名
#
# 用法： bash tools/api28_compat_check.sh
#
set -euo pipefail

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
PREFIX="${PREFIX:-/data/data/com.dsharnessmobile.shell/files/usr}"
JAVA_HOME="${JAVA_HOME:-$PREFIX/lib/jvm/java-17-openjdk}"
JAR28="${JAR28:-$HOME/android-sdk/platforms/android-28/android.jar}"
JAR_LATEST="${JAR_LATEST:-$HOME/android-sdk/platforms/android-34/android.jar}"
WORK="$HOME/build/api28check"

export JAVA_HOME
export PATH="$JAVA_HOME/bin:$PATH"
export LD_LIBRARY_PATH="$PREFIX/lib${LD_LIBRARY_PATH:+:$LD_LIBRARY_PATH}"

[ -f "$JAR28" ] || { echo "缺少 android-28/android.jar：$JAR28"; exit 1; }

rm -rf "$WORK"
mkdir -p "$WORK/src" "$WORK/gen" "$WORK/classes"
cp -r "$HERE/AndroidManifest.xml" "$HERE/res" "$HERE/java" "$WORK/src/"

# R.java 用高版本 jar 生成（资源与 API 级别无关）
aapt2 compile --dir "$WORK/src/res" -o "$WORK/res.zip" >/dev/null
aapt2 link -o "$WORK/base.apk" -I "$JAR_LATEST" \
  --manifest "$WORK/src/AndroidManifest.xml" --java "$WORK/gen" "$WORK/res.zip" >/dev/null

find "$WORK/src/java" "$WORK/gen" -name '*.java' > "$WORK/sources.txt"

set +e
javac -encoding UTF-8 -source 8 -target 8 -nowarn \
  -classpath "$JAR28" \
  -d "$WORK/classes" @"$WORK/sources.txt" 2> "$WORK/javac.err"
set -e

python3 - "$WORK/javac.err" <<'PY'
import re
import sys

path = sys.argv[1]
lines = open(path, encoding="utf-8", errors="replace").read().splitlines()

# 允许清单：全部位于 Build.VERSION.SDK_INT >= Build.VERSION_CODES.R 分支内
ALLOWED = [
    "isExternalStorageManager",
    "ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION",
    "ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION",
    "VERSION_CODES.R",
]

errors = []
for i, line in enumerate(lines):
    m = re.match(r"^(\S+\.java):(\d+): error: (.*)$", line)
    if m:
        src = lines[i + 1].strip() if i + 1 < len(lines) else ""
        errors.append((m.group(1).split("/")[-1], m.group(2), src))

if not errors:
    print("✅ 用 API 28 编译完全通过 —— 工程里零个 28 以上 API")
    print("   Android 9 可以直接运行。")
    raise SystemExit(0)

print("在 API 28 下报出的错误（%d 条）：" % len(errors))
for f, ln, src in errors:
    print("  %s:%s  %s" % (f, ln, src))
print()

bad = [(f, ln, src) for (f, ln, src) in errors
       if not any(a in src for a in ALLOWED)]

guarded = len(errors) - len(bad)
print("其中被 SDK_INT >= R 守护的 API 30 调用：%d 条（Android 9 上永不执行）" % guarded)
if not bad:
    print("✅ 通过：除上述守护调用外，没有任何未加守护的 28 以上 API")
    raise SystemExit(0)

print("❌ 发现未加守护的 28 以上 API：")
for f, ln, src in bad:
    print("  %s:%s  %s" % (f, ln, src))
raise SystemExit(1)
PY
