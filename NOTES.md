# 开发笔记：踩过的坑与接手须知

这份文档不是使用说明（那个看 [README](README.md)），而是写给**要改这个工程的人**。
下面每一条都是真实踩过的坑，格式是「症状 → 根因 → 所以代码里为什么这么写」。

## 一、代码地图

| 文件 | 管什么 | 备注 |
|---|---|---|
| `MainActivity` | 文件列表、权限引导、系统「打开文件」 | |
| `ReaderActivity` | 阅读界面的胶水：打开文档、顶栏按钮、编辑弹窗 | 依赖下面所有 |
| `ZoomScrollView` | 连续滚动 + 缩放 + 惯性的**唯一实现** | 被两个阅读视图继承 |
| `PdfPageView` | PDF：渲染、位图缓存、页面排版 | 继承 `ZoomScrollView` |
| `TxtView` | TXT：字号、绘制、与后台排版的胶水 | 继承 `ZoomScrollView` |
| `TxtDocument` | TXT 分块读 + 编码探测 + 折行索引 | 纯 IO/排版，可 headless 验证 |
| `DocxView` | docx：把模型排版成绘制指令流 | 继承 `ZoomScrollView` |
| `DocxModel` / `DocxLoader` | docx 中间模型 / OOXML 解析 | 纯数据、纯解析，不碰界面 |
| `DocxEditSession` | 编辑指令集 + 撤销重做快照 | 纯数据，非破坏性 |
| `DocxWriter` | 把编辑写回 docx（只改被碰过的段落） | 纯 IO |
| `DocxSaver` | 保存管线：备份、生成、校验、落盘 | 用 `DocxWriter` |
| `NightFilter` | 智能反色（只反灰阶像素） | 纯函数 |
| `Prefs` | 本地设置 | |

有一条经验值得记住：**纯函数/纯数据的部分（模型、解析、写回、滤镜）都能在 app_process 里
headless 验证；绑在 View/Activity 上的只能真机试。** 所以新功能尽量往前者放——
能不能自动验证，直接决定了它会不会长成没人敢动的一团。

## 二、构建环境

### 0. 环境重装过，先跑自检
2026-10-18 重装 App 把 `$HOME` 里的 JDK/aapt2/android-sdk 一起清掉了，工作区（`/sdcard`）没丢。
现在恢复流程是：

```bash
bash tools/check-env.sh          # 只读自检，一条命令看还缺什么
bash tools/install-toolchain.sh  # 缺就重建：装 JDK17 + aapt2 + d8 + apksigner + android-34/28 jar
source tools/env.sh              # 交互式排查时把 PATH/JAVA_HOME 装进当前 shell
```

**离线恢复**：本机工作区里的 `../toolchain-backup/`（不在本仓库，233 MB 压缩 / 790 MB 解包）
是当时环境打的包，重装后不联网也能还原：

```bash
bash ../toolchain-backup/restore.sh
```

快照只含工具链文件，不含 deb 缓存，`lib/jvm/java-21-openjdk` 也排除了（实测 d8/apksigner
走 PATH 里的 java 17，用不到 21）。

`install-toolchain.sh` 是幂等的（工具齐全就直接跳过，`FORCE=1` 才重装），但它装的东西在
App 私有目录里，**卸载重装 = 全没**；所以每次大改环境后至少跑一次 `check-env.sh` 存个底。
工具链本身仍是 aarch64 原生 + 纯 Java，没有 Gradle。

**恢复验证**（2026-10-18 重装后）：`run_probe.sh ... PdfViewProbe <测试pdf>` 的出图与
`生成文件/pdfview_after_0.png` **逐字节相同**（md5 `4908777f…`），说明 aapt2/javac/d8/
app_process/Skia 整条链路恢复得和重装前完全一致。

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

## 五、docx 解析、渲染与写回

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

## 七、改代码时的规矩

1. 加了新 API 就跑 `bash tools/api28_compat_check.sh`：用 android-28 的 jar 编译，
   只有被 `SDK_INT >= R` 守护的那几处报错才算通过。
2. 别在 `build.sh` 里引入 Gradle，也别删 JDK-only API 那道 grep 守门。
3. **改 PDF 视图后跑 `PdfViewProbe` 并与基准图比对**：
   `bash tools/run_probe.sh ...PdfViewProbe <pdf> <输出前缀>`，和上次的图 `cmp` 一致就说明没改坏渲染。
   按页出图可用 `... <pdf> <前缀> 1080 1400 0 pages=0,20,372`。
   用户报「某个 PDF 打不开」时，先跑 `PdfPageProbe`（逐页报告 open 异常与页面尺寸），
   不要靠猜。
4. **换图标**：改 `docs/icon-source.png` 后跑 `tools/make_launcher_icon.py` 再构建，
   别手改 `res/mipmap-*/` 里的 PNG（那是生成物）。
5. **改 TXT 排版/绘制后跑 `TxtViewProbe`**：
   `python3 tools/make_test_txt.py /tmp/txt` 生成样本，再
   `bash tools/run_probe.sh ...TxtViewProbe /tmp/txt/t-utf8.txt /tmp/out`。
   `t-utf8.txt` 与 `t-gbk.txt` 内容相同，两张图应**逐字节一致**（编码探测的回归）。
4. **改 docx 写回后跑 `DocxEditProbe`**，再做一次独立交叉校验（Python 的 zipfile + minidom，
   别用自己写的解析器自证）。
5. UI 手势没法自动测：改 `ZoomScrollView` 或 Activity 里的交互，必须真机确认。
6. 探针别加 mtime 缓存（见坑 4）。

## 八、还欠着的债

| 项 | 说明 |
|---|---|
| `ReaderActivity` 仍偏大（~710 行） | 里面是三类东西：文档打开/解析、编辑会话管理、UI 弹窗。保存管线已经抽到 `DocxSaver`；**下一步该抽的是"编辑会话管理 + 弹窗"成 `DocxEditController`**，让 Activity 只做胶水。收尾版没做，因为 UI 逻辑无法自动验证，动它的风险大于收益。 |
| `PdfPageView` 的位图缓存仍在类内（约 150 行） | 可以抽成 `PageRasterCache`。没做是因为并发细节多，收益是"更短"而不是"更对"。 |
| PDF 渲染宽度上限 2000px | 3 倍以上放大发虚。真正解法是分块渲染（只渲染可视区域的高分辨率切片）。 |
| `DocxView` 730 行 | 段落排版、表格排版、绘制指令流都在一个类里；要拆可按这三块分。 |
| 功能上没做的 | 自动裁剪白边、页面总览缩略图、加密 PDF、PDF 文本选择/搜索。取舍理由见 [CHANGELOG](CHANGELOG.md) 的"有意没做"清单。 |
