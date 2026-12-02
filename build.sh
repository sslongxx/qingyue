#!/usr/bin/env bash
#
# pdf查看 —— 本机离线构建脚本
#
# 工具链（全部 aarch64 原生，无需 x86_64 程序，也无需 Gradle / 网络依赖解析）：
#   aapt2     资源编译与链接
#   javac     编译 Java（JDK 17）
#   d8        Java 字节码 -> dex
#   tools/zipalign.py  自研对齐（官方 zipalign 是 x86_64 二进制，本机跑不了）
#   apksigner v1+v2+v3 签名
#
# 用法：  bash build.sh
# 可选环境变量：
#   ANDROID_JAR   默认 $HOME/android-sdk/platforms/android-34/android.jar
#   WORK          构建工作目录，默认 $HOME/build/pdfviewer
#   SIGN=0        跳过签名，只产出未签名 APK（CI / 调试用）
#   KS / KS_PASS / KS_ALIAS   签名密钥；不设时按下面的「签名」一节自动查找
#
# 签名密钥（keystore）**不要提交到 Git**：拿到它的人可以冒名发布更新。见 RELEASING.md。
#
set -euo pipefail

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
# 工具链位置（PREFIX / JAVA_HOME / ANDROID_JAR / PATH）：两套环境（Termux 派生 / proot Ubuntu）
# 的差异都收在 tools/prefix.sh 里，别在本脚本里再写一份默认值。
. "$HERE/tools/prefix.sh"

APP=pdfviewer
# 产物文件名用新品牌；包名见 AndroidManifest（v2.1 起是 com.QingYue.viewer）
BRAND=qingyue
MIN_SDK=26
TARGET_SDK=34
VERSION_CODE=30
VERSION_NAME="2.8.1"

APK_NAME="$BRAND-v$VERSION_NAME"
WORK="${WORK:-$HOME/build/$APP}"
OUT="$WORK/out"
SIGN="${SIGN:-1}"
KS="${KS:-}"
KS_PASS="${KS_PASS:-}"
KS_ALIAS="${KS_ALIAS:-pdfviewer}"
# 密钥查找顺序：$KS > 仓库内的 keystore/（本机开发用，已 gitignore）> ~/.config/pdfviewer/
LEGACY_KS="$HERE/keystore/pdfviewer.jks"
LOCAL_CFG="$HOME/.config/pdfviewer"

for t in aapt2 javac d8 apksigner keytool python3 zip; do
  command -v "$t" >/dev/null 2>&1 || { echo "缺少工具: $t"; exit 1; }
done
[ -f "$ANDROID_JAR" ] || { echo "缺少 android.jar: $ANDROID_JAR"; exit 1; }

# 工作区在 /sdcard 上不可执行，因此统一复制到 $HOME 下构建
rm -rf "$WORK"
mkdir -p "$WORK/src" "$OUT/gen" "$OUT/classes" "$OUT/dex"
cp -r "$HERE/AndroidManifest.xml" "$HERE/res" "$HERE/java" "$WORK/src/"

# 工作区在 FUSE(/sdcard) 上，写入对 bash 有可见性延迟，复制时可能读到旧版本（NOTES 坑 4）。
# 打印几个常改文件的字节数与 md5，跑完可以和 `md5sum java/com/QingYue/viewer/<文件>` 对一下,
# 确认这次编译用的确实是刚改完的源码。
echo "    源码快照："
for f in PdfPageView.java ZoomScrollView.java ReaderActivity.java FastScrollPainter.java; do
  src="$WORK/src/java/com/QingYue/viewer/$f"
  [ -f "$src" ] || continue
  printf '      %-22s %8s bytes  %s\n' "$f" "$(wc -c < "$src")" "$(md5sum "$src" | cut -d' ' -f1)"
done

echo "==> 1/6 aapt2 compile（资源编译）"
aapt2 compile --dir "$WORK/src/res" -o "$OUT/res.zip"

echo "==> 2/6 aapt2 link（资源链接 + 生成 R.java）"
aapt2 link -o "$OUT/base.apk" \
  -I "$ANDROID_JAR" \
  --manifest "$WORK/src/AndroidManifest.xml" \
  --java "$OUT/gen" \
  --min-sdk-version "$MIN_SDK" \
  --target-sdk-version "$TARGET_SDK" \
  --version-code "$VERSION_CODE" \
  --version-name "$VERSION_NAME" \
  "$OUT/res.zip"

echo "==> 3/6 javac（编译 Java）"
find "$WORK/src/java" "$OUT/gen" -name '*.java' > "$OUT/sources.txt"
# 安全网：android.jar 里没有 java.lang.invoke.LambdaMetafactory，lambda 只能靠 JDK 的
# java.* 编译；代价是编译期看不到 java.* 的 Android 版本差异，因此这里拦掉
# Java 9+ 才有的 JDK API（能编译过，但在 Android 9 上会 NoSuchMethodError）。
JDK_ONLY=$(grep -rnE '\.stream\(|List\.of\(|Map\.of\(|Set\.of\(|java\.time|java\.nio\.file|Optional<|\.isBlank\(|\.strip\(' "$WORK/src/java" 2>/dev/null || true)
if [ -n "$JDK_ONLY" ]; then
  echo "❌ 检出 JDK-only API（Android 上不可用）："
  echo "$JDK_ONLY"
  exit 1
fi
javac -encoding UTF-8 -source 8 -target 8 -nowarn \
  -classpath "$ANDROID_JAR" \
  -d "$OUT/classes" \
  @"$OUT/sources.txt"

echo "==> 4/6 d8（生成 classes.dex）"
find "$OUT/classes" -name '*.class' > "$OUT/classes.txt"
d8 --min-api "$MIN_SDK" --lib "$ANDROID_JAR" --output "$OUT/dex" @"$OUT/classes.txt"

echo "==> 5/6 打包 + 4 字节对齐"
cp "$OUT/base.apk" "$OUT/unsigned.apk"
( cd "$OUT/dex" && zip -q -X "$OUT/unsigned.apk" classes.dex )
python3 "$HERE/tools/zipalign.py" "$OUT/unsigned.apk" "$OUT/aligned.apk"

mkdir -p "$HERE/dist"
FINAL_APK="$OUT/$APP.apk"

if [ "$SIGN" = "0" ]; then
  echo "==> 6/6 跳过签名（SIGN=0）"
  FINAL_APK="$OUT/$APP-unsigned.apk"
  cp "$OUT/aligned.apk" "$FINAL_APK"
  cp "$FINAL_APK" "$HERE/dist/$APK_NAME-unsigned.apk"
  echo "已复制到： $HERE/dist/$APK_NAME-unsigned.apk（未签名，不能直接安装）"
  echo "构建完成： $FINAL_APK"
  ls -la "$FINAL_APK"
  exit 0
fi

echo "==> 6/6 apksigner（v1+v2+v3 签名）"
# 找 keystore
if [ -z "$KS" ]; then
  for c in "$LEGACY_KS" "$LOCAL_CFG/pdfviewer.jks"; do
    if [ -f "$c" ]; then KS="$c"; break; fi
  done
fi
# 找密码（环境变量优先，其次是和 keystore 同目录的 pass.txt）
if [ -z "$KS_PASS" ]; then
  for c in "$HERE/keystore/pass.txt" "$LOCAL_CFG/pass.txt"; do
    if [ -f "$c" ]; then KS_PASS="$(tr -d '\r\n' < "$c")"; break; fi
  done
fi
# 首次构建：生成一把新的本机密钥（不进仓库）
if [ -z "$KS" ]; then
  KS="$LOCAL_CFG/pdfviewer.jks"
  mkdir -p "$LOCAL_CFG"
  KS_PASS="$(head -c 48 /dev/urandom | base64 | tr -d '/+=' | cut -c1-24)"
  printf '%s' "$KS_PASS" > "$LOCAL_CFG/pass.txt"
  chmod 600 "$LOCAL_CFG/pass.txt"
  echo "    首次构建：已生成签名密钥 $KS"
  echo "    ⚠️ 请备份 $KS 和 $LOCAL_CFG/pass.txt：丢了就无法给已安装的用户发更新"
fi
if [ -z "$KS_PASS" ]; then
  echo "❌ 找不到签名密码。设置 KS_PASS，或把密码写进 keystore/pass.txt（该文件已 gitignore）"
  exit 1
fi
mkdir -p "$(dirname "$KS")"
if [ ! -f "$KS" ]; then
  echo "    生成自签名密钥: $KS"
  keytool -genkeypair -keystore "$KS" -storetype PKCS12 -alias "$KS_ALIAS" \
    -keyalg RSA -keysize 2048 -validity 10000 \
    -storepass "$KS_PASS" -keypass "$KS_PASS" \
    -dname "CN=pdf, O=sslongxxpdf, C=CN" >/dev/null 2>&1
fi
apksigner sign --ks "$KS" --ks-key-alias "$KS_ALIAS" \
  --ks-pass "pass:$KS_PASS" --key-pass "pass:$KS_PASS" \
  --v1-signing-enabled true --v2-signing-enabled true --v3-signing-enabled true \
  --out "$FINAL_APK" "$OUT/aligned.apk"

echo "==> 校验签名"
apksigner verify --print-certs "$FINAL_APK" | head -6
echo
echo "签名密钥： $KS"
echo "把这个证书指纹写进 Release 说明，方便用户核对下载的 APK："
apksigner verify --print-certs "$FINAL_APK" | grep -i "SHA-256 digest" | head -1
echo

# 产物名带版本号（pdfviewer-v1.8.apk），避免多版本并存时装错
cp "$FINAL_APK" "$HERE/dist/$APK_NAME.apk"
echo "构建完成： $FINAL_APK"
echo "已复制到： $HERE/dist/$APK_NAME.apk"
ls -la "$FINAL_APK" "$HERE/dist/$APK_NAME.apk"
