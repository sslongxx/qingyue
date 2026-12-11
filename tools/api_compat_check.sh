#!/usr/bin/env bash
#
# Android API 兼容性审计（按 API 级别编译整个工程）
#
# 思路：用 android-<API> 的 android.jar 当 classpath 编译全部源码。
#   · 编译完全通过            -> 代码没有用到该 API 级别以上的任何 android.* API（最强结论）
#   · 只报「已知的、被 Build.VERSION.SDK_INT >= Build.VERSION_CODES.R 守护的
#     API 30 符号」            -> 同样通过：这些调用在低版本上永不执行
#   · 报出任何别的更高 API     -> 失败并点名
#
# 注意：java.* 来自 JDK，所以这个脚本**查不到** java.time / stream / Optional
# 这类「Android 上缺库」的问题。那道由 build.sh 的 grep 守门 + dex 扫描负责。
#
# 用法： bash tools/api_compat_check.sh <API 级别>        # 如 26、28
#        bash tools/api26_compat_check.sh                # 常用级别有包装脚本
#
set -euo pipefail

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
. "$HERE/tools/prefix.sh"

API="${1:-}"
if [ -z "$API" ]; then
  echo "用法: bash tools/api_compat_check.sh <API 级别，如 26 / 28>"
  exit 1
fi
shift || true

JAR="${JAR:-$HOME/android-sdk/platforms/android-$API/android.jar}"
JAR_LATEST="${JAR_LATEST:-$ANDROID_JAR}"
WORK="$HOME/build/api${API}check"

[ -f "$JAR" ] || { echo "缺少 android-$API/android.jar：$JAR"; exit 1; }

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
  -classpath "$JAR" \
  -d "$WORK/classes" @"$WORK/sources.txt" 2> "$WORK/javac.err"
set -e

python3 - "$WORK/javac.err" "$API" "$WORK/src/java" <<'PY'
import glob
import os
import re
import sys

path, api, srcroot = sys.argv[1], sys.argv[2], sys.argv[3]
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
    print("✅ 用 API %s 编译完全通过 —— 工程里零个 %s 以上 API" % (api, api))
    raise SystemExit(0)

print("在 API %s 下报出的错误（%d 条）：" % (api, len(errors)))
for f, ln, src in errors:
    print("  %s:%s  %s" % (f, ln, src))
print()

# 判断「这个调用有没有被 SDK_INT 守卫」：读源码，看错误行往上 5 行内有没有
# `SDK_INT >= xxx`。以前只认硬编码的 API 30 清单，换个版本号（比如 O=26）就误报，
# 而误报会训练人「看到红字就忽略脚本」，那这个脚本就白写了。
def guarded_in_source(basename, lineno, src_text):
    if any(a in src_text for a in ALLOWED):
        return True
    hits = glob.glob(os.path.join(srcroot, "**", basename), recursive=True)
    if not hits:
        return False
    try:
        sl = open(hits[0], encoding="utf-8", errors="replace").read().splitlines()
    except Exception:
        return False
    n = int(lineno)
    ctx = "\n".join(sl[max(0, n - 6):n])
    return re.search(r"SDK_INT\s*(>=|>)\s*(Build\.VERSION_CODES\.\w+|\d+)", ctx) is not None

bad = [(f, ln, src) for (f, ln, src) in errors
       if not guarded_in_source(f, ln, src)]

guarded = len(errors) - len(bad)
print("其中被 SDK_INT 守卫的调用：%d 条（不满足条件的系统版本上不会执行）" % guarded)
if not bad:
    print("✅ 通过：除上述守护调用外，没有任何未加守护的 %s 以上 API" % api)
    raise SystemExit(0)

print("❌ 发现未加守护的 %s 以上 API：" % api)
for f, ln, src in bad:
    print("  %s:%s  %s" % (f, ln, src))
raise SystemExit(1)
PY
