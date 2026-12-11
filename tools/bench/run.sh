#!/usr/bin/env bash
#
# 一键跑 JVM 侧基线：生成样本（若没有）→ 编译 → 测量 → 打印表格 + 写 CSV。
#
#   bash tools/bench/run.sh [样本目录] [轮数] [csv 输出]
#
# 只编译 Bench.java 和它真正用到的两个类（EpubLoader / TxtEncoding），
# 不碰 R、不打包 dex，所以在任何装了 JDK 的机器上都能跑，不需要 Android。
# 编译期仍然要 android.jar：EpubLoader import 了 android.util.Xml，
# 但基线只调它的纯函数 htmlToText / decodeEntities，运行期不会加载框架类。
#
# 设备侧的打开耗时 / 首屏渲染 / native 堆见 tools/probe/BenchProbe.java。
set -euo pipefail

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
. "$HERE/tools/prefix.sh"

SAMPLES="${1:-$HERE/build/bench-samples}"
ROUNDS="${2:-3}"
CSV="${3:-$SAMPLES/baseline-jvm.csv}"
WORK="$HERE/build/bench"

if [ ! -d "$SAMPLES" ]; then
  echo "[bench] 样本不存在，先生成: $SAMPLES"
  python3 "$HERE/tools/bench/make_samples.py" "$SAMPLES"
fi

mkdir -p "$WORK/classes"
# 每次都全量重编：这套脚本的意义就是"数字可信"，不值得为几秒增量编译冒险
find "$WORK/classes" -name '*.class' -delete

"$JAVA_HOME/bin/javac" -encoding UTF-8 -source 8 -target 8 -nowarn \
  -classpath "$ANDROID_JAR" \
  -sourcepath "$HERE/java" \
  -d "$WORK/classes" \
  "$HERE/tools/bench/Bench.java" \
  "$HERE/java/com/QingYue/viewer/EpubLoader.java" \
  "$HERE/java/com/QingYue/viewer/TxtEncoding.java"

"$JAVA_HOME/bin/java" -cp "$WORK/classes" com.QingYue.viewer.bench.Bench "$SAMPLES" "$ROUNDS" "$CSV"
