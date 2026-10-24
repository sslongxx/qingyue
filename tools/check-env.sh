#!/usr/bin/env bash
#
# 构建环境自检：一条命令回答「这台手机现在还能编/能探针吗」。
#
#   bash tools/check-env.sh
#
# 只读检查，不改任何东西。缺什么会明确指出来，并按 install-toolchain.sh 的约定报路径。
#
set -u

PREFIX="${PREFIX:-/data/data/com.dsharnessmobile.shell/files/usr}"
JAVA_HOME="${JAVA_HOME:-$PREFIX/lib/jvm/java-17-openjdk}"
: "${HOME:=/data/data/com.dsharnessmobile.shell/files/home}"
SDK="${SDK:-$HOME/android-sdk}"

export JAVA_HOME
export PATH="$JAVA_HOME/bin:$PREFIX/bin:$PATH"
export LD_LIBRARY_PATH="$PREFIX/lib${LD_LIBRARY_PATH:+:$LD_LIBRARY_PATH}"

fail=0

probe_tool() {
  local name="$1" ver_cmd="$2"
  printf '  %-12s ' "$name"
  if ! command -v "$name" >/dev/null 2>&1; then
    echo "缺失"; fail=1; return
  fi
  local out
  out=$(eval "$ver_cmd" 2>&1 | head -1)
  echo "${out:-ok}"
}

echo "== 工具链 =="
probe_tool java      "java -version"
probe_tool javac     "javac -version"
probe_tool keytool   "keytool -help"
probe_tool aapt2     "aapt2 version"
probe_tool d8        "d8 --version"
probe_tool apksigner "apksigner --version"
probe_tool python3   "python3 --version"
probe_tool zip       "zip -v"

echo "== android.jar =="
for jar in "$SDK/platforms/android-34/android.jar" "$SDK/platforms/android-28/android.jar"; do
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
echo "$(getprop ro.build.version.release 2>/dev/null) / API $(getprop ro.build.version.sdk 2>/dev/null)"

echo
if [ "$fail" = "0" ]; then
  echo "✅ 环境完整：build.sh / run_probe.sh / api28_compat_check.sh 都能跑。"
else
  echo "❌ 有缺失项。重建环境： bash tools/install-toolchain.sh"
  exit 1
fi
