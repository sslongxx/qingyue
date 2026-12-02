#!/usr/bin/env bash
#
# 把本机的 Android 构建环境装进当前 shell：
#
#   source tools/env.sh
#
# 之后 javac / aapt2 / d8 / apksigner 直接可用，ANDROID_JAR / JAR28 也已设好。
# （build.sh / run_probe.sh / api28_compat_check.sh 自己会设这些，不 source 也能跑；
#   这个脚本是给交互式排查、手动 javac 用的。）
#
# 环境被清空（例如重装 App）后，先跑一次：
#   bash tools/check-env.sh      # 看缺什么
#   见 NOTES.md「二、构建环境」重建
# 再用本脚本确认变量。
#
HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
. "$HERE/prefix.sh"
ANDROID_HOME="${ANDROID_HOME:-$HOME/android-sdk}"
export ANDROID_HOME

echo "PREFIX       = $PREFIX"
echo "JAVA_HOME    = $JAVA_HOME"
echo "ANDROID_JAR  = $ANDROID_JAR"
echo "JAR28        = $JAR28"
