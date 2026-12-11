#!/usr/bin/env bash
#
# 纯逻辑回归（纯 JVM，不需要 Android）：改 EPUB 清洗或 TXT 解码前后，先跑这个。
#
#   bash tools/bench/run_pure.sh [样本目录]
#
# 包含两组：
#   1. EpubTextDiffProbe  旧 htmlToText（钉在探针里）vs 当前实现，逐字节比对；
#   2. TxtDecodeProbe     复用解码器 vs new String，逐块比对 + 报耗时。
# 两项都输出 *_RESULT=OK 才算过；任何一项失败，脚本以非 0 退出。
set -uo pipefail

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
. "$HERE/tools/prefix.sh"

SAMPLES="${1:-$HERE/build/bench-samples}"
WORK="$HERE/build/bench-pure"

if [ ! -d "$SAMPLES" ]; then
  echo "[pure] 样本不存在，先生成: $SAMPLES"
  python3 "$HERE/tools/bench/make_samples.py" "$SAMPLES"
fi

mkdir -p "$WORK/classes"
find "$WORK/classes" -name '*.class' -delete

"$JAVA_HOME/bin/javac" -encoding UTF-8 -source 8 -target 8 -nowarn \
  -classpath "$ANDROID_JAR" \
  -sourcepath "$HERE/java" \
  -d "$WORK/classes" \
  "$HERE/tools/probe/EpubTextDiffProbe.java" \
  "$HERE/tools/probe/TxtDecodeProbe.java" \
  "$HERE/java/com/QingYue/viewer/EpubLoader.java" \
  "$HERE/java/com/QingYue/viewer/TxtEncoding.java"

rc=0
echo "== htmlToText 差分 =="
"$JAVA_HOME/bin/java" -cp "$WORK/classes" com.QingYue.viewer.probe.EpubTextDiffProbe "$SAMPLES" || rc=1
echo
echo "== TXT 分块解码一致性 =="
"$JAVA_HOME/bin/java" -cp "$WORK/classes" com.QingYue.viewer.probe.TxtDecodeProbe "$SAMPLES" || rc=1

exit $rc
