# 变更记录

## v1.8 (versionCode 9) — 换图标

- 启动器图标换成「蓝色圆盘 + 白色文档 + 眼睛」新图（原图见 `docs/icon-source.png`）。
- **仍是自适应图标**（`mipmap-anydpi-v26`）：前景是各密度位图，背景是卡片底色 `#F2F7FE`，
  圆形 / 方形遮罩下都不会露白边（预览图：`docs/icon-adaptive-circle.png`、
  `docs/icon-adaptive-squircle.png`）。
- 生成工具 `tools/make_launcher_icon.py`：**纯 Python**（自己实现 PNG 解码/编码 + 面积平均缩放），
  不引 Pillow。图案在 108dp 画布上占 80%，改这个比例就能整体放大/缩小。
- 删掉了旧的「白纸 + 灰描边」矢量前景与背景 drawable；`roundIcon` 一并指向新图标。

## v1.7 (versionCode 8) — TXT 阅读 + PDF 倍率滑块 / 倍率锁定

### 1. 新增 TXT 阅读

- **分块读，不整份进内存**：顺序读文件，块边界只落在换行之后，所以每块都能独立解码
  （不会把多字节字符切两半）。只保留「每个显示行的字符区间 + 块字节偏移」，
  屏幕要画哪几十行就回读哪一块；100 MB 的 txt 也不会把内存吃光。
- **自动排版**：按当前宽度折行；英文单词不拦腰截断，中文标点不落行首，emoji 不劈成两半。
- **编码**：BOM（UTF-8/UTF-16LE/BE）、无 BOM 时严格试 UTF-8，失败按 GB18030（兼容 GBK/GB2312）。
- **字号调节**：左上角滑块（12–40 sp），松手后后台重新排版；字号记在本机。
- 支持夜间模式、滚动百分比、末尾提示；超过 200 万行只索引前一部分并提示。

### 2. PDF 倍率手动调节

左上角滑块，档位 **50% / 80% / 100% / 120% / 150% / 200%**。
捏合缩放后滑块跟着回显最近档位；倍率记在 Prefs 里，下次打开自动恢复。

### 3. PDF 倍率锁定

右上角「锁定 / 已锁定」按钮。锁定后**手势**（捏合、双击）不再改变倍率，滑块仍可用
（点滑块就是明确要改，不该拦）。锁定状态不持久化：重新打开默认不锁，但保留上次倍率。

### 过程中踩到的坑（已写进 NOTES）

- 对整段调用 `Paint.breakText` 是 O(n²)：600 KB 的单行文件要 5 秒以上；
  改成每次只量 256 字（放不下再扩到 4096），降到 1.4 秒。
- 字号变化时「保持阅读位置」的比例必须用**旧行高**算，先改行高再算就是错的。
- 快捷条是浮层，`GONE` 时 `getHeight()` 为 0，不能拿它算文本顶部留白。

### 验证

- `TxtViewProbe`（新增，headless）：UTF-8 与 GBK 两个样本渲染结果**逐字节相同**；
  600 KB 单行 12766 行、1.2 MB / 20000 行都在 1.5 秒内完成排版；字号 18→30 行数 442→754，折行正确。
- `PdfViewProbe` 回归：第 1 页 / 第 373 页与 v1.6 逐字节相同（md5 `c4efdc8e…` / `2ed352c2…`），
  说明新增的倍率/锁定逻辑没有动到渲染。
- `api28_compat_check.sh` 通过（Android 9 可运行）。

## v1.6 (versionCode 7) — 修「某些 PDF 在 Android 9 上整本打不开」

### 症状

用户反馈：有些 PDF 在这台 Android 16 机器上正常打开，在要求适配的 **Android 9** 机器上
直接打不开（提示「无法打开该文档」）；同样的文件用百度网盘自带的阅读器能正常看。

### 根因

拿到的样本 `结构化学基础.pdf`（9.3 MB，373 页，全页 CCITT G4 扫描图，未加密）里，
**页树引用了 24 个在文件中并不存在的页对象**（对象 77、81…173，对应第 21–44 页）。
文件本身能用——新版 PDFium 给这些页返回 0x0 的占位页，百度网盘的阅读器也会跳过，
所以别人打得开。

而 Android 9 的 PDFium（2018 年版）在 `fpdfsdk/fpdfview.cpp` 里是这样的：

```cpp
CPDF_Dictionary* pDict = pDoc->GetPage(page_index);
if (!pDict) return nullptr;     // ← 页对象缺失，直接返回空
```

JNI 层拿到空页就抛 `IllegalStateException("cannot load page")`。我们的
`initRendererAsync()` 为了排版**逐页**取尺寸，没有逐页容错：

```java
for (int i = 0; i < n; i++) {
    PdfRenderer.Page p = r.openPage(i);   // 第 20 页这里抛异常
    ...
}
```

异常一路冒到外层 `catch (Throwable)` → `postError(pdf_failed)` →
**一页坏了，整本书打不开**。（Android 16 的 pdfclient 不抛，所以同一个文件在新机器上正常。）

### 修改

1. **逐页容错**：单页 `openPage`/取尺寸失败只把该页标记为坏页，用相邻页的宽高比占位，
   继续解析其余页；只有当**所有页都不可用**时才判定文档打不开。
2. **坏页占位**：坏页画灰色页面 +「第 N 页 数据在文件中缺失」（渲染失败则是「第 N 页 无法显示」），
   页码与文件声明的一致，不会因为跳过而错位。
3. **不再无限重试**：以前渲染异常被 `catch (Throwable)` 吞掉、位图留空，下一帧又发起同样的
   渲染请求 —— 表现是整页永远停在「渲染中」。现在失败即标记坏页并停止重试。
4. **位图尺寸上限**：单页位图限制在 600 万像素（约 24 MB ARGB）以内，超了就降分辨率，
   避免"页面特别长/特别大"的 PDF 在低内存机器上 `Bitmap.createBitmap` 直接 OOM。
5. 文档级失败时，错误提示里带上异常信息（以前 `getMessage()` 为 null 会显示 "null"）。
6. 构建产物改名带版本：`dist/pdfviewer-v1.6.apk`（`build.sh` 顶部的 `VERSION_NAME` 决定），
   以后多个版本并存也不会装错。

### 验证

新增 `tools/probe/PdfPageProbe.java`（headless，不装 App）：逐页报告「能不能开、多大、渲染有没有抛错」，
用来把这类问题一步定位到「整份打不开」还是「某几页打不开」。

```
$ run_probe.sh ...PdfPageProbe 结构化学基础.pdf 18 8
PAGE_COUNT 373
PAGE 18 size=595x842 ink=57%
PAGE 19 size=595x842 ink=53%
PAGE 20 size=0x0 ink=0%      ← 文件里这 24 页的页对象不在
...
```

改后 `PdfViewProbe` 出图：第 1 页、第 373 页与改动前**逐字节相同**
（md5 `c4efdc8e…` / `2ed352c2…`），第 21 页变成占位页 —— 正常页的渲染没有被动到。

另外补了两样可以长期用的东西：

- `tools/make_missing_page_pdf.py` + `docs/test-missing-pages.pdf`：造一份"页树引用不存在页对象"
  的小样本（5 页里第 3 页悬空），不用依赖那本书就能回归这个 bug；
- `PdfViewProbe` 支持按页出图：`... <pdf> <前缀> 1080 1400 0 pages=0,20,372`。

## v1.5 (versionCode 6) — 代码整理 + 开发笔记

功能没有新增，这一版只做结构和文档。起因是自查时发现两处"屎山苗头"：

### 1. `PdfPageView` 没复用 `ZoomScrollView`，手势/滚动/缩放有两套实现

v1.1 为了修缩放 bug 抽出了 `ZoomScrollView`，但只有 docx 视图继承了它；
`PdfPageView` 仍留着自己那套 `Scroller`/`GestureDetector`/`ScaleGestureDetector`/
`clampScroll`/`maxScroll*`/`computeScroll`/`onTouchEvent`（约 200 行），
也就是说以后改手势要改两处、很容易漂移。

现在 `PdfPageView extends ZoomScrollView`，只保留 PDF 特有的：渲染、位图缓存、页面排版、智能夜间。
**828 → 689 行**，且重复实现被彻底消除。

顺带在基类加了 `onZoomSettled()`（缩放缓下来才回调），把"捏合过程中不重渲染"这个 v1.1 的行为
从 PDF 里挪到基类语义上——它是手势层的知识，不是 PDF 的知识。

### 2. `ReaderActivity` 混着界面和 IO

把**保存管线**（备份原文件 → 生成新文件 → 回读校验 → 写到你选的位置）抽成了 `DocxSaver`，
Activity 只留弹窗和按钮（它本来就是界面胶水）。746 → 710 行。

### 3. 重构是怎么验证的（不是"看起来更干净"）

新写了 `tools/probe/PdfViewProbe.java`：不安装、不授权，直接实例化 `PdfPageView`，
等后台渲染完，画到 Bitmap 输出 PNG。流程是**改前存基准图 → 改后再出图 → `cmp` 逐字节比对**：

```
slice 0/1/2: 完全一致 ✅
```

这同时补上了 `PdfPageView` 一直没有的自动回归手段：以后改它，能拿图对比，
不必只靠真机手感。

### 4. 新文档：`NOTES.md`

把所有踩过的坑按「症状 → 根因 → 所以代码为什么这么写」整理成 20 条，外加代码地图、
改代码的规矩、以及**明确列出的技术债**（哪里还能拆、为什么收尾版没拆）。
起因：这个项目里有些写法（比如惯性要取反、夜间要按像素处理）如果没人写下来，
后来的人只会觉得"为什么这么怪"，然后改坏。

### 过程中定位到的一个环境坑

`app_process` 探针里 **`Looper.loop()` 一旦返回，进程立刻被杀**（SIGKILL 137），
而且 posted runnable 里的未捕获异常也是同样下场（连堆栈都看不到）。
探针因此改成全事件驱动、最后 `System.exit(0)`。这条也记进了 NOTES.md。

---

## v1.4 (versionCode 5) — PDF 阅读优化

用户反馈：「夜间模式只对黑白 PDF 有效，彩色 PDF 会变色」。这轮针对 PDF 阅读做了一轮审计与优化。

### 智能夜间（替换原来的整页反色）

原实现用 `ColorMatrixColorFilter` **整页反色**，彩色内容一律变负片。
新实现 `NightFilter.smartInvert()` 逐像素判断色度（max−min）：

| 像素类型 | 处理 |
|---|---|
| 近似灰阶（黑字、白底、灰线），色度 ≤ 30 | **反色** → 黑字白底变成白字黑底 |
| 有彩色（照片、图表、彩色标题、印章） | **原样保留** |

逐行处理（`getPixels`/`setPixels` 单行缓冲），避免为整页再分配一份 `int[]`
（2000×2800 的整页数组要 22MB）。实测 **35ms/页**（1000×1415），发生在后台渲染线程，
不影响滑动；模式切换时缓存位图会整体失效重渲染，且渲染回调会校验"请求时的模式"，
避免把旧模式的位图当成新模式的。

**数值验证**（`tools/probe/NightProbe.java`，真机跑）：

```
彩色像素: #ffff0000 -> #ffff0000   色度=255   ✅ 保持不变
角落背景: #ffffffff -> #ff000000   ✅ 已反色
SMART_NIGHT_MS=35
```

对比图见 `docs/pdf-night-day.png` 与 `docs/pdf-night-smart.png`。

另加「暗色」档：不反色，只把页面整体压暗（`0x66000000` 蒙层），适合照片/图表为主的文档。
夜间按钮现在按 **日间 → 智能夜间 → 暗色 → 日间** 循环。

### 其他四项

| 项 | 说明 |
|---|---|
| 阅读时常亮 | `FLAG_KEEP_SCREEN_ON`，默认开，可关（⋯ 菜单）；解决看 PDF 时屏幕自动熄灭 |
| 适应整页 | ⋯ 菜单可在「适应宽度 / 适应整页」间切换；适应整页按首页高宽比把整页塞进视口高度 |
| 位图内存自适应 | 按 `ActivityManager.getMemoryClass()` 取一半（夹在 16–96MB）作为位图预算，低配老机型自动降级，降低 OOM 风险 |
| 首页不再被顶栏遮挡 | 按顶栏实际高度给页面视图加 `topInset`，内容从顶栏下方开始 |

偏好（夜间档、适应方式、常亮）都持久化，下次打开沿用。

### 审计中还发现、但**本轮有意没做**的项

| 项 | 为什么先不做 |
|---|---|
| **自动裁剪白边** | 收益最大（手机上文字能大 30%+），但要先用低分辨率渲染分析每页内容框，会改变布局与首屏时序，想先跟你确认再加 |
| 页面总览（缩略图网格跳页） | 新功能，对长文档很有用，工作量中等 |
| 加密 PDF 支持 | 要自研 PDF 标准加密（RC4/AES + 标准安全处理器），是个独立项目 |
| PDF 文本选择/复制/搜索 | 要自研文本层提取（解析 content stream 与字体编码），工作量大 |
| 渲染宽度上限 2000px | 3x 以上放大仍会发虚；真正解法是分块渲染，属较大改造 |

---

## v1.3 (versionCode 4) — docx 简单编辑

新增「改现有 docx 的文字」这条链路。APK 62 KB → 74 KB。**仍然零第三方库、不新增任何权限、minSdk 28 不变。**

### 设计：非破坏性编辑

打开文档后**不在原文件上做任何修改**，只在内存里累积「改过哪些段落」的指令集
（`DocxEditSession`）；撤销/重做就是这份指令集的历史快照。点保存时才生成新文件。

写回（`DocxWriter`）走**外科手术式**而不是"重新生成整个文档"：

| 做法 | 效果 |
|---|---|
| zip 里除 `word/document.xml` 外**原样复制** | 页眉、脚注、图片、主题、样式定义全不动 |
| `document.xml` 流式解析 + 流式序列化**逐节点照抄**（保留原前缀与属性） | 域代码、公式、文本框等"我不认识的节点"不会被丢掉 |
| 只改被碰过的那几段：`<w:t>` 文字、`w:pPr/w:jc` 对齐、整段删除、新增段 | 没碰过的段落一个字节都不变 |

段落用「按文档顺序摊平后的序号」定位（`DocxModel.flatten`），写回时按同样顺序遍历 XML，
因此**表格单元格内的段落也能对上**。

### 功能

- 点段落 → 弹框改文字（该段若原本混排，改动后统一为原段第一个文本 run 的格式——已确认的降级口径）
- 长按段落 → 插入段落 / 删除段落 / 段落对齐（左/中/右/两端）
- 撤销 / 重做
- **另存为新文件**（`ACTION_CREATE_DOCUMENT`，不需要新权限）；打开时自动备份原文件到应用私有目录；
  保存流程：写临时文件 → `DocxLoader` 回读校验 → **通过才写到你选的位置**
- 表格内段落暂不支持增删（可改文字与对齐），最后一段不允许删除

### 验证（headless，无需安装）

`tools/probe/DocxEditProbe.java`：打开 → 改文字 → 改对齐 → 插入段 → 删除段 → 撤销/重做 →
写回 → 回读校验。**结果 OK**。

另做**独立实现交叉校验**（Python `zipfile` + `xml.dom.minidom`，与 App 的解析器完全无关）：

```
test-docx.docx:   zip=OK XML部件=6 XML错误=无 <w:p>数=31
edited-probe.docx: zip=OK XML部件=6 XML错误=无 <w:p>数=31
改动落点确认: 改文字 True / 新段落 True / 对齐在 pPr 内 True / 无游离 pPr True
```

改后的文件再用 `DocxRenderProbe` 渲染确认可正常显示。

### 过程中修掉的 3 个真 bug（都是探针抓出来的）

1. **文字改不进去**：判断是否要替换 `<w:t>` 时用了 `topLevel`，而该标志只在 `<w:p>` 上成立，
   对 `<w:t>` 永远为 false。
2. **对齐写在段落外面**：为"原段落没有 pPr"补对齐时，条件没排除 `<w:p>` 自身，
   于是 `<w:pPr><w:jc/></w:pPr>` 被插到了 `</w:p>` 之后，成了游离节点。
3. **可能写出重复属性**：先 `copyAttributes` 又追加 `w:val`/`xml:space`，
   重复属性属于无效 XML。改为在写 startTag 之前决定属性、`xml:space` 只在缺失时补。

---

## v1.2 (versionCode 3) — docx（Word）阅读

新增自研 docx 渲染链路，全程零第三方库、不联网。APK 从 42 KB 增至 62 KB。

### 新增

| 模块 | 说明 |
|---|---|
| `DocxModel.java` | 中间模型（与 Android 无关，可 headless 测试）：页面/页边距、段落、run、表格、样式、编号 |
| `DocxLoader.java` | OOXML 解析：`document.xml` / `styles.xml` / `numbering.xml` / `document.xml.rels` + zip 内图片；只用 `android.util.Xml`(XmlPullParser) 与 `java.util.zip` |
| `DocxView.java` | 渲染：模型 → 绘制指令流（`StaticLayout` 排版文字、表格网格与底纹、内嵌图片），只用框架能力 |
| `ZoomScrollView.java` | 抽出「连续缩放 + 惯性滚动」基类：docx 视图直接复用 PDF 上已验证的手势逻辑（含 v1.1 的两个修复），避免两份实现漂移 |

### 支持范围

文字（中英混排自动换行）、行内样式（粗/斜/下划线/删除线/字号/颜色/高亮）、段落对齐与两端对齐、
首行缩进与悬挂缩进、行距、项目符号与编号列表（含 `decimal/letter/roman/bullet`）、
表格（列宽、表头底纹、边框、`gridSpan` 跨列、单元格内嵌套段落）、内嵌图片（按 EMU 尺寸排版并按需降采样）、
夜间模式（按亮度自动把深色文字翻浅，保留彩色文字）。

不做（有意取舍）：分栏、文本框、公式、页眉页脚页码位置、`doc` 二进制格式（迭代 2）。

### 验证方式（headless，无需安装与授权）

本轮把「不安装 App 也能看见渲染结果」这件事做通了，工具在 `tools/probe/`：

1. `Boot.java` — 在 `app_process` 里准备可绘图环境。两个坑：
   - `ActivityThread.systemMain()` 内部要建 Handler，主线程必须先 `Looper.prepareMainLooper()`；
   - 框架在真实应用进程里会调用 `Typeface.init()` 装载字体，`app_process` 里没人调，
     导致 `gDefaultTypeface == nullptr`，**任何文字绘制都会触发 Skia 断言直接 abort**。
     且 `Typeface.init()` 在 API 36 上是空实现、`Typeface.setDefault()` 会直接崩，
     最终只能绕开默认字体：用 `Typeface.createFromFile()` 指定字体文件。
     因此 `DocxView` 留了两个可覆盖的钩子（`baseTypeface()` / `fontSpanFor()`），
     生产代码用框架默认字体，探针子类 `ProbeDocxView` 用文件字体 + 伪粗/伪斜。
2. `DocxProbe.java` — 只验解析：把模型逐层打印出来（样式继承、编号计数、表格网格都核对过）。
3. `DocxRenderProbe.java` — 真渲染：measure/layout/draw 到 Bitmap，按滚动位置切成若干 PNG，直接看图。
4. `ViewProbe.java` / `FontProbe.java` / `ContextProbe.java` — 环境能力边界实验，用于定位上面那些坑。

依赖包：`DocxRenderProbe` 渲染出的页面（表格有内容、图片正常、中文断行正确）即本次交付的视觉证据。

### 修复

- **表格单元格文字跑到文档顶部**：`layoutTable` 把单元格内容按 `y=0` 排版后，内容却写进了全局
  指令流，随后又用一个空列表去做偏移，导致单元格文字全部堆在页首、表格里空着。
  改为显式输出目标 `sink`（单元格先排到自己的列表，算出行高后再统一偏移），并修正绘制顺序为
  「底纹 → 单元格内容 → 边框」。

### 工程修正

- **构建口径**：`android.jar` 里没有 `java.lang.invoke.LambdaMetafactory`，
  `-bootclasspath android.jar` 无法编译 lambda。改用 `-classpath android.jar`（`java.*` 来自 JDK），
  并在 `build.sh` 里加了一道 **JDK-only API 安全网**（拦 `stream()/List.of()/java.time/Optional` 等会编译过但
  在 Android 上崩溃的写法）。API 28 审计脚本同步改口径。
- **探针构建**：探针改为每次都重建（工作区在 FUSE 上，`mtime` 判定不可靠，曾因此跑到旧代码得出错误结论），
  并打印关键源文件字节数以便核对。
- **事实纠错**：本机系统是 **Android 16（API 36）/ Redmi HyperOS**，不是此前文档里写的 Android 12
  （那是从内核串 `android12-9` 误判的；内核版本与系统版本无关）。

---

## v1.1 (versionCode 2) — 手势 bug 修复

用户反馈两个问题，均已定位到根因并修复。

### 修复 1：快速滑动后松手会回弹（甚至往回跑一点）

**根因**：惯性方向符号搞反。

`GestureDetector` 交给我们的两套数值符号约定**相反**：

| 回调 | 参数 | 手指上滑时的值 |
|---|---|---|
| `onScroll(e1,e2,dx,dy)` | `dy = e1.y - e2.y` | **正**（+1000） |
| `onFling(e1,e2,vx,vy)` | `vy` = VelocityTracker 速度 | **负**（-12499） |

拖动时用的是 `dy`（正确），但 v1.0 把 `vy` **原样**喂给了 `Scroller.fling`，
而 `Scroller` 的位移方向与速度同号（正速度 = 滚动位移增加 = 向下滚）。
于是惯性方向与拖动方向相反：松手后往回冲，回到起始位置甚至过冲一点。

**真机实证**（`tools/probe/GestureProbe.java`，在设备上跑合成事件）：

```
① 手指上滑（想往下翻）  轨迹 y: 1600 -> 600 (80ms)
   GestureDetector.distanceY = e1.y - e2.y = 1000
   VelocityTracker.getYVelocity() = -12499.815
   两者符号 相反 —— Scroller 必须取反
   Scroller.fling 应喂入的 velocityY = +12499.815 => 滚动位移将增加(向下滚动) ✅
```

**改动**：`PdfPageView.GestureListener.onFling` → `scroller.fling(..., (int) -vx, (int) -vy, ...)`

### 修复 2：双指缩放手一松就回到原大小

**根因**：这不是渲染问题，是**设计问题**——v1.0 把缩放吸附到固定档位 `{1x, 1.5x, 2x, 3x}`。
捏到 1.2x 时最近档位是 1x，松手就"跳回原来大小"；捏到 1.4x 则会跳到 1.5x。用户感知即为"无法保持缩放"。

**改动**：
- 缩放改为**连续量**（`float zoom`，范围 0.5x–4x），`onScaleEnd` **不再吸附**，松手后保持当前倍数；
- 只在缩放**跨过 0.25 的量化格**时才按新分辨率重新渲染位图（`renderStep`），
  这样捏合过程中不会反复重渲染导致闪烁，且画面尺寸不会跳；
- 双击缩放改为 1x ↔ 2.5x；
- 顺带：手势期间不再屏蔽 `onScroll`，因此双指也可以平移画面。

**验证**：

```
静态检查：zoom 的赋值只出现在 ① 字段初值 ② resetDocument（打开新文档）
          ③ setZoom（双击） ④ onScale（捏合中）—— 手势结束路径上没有任何重置 ✅

锚点数学（复刻代码公式）：
  焦点处内容坐标 c=400：屏幕位置 400.000 -> 400.000   偏差 = 0.000000000px ✅
  非焦点内容 c=1000 距焦点：600.0px -> 822.0px  比值 = 1.3700 = zoom 比 ✅
```

### 新增的验证工具（不装 App、不需要任何权限）

| 工具 | 作用 |
|---|---|
| `tools/run_probe.sh` | 用 `app_process` 以本应用 uid 直接跑 Java 探针（编译 + 打包 dex + 执行） |
| `tools/probe/RenderProbe.java` | 真机用 `PdfRenderer` 渲染 PDF 成 PNG，并输出非白像素占比与 ASCII 密度图 |
| `tools/probe/GestureProbe.java` | 真机实证 `distanceY` 与 `getYVelocity()` 的符号约定 |
| `tools/probe/VideoProbe.java` | 用 `MediaMetadataRetriever` 抽视频帧（单帧模式，内存友好） |
| `tools/run_render_probe.sh` | `run_probe.sh` 的便捷包装 |
| `tools/api28_compat_check.sh` | 用 `android-28/android.jar` 编译全工程，审计是否存在未加守护的 28 以上 API |

---

## v1.0 (versionCode 1) — 首个 MVP

- 纯自研、零第三方依赖（连 AndroidX 都没用）、零 `.so`，单 APK 通吃所有 ABI
- 不声明 `INTERNET` 权限
- PDF 只读：连续滚动、双指缩放、跳页、夜间模式、记住阅读位置
- 文件列表浏览 + 系统「打开方式 / 分享」接收
- 自研 aarch64 构建链路：`aapt2` + `javac` + `d8` + 自研 `zipalign.py` + `apksigner`
