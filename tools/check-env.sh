#!/usr/bin/env bash
#
# 构建环境自检：一条命令回答「这台手机现在还能编/能探针吗」。
#
#   bash tools/check-env.sh
#
# 只读检查，不改任何东西。缺什么会明确指出来，并按 tools/prefix.sh 的约定报路径。
#
set -u

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
. "$HERE/tools/prefix.sh"

SDK="${SDK:-$HOME/android-sdk}"
fail=0

probe_tool() {
  local name="$1" ver_cmd="$2"
  printf '  %-12s ' "$name"
  if ! command -v "$name" >/dev/null 2>&1; then
    echo "缺失"; fail=1; return
  fi
  # 版本命令本身失败也算失败（例如包装脚本的 shebang 指向不存在的 sh）
  local out rc
  out=$(eval "$ver_cmd" 2>&1); rc=$?
  out=$(printf '%s\n' "$out" | head -1)
  if [ "$rc" -ne 0 ]; then
    echo "运行失败：${out:-未知错误}"; fail=1; return
  fi
  echo "${out:-ok}"
}

echo "== 环境 =="
echo "  PREFIX       $PREFIX"
echo "  JAVA_HOME    $JAVA_HOME"

echo "== 工具链 =="
probe_tool java      "java -version"
probe_tool javac     "javac -version"
probe_tool keytool   "keytool -help"
# aapt2 把版本打到 stderr，且 rc=0 才是真的能跑
probe_tool aapt2     "aapt2 version"
probe_tool d8        "d8 --version"
probe_tool apksigner "apksigner --version"
probe_tool python3   "python3 --version"
probe_tool zip       "zip -v"

echo "== android.jar =="
for jar in "$SDK/platforms/android-34/android.jar" "$SDK/platforms/android-28/android.jar" "$SDK/platforms/android-26/android.jar"; do
  printf '  %-12s ' "$(basename "$(dirname "$jar")")"
  if [ -f "$jar" ]; then
    echo "ok  ($(wc -c < "$jar") bytes)"
  else
    echo "缺失 ($jar)"; fail=1
  fi
done

echo "== 运行时 =="
printf '  %-12s ' app_process
if [ -x /system/bin/app_process ] || [ -x /system/bin/app_process64 ]; then
  echo "ok"
else
  echo "缺失"; fail=1
fi
printf '  %-12s ' sdk
rel=$(/system/bin/getprop ro.build.version.release 2>/dev/null)
api=$(/system/bin/getprop ro.build.version.sdk 2>/dev/null)
echo "${rel:-?} / API ${api:-?}"

echo
if [ "$fail" = "0" ]; then
  echo "✅ 环境完整：build.sh / run_probe.sh / api26·api28_compat_check.sh 都能跑。"
else
  echo "❌ 有缺失项。重建环境：见 NOTES.md「二、构建环境」"
  exit 1
fi
