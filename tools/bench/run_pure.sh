#!/usr/bin/env bash
#
# 纯逻辑回归（纯 JVM，不需要 Android）：改解析 / 排版 / 存储键之前先跑这个。
#
#   bash tools/bench/run_pure.sh [样本目录]
#
# 包含十四组，全部只要 JDK（DocTypesProbe 用到 android.jar 里的 Uri 常量）：
#   1. EpubTextDiffProbe 旧 htmlToText（钉在探针里）vs 当前实现，逐字节比对；
#   2. TxtDecodeProbe    复用解码器 vs new String，逐块比对 + 报耗时；
#   3. ImageScaleProbe   图片下采样倍数的边界与溢出；
#   4. DocTypesProbe     扩展名 / MIME 判型（分享进来的文档没有扩展名时全靠它）；
#   5. DocxMarkerProbe   列表编号：字母偏移、罗马数字、多级 %1.%2. 模板；
#   6. ZipPathsProbe     zip 内部路径查找：%20 / 中文 / 前导斜杠 / 兜底；
#   7. KeysProbe         文档键摘要：稳定性、定长、10 万条无碰撞；
#   8. PdfParseProbe     PDF 对象解析 + 链接提取：xref 表 / xref stream / 对象流 /
#                        CropBox 偏移 / Rotate 旋转 / 坏文件降级；
#   9. BookmarkProbe     书签编解码：分隔符注入、坏行跳过、去重排序、超长截断；
#  10. FileScannerProbe  首页目录列举与排序：过滤、目录优先、名称/时间降序、空边界。
#  11. ZoomGeometryProbe 缩放坐标换算：缩小状态水平居中、焦点锚点、PDF 链接归一化。
#  12. SearchChaptersProbe 全文搜索与 TXT 章节：忽略大小写/偏移/截断、章节正反例、DOCX 搜索。
#  13. PdfOutlineProbe   PDF 内置大纲：UTF-16 标题、层级、Dest/GoTo/命名目标。
#  14. StorageCleanupProbe 缓存统计与清理：递归大小、清空保留目录、符号/缺失安全。
# 各项都输出 *_RESULT=OK 才算过；任何一项失败，脚本以非 0 退出。
set -uo pipefail

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
. "$HERE/tools/prefix.sh"

SAMPLES="${1:-$HERE/build/bench-samples}"
WORK="$HERE/build/bench-pure"

# 老目录里可能还没有新加的样本（比如 v2.9 的 pdf-links.pdf），缺了就重新生成一遍
if [ ! -d "$SAMPLES" ] || [ ! -f "$SAMPLES/pdf-links.pdf" ] || [ ! -f "$SAMPLES/pdf-outline.pdf" ]; then
  echo "[pure] 样本缺失，重新生成: $SAMPLES"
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
  "$HERE/tools/probe/ImageScaleProbe.java" \
  "$HERE/tools/probe/DocTypesProbe.java" \
  "$HERE/tools/probe/DocxMarkerProbe.java" \
  "$HERE/tools/probe/ZipPathsProbe.java" \
  "$HERE/tools/probe/KeysProbe.java" \
  "$HERE/tools/probe/PdfParseProbe.java" \
  "$HERE/tools/probe/BookmarkProbe.java" \
  "$HERE/tools/probe/FileScannerProbe.java" \
  "$HERE/tools/probe/ZoomGeometryProbe.java" \
  "$HERE/tools/probe/SearchChaptersProbe.java" \
  "$HERE/tools/probe/PdfOutlineProbe.java" \
  "$HERE/tools/probe/StorageCleanupProbe.java" \
  "$HERE/java/com/QingYue/viewer/EpubLoader.java" \
  "$HERE/java/com/QingYue/viewer/TxtEncoding.java" \
  "$HERE/java/com/QingYue/viewer/ImageScale.java" \
  "$HERE/java/com/QingYue/viewer/DocTypes.java" \
  "$HERE/java/com/QingYue/viewer/DocItem.java" \
  "$HERE/java/com/QingYue/viewer/DocxModel.java" \
  "$HERE/java/com/QingYue/viewer/ZipPaths.java" \
  "$HERE/java/com/QingYue/viewer/Keys.java" \
  "$HERE/java/com/QingYue/viewer/PdfObjects.java" \
  "$HERE/java/com/QingYue/viewer/PdfLinks.java" \
  "$HERE/java/com/QingYue/viewer/Bookmarks.java" \
  "$HERE/java/com/QingYue/viewer/FileScanner.java" \
  "$HERE/java/com/QingYue/viewer/ZoomGeometry.java" \
  "$HERE/java/com/QingYue/viewer/TextSearch.java" \
  "$HERE/java/com/QingYue/viewer/TxtChapters.java" \
  "$HERE/java/com/QingYue/viewer/DocxSearch.java" \
  "$HERE/java/com/QingYue/viewer/TextCompat.java" \
  "$HERE/java/com/QingYue/viewer/PdfOutline.java" \
  "$HERE/java/com/QingYue/viewer/StorageCleanup.java"

rc=0

run() {
  local label="$1"
  local main="$2"
  shift 2
  echo "== $label =="
  if ! "$JAVA_HOME/bin/java" -cp "$WORK/classes:$ANDROID_JAR" "com.QingYue.viewer.probe.$main" "$@"; then
    rc=1
  fi
  echo
}

run "htmlToText 差分"        EpubTextDiffProbe  "$SAMPLES"
run "TXT 分块解码一致性"     TxtDecodeProbe     "$SAMPLES"
run "图片下采样倍数"         ImageScaleProbe
run "文档类型判定"           DocTypesProbe
run "列表编号"               DocxMarkerProbe
run "zip 路径查找"           ZipPathsProbe
run "文档键摘要"             KeysProbe
run "PDF 对象与链接解析"     PdfParseProbe      "$SAMPLES"
run "书签编解码"             BookmarkProbe
run "首页目录列举与排序"     FileScannerProbe
run "缩放坐标换算"           ZoomGeometryProbe
run "全文搜索与 Txt 章节"     SearchChaptersProbe
run "PDF 内置大纲"           PdfOutlineProbe      "$SAMPLES"
run "缓存清理"               StorageCleanupProbe

exit $rc
