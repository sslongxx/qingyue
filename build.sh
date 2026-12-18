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
#   ANDROID_JAR   默认 $HOME/android-sdk/platforms/android-36/android.jar
#   WORK          构建工作目录，默认 $HOME/build/pdfviewer
#   SIGN=0        跳过签名，只产出未签名 APK（CI / 调试用）
#   KS / KS_PASS / KS_ALIAS   签名密钥；不设时按下面的「签名」一节自动查找
#   KS_KEY_PASS   私钥密码（只有 JKS 分设两套密码时才需要，默认同 KS_PASS）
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
MIN_SDK=24
TARGET_SDK=36
VERSION_CODE=47
VERSION_NAME="2.9.9sp3"

APK_NAME="$BRAND-v$VERSION_NAME"
WORK="${WORK:-$HOME/build/$APP}"
OUT="$WORK/out"
SIGN="${SIGN:-1}"
KS="${KS:-}"
KS_PASS="${KS_PASS:-}"
# 老式 JKS 允许「库密码」和「私钥密码」不同（PKCS12 一般相同）。分开接，默认沿用库密码。
KS_KEY_PASS="${KS_KEY_PASS:-}"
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
  echo "    ⚠️ 这是一把**新的**密钥。如果是在给已发布的应用做更新，签出来的包装不上"
  echo "       （报「签名不一致」）——把线上的 keystore 放进 keystore/pdfviewer.jks 再构建。"
  echo "       签名后核对证书指纹是否等于 RELEASING.md 里记的那串。"
fi
if [ -z "$KS_PASS" ]; then
  echo "❌ 找不到签名密码。设置 KS_PASS，或把密码写进 keystore/pass.txt（该文件已 gitignore）"
  exit 1
fi
KS_KEY_PASS="${KS_KEY_PASS:-$KS_PASS}"
mkdir -p "$(dirname "$KS")"
if [ ! -f "$KS" ]; then
  echo "    生成自签名密钥: $KS"
  keytool -genkeypair -keystore "$KS" -storetype PKCS12 -alias "$KS_ALIAS" \
    -keyalg RSA -keysize 2048 -validity 10000 \
    -storepass "$KS_PASS" -keypass "$KS_PASS" \
    -dname "CN=pdf, O=sslongxxpdf, C=CN" >/dev/null 2>&1
fi

# 别名兜底：外来 keystore 的别名往往不叫 pdfviewer，而 alias 记错只会得到一句
# 「No key with alias ... found」的报错。这里先看一眼库里有几个私钥条目：
# 如果只有一个，就用它（并在日志里说出来），省得为一个名字反复试。
#
# 三个细节：
#   · 用 JVM 参数（-J-Duser.language=en）让 keytool 说英文，**不要用 LANG=C**：
#     LANG=C 会让 JVM 用 ASCII 处理文件名，keystore 放在中文目录里时路径会变成
#     `??????2.8.2???`，keytool 直接报 "Keystore file does not exist"（v2.8.2 踩过）；
#   · 比较时转小写，因为 JKS 的别名大小写不敏感，`keytool -list` 还会把 keyA 显示成 keya；
#   · **绝不能把 keytool 直接接进 `grep -q`**。开了 `set -o pipefail` 时，grep 命中即退出，
#     keytool/sed 会收到 SIGPIPE(141)，整条管道被判失败——别名明明存在也会走进兜底分支；
#     随后的 `$(... | head -2)` 同样返回非零，`set -e` 直接让脚本**静默退出**（没有报错）。
#     所以先把结果落到变量，再用纯 bash 比较。
list_aliases() {
  keytool -J-Duser.language=en -J-Duser.country=US \
    -list -keystore "$KS" -storepass "$KS_PASS" 2>/dev/null \
    | sed -n 's/^\([^,]*\),.*PrivateKeyEntry.*$/\1/p'
}

ALIASES="$(list_aliases)" || ALIASES=""
NEED_LC="$(printf '%s' "$KS_ALIAS" | tr 'A-Z' 'a-z')"
ALIAS_FOUND=0
while IFS= read -r _alias_line; do
  [ -n "$_alias_line" ] || continue
  if [ "$(printf '%s' "$_alias_line" | tr 'A-Z' 'a-z')" = "$NEED_LC" ]; then
    ALIAS_FOUND=1
    break
  fi
done <<< "$ALIASES"

if [ "$ALIAS_FOUND" -eq 0 ]; then
  ALIAS_COUNT="$(printf '%s\n' "$ALIASES" | grep -c . || true)"
  if [ "$ALIAS_COUNT" -eq 1 ]; then
    echo "    密钥库里只有别名「$ALIASES」，改用它（原定 $KS_ALIAS）"
    KS_ALIAS="$ALIASES"
  else
    echo "❌ 无法确认别名 $KS_ALIAS。"
    if [ -z "$ALIASES" ]; then
      echo "   也读不出库里的私钥条目——密码（KS_PASS）可能不对。"
    else
      echo "   库内私钥条目："
      printf '%s\n' "$ALIASES" | sed 's/^/    /'
    fi
    echo "   用 KS_ALIAS=<别名> 指定正确的名字"
    exit 1
  fi
fi

# 签名失败时 apksigner 会糊一脸 UnrecoverableKeyException 堆栈，真正的原因（密码或别名）
# 埋在最后一行，这里只留最后一句，再补两句能直接照做的提示。
if ! apksigner sign --ks "$KS" --ks-key-alias "$KS_ALIAS" \
  --ks-pass "pass:$KS_PASS" --key-pass "pass:$KS_KEY_PASS" \
  --v1-signing-enabled true --v2-signing-enabled true --v3-signing-enabled true \
  --out "$FINAL_APK" "$OUT/aligned.apk" >"$OUT/sign.log" 2>&1; then
  # 堆栈末行往往是「... 4 more」，真正的原因在最后一条 Caused by 上
  SIGN_ERR="$(grep -E '^Caused by:' "$OUT/sign.log" | tail -1)"
  [ -n "$SIGN_ERR" ] || SIGN_ERR="$(tail -1 "$OUT/sign.log")"
  echo "❌ 签名失败：$SIGN_ERR"
  echo "   常见原因："
  echo "   · 私钥密码和库密码不同（老式 JKS）→ 加 KS_KEY_PASS=<私钥密码>"
  echo "   · 别名不对 → 加 KS_ALIAS=<别名>（脚本会列出库里有哪些私钥条目）"
  exit 1
fi

echo "==> 校验签名"
# 先收进变量再打印：apksigner 的输出有十来行，直接 `| head -6` 会让它在写完前收到 SIGPIPE，
# `pipefail` 把整条管道判为失败，`set -e` 于是让构建在"签名已成功"之后报错退出。
VERIFY_OUT="$(apksigner verify --print-certs "$FINAL_APK")"
printf '%s\n' "$VERIFY_OUT" | head -6
echo
echo "签名密钥： $KS"
echo "把这个证书指纹写进 Release 说明，方便用户核对下载的 APK："
printf '%s\n' "$VERIFY_OUT" | grep -i "SHA-256 digest" | head -1
echo

# 产物名带版本号（pdfviewer-v1.8.apk），避免多版本并存时装错
cp "$FINAL_APK" "$HERE/dist/$APK_NAME.apk"
echo "构建完成： $FINAL_APK"
echo "已复制到： $HERE/dist/$APK_NAME.apk"
ls -la "$FINAL_APK" "$HERE/dist/$APK_NAME.apk"
