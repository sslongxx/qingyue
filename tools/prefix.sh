#!/usr/bin/env bash
#
# 工具链前缀探测：所有构建 / 探针脚本共用这一份，别再各写一份默认值。
#
#   . "$HERE/tools/prefix.sh"      # 之后 PREFIX / JAVA_HOME / ANDROID_JAR / JAR28 可用
#
# 两套环境都支持：
#
#   1) Termux 派生（历史做法）：PREFIX=$HOME 风格的 usr 前缀，JDK 是 Termux 的 openjdk-17，
#      aapt2 也是 Termux 的 bionic 二进制，依赖库在 $PREFIX/lib。
#   2) proot Ubuntu（本机现状）：系统 JDK 在 /usr/lib/jvm/，aapt2 装在 /root/toolchain，
#      它的 bionic 依赖库单独放在 /root/toolchain/lib-aapt2 —— **不能**并进全局
#      LD_LIBRARY_PATH，否则 glibc 的 java 会优先加载到 bionic 的 libz/libc++ 而崩溃。
#      /root/toolchain/bin/aapt2 是个包装脚本，只给自己设库路径。
#
# 显式 export 了 PREFIX / JAVA_HOME / ANDROID_JAR / JAR28 时，以你的为准。

if [ -z "${PREFIX:-}" ]; then
  if [ -x /root/toolchain/bin/aapt2 ]; then
    PREFIX=/root/toolchain
  else
    PREFIX=/data/data/com.dsharnessmobile.shell/files/usr
  fi
fi

if [ -z "${JAVA_HOME:-}" ]; then
  for j in "$PREFIX/lib/jvm/java-17-openjdk" \
           /usr/lib/jvm/java-17-openjdk-arm64 \
           /usr/lib/jvm/java-17-openjdk; do
    if [ -x "$j/bin/javac" ]; then JAVA_HOME="$j"; break; fi
  done
fi

export PREFIX JAVA_HOME
export PATH="$JAVA_HOME/bin:$PREFIX/bin:$PATH"

# Termux 系环境把共享库放在 $PREFIX/lib；proot 这套没有这个目录，aapt2 自带库路径。
if [ -d "$PREFIX/lib" ]; then
  export LD_LIBRARY_PATH="$PREFIX/lib${LD_LIBRARY_PATH:+:$LD_LIBRARY_PATH}"
fi

ANDROID_JAR="${ANDROID_JAR:-$HOME/android-sdk/platforms/android-34/android.jar}"
JAR28="${JAR28:-$HOME/android-sdk/platforms/android-28/android.jar}"
export ANDROID_JAR JAR28
