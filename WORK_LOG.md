# ShuPage Android 阅读器工作日志

> 历史文件说明：以下记录随 ShuPage 基线源码保留，描述的是上游 ShuPage 当时的版本、测试结果和交付路径，不代表 NovelShell 当前 APK、版本、源码包或测试状态。NovelShell 当前事实以根目录 `README.md` 和 `docs/产品方向与AI交接说明.md` 为准。

日期：2026-12-14

## 完成内容

- 建立原生 Android WebView 应用，默认打开 `https://shu9999.com/`，提供常驻的回首页按钮。
- 增加纯净阅读模式、字号与日间/夜间/护眼主题切换、章节书签、下载书架和 TXT 分页阅读。
- 下载时解析小说详情页的多书源列表，显示书源名称、章节数和最新章节供用户选择；选择后读取该来源的章节目录。
- 通过章节页的 `html_b` 包装解码并抽取 `.entry-content` 正文，按章节顺序写入 UTF-8 TXT；显示进度，允许停止并保留已完成部分。
- 文件名采用 `小说名_作者.txt`，若同名文件已存在则添加 `_2` 等序号，避免覆盖。
- TXT 文件头依次写入小说名、作者、简介和所选书源的章节总数，再开始章节内容；缺少作者或简介时保留明确的空值格式。
- 抓取 WebView 限制到 `shu9999.com` HTTPS，并阻止跨站资源及已观察到会注入第三方脚本的 `/static/tp2/d.js`；下载回调带会话编号，旧会话事件不会写入新任务。
- 增加独立手工构建脚本、构建说明和 `.gitignore`。源码包不包含 APK、构建目录或本地签名密钥。

## 构建与验证

- 使用 Android SDK API 23、`javac --release 8`、R8/D8 8.3.37、AAPT、zipalign 29.0.3 和 apksigner 手工构建；无需 Gradle。
- `bash build.sh` 已成功完成，APK 包名为 `com.shu9999.reader`，版本 `1.0`，最低 API 23，目标 API 28。
- apksigner 已验证 APK 的 v1、v2、v3 签名。签名密钥仅保存在本地 `build/shupage.keystore`，不放入源码归档。
- `build.sh` 默认在本机检测到 `/sdcard/Download/DSH-Go` 时复制 APK；普通 Linux 环境只生成 `build/ShuPage.apk`，也可通过 `SHUPAGE_DELIVERY_DIR` 指定复制目录。

## 交付路径

- APK：`/sdcard/Download/DSH-Go/ShuPage/ShuPage.apk`
- GitHub 上传用源码包：`/sdcard/Download/DSH-Go/ShuPage/ShuPage-source.zip`
- 源码目录：`/sdcard/workspace/shu9999-reader/`

## 用户反馈修复（2026-12-14）

- 小说详情页简介收集全部简介段落，排除“最新5个章节 / 全部章节列表 / 催促更新”等操作链接。
- 下载 TXT 与纯净阅读模式统一克隆并清理 `.entry-content`：递归移除 `#content_html_bottom`、脚本/样式，以及本站推广、“正在阅读”“当前章节”“下一章节”等非正文尾行；DOM 清洗使用旧版 WebView 兼容写法。
- 网页和纯净阅读容器增加右侧可拖动进度轨道；阅读滚动与字体变化后会重算进度范围，并保留字体调整前的相对阅读位置。
- 纯净阅读模式提供上一章/下一章；优先读取站点导航链接，尚未填充时按 `book_data.chapter_list` 的相邻条目回退计算，边界章节禁用对应按钮。加载/提取失败保留原正文和邻章状态并恢复操作，旧页面异步回调会失效。
- 书架列表长按下载 TXT 或书签会显示删除确认；顶部来源标签先显示当前域名占位，再读取 `#header .header-logo h1 a`，避免沿用上一来源名称。
- APK 版本升至 1.3（versionCode 4），以便通过现有本地签名密钥覆盖更新 1.2。
- 最终 `bash build.sh` 成功，APK 包名 `com.shu9999.reader`、版本 1.3（versionCode 4）、最低 API 23、目标 API 28；下载目录 APK 的 v1/v2/v3 签名均有效，SHA-256 为 `5bf4a932a2ef3bd15a0655c7ec4efcd47d65365e40c4a0d91049b125ed41e8c3`。
- 下载脚本改用 ES5 可解析的 Promise 链，并在创建输出文件前检测 `fetch`/`Promise` 支持；每章请求最多等待 20 秒。停止后当前章节计为失败、及时收尾并不再抓后续章节；有 `AbortController` 的内核会中止网络请求，旧内核可能只能结束 Promise 流程而无法主动中止底层请求；超时后隔离晚到结果，有抓取失败时记录为部分完成。
- 新增 `tests/catalog-probe.test.cjs`、`package.json` 和锁文件；`npm test` 11/11 通过。测试从实际 Java 字符串提取脚本，用 Acorn 按 ES5 解析，并以 linkedom DOM 覆盖正文清洗、顺序抓取、失败继续、超时与停止。此回归套件不参与 APK 构建；在 `/sdcard` 安装依赖需使用 `npm ci --no-bin-links`，避免 npm 创建不受支持的 `.bin` 符号链接。
- 最终源码 ZIP 共 13 个文件，CRC 检查通过，包含应用源码和资源、回归测试与 npm 锁定文件、README、构建脚本、`.gitignore` 与工作日志；不含 `node_modules/`、APK、`build/` 或 keystore。下载目录 APK 与构建产物字节一致。

## 界面与拖动反馈修复（2026-12-15）

- 移除金色自绘进度轨道，保留 WebView / 阅读 ScrollView 系统原生细滚动条；以透明窄触摸层仅在当前滑块附近接收拖动，避免遮盖正文和网页链接。
- 阅读 ScrollView 在拖动开始时通过 DOWN→CANCEL 终止当前 OverScroller 动画。WebView 没有受支持的公开 stopFling 接口；实现保留 provider 的 `computeScroll()`，以 DOWN→CANCEL 尝试取消手势，并在滑动偏移晚到时合并逐帧校正，将位置锁定在拖动目标，直至下一次真实触摸或导航开始。此 compositor 行为需在目标 WebView 版本设备上复测。
- 底栏三个操作改为同一 24 单位矢量笔画网格、同尺寸图标和统一文字字号/排布；顶栏书架与刷新按钮统一 48dp 方形规格并垂直居中。
- 纯净阅读页增加当前书源小标题；镜像章节页无 Logo 时根据可信站内书源/分类/书籍 ID 路径识别，首页回落 AU文学。阅读字号、主题、书签改为右侧可展开栏；展开时隐藏网页按钮，收起后显示网页按钮。
- APK 版本升至 1.4（versionCode 5），以供现有本地密钥覆盖更新。`bash build.sh` 成功，包名 `com.shu9999.reader`、最低 API 23、目标 API 28；v1/v2/v3 签名有效，SHA-256 为 `35f407ff2a45c5ead73e50c0e260097865ca43e9f991474f6127db75d320a216`，下载目录 APK 与构建产物哈希一致。
- 最终 `npm test` 30/30 通过：下载脚本 11 项、书源识别 1 项、滚动条 JVM 桩测试 14 场景/235 条 Java 断言、静态 UI 集成检查 4 项。JVM 桩和静态检查不等同于 Android/Chromium 设备验证。
- 最终源码 ZIP 共 19 个文件，包含 6 个 Android Java 源文件、4 个资源/清单文件、3 个回归测试文件、npm 锁定文件及项目说明；CRC 校验通过。不含 `node_modules/`、APK、`build/` 或签名密钥。尚未在真机安装或实测 Chromium 滚动惯性与滚动条几何。

## 阅读页顶栏与标题反馈（2026-12-15）

- 阅读页顶栏将“网页”和“工具”按钮并排，工具位于网页右侧。工具栏固定在右侧向左展开；展开时隐藏网页按钮与章标题，工具按钮仍显示，收起时恢复两者。
- 章标题改用单行跑马灯，文本超出可用宽度时滚动显示，不再直接省略。
- APK 升至 1.5（versionCode 6）。`bash build.sh` 成功；包名 `com.shu9999.reader`，最低 API 23、目标 API 28，v1/v2/v3 签名有效。SHA-256：`4d996c3f8ed1f76bd61fb4058e3490a5f1690a732a6aeb0034bd7a777bb648f4`，构建产物与下载目录 APK 一致。
- 最终 `npm test` 31/31 通过：下载脚本 11 项、书源识别 1 项、滚动条 JVM 桩 14 场景/235 条断言、UI 静态检查 5 项。没有在真机上安装验证；Android/Chromium 的真实跑马灯显示和滚动几何仍未设备实测。
- 最终源码 ZIP 共 20 个文件，包含应用源码、4 个回归测试、说明与构建脚本，CRC 校验通过；不含 `node_modules/`、APK、构建目录或密钥。

## 阅读工具横向展开修正（2026-12-15）

- 将字号、主题、书签动作栏移入阅读页顶栏，“工具”按钮固定在最右侧；展开后动作按钮水平排列在其左边，避免纵向向下堆叠。展开时继续隐藏“网页”按钮和章标题，收起后恢复。
- 工具栏不再覆盖正文，也不改变阅读正文和滚动条可用宽度。
- APK 升至 1.6（versionCode 7）。`bash build.sh` 成功；包名 `com.shu9999.reader`，最低 API 23、目标 API 28，v1/v2/v3 签名有效。SHA-256：`747f2226acd88a521ee67ddacc85fa07abc5bcc2d63e1282d42d34f80d34c595`，构建产物与下载目录 APK 一致。
- 最终 `npm test` 31/31 通过：下载脚本 11 项、书源识别 1 项、滚动条 JVM 桩 14 场景/235 条断言、UI 静态检查 5 项。尚未在真机验证真实排版和交互表现。
- 最终源码 ZIP 共 20 个文件，CRC 校验通过；含 4 个回归测试，不含 `node_modules/`、APK、构建目录或签名密钥。

## 三并发下载与暂停续传（2026-12-15）

- 章节下载改为最多 3 个并发 worker；每章仍保留 20 秒超时，暂停会停止排队并取消活动 Promise/尽力 abort 网络请求，不把被暂停的活动章节登记为失败。
- 新增应用私有断点存储：每章正文和结果写到同目录临时文件、`sync` 后原子 rename；已完成章按零基索引回传给 worker，恢复时跳过成功项，失败/中断项可重试。
- 暂停、应用退出和正常结束时按目录顺序重新组装 TXT，已完成章不重复；缺失或失败章节带占位标记。保留任务的输出文件名/URI，续传覆盖同一 TXT。书架列出可续传任务，底栏在当前小说存在断点时显示“继续下载”。
- 新增 checkpoint JVM 文件系统测试，并扩展实际注入脚本测试，覆盖三路并发上限、暂停无 AbortController 时立即终止 worker、恢复跳过已完成项、乱序落盘后有序导出、重启/损坏/temp/失败重试。
- APK 升至 1.7（versionCode 8）。最终 `bash build.sh` 成功；包名 `com.shu9999.reader`、最低 API 23、目标 API 28，v1/v2/v3 签名有效。SHA-256：`6545ae76141a9c21c82c774bded0e0a1516b20d510c0e8af4048886ba84ac0c9`，构建产物和下载目录 APK 一致。
- 最终 `npm test` 36/36 通过：下载脚本 12 项、断点文件系统 1 项、桥接/续传集成契约 3 项、阅读顶栏 1 项、滚动条 JVM 桩/静态检查 18 项、书源识别 1 项。测试不模拟真实 Android/Chromium 网络和屏幕表现。
- 最终源码 ZIP 共 23 个文件，包含应用 Java 源码、6 个回归测试、资源、构建脚本及文档；CRC 校验通过。不含 `node_modules/`、APK、`build/` 或签名密钥。未在真机进行实际下载、暂停或续传验证。
