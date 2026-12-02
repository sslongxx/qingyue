#!/usr/bin/env bash
#
# 通用真机探针运行器：把 tools/probe/*.java 编译成 dex，用 app_process 以本应用 uid 直接运行。
# 不需要安装 App、不需要任何权限、不需要 ffmpeg。
#
# 用法：
#   bash tools/run_probe.sh <主类全名> [参数...]
#
# 例：
#   bash tools/run_probe.sh com.QingYue.viewer.probe.RenderProbe a.pdf out.png 0 1000
#   bash tools/run_probe.sh com.QingYue.viewer.probe.VideoProbe a.mp4 /out/dir 12 700
#
set -euo pipefail

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
. "$HERE/tools/prefix.sh"
WORK="$HOME/build/probe"

CLASS="${1:-}"
if [ -z "$CLASS" ]; then
  echo "用法: bash tools/run_probe.sh <主类全名> [参数...]"
  exit 1
fi
shift

# 每次都重建：工作区在 FUSE(/sdcard) 上，mtime 判定不可靠；
# 而且工作区写入对 bash 存在可见性延迟，曾因此跑到旧代码、得出错误结论。
# 重建只要十来秒，可靠性优先。
if true; then
  rm -rf "$WORK"
  mkdir -p "$WORK/src/probe" "$WORK/classes" "$WORK/dex" "$WORK/gen"
  # 先复制到 $HOME 下（工作区路径含空格，javac 的 @argfile 会按空白切分而报错）
  cp -r "$HERE/java" "$HERE/res" "$HERE/AndroidManifest.xml" "$WORK/src/"
  cp "$HERE"/tools/probe/*.java "$WORK/src/probe/"
  # 生成 R.java：探针会直接实例化 App 内的 View，需要 R
  aapt2 compile --dir "$WORK/src/res" -o "$WORK/res.zip" >/dev/null
  aapt2 link -o "$WORK/base.apk" -I "$ANDROID_JAR" \
    --manifest "$WORK/src/AndroidManifest.xml" --java "$WORK/gen" "$WORK/res.zip" >/dev/null
  find "$WORK/src/java" "$WORK/src/probe" "$WORK/gen" -name '*.java' > "$WORK/sources.txt"
  # 打印关键文件指纹，避免"跑到旧代码"这类问题再次无声发生
  echo "[probe] DocxView.java $(wc -c < "$WORK/src/java/com/QingYue/viewer/DocxView.java") bytes"
  javac -encoding UTF-8 -source 8 -target 8 -nowarn \
    -classpath "$ANDROID_JAR" \
    -d "$WORK/classes" @"$WORK/sources.txt"
  find "$WORK/classes" -name '*.class' > "$WORK/classes.txt"
  d8 --min-api 28 --lib "$ANDROID_JAR" --output "$WORK/dex" @"$WORK/classes.txt"
  cp "$WORK/dex/classes.dex" "$WORK/classes.dex"
  ( cd "$WORK" && zip -q -X probe.jar classes.dex )
  chmod 0400 "$WORK/probe.jar"   # 规避 Android 14+ 的「可写 dex 文件」限制
fi

# app_process 需要 Android 的目录约定。proot Ubuntu 这套 rootfs 里没有把 /data 挂进来，
# 不设 ANDROID_DATA 就是静默 SIGABRT（无参数跑 app_process 才会打印
# "ANDROID_DATA environment variable unset"）。指一个可写目录即可，dex 缓存写在里面。
export ANDROID_ROOT="${ANDROID_ROOT:-/system}"
export ANDROID_DATA="${ANDROID_DATA:-$HOME/android-data}"
mkdir -p "$ANDROID_DATA/dalvik-cache"

# zygote 必须继承干净的库环境
export CLASSPATH="$WORK/probe.jar"
unset LD_LIBRARY_PATH LD_PRELOAD

exec /system/bin/app_process -Xnoimage-dex2oat / "$CLASS" "$@"
