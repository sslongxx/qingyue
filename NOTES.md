# 开发笔记：踩过的坑与接手须知

这份文档不是使用说明（那个看 [README](README.md)），而是写给**要改这个工程的人**。
下面每一条都是真实踩过的坑，格式是「症状 → 根因 → 所以代码里为什么这么写」。

## 一、代码地图

| 文件 | 管什么 | 备注 |
|---|---|---|
| `MainActivity` | 文件列表、权限引导、系统「打开文件」 | |
| `ReaderActivity` | 阅读界面的胶水：打开文档、顶栏按钮、复制弹窗 | 依赖下面所有；v2.8.2 把三类格式的分发与后台加载拆了出去 |
| `IncomingFiles` | 外部 Uri → 缓存文件：复制、取显示名，负责关流 | 纯 IO，不碰界面（v2.8.2）；v2.8.4 改为写 .part 再 rename |
| `BackgroundLoad` | 「后台线程解析 → 回主线程」的模板，页面销毁后丢弃回调 | 不依赖 android.*，有探针（v2.8.2） |
| `QuickSteps` | 顶栏快捷条的倍率/字号档位表与档位换算 | 纯函数，有探针（v2.8.2） |
| `ZipPaths` | zip 内路径查找：URL 解码 / 前导斜杠 / 文件名兜底 | 纯 `java.util.zip`，有探针（v2.8.4） |
| `Keys` | 文档标识的 64 位摘要（阅读位置键 / 缓存名） | 纯函数，有探针（v2.8.4） |
| `PdfObjects` | 最小 PDF 对象读取：xref 表 / xref 流 / 对象流 / Flate | 纯 `java.*` + RandomAccessFile，失败一律 null（v2.9） |
| `PdfLinks` | 从 /Annots 提取链接矩形与目标页，坐标归一化 + 旋转 | 纯函数几何部分可测（v2.9） |
| `Bookmarks` | 书签的编解码与增删（存 Prefs，不落文件） | 编解码纯函数，有探针（v2.9） |
| `ZoomScrollView` | 连续滚动 + 缩放 + 惯性的**唯一实现** | 被两个阅读视图继承 |
| `PdfPageView` | PDF：渲染、位图缓存、页面排版 | 继承 `ZoomScrollView` |
| `TxtView` | TXT：字号、绘制、与后台排版的胶水 | 继承 `ZoomScrollView` |
| `TxtDocument` | TXT 分块读 + 编码探测 + 折行索引 | 纯 IO/排版，可 headless 验证 |
| `TxtEncoding` | 编码判定（UTF-8 前缀 / UTF-16 猜测） | 纯函数，有探针（v2.8.1） |
| `EpubLoader` | EPUB：OPF/NCX/nav 解析 + 正文抽成 txt | 纯 IO/正则，可 headless 验证 |
| `PptxLoader` | PPTX：spTree 遍历 → `DocxModel` | 纯 IO/XML，可 headless 验证 |
| `DocxView` | docx：把模型排版成绘制指令流 | 继承 `ZoomScrollView`；图片按需解码（v2.8.3） |
| `ImageScale` | 内嵌图片按显示尺寸算解码采样倍数 | 纯函数，有探针（v2.8.3） |
| `DocxModel` / `DocxLoader` | docx 中间模型 / OOXML 解析 | 纯数据、纯解析，不碰界面 |
| `DocxText` | 从模型取「可复制纯文本」（按段 / 整篇） | 纯函数，有探针 |
| `NightFilter` | 智能反色（只反灰阶像素） | 纯函数 |
| `PageOverviewView` | 页面总览：手势/惯性 + 缩略图请求与缓存 | 只做 PDF |
| `PageOverviewGeometry` | 总览网格的列数/格子/命中/可见范围 | 纯算术，可 headless 验证 |
| `PageOverviewPainter` | 总览的绘制（标题栏、格子、页码、当前页标记） | 纯 Canvas，可出图验证 |
| `FastScrollGeometry` / `FastScrollPainter` | 右侧快速滚动条的几何 / 绘制 | 同上，各自有探针 |
| `RenderWindow` | 渲染任务「还值不值得做」的判定 | 纯算术，v2.3.1 修积压用 |
| `Prefs` | 本地设置 | |
| `ThemeColors` | 主题取色（唯一实现） | 纯静态，别在别处再抄一份 |
| `DocTypes` | 扩展名/MIME → 文档类型 | 纯函数，有探针 |
| `ThumbCache` | 总览的缩略图缓存与淘汰 | 纯数据，有探针 |
| `ReaderMorePanel` | ⋯ 浮层的视图构建 | 只负责摆行，菜单项由 Activity 给 |

有一条经验值得记住：**纯函数/纯数据的部分（模型、解析、写回、滤镜）都能在 app_process 里
headless 验证；绑在 View/Activity 上的只能真机试。** 所以新功能尽量往前者放——
能不能自动验证，直接决定了它会不会长成没人敢动的一团。

## 二、构建环境

### 0. 先跑自检；环境已经换过一次，别照抄旧路径
```bash
bash tools/check-env.sh          # 只读自检，一条命令看还缺什么
source tools/env.sh              # 交互式排查时把 PATH/JAVA_HOME 装进当前 shell
```

**2026-11-05：环境从「Termux 派生 + Android 16」换成了「proot Ubuntu 24.04 + Android 9」**，
工具链整个重建过一次。现在这套是这样装的（都是联网装，`PREFIX` 探测见下面的 `prefix.sh`）：

| 组件 | 位置 | 怎么来的 |
|---|---|---|
| JDK 17 | `/usr/lib/jvm/java-17-openjdk-arm64` | `apt-get install openjdk-17-jdk-headless`（装完若卡在 man 软链，`mkdir -p /usr/share/man/man1 && dpkg --configure -a`） |
| `aapt2` | `/root/toolchain/bin/aapt2`（**包装脚本**）+ `aapt2.bin` | Termux 的 aarch64 deb（USTC 镜像），依赖库放在 `/root/toolchain/lib-aapt2` |
| `d8` / `apksigner` | `/root/toolchain/bin/` + `share/java/*.jar` | Termux 的 `d8`/`apksigner` deb 里就是两个 jar，包装脚本改成调系统 `java` |
| `android.jar` | `$HOME/android-sdk/platforms/android-34`（= `platform-34-ext7_r03.zip`）、`android-28`（`platform-28_r06.zip`）、`android-26`（`platform-26_r02.zip`） | 直接从 dl.google.com 下 platform zip，**不用 sdkmanager**（省掉 150 MB cmdline-tools） |

三条都是踩出来的：

- **`aapt2` 是 bionic 二进制，它的库不能并进全局 `LD_LIBRARY_PATH`**。一旦并进去，glibc 的
  `java` 就会优先加载到 bionic 的 `libz.so`/`libc++_shared.so` 而崩。所以装成一个包装脚本，
  只给自己设库路径；`/root/toolchain/lib` 这个目录故意不存在。
- 路径差异不再散在各脚本里：`tools/prefix.sh` 一份，`build.sh` / `run_probe.sh` /
  `api28_compat_check.sh` / `env.sh` / `check-env.sh` 都 `.` 它。
- `install-toolchain.sh` 是给 Termux 系环境用的（它假设 `OLD_PREFIX=com.termux` 且 JDK 也来自
  Termux）；proot 这套别直接跑它，按上表装。它仍然是幂等的，Termux 环境上照旧可用。

**实测**（2026-11-05）：`bash build.sh` 全流程 **18 秒**，产物 259 474 字节，证书 SHA-256 仍是
`85ba51e8…`（和 RELEASING.md 一致）。与线上那个 v2.2 APK 逐条对比：**18 个 zip 条目 CRC 全同、
`classes.dex` md5 相同**（`c412df47…`），只是整个文件的 md5 不同 —— 因为 `build.sh` 没固定 zip
时间戳，**构建不可字节复现**。所以 APK 之间别用 `cmp` 下结论，要比就比条目 CRC / dex。
（顺带：`dist/qingyue-v2.2.apk` 保留的是线上发布的那一份，`build.sh` 会覆盖它，要留就先备份。）

**恢复验证**：`api28_compat_check.sh` 通过（6 条都是被 `SDK_INT >= R` 守护的），
`PdfPageProbe` 能识别坏页（`docs/test-missing-pages.pdf` 第 3 页
`IllegalStateException: cannot load page` —— 正是 Android 9 老 PDFium 的行为），
`DocxProbe` 解析正常。**需要 View 的探针（`PdfViewProbe` / `DocxRenderProbe` / `TxtViewProbe` /
`EpubProbe`）在这台机器上跑不起来**，原因见坑 37–39。

**旧的离线备份已经没了**：`../toolchain-backup/`（233 MB 压缩）在换机时没带过来，别再指望它。

### 1. 官方 `aapt2` / `zipalign` 在手机上跑不了
SDK 里带的是 linux x86_64 程序，本机是 aarch64。所以构建用的是：Termux 的 aarch64 `aapt2`
+ 纯 Java 的 `d8`/`apksigner`（靠 JDK 运行）+ 自己写的 `tools/zipalign.py`。
**别改回 Gradle**：AGP 会去下 x86_64 的 aapt2，跑不起来。

### 2. `android.jar` 里没有 `LambdaMetafactory`
用 `-bootclasspath android.jar` 编不出 lambda。所以 javac 用的是 `-classpath android.jar`
（`java.*` 来自 JDK，`android.*` 来自 android.jar）。代价是**编译期看不到 `java.*` 的 Android
版本差异**，所以 `build.sh` 里加了一道 grep 守门，拦 `stream()/List.of()/java.time/Optional`
这类"能编译过、但在 Android 9 上 NoSuchMethodError"的写法。**别删这道守门。**

### 3. Termux 的 deb 是按 `com.termux` 前缀打包的
本机前缀不同，直接 `dpkg -i` 会"报告成功"却把文件丢到错位的目录树里。
`tools/install-toolchain.sh` 的做法是：解包 → 重写文本文件里的旧前缀 → 合并进真实前缀。
二进制不重写（路径长度不同，改写会损坏文件），改用 `LD_LIBRARY_PATH` 让动态链接器找到库。

### 4. 工作区在 FUSE（`/sdcard`）上，有两条坑
- 路径含空格，javac 的 `@argfile` 会按空白切分 → 构建脚本一律先把源码拷到 `$HOME` 再编译。
- **写入对 bash 有可见性延迟**，`mtime` 判定不可靠 → `tools/run_probe.sh` 改成每次都重建探针，
  并打印关键源文件的字节数。曾经因为跑到旧代码，得出过错误结论。

### 66. 版本号有两处，aapt2 的 `--version-code` 盖不过清单

`build.sh` 把 `--version-code/--version-name` 传给 aapt2，但 `AndroidManifest.xml` 里也写着
`android:versionCode/versionName` 时，**清单里的值赢**，而且 aapt2 不会报错。v2.7.0 第一次构建
就是这样：脚本改成 28/2.7.0，产物 `aapt2 dump badging` 仍是 27/2.6.7，文件名却是 v2.7.0。
两个地方必须一起改（RELEASING 第 1 步也这么写）。打完包用
`aapt2 dump badging dist/<apk> | head -1` 核对一次，别只看文件名。

## 三、手势与滚动（`ZoomScrollView`）

### 5. 惯性必须取反：`GestureDetector` 与 `Scroller` 的符号约定相反
`onScroll` 给的 `dy = e1.y - e2.y`（手指上滑为正），而 `onFling` 给的 `velocityY`
是原始速度（手指上滑为负）。把 `vy` 直接喂给 `Scroller.fling`，表现就是**快滑松手后往回弹**。
真机实测（`tools/probe/GestureProbe`）：上滑时 `distanceY=+1000`、`getYVelocity()=-12499`。
所以 fling 里必须写 `-vx / -vy`。

### 6. 缩放不要"吸附档位"
v1.0 把缩放吸附到 {1x, 1.5x, 2x, 3x}，用户捏到 1.2x 松手就跳回 1x，被当成 bug 反馈。
现在缩放是**连续量**、松手保持；只有位图重渲染按 0.25 的刻度量化（`renderStep`）。

### 7. 捏合过程中不要重渲染
重活放在 `onZoomSettled()`（缩停放稳后），不要放在 `onScaleChanged()`（每帧都调）。
否则捏合时会反复丢缓存重渲染，画面闪。

## 四、PDF 渲染

### 8. 夜间模式不能用 `ColorMatrix` 整页反色
用户原话："只对黑白 pdf 有效，彩色 pdf 会变色"。现在用 `NightFilter.smartInvert`：
逐像素看色度，灰阶像素反色、彩色像素原样保留。实测 35ms/页（1000×1415），在后台线程做。

### 9. 位图缓存要连"请求时的刻度与模式"一起校验
渲染在 worker 线程上，结果 post 回主线程。如果这期间用户改了缩放或夜间模式，
旧结果落进缓存就会显示成错误的图。所以回调里要比对 `stepAtRequest` 与 `modeAtRequest`。

### 10. 加密 PDF 打不开是系统限制，不是 bug
`PdfRenderer` 没有密码接口，遇到加密文档直接抛 `SecurityException`。要支持就得自研 PDF 加密。

## 五、docx 解析、渲染（与 v2.7.0 已删除的写回）

> **v2.7.0 起 docx 不再支持编辑**：`DocxEditSession` / `DocxWriter` / `DocxSaver`
> 及 Activity 里的编辑流程已删除（取回见 `docs/docx-edit-removed-v2.6.7.zip`）。
> 下面 11–15 条是当年的记录，真要恢复写回时再照着重踩一遍。

### 11. 判断"这段要不要改"不能用 `topLevel`
`DocxWriter` 里一开始用 `topLevel` 判断是否替换 `<w:t>`，但那个标志只在 `<w:p>` 上成立，
对 `<w:t>` 永远为 false → **文字根本改不进去**。现在用 `inEditedPara` 状态位。

### 12. 补 `<w:pPr>` 时要排除 `<w:p>` 自身
否则 `<w:pPr><w:jc/></w:pPr>` 会被插到 `</w:p>` 之后，变成游离节点（Word 会报文件损坏）。

### 13. 别写出重复属性
XmlSerializer 里先 `copyAttributes` 再追加 `w:val` / `xml:space`，会产生重复属性（无效 XML）。
正确做法是**在写 startTag 之前就决定属性**，`xml:space` 只在原元素没有时才补。

### 14. 写回只能"外科手术"，不要整篇重新生成
解析是**有损**的（不认页眉、脚注、域代码、公式、文本框）。整篇重新生成 = 把这些丢掉。
`DocxWriter` 的做法：zip 里除 `document.xml` 外**原样复制**；`document.xml` **逐节点照抄**，
只改被用户碰过的那几段。

### 15. 表格单元格的文字错位
曾经把单元格内容写进了全局指令流、又拿一个空列表去做偏移，结果所有单元格文字堆到文档顶部。
现在用 `sink`（当前输出目标）显式切换，并保证绘制顺序是"底纹 → 内容 → 边框"。

### 16. 找 drawing 里的 `extent` / `blip` 要递归
它们藏在 `wp:inline` 里面，只看直接子元素会漏 → 图片不显示。

## 六、headless 验证（`tools/probe`）

这套东西能在**不安装、不授权**的情况下把渲染结果输出成 PNG 自己看。踩过的坑：

### 17. `app_process` 里字体没初始化
框架在真实应用进程里会调 `Typeface.init()`；`app_process` 里没人调，
于是 `gDefaultTypeface == nullptr`，**任何文字绘制都会触发 Skia 断言直接 abort**。
而且 `Typeface.init()` 在新版本是空实现、`Typeface.setDefault()` 会直接崩，
最后只能绕开默认字体：用 `Typeface.createFromFile` 指定字体文件。
为此 `DocxView` / `PdfPageView` 各留了一个 `baseTypeface()` 覆盖点（生产环境返回框架默认字体）。

### 18. `Looper.loop()` 一旦返回，进程立刻被杀
`app_process` 的主方法返回后进程就不合法了，runtime 直接杀掉（SIGKILL，退出码 137）。
所以探针必须**全事件驱动**：所有工作放在 `postDelayed` 的 runnable 里，
最后 `System.exit(0)`，永不从 `loop()` 返回。

### 19. posted runnable 里的未捕获异常同样会让进程被 SIGKILL
连堆栈都看不到。两个后果：
- 探针里要对 runnable 体做 try/catch 并打印；
- 生产代码取字符串要兜底：探针用的是**系统 Context**，取不到本应用的资源，
  `getString(R.string.x)` 会抛 `NotFoundException`。见 `PdfPageView.text()` / `DocxView.text()`。

### 20. 别用内核版本猜系统版本
我一度从内核串 `android12-9` 断定"本机是 Android 12"，实际是 **Android 16 / API 36**。
内核版本和系统版本无关，要查 `ro.build.version.release` / `ro.build.version.sdk`。

### 21. PDF「一页坏了」不能让整本打不开

症状：同一份 PDF，Android 16 上正常，Android 9 上一点就报「无法打开该文档」。

根因：`initRendererAsync()` 为了排版逐页 `openPage(i)` 取尺寸，而有些 PDF 的页树引用了
**文件里根本不存在的页对象**（下载/转存/"压缩"过的书常见，我手里的样本 373 页里有 24 页是
这种悬空引用）。新版 PDFium 会给这种页返回 0x0 占位页，Android 9 的 2018 版 PDFium 则
`FPDF_LoadPage()` 返回 nullptr → JNI 抛 `IllegalStateException("cannot load page")` →
异常冒到外层 catch，整份文档报错。

所以代码里必须**逐页 try/catch**：坏页用相邻页的宽高比占位（`pageBroken` / `pageMissing`），
只有所有页都不可用时才算文档打不开。另外渲染失败要**停止重试**并画占位，
不能像以前那样把异常吞掉、下一帧再试一次（表现为永远「渲染中」）。

排查这种问题用 `tools/probe/PdfPageProbe.java`：逐页报告能不能开、多大、渲染有没有抛错，
一眼看出是"整份打不开"还是"某几页打不开"。

没有真实坏文件时，用 `python3 tools/make_missing_page_pdf.py out.pdf 5 2` 现造一份：
5 页里第 3 页的页对象不写进文件，页树照样引用它。`docs/test-missing-pages.pdf` 就是它。

## 六点五、TXT 阅读（v1.7）

### 22. 折行不能对整段调用 `Paint.breakText`

`breakText(text, start, end, ...)` 从 start 量到 `end`，如果每折一行都传整段，
复杂度就是 O(n²)。600 KB 的单行 txt 实测要 5 秒以上（手机上像卡死）。
现在每行只量 `window = 256` 字，只有当这 256 字全部放得下（字号特别小）才扩到 4096。

### 23. 分块的边界必须落在换行之后

TxtDocument 为了「按行随机访问」把文件切成块，切点**只能**是换行符之后：
这样每块都能用 `new String(bytes, charset)` 独立解码。若按固定字节数切，
UTF-8/GBK 的多字节字符会被切成两半，屏幕上就是乱码方块。
（UTF-16 要连同换行符的第二个字节一起切，见 `lastNewlineEnd`。）

行索引存的是「解码后字符流里的偏移」，所以不需要给每个字符记字节位置；
取某一行时用块表二分到块、回读该块、再按偏移截取。最近用过的两块做缓存。

### 24. 改字号时「保持阅读位置」的比例要用旧行高算

`setFontSizeSp` 里如果先把 `lineHeight` 改成新的、再去算 `scrollY / maxScrollY()`，
分母是新内容的（旧行数 × 新行高），比例就错了，松手后会跳到奇怪的位置。
顺序必须是：算比例 → 改行高 → 后台重排 → 按比例恢复。

### 25. 浮层控件的高度不能拿来算留白

左上角快捷条（字号/倍率滑块）默认 `GONE`，`getHeight()` 返回 0。
拿它给 TXT 算顶部留白，第一行会被滑块盖住。现在按固定值（42dp）预留。

## 六点七、EPUB（v1.9）

EPUB 是「顺带支持」的功能，做法是**把书抽成 txt 交给 TxtView**，不写第二套渲染：

```
epub.zip
  ├─ META-INF/container.xml → OPF 路径
  ├─ content.opf → manifest / spine / 标题 / NCX 引用
  ├─ toc.ncx   (EPUB2) 或 nav.xhtml (EPUB3) → 目录
  └─ 每个 spine 项：XHTML → 纯文本 → 追加到缓存 txt
```

目录条目只记 `(标题, 章节起始字符偏移)`，点击时调 `TxtView.jumpToCharOffset()`——
TxtDocument 里行索引就是按字符偏移排的，二分一下就知道该滚到哪一行。

### 26. 英文断词回退不能把「扫描下界」当断点

「不要在单词中间断行」的实现是：断点落在字母中间时往回找空格。找不到空格时，
**必须保留原来的断点**。曾经写成 `cut = back`（back 是循环停下时的下标，可能已经退到
`p+1`），于是没有空格的中英混排段落会变成一行一个字。

正确做法：找到空格就退到空格；找不到就把整个单词挪到下一行（退到单词首字母）；
整行只有一个超长单词时才硬切。

### 27. NCX 里的 `<docTitle>` 也有 `<text>`

用正则抓 `<text>…</text>` + `<content src>` 配对时，如果不限定在 `<navMap>` 内，
第一个匹配到的是书名（`<docTitle><text>书名</text></docTitle>`），目录第一条就变成书名。

### 28. 章节偏移要记在分隔空行之后

生成 txt 时章节之间写 `\n\n`。如果先记 `start[i]` 再写这两个换行，偏移会指向空行，
跳章后标题会出现在屏幕第二行（上面多出一条上一章的尾巴）。顺序必须是：
写分隔 → 记偏移 → 写正文。

### 29. EPUB 的验证方式

```bash
python3 tools/make_test_epub.py docs
bash tools/run_probe.sh ...EpubProbe docs/test-epub-long.epub /tmp/epub
```

探针会打印 `TITLE / CHAPTERS / TOC i offset=…`、跳章后的 `scrollY`，并把每章开头渲染成
`_tocN.png`。scrollY 应当随章节单调递增；图片里章节标题应当贴在最上面。

## 六点九、PPTX（v1.10）

PPTX 走的是「**解析成 DocxModel，交给 docx 的文档流渲染**」，不写第三套渲染：

```
ppt/presentation.xml → sldIdLst + rels → 幻灯片顺序
ppt/slides/slideN.xml → p:spTree
    p:sp（文字） → a:txBody → a:p → a:r（sz/b/i/u/颜色）
    p:pic（图片）→ a:blip r:embed → rels → ppt/media/*
    p:grpSp（组合）→ 递归
    p:graphicFrame（表格）→ 按行合并
```

版式（坐标、母版继承、主题字体、自动缩排）一律不做——这是有意的取舍，见 CHANGELOG。

### 30. 标题占位符会重复

标题占位符（`p:ph type="title"`）的文字既被拿去当页眉，又被当正文段落输出，
结果每页最上面出现两遍标题。现在标题占位符只进页眉，不再进正文。

### 31. 表格别按段落逐个输出

表格 XML 里每个单元格是一串 `a:p`。如果见 `a:p` 就输出一段，表格会变成**一格一行**。
正确做法是在 `a:tr` 层收拢：把一个 `a:tc` 里的段落文字拼成一个单元格，
整行用 ` | ` 连起来输出成一段。

### 32. `schemeClr` 在 `rPr` 里面

主题色是 `<a:rPr><a:solidFill><a:schemeClr val="accent1"/></a:solidFill></a:rPr>`。
测试文件里如果把 `solidFill` 写成 `rPr` 的兄弟节点，解析器读不到，看起来像"主题色没实现"。
另外 `sz` 单位是 1/100 pt，转 `DocxModel.sizeHalfPt` 要除以 50。

### 33. 图片必须按像素数过滤

`DocxView` 会把每张图片整张解码成 Bitmap。几十张手机照片直接 OOM。
`PptxLoader` 从 PNG/JPEG 头里读宽高，超过 250 万像素、单张 4 MB、总量 16 MB 就省略，
并在文末提示省略了几张。读不出尺寸的格式（EMF/SVG）同样省略。

### 34. 验证方式

```bash
python3 tools/make_test_pptx.py docs docs/icon-adaptive-circle.png
bash tools/run_probe.sh ...PptxProbe docs/test-slides.pptx /tmp/pptx 1080 1400 2
```

看控制台段落列表（`[b]` 加粗、`[•]` 项目符号、`[IMG]` 图片）和渲染出的 PNG。

## 六点六、大 PDF 与 emoji（v2.2）

### 35. 启动时别逐页 `openPage`

`PdfRenderer.openPage()` 不只是读个尺寸：PDFium 会解析页面对象，Android 9 的旧版本还会解析内容。
几千页的 PDF 在启动时全跑一遍，就是用户感知的"加载好久"。

现在的策略：**首页快速打开 + 后台分块补测**。补测结果只在用户还没滚动时应用到排版
（`scrollY <= 1`），否则停止——重排会让阅读位置跳走，这个取舍写在这里免得以后有人"优化"回去。

### 36. emoji 只在渲染层替换

docx 的写回是"外科手术"，解析层要是把 emoji 换成空格，用户改一段文字保存后原文件里的 emoji 就没了。
所以替换放在 `DocxView` / `TxtView` 的绘制路径上（`TextCompat.sanitize`），
判断规则：非 BMP、变体选择符、ZWJ、keycap → 空格；BMP 普通符号保留。

## 六点八、启动器图标（v1.8）

图标是**自适应图标**：`res/mipmap-anydpi-v26/ic_launcher.xml` 引用前景位图 + 背景色。
minSdk 28 > 26，所以不需要再放老式的整套 mipmap PNG（放了也只会被这套盖住）。

换图流程：

```bash
cp 新图.png docs/icon-source.png
python3 tools/make_launcher_icon.py docs/icon-source.png   # 生成 5 个密度的前景
bash build.sh
```

几条经验：

- **前景要比遮罩大**：启动器只显示 108dp 画布中央 72dp 的遮罩区域。图案按 80% 缩放后，
  圆形/方形遮罩都落在图片内部，不会露透明边；`tools/make_launcher_icon.py` 顶部的
  `CONTENT_RATIO` 就是调这个的。
- **不要只改 drawable 里的矢量**：`mipmap-anydpi-v26` 优先级最高，旧的
  `drawable/ic_launcher_foreground.xml` 即使改了也不会生效（v1.8 已删掉）。
- **不引 Pillow**：这个工程的构建不依赖第三方包，图标又只在换图时生成一次，所以
  `make_launcher_icon.py` 里面自己实现了 PNG 解码/编码与面积平均缩放（见文件头注释）。

## 六点十、当前这台机器（proot Ubuntu / Android 9）

换机之后环境变了，探针踩到三个新坑。共同特征是**进程被 SIGKILL、连堆栈都看不到**，
只有 `logcat` 里才有真相：

```bash
/system/bin/logcat -d | grep -A6 "FATAL EXCEPTION"
```

### 37. `app_process` 必须显式给 `ANDROID_DATA`

症状：探针一声不响、退出码 134（SIGABRT），`stdout`/`stderr` 全空。

根因：proot 这套 rootfs 里 **`/system` 挂进来了，`/data` 没有**。ART 找不到
`/data/dalvik-cache` 就直接 abort；而且只有「不带参数」跑 `app_process` 才会打印
`ANDROID_DATA environment variable unset`，带参数跑是静默的。

所以 `run_probe.sh` 里必须写：

```bash
export ANDROID_ROOT=/system
export ANDROID_DATA="$HOME/android-data"     # 任意可写目录
mkdir -p "$ANDROID_DATA/dalvik-cache"
```

（顺带还能看到 `Cannot relocate image /system/framework/boot.art: Patching disabled`
—— 无害，ART 会退回 imageless 模式继续跑。）

### 38. Android 9 没有 `Typeface.init()`

`Boot.context()` 原来无条件反射调 `Typeface.init()`，在这台 Android 9 上是
`NoSuchMethodException`，然后未捕获异常 → SIGKILL 137。现在改成「有就调，没有就算了」；
探针子类本来就用 `Typeface.createFromFile` 绕开默认字体，不依赖它。

### 39. 要实例化 View 的探针在这台机器上跑不了（待解决）

`PdfViewProbe` / `DocxRenderProbe` / `TxtViewProbe` / `EpubProbe` 都要 `new` 一个 View，
而 `View.<init>` → `ViewConfiguration` → `IWindowManager.hasNavigationBar()` 拿到 null：

```
java.lang.NullPointerException: Attempt to invoke interface method
'boolean android.view.IWindowManager.hasNavigationBar()' on a null object reference
    at android.view.ViewConfiguration.<init>(ViewConfiguration.java:390)
```

原因是本进程跑在 `untrusted_app` 的 SELinux 上下文里（`logcat` 里的 `scontext`），
拿不到 `window` 服务。**纯数据/纯解析的探针不受影响**：`PdfPageProbe`、`DocxProbe` 都正常。

所以在这台机器上，视图层改动的自动回归暂时只能靠：装 App 真机看 + `classes.dex` 比对。
要恢复图对比，得让进程拿到 `window` 服务（换有权限的运行方式），目前未做。

## 六点十一、右侧快速滚动条（v2.3）

实现在 `ZoomScrollView` 里（所以 PDF / docx / TXT / EPUB 一次全有），只有两处子类相关：
`fastBarLabel()` 给气泡文字（`PdfPageView` 覆盖成页码），`setFastBarInset()` 给顶栏高度。

拆成了两块**不依赖 View** 的东西，就是为了在这台机器上还能自动验证（View 探针跑不了，见坑 39）：

| 文件 | 管什么 | 怎么验 |
|---|---|---|
| `FastScrollGeometry` | 滑块高度/位置、手指 y → 进度的纯算术 | `run_probe.sh ...FastScrollProbe`（16 项断言） |
| `FastScrollPainter` | 轨道/滑块/气泡的绘制（只吃 Canvas + 几何） | `run_probe.sh ...FastScrollPaintProbe`（出 PNG 直接看） |

### 40. 滑块要「中心跟手」，不是「顶部跟手」

第一种写法是 `progress = (y - trackTop) / trackH`（滑块顶部对齐手指）。看起来对，实际拖到
轨道末端时进度永远差一个滑块高度，**到不了 100%**；拖到顶端也一样到不了 0。

正确做法是先扣掉滑块自身高度，让滑块中心跟手：

```java
progress = clamp01((y - trackTop - thumbH/2) / (trackH - thumbH));
```

`FastScrollProbe` 里「手指拖到轨道顶端 → 0 / 底端 → 1」和「进度→滑块→手指十等分往返」
就是钉这条的。

### 41. 顶栏会先吃掉右上角的触摸

滚动条如果从 `y=8dp` 开始，进度 0 时滑块正好藏在顶栏（`topBar` 是 FrameLayout 里更靠上的
兄弟，触摸先给它）底下 —— 用户看到一条轨道，但抓不到顶端那一截。

所以轨道起点要按顶栏实际高度下移：`ReaderActivity` 在 `topBar.post{}` 里量完高度后，
除了 `setTopInset` 还要 `setFastBarInset`。**顶栏高度是量出来的，不是写死的**，
换主题/换字号时不用改代码。

### 42. 触摸判定只在「右边缘 30dp + 内容可滚动」时接管

`onTouchEvent` 里先判滚动条，其余原样交给 `ScaleGestureDetector` / `GestureDetector`。
一旦进入拖动就**不再把事件喂给手势**，并且松手后也不补发 UP（手势那边没收到 DOWN，
状态本来就干净）。这样斜着拖也不会一边跳页一边放大。30dp 是权衡：太窄不好抓，太宽会
抢走正常的边缘滑动。

### 43. 夜间气泡必须反相配色（只有出图才看得出来）

第一版气泡是固定「深底白字」（`0xE6212224`）。日间很好看，但夜间模式背景是 `#15171A`，
深色气泡等于糊在背景上，只剩一行白字飘着。

现在按 `night` 反相：夜间 `0xFFE9EBEE` 底 + `0xFF15171A` 字。
这个问题**纯读代码看不出来**，是 `FastScrollPaintProbe` 出了夜间图才发现的 ——
所以改了绘制就重跑那个探针，别只靠想象力。

## 六点十二、PDF 渲染队列与"拖完滚动条整本就废了"（v2.3.1）

### 44. 单线程 FIFO + 每帧请求 = 积压

渲染是**一条单线程队列**（`Executors.newSingleThreadExecutor()`），一页实测 286 ms
（PDFium 213 + 夜间反色 46，见 `PdfRenderCostProbe`）。而 `onDraw` 每帧都会为当时可见的页
投任务 —— 拖动滚动条时视口每帧都在换页，于是"滑过的每一页"都排进了队列。

115 页的书从第 1 页拖到第 115 页，落点那页排在最后：**286 ms × 100 ≈ 29 秒**。
用户看到的就是"拖完之后每一页都要等十几秒"（而且这期间继续滑还会继续变长）。

教训：**任何"每帧投任务"的地方都要问一句「排到时这件事还值得做吗」**。
现在的做法是 `RenderWindow.accepts(index, wantFrom, wantTo, AHEAD)`：
`onDrawContent` 每帧把真正画到的页范围写进 `wantFrom/wantTo`（`volatile`），
worker 排到时再判一次，过期就丢弃 —— 代价几微秒。

### 45. 丢弃任务必须把 `rendering[]` 标志清掉

`rendering[index] = true` 是防重复排队用的。跳过任务时如果只 `return` 不清标志，
这一页就**再也不会被请求**，界面永远停在"渲染中"（和坑 21 里那种"永远渲染中"是同一类）。
跳过路径走 `ui.post` 清标志，但不 `invalidate()`：它已经不在视口里，重绘没意义。

### 46. 排查同类问题的顺序

1. 先量单页成本：`run_probe.sh ...PdfRenderCostProbe <pdf> 1080 pages=0,30,60`
   —— 是"单页本身贵"还是"积压"，从这里分叉；
2. 积压就看队列：谁在投任务、投多快、排到时还值不值得做；
3. 策略改完跑 `run_probe.sh ...RenderWindowProbe`（含"正常逐页阅读一页不少"的回归）。

### 47. 构建前先看一眼 `源码快照`

`build.sh` 会把源码先复制到 `$HOME` 再编译（工作区在 FUSE 上，路径含空格、且写入有可见性
延迟）。**这个延迟会导致复制读到旧版本**：v2.3.1 收尾时就出现过一次 —— 改完代码重新构建，
产物 md5 和改动前一样。

所以 `build.sh` 现在会打印 `源码快照：<文件> <字节数> <md5>`。改完代码构建一次，
把这几行和自己 `md5sum java/com/QingYue/viewer/<文件>` 对一下；不一致就再构建一次。
（`run_probe.sh` 一直有类似的字节数打印，是同一个理由。）

### 48. `run_probe.sh` 不能并发跑

它固定用 `$HOME/build/probe` 当工作目录，每次都先 `rm -rf` 再复制。两个探针同时跑会互相踩，
报错长这样 —— `cp: cannot create directory '/root/build/probe/src/java': File exists`，
看着像源码问题，其实是并发冲突。多个探针就**串行**跑。

## 六点十三、页面总览（v2.4.1）

入口在 PDF 的「⋯ → 页面总览」。分成三块，两块**不依赖 View**，所以能自动验证：

| 文件 | 管什么 | 怎么验 |
|---|---|---|
| `PageOverviewGeometry` | 列数、格子尺寸、滚动夹取、命中判定、可见范围 | `run_probe.sh ...PageOverviewProbe`（17 项断言） |
| `PageOverviewPainter` | 标题栏 / 卡片 / 页码 / 当前页描边 | `run_probe.sh ...PageOverviewPaintProbe`（出 PNG，可带 `pdf=` 用真文档） |
| `PageOverviewView` | 手势惯性、缩略图请求与缓存 | 只能真机 |

### 49. 缩略图并不便宜，别想着「全量预生成」

直觉是「115 页不过是缩略图，几秒就生成完」。实测（`PdfRenderCostProbe`，320 px 宽）：
**147 ms 渲染 + 17 ms 反色 ≈ 164 ms/页**，因为瓶颈是 PDFium 解析扫描图，跟像素数关系不大。

所以只能：**只渲染可见那几行 + 当前页优先 + 滑出窗口立即回收**（上限 20 张，约 10 MB），
并且已经渲染过的页直接复用正文位图缩放，省一次解码。

### 50. 面板打开时要暂停正文渲染

缩略图和正文共用**同一条单线程 + 同一把 `PdfRenderer` 锁**（PdfRenderer 不是线程安全的）。
不暂停的话，被盖住的正文还在为看不见的页排队，缩略图只能干等。
`PdfPageView.setPaused(true)` 让 `requestRender` 直接返回；关面板时 `setPaused(false)` 并重绘，
没渲染的页会在下一帧重新排队。

### 51. 关闭面板后，在途的缩略图要作废

关掉/换文档时 `generation++`，回调里一比对就丢掉结果（并 `recycle`）。
不然用户关掉面板后后台还在为看不见的格子渲染，白白占着队列。

## 六点十四、缩略图为什么必须用磁盘缓存（v2.4.2）

### 52. 缩略图的耗时几乎全在 `openPage`，跟画多大无关

一屏 15 张要三秒多，直觉会去怪分辨率或磁盘。实测都不是（`PdfThumbSpeedProbe` / `PdfRenderCostProbe`）：

| 变量 | 结果 |
|---|---|
| 宽度 1080 → 320 → **32 px** | 213 → 147 → **201 ms**（几乎没有差别） |
| 文件放 ext4 vs FUSE(`/sdcard`) | 3.37 s vs 3.44 s |
| 3 个 PdfRenderer 实例并行 | **1.03×** |

所以优化方向只有「**别重复解析同一页**」：磁盘缓存 + 后台预生成。
（降分辨率换清晰度是亏的；多线程在 PDFium 全局锁面前没用。）

### 53. 缓存要存「日间原图」，夜间效果在显示前再套

同一份缩略图在日间/夜间/暗色下长得不一样。如果把套过效果的图存进缓存，
用户一切换夜间，整份缓存就全废，还得重新解析 200 ms/页。
当时 `ThumbStore` 只存原图，`PdfPageView.styleThumb()` 在交给界面前临时套（两者都已随 v2.5.0 删除）。

注意：**从正文位图缩下来的那份已经是套过效果的**（正文缓存本身就是反色后的），
不要再套第二次 —— 代码里用 `alreadyStyled` 标记区分这三条路径。

### 54. 预生成必须一次只排一张

预生成 25 张如果一口气全塞进 worker，就重演 v2.3.1 的积压（正文翻页被堵在后面）。
现在 `nextPrefetchStep()` 做完一张、`ui.post` 里再排下一张，队列里最多一个预生成任务，
正文渲染随时能插队。另外：面板打开时（`setPaused(true)`）直接停掉预生成。

## 六点十五、首页改版（v2.5.0）与 2.4.2 的回退

### 55. 2.4.2 的缓存方案已废弃，别照着再做一遍

v2.4.2 给页面总览加了「磁盘缓存 + 后台预生成」，实测确实把 3.4 秒降到 0.06 秒，
**但产品上被否掉了**：往手机里写缩略图文件、后台持续解析，和「极轻量」的定位冲突。
回退时删掉了 `ThumbStore`、`PdfPageView` 的三级回退/预生成、`PageOverviewGeometry.cellWidthFor`。
实测数据留在 CHANGELOG 的 2.4.2 条目里，以后真要再做可以参考，但别默认又加回来。

**回退的验证方法**（很重要）：同一份源码连续构建两次，`classes.dex` 的 md5 必须相同
（说明构建是确定性的）；再和上一个版本的 dex 比，一致才叫"回退干净"。
只靠"看起来差不多"是不行的 —— `PdfPageView` 里那几处 `schedulePrefetch()` 很容易漏删。

### 56. 首页的主题色走 attrs.xml，不要写死在布局里

日间/夜间是两套 `style`（`AppTheme` / `AppTheme.Dark`），运行时 `setTheme` 切换。
首页要用的颜色（页面底、卡片底、描边、图标按钮底）定义在 `res/values/attrs.xml`，
两套主题各给一份，布局和 drawable 里用 `?attr/cardBg` 这种引用 ——
这样只需要一份布局，夜间自动生效。**别在布局里写 `#FFFFFFFF`**，否则夜间就是一块白板。

同理，列表里类型图标的"淡色底"是代码里算的（`tintOver()`：把类型色按 14% 混到卡片底色上），
所以夜间它自然变暗，不用为夜间写第二套资源。

### 57. 界面改动只能真机验证，先出设计稿

这台机器上实例化 View 的探针跑不了（坑 39），首页/阅读页改完没法自动截图。
所以流程是：先用 `tools/probe/UiMockProbe` 出 PNG 定稿 → 再改代码 → 用户真机确认。
`UiMockProbe` 里的配色/尺寸要和 `res/` 里最终用的一致，否则设计稿和真机对不上。

## 六点十六、删「适应整页」的教训 + 一次真实的手滑（v2.6.4）

### 58. 两个"适应模式"就是负担，早该删

「适应宽度」的基准宽度是屏宽，「适应整页」是按页高反算出来的窄宽度，两者差 3 倍多。
于是同一个百分比对应两种大小：v2.6.2 试过切模式时归 100%，v2.6.3 试过统一显示口径，
都没根治 —— 用户实测滑块上限在两种模式下分别是 400% 和 131%，仍然混乱。

最后直接删掉「适应整页」：**页面宽度恒等于「屏宽 − 左右留白」，倍率只有一套含义（16%~400%）**。
教训：当两个模式需要在"显示层"做换算才能自洽时，说明它们不该共存。

### 59. 用脚本按索引切片删代码，会连带删掉相邻的公开方法

这次用 `s[:start] + s[end:]` 删 `setFitMode` 到 `contentHeightZ1` 之间的一段，
结果把夹在中间的 `setTopInset` / `setMemoryClass` / `openFile` / `close` /
`jumpToPage` / `baseTypeface` 一起删了。编译期立刻报了一堆 `cannot find symbol`，才发现。

规矩：**按索引切片前先把区间内容打印出来确认**；删完必须完整构建（不是只跑探针），
并且 `grep` 一遍公开 API 的调用点。恢复时可以从 `dist/pdfviewer-src-vX.zip` 里的旧源码
把方法体取回来（这次就是这么恢复的）。

### 60. 缓存上限小于一屏 → 可见内容被反复删掉（v2.6.5）

页面总览「上排一直空白」的根因：`MAX_THUMBS = 20`，而一屏有 20+ 个格子；
淘汰又是 `removeAt(0)`（删页码最小的），正好删掉最上面一排。于是上排永远在
"渲染好 → 被删 → 再请求"的循环里。

两条通用规矩：

1. **任何"按数量淘汰"的缓存，上限必须明显大于一屏可见数量**，否则会自我打断。
2. **淘汰要按"离视口/焦点中心的距离"**，而不是按 key 大小 —— 后者在"页码当 key"的结构里
   等价于"总是删最上面/最左边"，看起来就像某一块永远加载不出来。

排查这类问题最快的办法：录屏抽帧（`VideoProbe` 每次抽一帧，见坑 40 附近），
把每隔 2 秒的画面并排一看，规律就出来了（这次是"上排每帧都空、下排每帧都有"）。

### 61. 缩略图也吃「作废」那一套（v2.6.6）

总览的缩略图和正文渲染共用一条单线程队列。点缩略图跳页时，队列里还压着十几张缩略图，
目标页的渲染排在后面 → "跳过去之后等半天"。和 v2.3.1 的渲染积压是同一类病。

第二次踩同一个坑，说明这套模式应该当成默认写法：

```java
final int gen = someGen;              // 排队时记下代次
worker.execute(() -> {
    if (gen != someGen || !stillWanted()) {   // 开跑前先自检
        notifySkipped();
        return;
    }
    ...真正的活...
});
```

要点：**跳过时也要回调一次**（哪怕回 null），否则上层的 loading 标记永远清不掉，
那一格就再也不重试了（v2.4.1 踩过）。

另外两个配套改动：渲染顺序按"屏幕上看得见的先来"排；后台页尺寸探测在总览打开时让路
（它每页独占渲染锁 ~150 ms，是隐藏的抢锁大户）。

## 六点十七、结构整理（v2.6.7）

这版只搬代码，不改行为。抽出来的四个东西和理由：

| 文件 | 原来在哪 | 为什么抽 |
|---|---|---|
| `ThemeColors` | MainActivity / ReaderActivity / ZoomScrollView 各一份 | 三份里两份踩过 ColorStateList 的坑（坑 56） |
| `ThumbCache` | PageOverviewView | 淘汰规则出过 v2.6.5 的"上排空白"，抽出来才测得动 |
| `ReaderMorePanel` | ReaderActivity | 面板的 View 构建占了 ~150 行，和菜单内容混在一起 |
| `DocTypes` | ReaderActivity.onCreate 的分支 | 纯判定逻辑，埋在 UI 流程里没法验 |

**有意没动的**：`ReaderActivity` 里的 docx 编辑流程（~225 行，坑 8 那一节列过）。
它和 `startActivityForResult` 的保存链路 + 一串 AlertDialog 绑在一起，
改错的表现是"编辑完存不下来"，而这台机器上 UI 一行都没法自动验证。
要拆就单独一版做，并且先真机把"改文字 → 另存为 → 回读"走一遍。

给以后再整理的顺序建议：先看有没有**纯函数**可以抽（能写探针），
再抽**只碰 View 层级**的（编译期能抓到漏改），最后才碰带 Activity 回调的流程。

## 六点十八、最低版本降到 Android 8.0（v2.8.0）

### 67. 能降下来的前提：本来就没用 28+ API

`api28_compat_check.sh` 早就只剩 6 条被 `SDK_INT >= R` 守护的调用；这次用 android-26 的 jar
再编一遍整个工程，结果一模一样。做法：

- 审计逻辑抽成 `tools/api_compat_check.sh <API>`，`api26` / `api28` 各是一个薄的包装脚本；
- android-26 的 jar 放在 `$HOME/android-sdk/platforms/android-26/android.jar`
  （`platform-26_r02.zip` 解出来的 `android-8.0.0/android.jar`）。

**这个审计只查 `android.*`**：`java.*` 来自 JDK，编译期根本看不到版本差异。
`java.time` / `stream` / `Optional` 那些要靠 `build.sh` 的 grep 守门 + 打完包扫 dex。
v2.8.0 扫过：`java/time`、`java/util/stream`、`Optional`、`java/nio/file`、`Base64`、
`LambdaMetafactory` 命中数全 0（lambda 已被 D8 脱糖成普通类）。

### 68. 只有自适应图标 → 第三方工具显示机器人

minSdk 26 起真机都走 `mipmap-anydpi-v26/ic_launcher.xml`，所以设备的桌面图标一直正常；
但 MT 管理器这类工具**不认版本限定符**，找不到 `ic_launcher.png` 就退默认机器人
（v2.7.0 那个"新包图标变机器人"就是这个原因，不是构建坏了）。

现在 `tools/make_launcher_icon.py` 会同时生成旧式 PNG：
`mipmap-{mdpi,hdpi,xhdpi}/ic_launcher.png`（48/72/96px，四角按 0.22 圆角切透明）。

- **只做 3 档**：5 档加起来 57 KB，APK 会超过 300 KB；缺 144/192 时工具拿 96px 放大，够用。
- 圆形旧图标不需要：minSdk 26 起 `<26` 的设备已经不存在，`roundIcon` 永远走 anydpi-v26。

### 69. Android 8.0 真正的不确定性在 PDFium，不在 API

8.0 的 PDFium 是 2017 版，比 9 更老。Java 层抛的异常有逐页 try/catch 兜底（坑 21），
但 native 崩溃（SIGSEGV）拦不住 —— 这类问题只能真机撞。
截至 v2.8.0 **没有 8.0 真机验证过**，只用编译审计 + API 26 的 dex 检查做了静态确认。
用户报"8.0 上某份 PDF 闪退"时，先看 logcat 是 Java 异常还是 native crash，再决定要不要加降级。

## 六点十九、编码检测：只读 64 KB 会切在字符中间（v2.8.1）

### 70. `decode(ByteBuffer)` 校验截断的 buffer 会把 UTF-8 判成 GBK

**症状**：EPUB 打开满屏怪字，《三日间的幸福》必现；TXT 也可能中招。

**根因**：`TxtDocument.detectCharset()` 读前 64 KB 判断编码。64 KB 是按字节截的，
边界正好落在 3 字节汉字中间时，`CharsetDecoder.decode(ByteBuffer)`（endOfInput=true）
把"尾巴缺字节"当成非法 UTF-8 → 回退 GB18030 → 整本按 GBK 读 UTF-8 字节 → 乱码。
样本文件第 65 536 字节恰好切开一个汉字，所以稳定复现。

**修法**：用增量解码（endOfInput=false）——**末尾不完整放行，中间非法仍然拒**。
判定逻辑抽到 `TxtEncoding.validUtf8Prefix()`，纯函数，探针能直接调。

**为什么值得抽**：`TxtDocument` 的入口要建行索引、要 `Paint`，headless 跑不起来（坑 17/39），
埋在里面的判定等于没法回归。抽出来以后 `EpubTextProbe` 用真实文件钉死：
修复前严格校验误判、修复后通过、真 GBK 仍拒、半个汉字/emoji 放行、中间截断仍拒。

### 71. 别用"读一小段严格解码"代替"检测整个前缀"

这条和 70 是同一个教训的另一面：判断编码时**任何按字节截断都会切坏字符**，
所以校验函数必须接受"末尾不完整"，否则文件长度、缓冲区大小一换就可能复发。
真要严格校验，就解码到 `endOfInput=true` 并自己容忍最后一个字符。

## 六点二十、通读修 bug 与结构整理（v2.8.2）

这一版没有加功能，是把 29 个文件通读一遍后修掉的真实 bug，并顺手把三处复制粘贴
收成了独立的小类。几个新类都不依赖 `android.*`，所以在普通 JDK 上就能跑探针
（见规矩 20），这是能回归这些改动的前提。

### 72. 字母列表编号整体错位一格

**症状**：docx 里的字母编号列表，第一项显示 `b.`，第 26 项显示 `a.`，大小写都错；
数字和罗马数字编号正常，所以不容易被注意到。

**根因**：`DocxModel.marker()` 用 `(char)('a' + index % 26)` 算字母，但 `index` 是从 1
开始的，等于整体偏移了一格；第 26 项 `26 % 26 == 0` 又绕回 `a`。

**修法**：抽成 `letterOffset(index) = Math.floorMod(index - 1, 26)`。用 `floorMod` 而不是 `%`，
是因为某些文档把 `start` 写成 0，`%` 会得到负数、画出字母表之前的控制字符。
`Math.floorMod` 自 API 24 可用，低于本工程 minSdk 26。`DocxMarkerProbe` 钉住了 14 项。

### 73. 复制外部 Uri 的那段代码抄了五遍，而且流没关

**症状**：`openTxtUri` / `openUri` / `openDocxUri` / `openPptxUri` / `openEpubUri` 五个方法
各有一段一模一样的「打开输入流 → 写到缓存目录」，约 70 行重复。`in.close()` / `out.close()`
写在 `try` 的末尾而不是 `finally`：复制途中抛异常（权限被收回、磁盘满、provider 断开），
两个流都不会被关闭。

**修法**：收成 `IncomingFiles.copyToCache()`，用 `finally` 关流；`openInputStream` 返回 null
和 `openFileDescriptor` 抛异常都按"拿不到文件"处理，由调用方提示。顺带修了 `queryDisplayName`
的兜底名：以前认不出名字时写死 `document.pdf`，现在给一个不带扩展名的名字，让 `DocTypes`
按 MIME 判定（坑 3 的原则）。

### 74. 一行只放得下半个 emoji 时，兜底会把它劈开

**症状**：字号很大、或者一个 emoji 前面刚好顶到行尾时，TXT 里出现方块或问号。

**根因**：`TxtDocument.wrapParagraph()` 在断点落进代理对时会先退一步（`cut--`），
然后兜底 `if (cut <= p) cut = p + 1`。当 `text.charAt(p)` 本身是高代理、而 `breakText`
只放得下一个 char 时，`cut` 先被减回 `p`，兜底又把它推到 `p + 1` —— 正好停在代理对中间。

**修法**：兜底推进「一个完整码点」：`cut = p + Character.charCount(text.codePointAt(p))`。
`codePointAt` 对孤立代理返回 1，不会越界到 `end` 之后（高代理后面一定还跟着低代理）。
这一条绑着 `Paint` 的测量结果，探针跑不了，**要真机确认**：把字号调到最大，打开一行连续 emoji。

### 75. 数字实体的 NUL / 孤立代理 / C1 控制码被原样写进正文

**症状**：EPUB 正文里偶发方块、问号，或者本该是「—」的地方什么都没有。

**根因**：`decodeEntities()` 对 `&#N;` 直接 `appendCodePoint(N)`，而浏览器（HTML5 规范）
会先做一步规范化：

| 写法 | 以前输出 | 现在输出 |
|---|---|---|
| `&#0;` | NUL 字符（画出方块） | U+FFFD |
| `&#xD800;` 等孤立代理 | 半个代理，UTF-8 写出时变成 `?` | U+FFFD |
| `&#151;` `&#133;` `&#146;` 这类 0x80~0x9F | 不可见的 C1 控制码 | Windows-1252 对照字符（`—` `…` `’`） |

最后一行最常见：Word 另存的 HTML 里大量使用 `&#151;`，原样输出就是一个看不见的控制字符。

**修法**：加 `normalizeCodePoint()`，只处理上面三种情况；其余码点（包括 0x10FFFF 以内的
非字符）按规范原样保留，不擅自替换。`EpubTextPureProbe` 钉住了全部规则，并且这条规则
做过**差分验证**：对修改前后的 `EpubLoader` 喂同一组 28 条 HTML 样本，除上表三类实体外
输出逐字节一致。

### 76. 页面退出了，后台解析线程还会回来碰视图

**症状**：打开大 docx 后立刻返回，没有任何提示，但解析完成后仍会执行 `setDocument`、
`setText` —— 给一个已经销毁的 Activity 做排版。

**根因**：三种格式的 `openXxx()` 都是 `new Thread` + `runOnUiThread`，没有判断页面是否还活着。

**修法**：三处收成 `BackgroundLoad.load()`，回调前先问 `Alive`（Activity 传
`!isFinishing() && !isDestroyed()`）。`BackgroundLoadProbe` 钉住了成功 / 失败 / 页面销毁 /
返回 null 四条路径。

### 77. 抽常量的时候先 grep 原值，别凭印象写

抽 `QuickSteps.ZOOM` 的时候差点把档位写成 0.5~5.0 —— 实际是 v2.6.4 定下的 16%~400%
（坑 58）。幸好编译前回头看了原文件。所以 `QuickStepsProbe` 把档位数量和首尾值都钉死了，
以后再动这张表，探针会先叫。

### 78. 在 x86_64 Linux 上构建比在手机上简单得多

v2.8.2 的构建环境是一台 x86_64 Linux（普通 JDK 20 + 官方 build-tools 34），不是 Termux：

- `aapt2` 直接用官方 `build-tools_r34-linux.zip` 里的二进制，不需要 Termux 那套 proot 兼容（坑 1）；
- `d8` 用 `java -cp lib/d8.jar com.android.tools.r8.D8`（`d8.jar` 没有 Main-Class）；
- `android.jar` 从 `platform-34-ext7_r03.zip` / `platform-26_r02.zip` / `platform-28_r04.zip` 里取；
- `dl.google.com` 偶发 502，`curl --retry 5 --retry-all-errors` 就能过。

基线验证：用未修改的源码构建出的 APK 与发布的 v2.8.1 **字节数完全一致**（294 091），
签名证书指纹也一致，说明工具链可以复现官方产物。

### 79. APK 大小不变，不代表代码没变（4096 对齐会吃掉小改动）

**症状**：v2.8.2 改了十几个文件、dex 从 175 296 长到 178 784（压缩后 +1 529），
但 `dist/*.apk` 还是 **294 091** 字节，和 v2.8.1 一模一样，很容易误判成"构建没生效"。

**根因**：`apksigner` 签名时会把 APK Signing Block 的起点对齐到 **4096 字节**边界，
在最后一个条目和签名块之间补 0。整个包的构成是：

```
[条目区][补 0 到 4096 边界][签名块 4096][中央目录 3253][EOCD 22]
```

v2.8.1：条目区结束 283 747 → 补 2 973 字节到 286 720（70×4096）
v2.8.2：条目区结束 285 275 → 补 1 445 字节到 286 720
两边补完都在同一个 4096 桶里，签名块、中央目录、EOCD 又完全一样，所以总长一字不差。
**只要增长量没把补 0 吃干净，总大小就不会变**；v2.8.2 再长 1 446 字节（压缩后）就会跳到 298 187。

**怎么确认改动真的进去了**：别只看大小，看 dex——

```sh
unzip -lv dist/*.apk classes.dex          # 未压缩长度会变
dexdump -d classes.dex | grep "name.*routeByType"   # 新方法在不在
aapt2 dump badging dist/*.apk | head -1   # versionCode/versionName
```

**顺带记住**：无签名包（`SIGN=0`）的条目区不含 v1 签名的 3 个 `META-INF` 文件（约 4.8 KB），
所以它比签名包小一万多字节，不能用它讨论"安装包体积"。

### 80. 找不到 keystore 时 build.sh 会自己造一把，签出来的包装不上

**症状**：包能构建、能签名、`apksigner verify` 也说 "Verifies"，但装到手机上弹
「安装包和已安装应用的签名不一致，是否先卸载」——就是装不上。

**根因**：`build.sh` 第 6 步在找不到 keystore 时会**静默生成**一把新的
（`~/.config/pdfviewer/pdfviewer.jks`），然后照常签名。日志里只有一行"首次构建：已生成签名密钥"，
很像正常输出；指纹也长得像模像样，不看具体值根本发现不了。

v2.8.2 就是这么踩的：在新环境（x86_64 沙箱）跑基线编译，脚本给自己造了一把
`436b4b8d…7073a5f5`，之后所有构建都用它，直到安装时才暴露。

**怎么防**：

```sh
# 签完必须核对指纹，且和 RELEASING.md 里那串逐字符比
apksigner verify --print-certs dist/qingyue-vX.Y.apk | grep "SHA-256 digest"
# 正确值：85ba51e8847cacfd5c2b72d56bb81bfe4909486a0dcb86e55547a96116ee89f4
```

**规矩**：正式出包前先确认 `keystore/pdfviewer.jks` 存在且指纹对得上；
`build.sh` 生成新密钥时现在会额外警告"这是新密钥，给已发布应用做更新会装不上"。

**另一个坑（同一次踩出来的）**：`apksigner verify --verbose` 在 `minSdk >= 24` 时会把
`Verified using v1 scheme` 报成 **false**，因为系统会用 v2、v1 不参与验证——**不代表没做 v1 签名**。
要确认 v1 真的在：

```sh
jarsigner -verify dist/*.apk | tail -2          # "jar verified."
apksigner verify --min-sdk-version 21 --verbose dist/*.apk | grep "v1 scheme"   # true
unzip -l dist/*.apk | grep META-INF             # .SF / .RSA / MANIFEST.MF 三个文件
```

### 81. `set -o pipefail` 碰上 `grep -q` / `head`，构建会在签名那步静默退出

**症状**：`build.sh` 打印完 `==> 6/6 apksigner（v1+v2+v3 签名）` 就直接退出，`exit 1`，
**一句报错都没有**，`dist/` 里也没有新包。看起来像 apksigner 崩了，实际根本没执行到签名。

**根因**：脚本开头是 `set -euo pipefail`。

1. `keytool ... | tr ... | grep -qx "$alias"`——`grep -q` 命中第一行就退出，
   上游 `keytool`/`sed` 还没写完，收到 **SIGPIPE(141)**；`pipefail` 取管道里最后一个非零退出码，
   于是**整条管道被判为失败**，脚本以为"别名不存在"，走进兜底分支。
2. 兜底里 `ONLY_ALIAS="$(list_aliases | head -2)"`——`head` 同样提前关闭管道，
   命令替换返回非零，**赋值语句失败** → `set -e` 立刻终止，所以什么也没打印。
3. 同类的第三处：`apksigner verify ... | head -6` 在**签名成功之后**才触发，
   于是失败信息看起来像是签名出了问题。

这是**非确定性**的：取决于上游命令是否已把输出写进管道缓冲区。同一份代码可能这次过、下次崩。
v2.8.2 第一次构建 `exit=0` 纯属运气。

**修法**（v2.8.2 已改）：

```sh
# ① 外部命令的输出先落到变量，再交给 head
VERIFY_OUT="$(apksigner verify --print-certs "$APK")"
printf '%s\n' "$VERIFY_OUT" | head -6

# ② 不要把 keytool 直接接进 grep -q，用纯 bash 逐行比
ALIASES="$(list_aliases)" || ALIASES=""
while IFS= read -r line; do ... done <<< "$ALIASES"

# ③ 需要计数用 grep -c（读完所有输入，不会提前退），不要用 grep -q
```

**规矩**：这个脚本里凡是 `外部命令 | head` / `| grep -q` 的写法都不安全，
上线前连跑三次 `bash build.sh` 看是否都 `exit=0`——一次成功说明不了问题。

**同一个函数里还埋着第二颗雷：别用 `LANG=C` 让 keytool 说英文。**
`LANG=C` 会把 JVM 的文件名编码压成 ASCII，keystore 一旦放在中文目录里，
路径直接被转成 `??????2.8.2????????????`，keytool 报
`Keystore file does not exist`——而 `2>/dev/null` 把这个错误吞掉了，
表现出来就是「读不出私钥条目，密码可能不对」，方向完全跑偏。

正确做法是用 JVM 参数只切消息语言，不动 locale：

```sh
keytool -J-Duser.language=en -J-Duser.country=US -list -keystore "$KS" -storepass "$KS_PASS"
```

这个坑只有把源码包装进**中文名文件夹**（比如「轻阅2.8.2源代码包」）再解压构建时才会暴露，
英文路径下一切正常，所以尤其容易漏测。

## 六点二十一、性能基线：先量再改（v2.8.2 之后）

以前每一版性能优化都是"用户说卡 → 找原因 → 修 → 再让用户试"，缺一份能放在手边的数字。
这一节补齐量尺，原则是**先把耗时分段量出来，再决定改哪里**，不凭感觉动渲染和解析。

### 两个工具，各量一半

| 工具 | 跑在哪 | 量什么 |
|---|---|---|
| `tools/bench/Bench.java` | 任何装了 JDK 的机器（不需要 Android） | 纯计算：EPUB 的 `htmlToText`（去标签 + 实体解码）、TXT 的编码判定与全文解码、zip 目录与主 XML 读取 |
| `tools/probe/BenchProbe.java` | 真机，走 `run_probe.sh` | 必须靠框架的部分：`PdfRenderer` 打开与首页渲染、`DocxLoader.load`、`TxtDocument.build` 折行 |

之所以拆开：`Paint`、`PdfRenderer`、`android.util.Xml` 在普通 JVM 上都是 stub，调用即抛；
而 EPUB 的正则清洗、TXT 的解码是纯 `java.*`，恰好能在 JVM 上量，也正是 v2.8.2 预编译正则那一刀的位置。
两边输出**同一套 CSV 列**（`sample,bytes,stage,cold_ms,best_ms,heap_kb,detail`），可以直接 `cat` 到一起。

### 用法

```sh
python3 tools/bench/make_samples.py        # 生成样本到 build/bench-samples/（已被 .gitignore 排除）
bash tools/bench/run.sh                    # JVM 基线：表格 + baseline-jvm.csv
bash tools/bench/run.sh <样本目录> 5        # 5 轮，cold 之外取 best 抗噪声

# 设备侧（样本先 adb push 到 /sdcard/bench-samples）
bash tools/run_probe.sh com.QingYue.viewer.BenchProbe /sdcard/bench-samples 3
```

样本生成只用 Python 标准库，PDF / EPUB 复用 `tools/make_test_pdf.py`、`make_test_epub.py`，
不重复造写法；`broken/` 里是截断 PDF、伪装 docx、空 epub、无扩展名文件、截断 UTF-8 这五类坏文件。
**坏样本必须落成一行 error，绝不能让基线中途退出** —— 否则"打不开"这个指标就量不到。

### 首轮 JVM 基线（JDK 20，x86 桌面，3 轮）

| 样本 | 规模 | 阶段 | cold ms | best ms |
|---|---|---|---|---|
| `epub-long.epub` | 200 章 / 595 KB | `html-to-text` | 60.8 | 24.2 |
| `epub3-long.epub` | 101 章 / 291 KB | `html-to-text` | 10.6 | 10.1 |
| `txt-big-utf8.txt` | 9.65 MB / 488 万字 | `decode-blocks` | 16.4 | 10.1 |
| `txt-big-gb18030.txt` | 7.32 MB / 488 万字 | `decode-blocks` | 30.9 | 11.5 |
| `txt-oneline.txt` | 1.58 MB 单行 | `decode-blocks` | 1.9 | 1.7 |
| `docx-heavy.docx` | 3000 段 + 20×6 表格 | 主 XML 读取（1.26 MB） | 4.5 | 1.3 |

读法：
- 这些是**桌面 JVM** 的数，只能纵向比较（改动前后谁快谁慢），**不能当手机耗时**；
  手机的绝对值用 `BenchProbe` 补。分段口径一致，所以两段能拼成一条完整的打开链路。
- `cold` 含 JIT 预热与首次 zip 目录读取，最接近用户第一次打开；`best` 用来判断"这段有没有被改慢"。
- `heapKb` 是 `System.gc()` 前后的 retained 堆差，噪声大，只看数量级；设备侧改用 native 堆。
- GB18030 解码比 UTF-8 慢（30.9 vs 16.4 cold），大文件中文编码是个值得留意的成本点。
- `decode-blocks` 按 `TxtDocument` 的真实切块方式（192 KB、切在换行后、长行回退续字节）测，
  和早期"整块 `new String`"的口径**不可直接比**；改口径就是为了让基线等于 App 的实际路径。

## 六点二十二、第二步：一次被证伪的优化，一次成立的优化

### 被证伪：合并 `htmlToText` 的正则遍历

**假设**：这段清洗对每章跑 10 遍全串 `replaceAll`（script、注释、br、块级、hr、td、标签、
实体、行内空白、换行两侧、连续空行），合并成 5 遍应该省三四成。

**做法**：script/注释合成一条 alternation，br/块级/hr 合成一条，行内空白与换行两侧合成一条；
用 `EpubTextDiffProbe`（301 章真实书稿 + 20 条边界样本）逐字节盯着。

**结果**：新旧各跑 7 轮，旧实现 best **19.1 ms**，新实现 **22.5 ms** —— 更慢。cold 也从 54.6 涨到 60.0。

**原因**：交替正则每次尝试多个分支的回溯成本、以及 `appendReplacement` 的逐次回调开销，
超过了省下来的那几遍线性扫描。短字符串上，多条简单 pattern 的顺序执行往往快过一条复杂 alternation。

**处理**：整段回退（`git checkout`）。差分探针保留，以后再动这段至少有一张 321 条用例的网。
红绿测试做过：把 `</td>` 的替换从 `" "` 改成 `""`，探针立刻在 edge#8 报出首个差异。

### 成立：TXT 分块解码复用 `CharsetDecoder`

**依据**：一本 9 MB 的书按 192 KB 切块要解 50 次，`new String(bytes, charset)` 每次都新建一次
解码器；基线与分解脚本都指向"解码是打开 TXT 的固定成本"。

**做法**：`TxtEncoding.newBlockDecoder` + `TxtEncoding.decodeBlock`（纯函数，JVM 可测），
`TxtDocument` 只负责持有复用件；缓冲按文件长度分配，超长单行块自动退回 `new String`。

**结果**（同一分块口径，5 轮取最好）：

| 编码 | `new String` | 复用解码器 | 变化 |
|---|---|---|---|
| UTF-8 | 12.4 ms | 9.4 ms | −24% |
| GB18030 | 12.5 ms | 11.3 ms | −10% |
| UTF-16LE（单行样本） | 2.7 ms | 1.5 ms | −44% |

**一致性**：123 个块逐字符 `equals` 全等，覆盖 UTF-8 / GB18030 / UTF-16LE 和截断 UTF-8 坏样本。
**兜底**：缓冲不够、解码器为空、任何异常，一律退回 `new String` —— 优化不能变成新的失败点。

### 顺带修掉的 bug：4 MB 单行 TXT 的强制切点会切开字符

**怎么发现的**：把基线改成按真实切块测之后，1.58 MB 单行样本解出 792 018 个字符，
而原文是 792 000 个 —— 多出的 18 个正好是 9 个块边界 × 2。

**根因**：`TxtDocument.safeCut` 只会回退"末尾是续字节"的情况
（`while (b[n-1] & 0xC0 == 0x80) n--`）。如果切点正好落在字符首字节**之后**，
`b[n-1]` 是首字节、不是续字节，循环一次都不进，于是原样切下去；
前一截缺尾巴、后一截以续字节开头，各解出一个 U+FFFD，一次切分多两个字符。
普通文本的块边界都在换行后，碰不到；只有超过 4 MB 的无换行块走强制切分才会中招。

**修法**：抽成 `TxtEncoding.safeUtf8Cut` —— 先找到末尾字符的首字节，按首字节算出它要几字节，
放得下就保留 n，放不下就退到首字节之前。`TxtDocument` 和两个基准工具共用同一个函数，
避免"探针自己切得比 App 好"这种假通过。

**验证**：单行样本字符数回到 792 000；`TxtDecodeProbe` 增加"分块解码总字符数 == 整段字符数"
这条断言，123 个块全过。

### 这一步的结论

EPUB 清洗的 10 步耗时是**均匀**的（每步 1.2~3 ms），没有单点热点，所以"挑最贵的一步优化"无效；
要再快只能做单遍扫描（手写状态机把 10 遍并成 1 遍），估计 2~3 倍，但属性引号、自闭合、
大小写等边界极多，在没法真机回归的前提下不做，记进欠债表。

这一轮真正的产出是：**1 个成立的性能优化（-24% / -10%）+ 1 个真实 bug 修复**，
以及一个被证伪并回退的假设。后者的价值不比前者小 —— 它省下了以后有人再走一遍这条路的成本。

## 六点二十三、第三步：把 docx 图片从「打开时全解」改成「画到才解」

### 为什么盯上这里

v2.8.2 的 README 把卖点定在「小体积、能看大文件」，但 `DocxView.rebuild()` 一进来就
`layoutPara → decodeImage`，把**每一个**图片 run 解成 `Bitmap` 挂在绘制指令上：

- 打开 100 张图的文档 = 一次性解 100 张，手机拍的照片一张 ARGB_8888 就是几十 MB；
- `imageCache` 是 `HashMap`，没有上限，也不淘汰；
- `onNightChanged()` 会 `rebuild()`，而 `rebuild()` 第一件事是 `imageCache.clear()` ——
  切夜间等于把全部图片重解一遍，哪怕图片颜色根本没变。

这三点叠起来就是「大 docx 打开卡、切夜间卡、切久了 OOM」。`builtNight` 这个字段
只写不读，说明以前想过「夜间只重排颜色」，但没做完。

### 怎么改的

1. `Op` 不再持有 `Bitmap`，改存 `imageData`（直接引用模型里的 `byte[]`，不复制）+ `imageSample`；
2. 排版时只 `BitmapFactory.decodeByteArray(..., inJustDecodeBounds)` 读一次宽高，
   用 `ImageScale.sampleFor(原宽, 原高, 显示尺寸)` 算出采样倍数 —— **不碰像素**；
3. 绘制时才 `imageFor(data, sample)` 解码；缓存换成 `LinkedHashMap(accessOrder=true)`，
   按 `getAllocationByteCount()` 累计，超过 48 MB 从最久未使用的开始删；
4. 缓存键是 `(byte[] 引用, sample)` 而不是 `identityHashCode` —— 后者有碰撞风险，
   碰撞的后果是「画错图」，比慢一点严重得多；
5. `rebuild()` 不再清缓存；只有 `setDocument` / `setError` 才清；
6. 每帧顺手预取下一屏最多两张（跳过已缓存的），否则快速滑动会先看到空白。

### 取舍

- **为什么用同步解码**：异步解码要处理「解码回来时已经滚走」「同一张图并发解两次」
  「ImageView 复用」等一堆状态，而一屏通常只有 2~3 张图，同步解的代价是掉一帧。
  先用最简单的，真机上如果 fling 明显卡，再改成单线程 + 优先级队列。
- **为什么采样倍数留 2 倍余量**：`sampleFor` 保证解码后的长边落在 `(want, 2×want]`。
  取更狠的倍数内存更省，但用户双指放大一点就会看到马赛克；2 倍是画质与内存的折中。
- **为什么不在 `rebuild` 里预解码首屏**：首屏本来就要画，绘制时解一次不可避免；
  提前解只是把同一份工作挪到 `rebuild` 里，还多占一次内存。

### 顺带修掉的两个真 bug

**表格高行漏画**：`onDrawContent` 用 `if (op.y > bottom) break;` 提前结束。
但表格一行的多个单元格是逐个 append 的：单元格 A 的末尾 y 很大，单元格 B 又从行首开始，
`ops` 的 y **不是全局单调**的。一行高超过一屏时，扫到 A 的末尾就退出，B 整块不画。
改成 `continue`。代价是每帧遍历全部指令（1 万条也就 0.1 ms），换来正确性。

> 本来想顺手把「找第一个可见指令」改成二分（O(n)→O(log n)），查到这里 y 不单调，
> 二分的前提不成立，于是放弃。**先确认数据结构性质，再谈算法**。

**分享进来的 docx 被判「不支持」**：`DocTypes.fromMime` 只认了 PDF / TXT / EPUB / PPTX。
从微信、QQ、浏览器「用其他应用打开」时，Intent 经常只有 MIME、名字没有扩展名，
这时 `resolve()` 会退回看 MIME —— 而 MIME 分支没有 Word，于是 docx 变成 `TYPE_OTHER`。
v2.8.2 刚把「拿不到文件名时的兜底名」改成不带扩展名，等于把更多文件推到了这条路上。
补 `wordprocessingml` → DOCX、`msword` → DOC，探针加了这两条。

### TXT 读失败不再白屏

`TxtDocument.build` 的 `catch (Throwable)` 以前会 `addLine(0,0)` 然后返回成功，
界面于是显示一张空白页。现在改成：一个字符都没读到就返回 false，让 `TxtView` 报
「无法读取这个文本文件」；读到一半失败仍返回成功（能看多少看多少）。
注意返回值语义：`false` + `lineCount>0` 是「被取消」，这条路径的界面回调已经被
generation 丢掉，不会卡在「载入中」。

### 这一轮的验证边界

- `ImageScaleProbe`：8 个具体值 + 120 组组合，检查解码后长边落在 `(want, 2×want]`；
- `DocTypesProbe`：补 docx / doc 两条，连同原有 12 条全过；
- `TxtDecodeProbe` / `EpubTextDiffProbe`：回归全过；
- 全量编译（主源码 + 39 个探针 + R）通过。

**没有做的**：真机上的内存峰值与掉帧没有数据。`DocxRenderProbe` 只能在设备上跑，
而这个环境没有设备。所以「打开快了多少、省了多少 MB」这一版只能说清机制，不能给数字。

## 六点二十四、第四步：解析层再扫一遍（v2.8.4）

前三步都在看「性能」，这一轮换了个角度：把解析层的**失败路径**逐条走了一遍。
结论是这类代码最难被用户正确描述——他们说「这页是白的」「图片没了」「编号不对」，
而不是「findEntry 没做 URL 解码」。

### 82. `p:grpSp` 里没有 `p:spTree`，所以「组合」的内容整块消失

`parseGroup` 的实现是「在组里找 spTree，找到就递归」。看着像通用写法，其实错了：

```
p:spTree      →  p:sp | p:pic | p:grpSp | p:graphicFrame     ← 顶层容器
p:grpSp       →  p:sp | p:pic | p:grpSp | p:graphicFrame     ← 组的容器（没有 spTree）
```

组的子元素标签和顶层**完全一样**，只是没有 spTree 这一层。所以找 spTree 永远找不到，
每个子元素都会落到 `else depth++` 被跳过。

这类 bug 的可怕之处是「看起来在工作」：PPT 能打开、页数正确、标题也在（标题通常在组外），
只是**组里的东西全空**。用户会以为是文件坏了。

修法是让两个容器共用同一份分发，代价是一个 `nest` 参数。顺手加了 32 层上限——
`grpSp` 嵌套 `grpSp` 是合法的，畸形文件可以嵌套几千层，把递归栈打爆成
`StackOverflowError`，而 `Error` 不会被 `catch (Exception)` 接住，进程直接没。

### 83. 「URL 里的路径」和「zip 里的名字」不是一回事

四处独立代码（`EpubLoader.open` / `EpubLoader.readBytes` / `DocxLoader.open` /
`DocxLoader.readEntry`）都写了同一段「精确 → 前导斜杠 → 按文件名扫」，**四份都没解码**。

EPUB 规范里 `href` 是 URL，epubcheck 甚至要求非 ASCII 必须转义。所以
`OEBPS/chapter%201.xhtml` 是**合法且常见**的写法，而 zip 里的条目名是 `OEBPS/chapter 1.xhtml`。
`getEntry` 找不到 → 那一章解出空字符串 → 用户看到的是「翻到这章就没了」。

修法抽成 `ZipPaths`，四层查找。两个容易踩的点：

- **不能直接 `URLDecoder.decode`**：它是 form 的规则，会把 `+` 解成空格。
  路径里的 `+` 就是加号，文件名 `a+b.txt` 会变成 `a b.txt` 而找不到。
  先 `replace("+", "%2B")` 再解码。
- **`%` 后面不一定是十六进制**：文件名真的可以叫 `100%.txt`，`URLDecoder` 会抛
  `IllegalArgumentException`。必须 catch 后原样返回，不能让它冒泡成「打不开」。

`ZipPathsProbe` 用真 zip（`ZipOutputStream` 现造）跑了 21 条，包括 `%20`、中文、
前导斜杠、`+`、裸 `%`、`%2520`、兜底命中、不存在返回 null。做过红测试：
临时禁用解码与兜底，第一条就报 `<null>`。

### 84. 多级列表的 `%2` 被填成了当前级编号

`lvlText` 是模板，`%1` 是第 1 级、`%2` 是第 2 级。原来的实现是：

```java
return lvlText.replace("%1", s).replace("%2", s);   // s 是当前级的编号
```

两个占位填同一个值。二级列表模板 `"%1.%2."`、当前二级第 3 项 → `3.3.`，应为 `1.3.`。
三级 `"%1.%2.%3."` → `4.4.4.`，应为 `2.1.4.`。

修法是把「各级当前值」和「各级格式」传进去。顺带把 `replace` 改成单遍扫描：
`replace("%1", …)` 会命中 `"%10"` 的前两个字符，虽然规范里只有 `%1..%9`，
但这种「模板替换」用扫描实现本来就更准确，也不用来回重扫整串。

`Ctx.counters` 里本来就有 `numId:ilvl → 当前值`，组装一个 `int[]` 就行。
父级还没出现（文档结构异常）时不能留下 `%3` 字样，退回当前级的值。

### 85. `setInput(in, "UTF-8")` 会覆盖 XML 声明

`XmlPullParser.setInput(InputStream, String)` 的第二个参数是**强制编码**，
传了就优先于文档里的 `<?xml encoding="..."?>`。`DocxLoader` 写死 `"UTF-8"`，
而 EPUB 和 PPTX 两个加载器都是 `setInput(in, null)`（自动判断）。

三处不一致就说明有一个是手滑。声明成 GBK / UTF-16 的 docx 不算常见，但确实存在
（部分 WPS 版本、某些第三方导出库），表现是整篇中文乱码。

### 86. 32 位哈希当持久化键，撞了就是串内容

`Prefs` 的 `"page:" + Integer.toHexString(key.hashCode())`，以及 EPUB 缓存文件名
`"epub-" + hex(hashCode) + ".txt"`。32 位，几百本书的碰撞概率约 n²/2³³。

阅读位置撞了是「跳到别的书的页码」；EPUB 缓存撞了是**打开 A 书显示 B 书的内容**——
这个没法用「小概率」说服自己，因为它不报错、不崩溃，用户只会觉得软件坏了。

换成 FNV-1a 64（`Keys.digest`，16 位十六进制定长）。旧键仍然读一次，写入只写新键，
升级后第一次打开不会把位置清零。`KeysProbe` 拿 `"Aa"` / `"BB"`（`hashCode` 都是 2112）
做对照，再跑 10 万条路径确认零碰撞。

### 87. 同一个「y 不单调」的坑，第二处

v2.8.3 修绘制漏画时发现：表格一行里的多个单元格是逐个 `sink.add` 的，
单元格 A 排完 y 已经很大，单元格 B 又从行首开始排。所以指令流的 y **不是全局单调**的，
任何 `if (op.y > xxx) break` 都是错的。

当时只改了 `onDrawContent`。这一轮发现 `paraIndexAt`（点击命中）也有同样的 break，
后果是「点表格下方的段落，命中的是表格里某一段」。改成全表遍历，并且第二段循环
（找最近的上一段）必须比较 `op.y` 取最大，不能取最后一条——不单调时「最后一条」
不等于「最下面那条」。

**教训**：修完一个「假设不成立」的 bug，要 grep 一遍这个假设还在哪些地方用着。

### 这一轮的验证边界

- `run_pure.sh` 现在 7 组：EpubTextDiff / TxtDecode / ImageScale / DocTypes /
  DocxMarker / ZipPaths / Keys，全绿；
- `ZipPathsProbe`、`DocxMarkerProbe` 的多级用例都做了红测试（退回旧实现 → 精确报错）；
- 全量编译（主源码 + 41 个探针 + R）通过；
- **PPTX 的组合修复没有探针**：`PptxLoader` 依赖 `android.util.Xml`，JVM 上是 stub。
  只能提供样本 `build/bench-samples/pptx-grouped.pptx`（组内 2 段文字，已用 python
  断言「组里没有 spTree」），真机跑
  `run_probe.sh com.QingYue.viewer.probe.PptxProbe /sdcard/bench-samples/pptx-grouped.pptx out`
  应看到「第 1 页 组标题 / 组内第一段 / 组内第二段 / 组外正文」四行。

## 六点二十五、加功能：PDF 书签与内部链接（v2.9）

前面几版都在「不加功能，把现有的做稳」。这次是真的加功能，也是第一次往 PDF 结构里伸手。

### 88. PdfRenderer 只给一张图，想要结构只能自己读文件

先把 API 面说清楚，免得下次又绕一圈：

```java
PdfRenderer(FileDescriptor / ParcelFileDescriptor)
int getPageCount()
Page openPage(int)      →  getWidth() getHeight() getIndex() render(Bitmap, Rect, Matrix, int)
```

就这些。**没有文本层、没有链接、没有大纲、没有密码参数、没有表单**。
所以：

- 「点链接跳页」不是「调用某个 API」，而是「自己解析 PDF 找到 /Annots」；
- 「加密 PDF」不是「传个密码」，而是「解密后重写对象再落盘」——这也是为什么
  文档里那条「加密 PDF 要独立项目」的判断是对的；
- 「搜索文字」要自己解释 content stream + 字体编码，等于写半个引擎。

这次只做了链接需要的那一小块：xref（表 + 流）、对象流、字典/数组/引用、FlateDecode。
约 900 行，覆盖 `/Rect` + `/Dest` 够用，别的一概不碰。

**降级是硬要求**：`open()` 失败返回 null，`get()` 失败返回 null，任何异常都吞掉。
调用方拿不到就当「这份文档没有链接」，点击退回切换工具栏。这一点必须先写进代码，
再写功能——否则「锦上添花」会变成「打不开文档」。

### 89. CropBox 不是 MediaBox，链接坐标却是用户空间

页面上真正显示的区域是 `/CropBox`（印刷厂裁切线），没写才是 `/MediaBox`。
但链接的 `/Rect` 用的是「默认用户空间」，原点跟着 MediaBox 走。

样例里 MediaBox 是 `[0 0 612 792]`、CropBox 是 `[36 36 576 756]`，于是：

```
nx = (rect.x - 36) / 540      ← 不是 /612
ny = (756 - rect.y) / 720     ← 不是 /792
```

不减那 36 点，整页链接会偏半厘米到一厘米，表现为「点下去跳到相邻页」。

继承也要注意：`/CropBox` `/MediaBox` `/Rotate` 都可以写在父节点 `/Pages` 上被所有子页继承，
遍历页树时要把它们往下传，子节点有就覆盖。

### 90. /Rotate 之后，坐标要跟着转，但归一化之后公式很干净

`/Rotate 90` 的页面在屏幕上顺时针转了 90 度。链接矩形如果原样用，点上去全错位。

先在页面内归一化成 `(u, v)`（左上原点），再按角度转：

| 角度 | 映射 | 矩形四个角 |
|---|---|---|
| 90 | `(u,v) → (1-v, u)` | `{1-b, l, 1-t, r}` |
| 180 | `(u,v) → (1-u, 1-v)` | `{1-r, 1-b, 1-l, 1-t}` |
| 270 | `(u,v) → (v, 1-u)` | `{t, 1-r, b, 1-l}` |

好处是**与页面原始宽高无关**：旋转会让宽高互换，但归一化坐标里不用管。
验证用「左上角转到右上角」这种直觉检查：90 度时 `(0,0) → (1,0)`，对得上。

### 91. 书签用「页码 + 分隔符」而不是 JSON

零依赖项目里手写 JSON 解析，等于凭空多一处会出错的地方（转义、嵌套、数字格式）。
书签只有两个字段，用 `页码<TAB>名称` 一行一条足够，而且**坏了只丢那一行**——
`decode` 里每一行独立 try，解析失败就跳过。用户宁可少一个书签，也不想升级后全没了。

代价是名称里不能有制表符和换行，`encode` 时压成空格。这一条有探针钉着：
名称里塞 `\t` 和 `\n`，断言解码回来仍然是 2 条而不是 4 条。

### 验证的边界

- `PdfParseProbe` 41 条、`BookmarkProbe` 20 条，都做了红测试；
- 四个样本覆盖：传统 xref 表 / xref stream + 对象流 / Rotate 90 / 截断损坏；
- **真机没验证**：归一化坐标是按「PdfRenderer 渲染出的位图 = CropBox 区域」推的。
  如果某个 Android 版本上它用的是 MediaBox（或者对 /Rotate 的处理和规范不一致），
  链接会整体偏移。第一次真机测试要专门看一页 `/Rotate 90` 的扫描件。

### 发出去之后又找到三个（v2.9.1）

三个都不影响正常文件，但都值得记，因为它们有一个共同的教训：
**新写一个解析器的第一天就该设好"两个上限"** ——递归深度、单次读取字节数。

1. `Parser.parse` 递归没有上限。`[[[[…]]]]` 两万层就能把栈打穿。
   `catch (Throwable)` 能接住 `StackOverflowError`，但栈耗尽后 catch 块本身也可能抛，
   属于"接住了但没完全接住"。设 64 层上限、`tooDeep` 标记、整对象丢弃，最省事。
2. `/Length` 是间接引用时走"扫 endstream"路径，原来一次读 32 MB。
   一个 PDF 里这种流可以有好几百个，累计分配上 GB。压到 4 MB，超出就放弃这个流。
3. 书签菜单在 `currentPage() == -1` 时拼出「第 0 页」——**任何 `xxx + 1` 的展示，
   都要先想清楚 `xxx` 为 -1 时是什么样**。这个模式在页码、索引、序号里到处都是。

顺带还有一个指针问题：`readLong` 解析失败前已经把 `-` 吃掉了，返回 def 时指针留在了错误位置。
所有"失败了但要返回默认值"的解析函数都该问一句：**失败时指针/游标该不该退回去？**
（同类问题在 v2.8.2 的 `grep -q` 踩过一次，那次是 shell 的管道指针。）

### 92. 项数会变的菜单，不能用 `wrap_content` 装（v2.9.5）

PDF 的 ⋯ 面板有 8 项，每项 56dp 起（带副标题约 64dp）。8 × 64 + 顶部 82dp 偏移 ≈ 594dp，
而 1080p 平板只有 **600dp 高**，扣掉系统栏就装不下，最后一项「关闭文档」被 `FrameLayout`
裁掉 —— **不只是看不见，是根本点不到**：被裁出父边界的区域不参与触摸分发。

三个容易忽略的点：

1. **项数不是常量**。同一个面板，PDF 8 项、docx 3 项、TXT/EPUB 4 项。所以它在开发者的
   手机上"够用"，在别的文档类型下就溢出。凡是 `rows.add(...)` 数量取决于运行时的容器，
   一律当"可能放不下"处理。
2. **dp 高度和分辨率不是一回事**。红米 Pad Pro 像素更高、dp 更高，所以没事；1080p 平板
   密度 2.0 时只有 600dp 高，反而更容易中。**横屏手机更窄（约 400dp）**，几乎必中。
   所以"我这台没事"不能作为判断依据。
3. **可滚还不够，底部也要让位**。加了 `ScrollView` 之后能滚到底，但如果面板 `marginBottom`
   没算 edge-to-edge 的手势条高度，最后一项会正好压在导航栏上 —— 从"被裁掉"变成"点不到"，
   症状不同、结果一样。

对照检查：`AlertDialog.setItems()` / `setAdapter()` 的列表自带 `ListView` 滚动和高度限制，
所以 EPUB 目录、书签列表不需要额外处理；只有自己用 LinearLayout 拼的菜单要手动包滚动。

**真机确认**：Android 9 / 1080p 平板（600dp 高）实测，面板可上滑，「关闭文档」完整可见
并能正常关闭。这类问题探针测不了，只能靠一台"dp 高度不够"的设备去撞。

### 93. 隐私政策里写的每一句，实现里都要能对上（v2.9.6）

给别人看之前，先把文档和代码对照一遍。最容易出事的不是"写少了"，是**写得太满**：

| 文档里的话 | 实际实现 | 风险 |
|---|---|---|
| "点击同意后使用" | 装完直接进主界面，没有弹窗 | 同意机制不存在，政策自己就违规 |
| "不读取任何文件内容" | 文件列表读了文件名、大小、修改时间 | 严格说读取了元数据，被抽查就是不一致 |
| "不复制文档内容" | `epub-<摘要>.txt` 里有整本书的文本 | 同上，而且这条最经不起翻代码 |
| "零第三方依赖" | 只有 `android.*` / `java.*` / `org.xmlpull` | 这条经得起查，但要**用 grep 核实**而不是凭印象 |

处理原则：

1. **能被代码证伪的表述，一律改成能被代码证实的表述**。"不收集个人信息" → "开发者不具备收集上传的能力，但应用会在本地读取您打开的文档"。
2. **绝对化副词是债务**。"从不"、"任何"、"绝对"、"无法" —— 每写一个，就要能指出对应的代码位置；指不出来就删。
3. **区分"我（开发者）"和"应用"**。应用在本地读了什么，是用户看得见的事实；开发者能不能拿到，是架构决定的事实。两件事写在一起才准确。
4. **第三方审阅意见要逐条核实，不能照单全改**。这次意见里"固定缓存名会串进度"就不成立 —— `docKey` 取的是 `uri`，缓存路径根本不参与。照着改会改出一个不存在的 bug，还会在 CHANGELOG 里留下假记录。

另外：条款全文要打包进 `res/raw` 让应用内能读。**不要跳浏览器**——一个自称"无网络权限"的应用去调浏览器打开链接，解释成本比多打包 25 KB 高得多。

## 六点二十六、v2.9.9p3 ~ v2.11.3：稳定性、界面改版与排序

这一段是接手后陆续修的问题，按「症状 → 根因 → 现在怎么做」记，改相关代码前先看。

1. **隐私确认的时序**：`PrivacyGate.askIfNeeded()` 的 `onAgreed` 只在用户点「同意」时调用；
   `MainActivity.onResume()` 若尚未同意直接返回，不触碰列表与权限；`ReaderActivity` 冷启动
   也必须先走隐私确认再解析文件。改启动路径时别绕过这道门。
2. **PDF 缩放闪屏**：旧位图不要先 `recycle()` 再渲染新档位；`PdfPageView` 先画旧档位位图
   （`stale`）并 `requestRender(index)`，新图就绪再替换，只置 null 不主动回收，避免
   `Canvas: trying to use a recycled bitmap` 与闪白。
3. **Zip 内部读取要有上限**：`ZipPaths.readBytes(zip, path, maxBytes)` 默认 64MB，
   `MAX_IMAGE_BYTES` 16MB；docx/pptx 图片按项传上限，`EpubLoader` 超 1600 万字符截断并
   `Result.truncated` 提示。别再用无上限的 `readAllBytes` 读压缩包条目。
4. **首页返回不重扫与排序的冲突**：2.10.0 为保留滚动位置，`onResume` 在同目录且权限未变时
   不再 `load()`；但「查看时间」排序依赖打开文档时写入的 `seen2:<摘要>`，从阅读页返回后
   列表仍是旧数据，会一直显示「尚未查看」。解法是 `Prefs.viewedRev`（每次 `setViewedAt`
   加 1），`MainActivity.refresh()` 在该排序下发现 `viewedRev` 变化才强制重载；其他排序
   保持不重扫。以后给列表加“会由其他页面改动”的状态时，也要走这种版本号判断。
5. **Toast 不要用在连续点击/错误输入上**：Android 16 的 Toast 会排队，连点几十次会刷屏
   几十秒（跳页输入非法页码、排序切换都踩过）。错误输入改成卡片内红字提示；排序状态直接
   显示在分组标题右侧（名称 / 查看时间 / 导入时间），点击循环切换，不弹任何提示。
6. **自定义 Dialog 的主题属性**：`new Dialog(this)` 默认主题没有应用自定义的 `cardBg` /
   `subText` 等属性，直接 `setContentView` 会在 inflate 时崩或取不到颜色。跳页弹窗改在
   Activity 上下文用 `LayoutInflater.from(this).inflate(R.layout.dialog_jump, null)`，再用
   `Dialog` 承载，透明背景 + `FLAG_DIM_BEHIND`。
7. **浮层与总览的层级**：`overview` 原来 `elevation=0`，会被顶栏/更多小窗（`elevation`
   3~10dp）盖住，导致“点开总览变成诡异叠加”。现在总览 `elevation=20dp`，打开前先
   `hideMorePanel()`，更多小窗打开时不再叠开总览。新增悬浮层时记得同时检查 z 序。
8. **界面改版（2.9.9sp ~ sp3）**：首页按「文件夹 / 文档」分组，新增 `item_header.xml`
   分组标题行（首行右侧带排序入口）；新增 `SettingsActivity` 与 `activity_settings.xml`，
   隐私政策/用户协议全文从阅读页 ⋯ 面板移到设置页（`PrivacyGate.showPrivacyPolicy` /
   `showUserAgreement`），并在 `AndroidManifest.xml` 以 `exported=false` 注册；阅读页新增
   自绘滑块 `seek_track` / `seek_thumb` 与底部页码胶囊，docx/pptx 不显示滑块只显示页码。
   UI 状态仍集中在 `ReaderActivity` / `MainActivity`，新增视图后记得同步 `SystemBars`
   的 padding 适配与 `toggleBars` 的显隐逻辑。
9. **文件排序**：`FileScanner.list(dir, sortMode, prefs)` 支持 `SORT_NAME`（名称升序）、
   `SORT_VIEWED`（查看时间降序，未看过的排在后面按名称）、`SORT_TIME`（修改/导入时间降序）。
   查看时间在后台线程一次性读入 `Map` 再排序，不要在比较器里反复读 `SharedPreferences`；
   文件夹与文档仍各自分组排序。
10. **条款文本改动要三处同步**：`docs/*.md` 是源，改完跑 `python3 tools/make_docs_pdf.py`
    同时生成 `res/raw/*.txt` 与 `docs/*.pdf`；界面文案（`res/values/strings.xml`）和
    隐私摘要也要同步。涉及本地保存数据的变更，必须在 `docs/privacy-policy.md` 附录 C
    增删键名并升政策版本号（v1.3 / 用户协议 v1.4 已补 `sortMode`、`seen2:<摘要>`、
   `viewedRev`，以及夜间的 `darkMain`、`darkReader`、`followSystem`）。
11. **夜间模式拆分与跟随系统**：首页/设置（外面）与阅读页各自独立，`Prefs` 用
    `darkMain` / `darkReader` / `followSystem`，旧 `dark` 只做首次兼容读取、不再写入。
    `isMainNight(Context)` / `isReaderNight(Context)` 统一处理“跟随系统时看系统深色，
    否则看各自开关”；设置页只改首页这一路，阅读页按钮只改阅读页这一路，若在跟随系统
    状态下手动切阅读页则退出跟随并把首页固定为当前系统外观。首页 `onResume` 比较
    `appliedMainNight`，变了就 `recreate()`；阅读页不重建，视图背景色必须像
    `ZoomScrollView.backgroundColor()` 那样按 `night` 直接取深浅，不能只靠主题属性。
    跟随系统依赖 `uiMode` 配置变化：清单里没有声明 `uiMode`，系统切深色会自动重建页面。
12. **阅读页「更多」小窗不要每次点击都重建**：`showMorePanel()` 原先每次点击都重新 build 行、
    清空内容并重播淡入+下落动画，连点「更多」时小窗反复闪。现在 `showMorePanel()` 在
    `morePanelUi.isShowing()` 时直接返回；点击遮罩/正文/其他顶栏按钮/拖动底部滑块时才收起。
    新增顶栏交互时记得先 `hideMorePanel()`，避免面板挂在新弹窗后面。
13. **阅读页「更多」只留四字标题 + 默认常亮**：`ReaderMorePanel.Row` 去掉说明副标题字段，
    行高保持 56dp 触控区；文案统一四个字（页面总览 / 页码跳转 / 增加书签（移除书签）/
    书签列表 / 适应宽度 / 开启常亮（关闭常亮）/ 锁定倍率（取消锁定）/ 关闭文档）。
    常亮拆成「设置里的默认值」和「本次阅读的临时状态」：`Prefs.defaultKeepScreenOn()`
    读 `keepScreenOn`（默认 `false`，隐私政策 v1.4 已同步），打开文档时读入
    `ReaderActivity.keepScreenOn`，菜单切换只改这个字段并 `applyKeepScreenOn()`，
    不写回偏好；设置页「默认常亮」开关改的是该偏好。以后不要再到阅读页直接写
    `keepScreenOn` 偏好，否则单独切一份文档会影响所有文档。

## 七、改代码时的规矩

0. **安装 apk 由用户自己来**：构建出新版本后，把 `dist/qingyue-v<版本>.apk` 的路径和
   「改了什么、验证了什么」交代清楚就结束，**不要问要不要推送安装、也不要自己去 adb 安装**。
   用户明确要求时才代劳。

1. 加了新 API 就跑 `bash tools/api26_compat_check.sh` 和 `bash tools/api28_compat_check.sh`：
   用对应版本的 jar 编译整个工程，只有被 `SDK_INT >= R` 守护的那几处报错才算通过。
   **26 是现在的最低线**，只跑 28 不够。
2. 别在 `build.sh` 里引入 Gradle，也别删 JDK-only API 那道 grep 守门。
3. **改 PDF 视图后跑 `PdfViewProbe` 并与基准图比对**：
   `bash tools/run_probe.sh ...PdfViewProbe <pdf> <输出前缀>`，和上次的图 `cmp` 一致就说明没改坏渲染。
   按页出图可用 `... <pdf> <前缀> 1080 1400 0 pages=0,20,372`。
   ⚠️ 当前这台机器上 `PdfViewProbe` 跑不起来（见坑 39），先用「装 App 真机看 + dex 比对」代替。
   用户报「某个 PDF 打不开」时，先跑 `PdfPageProbe`（逐页报告 open 异常与页面尺寸），
   不要靠猜。
4. **改 PPTX 解析后跑 `PptxProbe`**：`python3 tools/make_test_pptx.py docs` 后
   `bash tools/run_probe.sh ...PptxProbe docs/test-slides.pptx /tmp/pptx`。
5. **改 EPUB 解析后跑 `EpubProbe`**：`python3 tools/make_test_epub.py docs` 生成样本，
   再 `bash tools/run_probe.sh ...EpubProbe docs/test-epub-long.epub /tmp/epub`，
   看目录偏移是否随章节递增、跳章截图标题是否在顶部。
6. **换图标**：改 `docs/icon-source.png` 后跑 `tools/make_launcher_icon.py` 再构建，
   别手改 `res/mipmap-*/` 里的 PNG（那是生成物）。脚本会同时生成自适应前景和
   旧式 `ic_launcher.png`（只做 3 档，原因见坑 68）。
7. **改 TXT 排版/绘制后跑 `TxtViewProbe`**：
   `python3 tools/make_test_txt.py /tmp/txt` 生成样本，再
   `bash tools/run_probe.sh ...TxtViewProbe /tmp/txt/t-utf8.txt /tmp/out`。
   `t-utf8.txt` 与 `t-gbk.txt` 内容相同，两张图应**逐字节一致**（编码探测的回归）。
4. **改 EPUB 抽取 / 编码判定后跑 `EpubTextProbe`**：
   `run_probe.sh ...EpubTextProbe <某本 epub> /tmp/epub.txt`（7 项断言）。
   改 docx 取文字/复制后跑 `DocxTextProbe`：
   `run_probe.sh ...DocxTextProbe docs/test-docx.docx`（13 项断言，全 PASS 才算过）。
   docx 的编辑与写回在 v2.7.0 已删除，`DocxEditProbe` 跟着一起删了（要恢复先看坑 17）。
8. **改右侧滚动条就跑这两个探针**：几何改了就 `bash tools/run_probe.sh ...FastScrollProbe`
   （全 PASS 才算过），绘制改了就 `bash tools/run_probe.sh ...FastScrollPaintProbe /tmp/fastbar`
   并打开 PNG 看一眼（夜间/日间都要看）。两者都不用真机；手感和触摸判定仍只能真机确认。
9. **怀疑"某份 PDF 好慢"时先量，别猜**：
   `run_probe.sh ...PdfRenderCostProbe <pdf> 1080 pages=0,30,60,90`
   给出单页毫秒数；改渲染排队策略后跑 `run_probe.sh ...RenderWindowProbe`（含正常阅读的回归）。
10. **改页面总览**：几何动过就跑 `run_probe.sh ...PageOverviewProbe`（17 项断言），
    样式动过就跑 `run_probe.sh ...PageOverviewPaintProbe /tmp/ov` 看 PNG；
    想用真文档看图加 `pdf=<路径>`（会渲染真实缩略图）。手势/拖动仍只能真机。
11. **改缩略图缓存**：跑 `run_probe.sh ...ThumbCacheProbe`
    （淘汰规则、一屏可见数、按距离淘汰）。磁盘缓存/预生成 v2.5.0 已废弃，别再照坑 52–54 加回来。
12. UI 手势没法自动测：改 `ZoomScrollView` 或 Activity 里的交互，必须真机确认。
13. 探针别加 mtime 缓存（见坑 4）。
14. 探针不能并发跑（见坑 48）。
15. **改首页/阅读页样式**：先改 `tools/probe/UiMockProbe` 出图看效果，再动 `res/layout`；
    颜色走主题属性（坑 56）。改完只能真机确认。
16. **改缩略图缓存策略**跑 `run_probe.sh ...ThumbCacheProbe`（淘汰规则有过真实 bug）；
    改文档类型判定跑 `...DocTypesProbe`。取色一律用 `ThemeColors`，别再手写一份。
17. **要旧版本源码，先直接问用户**：用户手里有各版本的源码备份（至少 **v2.6.7 的完整源码**）。
    `dist/*.tar.lz4` 只是发布 APK 的压缩副本，**不是源码归档**；v2.6.x 在 `dist` 里也没有
    源码 zip（`pdfviewer-src-*.zip` 只到 v1.8）。需要找回被删的代码时不要自己拆归档、
    不要靠猜，开口要就行。
    v2.7.0 删掉的编辑管线另存了一份 `docs/docx-edit-removed-v2.6.7.zip`
    （只有 `DocxEditSession` / `DocxWriter` / `DocxSaver` / `DocxEditProbe` 四个文件，不是整份工程）。
18. **构建前先把版本号改好**：`build.sh` 会无条件覆盖 `dist/qingyue-v<当前版本>.apk`，
    只改代码不改版本，就会把已发布的同名 APK 冲掉（v2.7.0 开发时真发生过一次，
    后来从 `dist/qingyue-v2.6.7.tar.lz4` 里把那个 APK 恢复回来）。版本号两处一起改（见坑 66）。
19. **版本号怎么加**（`a.b.c`）：

    | 位 | 什么情况 | 例子 |
    |---|---|---|
    | 第一位 `a` | 较大的更新（重写/改定位/不兼容的变化） | 1.10 → **2.0** |
    | 第二位 `b` | 增加小功能 | 2.7.0 → **2.8.0** |
    | 第三位 `c` | 优化、修 bug，不加功能 | 2.6.6 → **2.6.7** |

    每次递增 `versionCode` +1，并且和 `VERSION_NAME` 一起在 `build.sh` 与
    `AndroidManifest.xml` **两处**同步（见坑 66）。删功能按"功能变化"算，走第二位。
20. **不依赖 android.\* 的探针，在普通 JDK 上就能跑**（不需要 app_process、不需要真机）：

    | 探针 | 什么时候跑 | 钉住什么 |
    |---|---|---|
    | `DocxMarkerProbe` | 改列表编号（`DocxModel.marker`） | 字母/罗马/小数/多级 `%1.%2.`，23 项 |
    | `EpubTextPureProbe` | 改 HTML 抽取或实体解码（`EpubLoader`） | 去标签/换行/实体规则，21 项 |
    | `QuickStepsProbe` | 改快捷条档位表（`QuickSteps`） | 档位范围、最近档位、越界夹取 |
    | `BackgroundLoadProbe` | 改后台加载模板（`BackgroundLoad`） | 成功/失败/页面销毁/返回 null |
    | `ImageScaleProbe` | 改图片采样（`ImageScale`） | 8 个具体值 + 120 组边界，含超大数溢出 |
    | `TxtDecodeProbe` / `EpubTextDiffProbe` | 改 TXT 分块解码 / EPUB 清洗 | 逐块、逐字节比对（见六点二十二） |
    | `ZipPathsProbe` | 改任何「按路径在 zip 里找条目」 | `%20` / 中文 / 前导斜杠 / `+` / 裸 `%` / 兜底，21 项（v2.8.4） |
    | `KeysProbe` | 改阅读位置键或缓存文件名 | 稳定性、定长、`Aa`/`BB` 不撞、10 万条无碰撞（v2.8.4） |
    | `PdfParseProbe` | 改 PDF 解析或链接坐标 | xref 表 / xref 流 / 对象流 / CropBox / Rotate / 坏文件，41 项（v2.9） |
    | `BookmarkProbe` | 改书签格式 | 往返、分隔符注入、坏行、去重排序，20 项（v2.9） |
    | `ZoomGeometryProbe` | 改缩放/点击坐标换算（`ZoomGeometry`） | 缩小状态居中、焦点锚点、PDF 链接归一化（v2.11.8） |

    最省事的是直接跑回归脚本（会自己编译并跑上面全部纯逻辑探针）：

    ```sh
    bash tools/bench/run_pure.sh            # 末行应全是 *_RESULT=OK
    ```

    想单独跑某个探针时：

    ```sh
    J=build/probe-jvm && mkdir -p $J && JAR=$HOME/android-sdk/platforms/android-34/android.jar
    javac -encoding UTF-8 -source 8 -target 8 -nowarn -bootclasspath $JAR -d $J \
      java/com/QingYue/viewer/{DocxModel,EpubLoader,QuickSteps,BackgroundLoad,DocTypes,DocItem,TxtEncoding,ImageScale,ZipPaths,Keys,PdfObjects,PdfLinks,Bookmarks}.java \
      tools/probe/{DocxMarkerProbe,EpubTextPureProbe,QuickStepsProbe,BackgroundLoadProbe,DocTypesProbe,ImageScaleProbe,ZipPathsProbe,KeysProbe,PdfParseProbe,BookmarkProbe}.java
    for p in DocxMarkerProbe EpubTextPureProbe QuickStepsProbe BackgroundLoadProbe DocTypesProbe \
             ImageScaleProbe ZipPathsProbe KeysProbe PdfParseProbe BookmarkProbe; do
      java -cp $J:$JAR com.QingYue.viewer.probe.$p | tail -1
    done
    ```
    最后一行输出 `*_PROBE_RESULT=OK` 才算过；真机上照旧用 `run_probe.sh`。
    `DocItem` 引用了 `android.net.Uri`，所以编译时要带 `-bootclasspath $JAR`，运行时这些路径不碰它。

21. **提交信息按「改了什么文件」写，不要用一个版本号盖住整个仓库**：

    GitHub 的文件列表里，每个文件/目录旁边显示的不是「文件说明」，而是
    **最后一次改动它的那条 commit message**。一个提交动了 18 个文件，
    这 18 行就全变成同一句「功能：xxx（v2.9.0）」。

    更糟的是错位：`RELEASING.md` 最后一次被改是在 v2.8.2 那个大提交里，
    于是它在列表里显示「修掉 6 个真实 bug」——点进去却是发行流程文档。

    所以：

    - 按层拆提交（解析层 / 视图层 / 资源 / 探针 / 文档），一个提交别超过 6~8 个文件；
    - message 用 `路径或模块: 做了什么` 开头，例如
      `java/PdfLinks: 链接提取与坐标归一化`、`res: 加书签图标与文案`；
    - 只有「版本号 + 文档」这类收尾工作，才允许一个提交覆盖多个顶层文件。

    已经推上去的大提交**不要重写**（force push 会让别人本地历史分叉）。
    下次动到某个文件时顺手单独提交一次，那一行自然就纠正了。

## 六点二十七、v2.11.8：缩小状态坐标换算与外部文件后台复制

1. **缩小状态的水平居中**：`ZoomScrollView.onDraw` 在内容比视口窄时把内容水平居中
   （`originX = (viewW - contentW) / 2`），比视口宽时才用 `originX = -scrollX`。
   v2.11.7 及以前的 `setZoom` / `onScale` / `onSingleTapUp` / `onLongPress` 都用
   `(scrollX + viewX) / zoom` 反算内容坐标，漏了居中偏移。结果 50% 时点页面中心会算成
   内容最右端（PDF 链接归一化 x 算成 1.015），捏合/双击从 50% 到 250% 时 `scrollX`
   被算成 1620（应为 810），画面横向跳半屏。现在统一走 `ZoomGeometry`
   （`originX` / `contentX` / `contentY` / `scrollXKeepingFocus`），并加
   `ZoomGeometryProbe` 第 11 组回归。以后改 `onDraw` 的平移/缩放，必须同步检查所有
   屏幕→内容坐标的反算。
2. **外部 Uri 复制离开主线程**：`ReaderActivity` 的五个 `open*Uri` 以前都在 `onCreate`
   里同步 `IncomingFiles.copyToCache`（TXT/DOCX/EPUB/PPTX 必走，PDF 在 fd 拿不到时走），
   大文件或慢 provider 会卡住打开页。v2.11.8 起统一经 `copyIncoming()` → `BackgroundLoad`
   在后台复制，回调仍由页面存活判断保护；成功后才打开视图，期间保留原有载入提示。
   缓存名（`incoming.*`）不变；同一 cacheName 的复制带代次，每个任务先写
   `cacheName.<代次>.tmp`，只有最新代次能改名成目标文件，旧任务晚完成时丢弃自己的
   临时文件，避免旧内容覆盖新打开的文件。
3. **探针自身**：`DocxRenderProbe` 的 `LAYOUT_MS` 原来写的是 `t2 - t2`，永远是 0，
   改为 `t3 - t2`。
4. **验证边界**：本环境（无 window 服务）仍跑不了实例化 View 的探针（坑 39）；
   缩放只验证了纯函数，外部 URI 复制只过了编译。真机需分别试：低于 100% 的捏合/双击/
   链接点击，以及各格式从「打开方式」进入。

## 六点二十八、v2.12.0：全文搜索、TXT 章节目录与纸张护眼

1. **搜索不要复用 TxtDocument 的共享缓存**：`lineText` 的 `cachedChunk/prevChunk` 是主线程
   绘制用的可变字段。后台搜索/章节识别改走 `scanChunks`，自己开 `RandomAccessFile` 和
   新的 `new String(data, charset)`，只读 `chunkChar/lineStart` 这些构建后不再变的索引；
   偏移与 `lineStart` 同一坐标系（解码字符流绝对偏移），高亮时用 `lineStartChar/lineEndChar`
   换算。搜索命中上限 500，按块扫描，跨越换行/块的短语不保证命中（chunk 边界在换行后）。
2. **DOCX 搜索偏移必须与绘制文本一致**：`DocxSearch.paraDisplayText` 必须和
   `DocxView.buildSpannable` 完全同源：marker + 两个空格、run 文本先
   `TextCompat.sanitize` 再 tab 转空格、图片跳过、`lineBreak` 保留换行。emoji 清理会把
   代理对缩成一个空格，所以不能直接用 `DocxText.paraText` 的原始偏移去加 span。
   高亮通过 `BackgroundColorSpan` 做，`setSearch` / `setActiveSearchHit` 会触发 `rebuild()`。
3. **TXT 章节识别走保守规则**：`TxtChapters.matchLine` 只认常见标题开头（第 N 章/回/卷…、
   序章/楔子/尾声/番外、Chapter N），拒绝超 60 字、句末标点、点线目录行，避免把正文
   误判；`TxtDocument.detectChapters` 按块按行扫描，最多 5000 条，加载完在后台跑，不阻塞阅读。
4. **纸张护眼的边界**：它是阅读页的画布配色，不重建 Activity 主题（首页/设置仍走原有
   日间/夜间主题）。`ZoomScrollView.paper` 与 `night` 互斥，由 `ReaderActivity.applyPaperTheme()`
   按 `prefs.paperReader() && !night` 同步三个视图；PDF 页面用 `PDF_TINT` 淡暖色叠层而不是
   重新渲染位图，避免破坏夜间反色/缩放缓存。`paperReader` 已写入隐私政策 v1.5 附录 C。
5. **搜索 UI 细节**：搜索条与顶栏同高、位于同一坐标，打开时隐藏 topBar/quickBar，关闭恢复；
   返回键优先关搜索；搜索栏文字变化做 260ms 防抖，IME 搜索立即执行；`searchSeq` 防止旧
   任务晚返回覆盖新结果；`DocxSearch` 与 `TextSearch` 都有第 12 组 `SearchChaptersProbe` 钉住。
6. **已知边界**：PDF 无文字层，搜索/文字选择仍未做；DOCX 搜索按段进行（跨段短语不命中），
   上限 500 条；TXT 跨块的查询（如包含换行）不保证命中；这些先保持最小实现，后续有需要
   再扩展。

## 六点二十九、v2.12.1：结构整理（行为不变）

1. **ReaderActivity 再瘦身**：v2.12.0 后它涨到 1710 行；把边界清楚、持有 View 的
   交互块拆成 5 个同包类：`ReaderSearchController`（搜索条 + 后台查找 + 高亮）、
   `ReaderTxtChapters`（TXT 章节识别与弹窗）、`ReaderJumpDialog`、`ReaderBookmarkDialogs`、
   `ReaderTextCopy`。`ReaderActivity` 只保留生命周期、格式路由、顶/底栏、总览与快捷条，
   降到约 1110 行。以后再加阅读页弹窗/浮层优先写独立类，避免再堆回 Activity。
2. **DocxView 图片缓存抽成 DocxImageCache**：缓存键（同一 `byte[]` 引用 + 采样倍数）、
   只读文件头的宽高缓存、48 MB accessOrder 淘汰全部收进该类；`DocxView` 只保留
   `images.imageFor/bounds/contains/trim/clear` 调用，夜景/转屏重排时仍故意不清缓存。
3. **重构验证**：只搬代码不改行为；全量编译 + 12 组纯逻辑回归 + API 26/28 兼容检查通过。
   视图类仍无法在无 window 服务的环境实例化，涉及 UI 的改动仍需真机确认。

4. **CI（v2.12.1 之后）**：新增 `.github/workflows/ci.yml` + `tools/check_version.sh`。
   workflow 在 ubuntu-latest 上装 JDK 17，用 runner 的 Android SDK + sdkmanager 补齐
   android-36 / android-28 / android-26 平台，跑版本一致性、14 组纯逻辑回归、API 26/28 审计，再以
   `SIGN=0` 构建未签名 APK 并上传 artifact。runner 是 x86_64，工具链直接取 build-tools；
   签名仍只在本地做，CI 不保存 keystore。`api_compat_check.sh` 默认从 `$HOME/android-sdk`
   找平台，workflow 里用软链把 SDK 指过去，避免了改脚本行为。

## 六点三十、v2.13.0：设置页补齐、PDF 大纲与搜索打磨

1. **设置页数据操作的安全边界**：`StorageCleanup` 只接受调用方传入的目录（设置页传
   `getCacheDir()`），递归统计/删除时不跟随符号链接；清理缓存保留 cache 目录本身。
   `Prefs.clearReadingRecords` 只按前缀删除 `page2:`/`zoom2:`/`seen2:`/`bm:` 和旧的
   `page:`/`zoom:`，并移除 `viewedRev`，不动字体、主题、排序、目录等设置；删除前必须
   二次确认，因为不可恢复。版本号从 `PackageManager` 实时读取，避免与 build.sh 漂移。
2. **PDF 内置大纲**：`PdfOutline` 复用 `PdfObjects`，页树映射对象号→页序；标题先看
   UTF-16BE/LE BOM 再退回 Latin-1；目标页支持 `/Dest` 数组、`/A /GoTo /D`、Catalog
   `/Dests` 字典与 `/Names /Dests` 名字树；用 visited 集合防 `/Next` 环路、限制 2000 条。
   只对本地文件路径做解析（`openDescriptor` 直接拿 fd 时无路径；分享进来的 PDF 暂不解析
   大纲，除非走缓存回退）。有目录才在 ⋯ 面板出现「文档目录」，失败静默降级。
3. **搜索打磨**：`TextSearch.Cancel` 是 volatile 标志；TXT 按块扫描、DOCX 按段扫描每个
   循环都检查它，避免大文件旧搜索白跑。`TextSearch.snippet` 折叠空白并补省略号；
   `TxtDocument.findMatches` 返回 `SearchOutcome{starts,snippets,truncated}`，
   `DocxSearch.Result` 加平行 `snippets`；控制器点 `searchCount` 弹出 AlertDialog 结果
   列表跳转。搜索词仍不落盘。
4. **探针**：`PdfOutlineProbe` 第 13 组（多级、UTF-16 标题、GoTo、命名目标、无大纲/
   缺文件）、`StorageCleanupProbe` 第 14 组（递归大小、清空保留目录）；`make_samples.py`
   生成 `pdf-outline.pdf` 并让 `run_pure.sh` 在样本缺失时重建。
5. **验证边界**：设置新卡片、大纲弹窗与结果列表都是 UI 路径，需真机确认；PDF 文字层
   搜索/选择仍未做。

## 八、还欠着的债

| 项 | 说明 |
|---|---|
| 设备侧基线还没跑过 | `tools/probe/BenchProbe.java` 只做了编译验证（含全量探针 + 主源码一起 javac），没有 Android 环境所以没跑出真机数字。第一次在有设备的机器上跑 `run_probe.sh` 时要把结果补进六点二十一的表。 |
| PDF 链接坐标没在真机验证 | 归一化公式假设「PdfRenderer 渲染出来的位图就是 CropBox 区域」。探针只能证明公式自洽（手算期望值），证明不了和 Android 实现一致。真机要专门看一页 `/Rotate 90` 的扫描件，点链接跳的是不是对的页。 |
| PPTX 组合修复没有自动回归 | `PptxLoader` 依赖 `android.util.Xml`，JVM 上是 stub，写不了纯 JVM 探针。样本已备好（`build/bench-samples/pptx-grouped.pptx`，组内 2 段文字），真机跑一次 `PptxProbe` 即可确认。同理，`DocxLoader` 的多级编号组装（`nextMarker` 取 `values` 那几行）也只在纯函数层钉住了 `marker`，端到端没有跑过。 |
| `PptxLoader` 的 7 个 `while (depth > 0)` 只加了一半的 END_DOCUMENT 保护 | `walkShapes` 加了，`parseShape` / `parseParagraph` / `parseRun` 等还没加。KXmlParser 在文档截断时会抛 `XmlPullParserException`（不是死循环），所以目前不会卡住，但换成别的解析器就不一定。 |
| `htmlToText` 仍是 10 遍全串扫描 | 六点二十二证明了"合并成复杂 alternation"更慢，正确解法是单遍状态机（一次遍历完成标签删除/替换 + 实体 + 空白归一），估计 2~3 倍。但边界多（属性里的 `>`、自闭合、注释、script 内容），必须有真机回归再动。 |
| docx 图片是「画到才解」的同步解码 | 六点二十三：首次滚到一张没显示过的图，那一帧要现场解码（几十毫秒），预取只提前一屏、每帧两张，fling 特别快时仍可能先见空白。真机上若明显，改成单线程解码 + 优先级队列（当前视口 > 下一屏 > 其余）。 |
| `ImageScale` 的 2 倍余量是经验值 | 解码后长边落在 `(want, 2×want]`。想要更省内存可以收紧到 1.5 倍，但放大时的观感会变差；需要真机对比截图才能定。 |
| `ReaderActivity` 约 1110 行 | v2.12.1 已把搜索、TXT 章节、跳页/书签弹窗、复制工具拆成独立类；剩下顶栏/快捷条、⋯ 面板、页面总览、格式打开与生命周期，仍绑着界面状态。再拆前先想清楚 UI 没法自动回归。 |
| ⋯ 面板与几个弹窗仍在 `ReaderActivity` 内 | `showMorePanel`（约 70 行）、`showJumpDialog`、`showParagraphText`、目录弹窗都直接持有 Activity 的 View。要拆可先做「只构建 View、回调由 Activity 给」的 `ReaderTocPanel` / `ReaderJumpDialog`，和已有的 `ReaderMorePanel` 同一种做法。 |
| `PdfPageView` 的位图缓存仍在类内（约 150 行） | 可以抽成 `PageRasterCache`。没做是因为并发细节多，收益是"更短"而不是"更对"。 |
| PDF 渲染宽度上限 2000px | 3 倍以上放大发虚。真正解法是分块渲染（只渲染可视区域的高分辨率切片）。 |
| `DocxView` 约 720 行 | 图片缓存已拆成 `DocxImageCache`；剩余段落排版、表格排版与绘制指令流仍在一个类里，再拆可按「排版 / 绘制」两块分。 |
| Android 8.0 真机验证 | v2.8.0 只做了 minSdk 26 + 编译审计 + 探针；8.0 的旧 PDFium 行为（尤其 native 崩溃）没验证过，见坑 69。 |
| 功能上没做的 | 自动裁剪白边、加密 PDF、PDF 文本选择/搜索等。取舍理由见 [CHANGELOG](CHANGELOG.md) 的"有意没做"清单。TXT/DOCX/EPUB 已有全文搜索与高亮，PDF 暂无文字层解析。 |
| 查看时间的局限 | `seen2:<摘要>` 只在打开受支持的文档且成功进入阅读页时写入；从外部 Uri 打开的临时文件无法回写原文件，排序时按「尚未查看」处理；目前也没有单独清除查看记录的入口（只能清除应用数据）。 |
| 首页排序的读取开销 | `SORT_VIEWED` 每次加载会对目录内每个条目读一次摘要键；目录极大时可考虑缓存查看时间或批量读取，当前只适合普通文件夹。 |
| 首页列表无搜索 / 长按操作 | 尚未做按文件名搜索、长按重命名/删除/分享；目录内文件极多时也没有分页或增量显示。 |
| 设置页仍可补充 | v2.13.0 已补清除缓存/清除阅读记录/版本号/开源许可；仍无「更新日志」原文页、字号/行距等阅读外观细项。 |
