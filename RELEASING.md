# 发布与签名

Android 要求**同一个应用的所有版本用同一把密钥签名**，否则新版本装不上去（只能先卸载，
用户数据一起没）。所以签名密钥是发布环节里最不能丢的东西。

## 仓库里为什么没有 keystore

`keystore/`、`*.jks`、`*.keystore`、`pass.txt` 都在 `.gitignore` 里。

原因很直接：**拿到密钥的人可以签出和你一模一样的「官方更新」**，把恶意代码推给已经装了
你应用的用户。把 keystore 和密码提交到公开仓库，等于把更新通道交出去。

## 本机签名（默认方式）

直接 `bash build.sh` 即可，脚本按这个顺序找密钥：

1. 环境变量 `KS`（推荐给 CI / 多密钥场景）；
2. 仓库下的 `keystore/pdfviewer.jks`（本机开发用，**不进 Git**）；
3. `~/.config/pdfviewer/pdfviewer.jks`。

密码同理：`KS_PASS` 环境变量 → `keystore/pass.txt` → `~/.config/pdfviewer/pass.txt`。

首次在干净环境构建时，脚本会自动生成一把新密钥，密码写在 `~/.config/pdfviewer/pass.txt`：

```bash
bash build.sh
# 首次构建：已生成签名密钥 /home/xxx/.config/pdfviewer/pdfviewer.jks
```

**马上备份**这两个文件（密码管理器 / 加密 U 盘 / 另一台机器）：

```
~/.config/pdfviewer/pdfviewer.jks
~/.config/pdfviewer/pass.txt
```

密钥丢了不是「重新生成一把」就能解决的：已经安装的用户必须卸载重装。

也可以显式指定，完全不依赖默认路径：

```bash
KS=/path/to/my.jks KS_PASS='...' KS_ALIAS=pdfviewer bash build.sh
```

拿到的 keystore 不是本工程生成的时候，还有两个变量能救场（v2.8.2 加的）：

- `KS_ALIAS`：别名记不清可以随便填，脚本会看库里有几个私钥条目——只有一个就自动采用并打印出来，
  多个才报错并列出所有别名；
- `KS_KEY_PASS`：老式 JKS 允许「库密码」和「私钥密码」不同，私钥密码单独用它传（默认沿用库密码）。

签名失败时脚本只打印一句真正的原因（如 `UnrecoverableKeyException: Cannot recover key`），
不再糊一脸堆栈。

只想编译、不签名（CI 检查、调试）：

```bash
SIGN=0 bash build.sh     # 产出 dist/pdfviewer-vX.Y-unsigned.apk
```

## 发布一次新版

1. 改版本号：`build.sh` 顶部的 `VERSION_CODE` / `VERSION_NAME`，以及
   `AndroidManifest.xml` 的 `android:versionCode` / `android:versionName`（两处要一致）。
   版本号规则见 NOTES「七、改代码时的规矩」第 19 条：大改第一位、加功能第二位、
   优化/修 bug 第三位；临时修复加 `pN`（如 `2.9.9p3`），界面/体验特别版加 `spN`
   （`sp` = special，`N` 为该特别版的第 N 次更新，如 `2.9.9sp3`）；`versionCode` 每次 +1。
2. 同步说明文档（每次发版必查）：
   - `CHANGELOG.md` 顶部加本版本条目，写清改了什么、验证结果、APK 体积与 versionCode；
   - `README.md` 的「最新版本」「安装包」体积与相关功能说明；
   - 若涉及本地保存的数据、权限或条款入口变化，同步 `docs/privacy-policy.md` /
     `docs/user-agreement.md`（升版本号、补修订记录、更新附录 C 键名与存储期限），
     再跑 `python3 tools/make_docs_pdf.py` 重新生成 `res/raw/*.txt` 与 `docs/*.pdf`；
   - 若改了实现方式、踩到新坑或遗留新债，更新 `NOTES.md` 与 `RELEASING.md`。
3. 构建：`bash build.sh`，并核对：
   - `aapt2 dump badging dist/qingyue-vX.Y.apk | head -1`（包名、versionCode、versionName）；
   - 签名证书指纹仍是 `85ba51e8…16ee89f4`；
   - 纯逻辑回归 `bash tools/bench/run_pure.sh` 全过、`tools/api26_compat_check.sh` /
     `tools/api28_compat_check.sh` 通过。
4. 记下两个指纹（构建日志里会打印）：

   ```bash
   sha256sum dist/qingyue-vX.Y.apk          # 文件指纹
   apksigner verify --print-certs dist/qingyue-vX.Y.apk | grep SHA-256
   ```

5. 把 APK 传到 **GitHub Releases**（仓库里不放二进制），Release 说明里写：
   - 版本号与更新内容（对应 CHANGELOG）；
   - APK 的 SHA-256；
   - 签名证书的 SHA-256 指纹（重点：这是判断「是不是官方包」的依据）。
   本地体验版（`spN` 或未定稿版本）可以只编译不推送、不打 tag，但同样要同步
   CHANGELOG / README / 隐私政策与用户协议，并升 versionCode。

## 用户怎么确认下载的是官方包

```bash
sha256sum pdfviewer-vX.Y.apk
apksigner verify --print-certs pdfviewer-vX.Y.apk
```

证书指纹应当和每个 Release 说明里公布的一致，并且历次版本都相同。

当前正式使用的密钥（**每次发版都要核对这个值**）：

```
别名：        pdfviewer
格式：        PKCS12
有效期至：    2054-02-25
证书 SHA-256: 85ba51e8847cacfd5c2b72d56bb81bfe4909486a0dcb86e55547a96116ee89f4
```

这把密钥放在 `keystore/pdfviewer.jks`，密码在同目录 `pass.txt`（两者都在 `.gitignore` 里）。
`build.sh` 会优先用它；签名完成后务必再跑一次核对：

```sh
apksigner verify --print-certs dist/qingyue-vX.Y.apk | grep "SHA-256 digest"
```

> **血泪教训（NOTES 坑 80）**：找不到 keystore 时 `build.sh` 会**自动生成一把新密钥**照常签名，
> 包能构建、能验证通过，但装到手机上报「签名不一致」。如果在干净环境里构建，
> 一定要先确认 `keystore/pdfviewer.jks` 存在、指纹等于上面那串，再出包。

## 关于 GitHub Actions

仓库内置了 CI：`.github/workflows/ci.yml`，在 push 到 `main`、PR 和手动触发时运行。

每次会依次做：

1. `bash tools/check_version.sh`：核对 `AndroidManifest.xml`、`build.sh` 与
   README / CHANGELOG 顶部版本号是否一致；
2. `bash tools/bench/run_pure.sh`：12 组纯逻辑回归；
3. `bash tools/api26_compat_check.sh` / `tools/api28_compat_check.sh`：低版本 API 兼容审计；
4. `SIGN=0 bash build.sh`：在 GitHub runner 的 x86_64 Android SDK 工具链上编译出未签名 APK；
5. `aapt2 dump badging` 检查元数据，并把未签名 APK 上传为 artifact（保留 7 天）。

workflow 里用 `sdkmanager` 安装 `platforms;android-36`、`platforms;android-28` 并使用
`build-tools` 里最新的 `aapt2/d8/apksigner`；因为 `build.sh` 的 `SIGN=0` 路径不碰
`keystore/`，CI 不需要也不应该保存签名密钥。正式签名发布仍在本机用 `keystore/pdfviewer.jks`
构建（见上文），如果以后要自动化签名发布，再把 keystore 转 base64 存 GitHub Secrets
（`KEYSTORE_BASE64` / `KEYSTORE_PASS`），并在 job 里临时解码，绝不能直接写进仓库或 workflow。

## 换密钥？

只有一种情况值得换：**密钥已经泄露**。

换的代价是所有已安装用户必须卸载重装（阅读位置等本地设置会丢）。真到那一步：

1. 立刻发公告说明；
2. 用新密钥构建，版本号继续递增；
3. 新包换个包名或明确标注「需卸载旧版」；
4. 在 Release 说明里更新新的证书指纹。
