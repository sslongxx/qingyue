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
#   bash tools/install-toolchain.sh
# 再用本脚本确认变量。
#
PREFIX="${PREFIX:-/data/data/com.dsharnessmobile.shell/files/usr}"
JAVA_HOME="${JAVA_HOME:-$PREFIX/lib/jvm/java-17-openjdk}"
: "${HOME:=/data/data/com.dsharnessmobile.shell/files/home}"
ANDROID_HOME="${ANDROID_HOME:-$HOME/android-sdk}"
ANDROID_JAR="${ANDROID_JAR:-$ANDROID_HOME/platforms/android-34/android.jar}"
JAR28="${JAR28:-$ANDROID_HOME/platforms/android-28/android.jar}"

export PREFIX JAVA_HOME ANDROID_HOME ANDROID_JAR JAR28
export PATH="$JAVA_HOME/bin:$PREFIX/bin:$PATH"
export LD_LIBRARY_PATH="$PREFIX/lib${LD_LIBRARY_PATH:+:$LD_LIBRARY_PATH}"

echo "JAVA_HOME    = $JAVA_HOME"
echo "ANDROID_JAR  = $ANDROID_JAR"
echo "JAR28        = $JAR28"
