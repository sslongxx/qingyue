#!/usr/bin/env bash
#
# 在 aarch64 Android（Termux 派生环境）上装配 Android 构建工具链。
#
# 背景：官方 Android SDK 的 aapt2 / zipalign 是 linux x86_64 原生程序，
# 在手机 aarch64 上无法执行。可行组合是：
#   JDK(openjdk-17, aarch64) + aapt2(aarch64) + d8/apksigner(纯 Java) + android.jar
# 而 Termux 官方 deb 是按 /data/data/com.termux/files/usr 打包的，
# 与本机前缀不同，因此必须「解包 → 重写文本前缀 → 合并」而不是直接 dpkg -i。
#
# 用法：
#   bash tools/install-toolchain.sh                # 装 JDK + aapt2 + apksigner + d8
#   DRY_RUN=1 bash tools/install-toolchain.sh      # 只解析依赖并打印下载清单
#
# 环境变量：PREFIX / MIRROR / WORK / SDK / API_LEVEL
#
set -euo pipefail

PREFIX="${PREFIX:-/data/data/com.dsharnessmobile.shell/files/usr}"
OLD_PREFIX="/data/data/com.termux/files/usr"
MIRROR="${MIRROR:-https://mirrors.ustc.edu.cn/termux/termux-main}"
SUITE="${SUITE:-stable}"
ARCH="${ARCH:-aarch64}"
WORK="${WORK:-$HOME/toolchain-build}"
SDK="${SDK:-$HOME/android-sdk}"
API_LEVEL="${API_LEVEL:-34}"
DRY_RUN="${DRY_RUN:-0}"

ROOT_PKGS=("$@")
DEFAULT_PKGS=0
if [ ${#ROOT_PKGS[@]} -eq 0 ]; then
  ROOT_PKGS=(openjdk-17 aapt2 apksigner d8)
  DEFAULT_PKGS=1
fi

JAVA_HOME="$PREFIX/lib/jvm/java-17-openjdk"
export JAVA_HOME
export PATH="$JAVA_HOME/bin:$PREFIX/bin:$PATH"
export LD_LIBRARY_PATH="$PREFIX/lib${LD_LIBRARY_PATH:+:$LD_LIBRARY_PATH}"

# 幂等快速通道：默认包集合齐全就直接收工（FORCE=1 可强制重装）
if [ "$DEFAULT_PKGS" = "1" ] && [ "${FORCE:-0}" != "1" ]; then
  ready=1
  for t in java javac keytool aapt2 d8 apksigner; do
    command -v "$t" >/dev/null 2>&1 || { ready=0; break; }
  done
  [ -f "$SDK/platforms/android-$API_LEVEL/android.jar" ] || ready=0
  if [ "$ready" = "1" ]; then
    echo "==> 工具链已就绪，跳过（FORCE=1 可强制重装）"
    java -version 2>&1 | head -1
    echo "    android.jar: $SDK/platforms/android-$API_LEVEL/android.jar"
    exit 0
  fi
fi

mkdir -p "$WORK/debs" "$WORK/stage"

echo "==> 1/5 获取软件包索引"
INDEX="$WORK/Packages"
if [ ! -s "$INDEX" ]; then
  curl -fsSL "$MIRROR/dists/$SUITE/main/binary-$ARCH/Packages" -o "$INDEX"
fi
echo "    $(grep -c '^Package: ' "$INDEX") 个包"

echo "==> 2/5 解析依赖（含递归）"
PKG_LIST=$(python3 - "$INDEX" "${ROOT_PKGS[@]}" <<'PY'
import re
import sys

index_path = sys.argv[1]
roots = sys.argv[2:]

packages = {}
with open(index_path, encoding="utf-8", errors="replace") as fh:
    block = {}
    for line in fh:
        line = line.rstrip("\n")
        if not line:
            if "Package" in block:
                packages[block["Package"]] = block
            block = {}
            continue
        m = re.match(r"^([A-Za-z0-9-]+):\s*(.*)$", line)
        if m:
            block[m.group(1)] = m.group(2)

resolved = []
seen = set()
queue = list(roots)
while queue:
    name = queue.pop(0)
    if name in seen:
        continue
    seen.add(name)
    info = packages.get(name)
    if info is None:
        # 虚拟包或已由 rootfs 提供，跳过
        continue
    resolved.append(name)
    depends = info.get("Depends", "") + "," + info.get("Pre-Depends", "")
    for clause in depends.split(","):
        clause = clause.strip()
        if not clause:
            continue
        for alt in clause.split("|"):
            alt = alt.strip()
            alt = re.sub(r"\(.*?\)", "", alt).strip()
            if not alt:
                continue
            if alt in packages:
                if alt not in seen:
                    queue.append(alt)
                break
print(" ".join(resolved))
PY
)
echo "    需要 $(echo "$PKG_LIST" | wc -w) 个包：$PKG_LIST"

echo "==> 3/5 下载 deb"
python3 - "$INDEX" $PKG_LIST <<'PY' > "$WORK/urls.txt"
import re
import sys

index_path = sys.argv[1]
names = set(sys.argv[2:])
with open(index_path, encoding="utf-8", errors="replace") as fh:
    block = {}
    for line in fh:
        line = line.rstrip("\n")
        if not line:
            if block.get("Package") in names:
                print(block["Filename"])
            block = {}
            continue
        m = re.match(r"^([A-Za-z0-9-]+):\s*(.*)$", line)
        if m:
            block[m.group(1)] = m.group(2)
PY
if [ "$DRY_RUN" = "1" ]; then
  echo "[DRY_RUN] 将下载以下文件到 $WORK/debs ："
  sed 's#^#    #' "$WORK/urls.txt"
  exit 0
fi
while read -r rel; do
  [ -z "$rel" ] && continue
  out="$WORK/debs/$(basename "$rel")"
  [ -s "$out" ] && continue
  curl -fsSL "$MIRROR/$rel" -o "$out"
  echo "    + $(basename "$rel")"
done < "$WORK/urls.txt"

echo "==> 4/5 解包 + 前缀重写 + 合并"
rm -rf "$WORK/stage"
mkdir -p "$WORK/stage"
for deb in "$WORK"/debs/*.deb; do
  dpkg-deb -x "$deb" "$WORK/stage"
done
STAGED="$WORK/stage$OLD_PREFIX"
if [ ! -d "$STAGED" ]; then
  echo "    错误：解包后未找到 $STAGED"
  exit 1
fi
# 只重写文本文件（二进制文件里的路径长度不同，改写会损坏文件；
# 二进制改用 LD_LIBRARY_PATH=$PREFIX/lib 让动态链接器找到库）
rewritten=0
while IFS= read -r f; do
  sed -i "s#$OLD_PREFIX#$PREFIX#g" "$f"
  rewritten=$((rewritten + 1))
done < <(grep -rIl "$OLD_PREFIX" "$STAGED" 2>/dev/null || true)
echo "    重写文本文件 $rewritten 个"
cp -a --backup=numbered "$STAGED/." "$PREFIX/"
echo "    已合并进 $PREFIX（被覆盖的文件保留 .~N~ 备份）"

# Termux 原本由 postinst 建立的 bin 软链，这里手工补齐
for t in java javac keytool jar jarsigner javadoc javap jshell; do
  if [ -x "$JAVA_HOME/bin/$t" ]; then
    ln -sf "../lib/jvm/java-17-openjdk/bin/$t" "$PREFIX/bin/$t"
  fi
done

echo "==> 5/5 安装 android.jar (API $API_LEVEL)"
if [ ! -f "$SDK/platforms/android-$API_LEVEL/android.jar" ]; then
  CLI="$SDK/cmdline-tools/latest"
  if [ ! -x "$CLI/bin/sdkmanager" ]; then
    mkdir -p "$SDK/cmdline-tools"
    curl -fsSL "https://dl.google.com/android/repository/commandlinetools-linux-11076708_latest.zip" \
      -o "$WORK/cmdline-tools.zip"
    ( cd "$SDK/cmdline-tools" && unzip -oq "$WORK/cmdline-tools.zip" \
      && rm -rf latest && mv cmdline-tools latest )
  fi
  yes 2>/dev/null | "$CLI/bin/sdkmanager" --sdk_root="$SDK" --licenses >/dev/null 2>&1 || true
  "$CLI/bin/sdkmanager" --sdk_root="$SDK" "platforms;android-$API_LEVEL"
fi

echo
echo "==> 自检"
for t in java javac keytool aapt2 d8 apksigner; do
  printf '    %-10s ' "$t"
  if command -v "$t" >/dev/null 2>&1; then
    case "$t" in
      java)      java -version 2>&1 | head -1 ;;
      javac)     javac -version 2>&1 | head -1 ;;
      aapt2)     aapt2 version 2>&1 | head -1 ;;
      d8)        d8 --version 2>&1 | head -1 ;;
      apksigner) apksigner --version 2>&1 | head -1 ;;
      *)         echo ok ;;
    esac
  else
    echo "缺失"
  fi
done
printf '    %-10s ' android.jar
ls "$SDK/platforms/android-$API_LEVEL/android.jar" 2>/dev/null || echo "缺失"
echo
echo "工具链就绪。构建： bash build.sh"
