# 说客（NovelShell）产品方向与 AI 接手说明

## 1. 产品目标

说客是 NovelShell 项目的中文名，是 Android 小说站阅读壳。常见模板的站点通过受限 SiteProfile 适配：用户在规则解析页输入 HTTPS 站点/章节 URL（也可粘贴 HTML），显式调用配置好的 AI API，审核/复制 JSON 或导入设置并启用，然后在 WebView 浏览并按章节规则进入纯净阅读。优先覆盖同类型常见页面结构，不刻意适配罕见单站特例。

Agent Skill 路径：`skills/novel-site-analysis/SKILL.md`。App 与 Skill 共用 SiteProfile v1/v2 合约；内置 ShuPage 继续使用 schema_version=1，不进入通用下载。Skill 不等于 Android 插件，也不接触 API 密钥。

## 2. 当前用户流程与实现

### AI 设置

AI 设置支持 OpenAI-compatible Responses API 与 Chat Completions API 二选一、流式输出开关、推理强度默认/低/中/高。API 请求固定发送用户提供的 DSH User-Agent：`deepseek-harness/0.2.2-rc.5(+https://github.com/deepseek-ai/dsh) dsh-profile/desktop`；设置页的自定义请求头可覆盖 User-Agent。自定义头逐行 `Name: value`，禁止覆盖 Authorization、Content-Type、Accept、Host、Content-Length、连接控制等应用/传输头，限制总长 8,192 字符、最多 24 项、单值最多 2,048 字符并拒绝控制字符。密钥与自定义头分别使用 Android Keystore AES-GCM 密钥加密保存，API 服务错误回显会对这些值脱敏。Base URL 填 HTTPS API 根地址（可含 `/v1`，不填接口路径）；客户端按模式追加 `/responses` 或 `/chat/completions`。兼容服务的流式和 reasoning 字段支持不同，设置页需继续保留提示。API 地址、模型与选项保存在本机。

顶部“站点”打开完整设置页，集中展示站点规则、AI API、下载摘要；自定义站点可设为当前、编辑、按上/下键排序、删除。内置站点名称为“书页”，其规则不可编辑或删除；编辑保存时保持列表位置及启用状态，若编辑的是当前规则则会更新当前配置。

站点规则区提供“解析历史”，最多保留最近 30 次完整规则分析。开始请求 AI 前先将六项原始用户输入（站点名、首页/章节/目录 URL、两份可选 HTML）写入应用私有文件；校验通过的 SiteProfile JSON 和实际验证用的章节/目录 HTML（与原始表单字段分开）在打开审核界面前落盘，因此审核取消、返回或 App 意外退出后仍能找回并离线重预览。历史可直接重新打开 JSON 审核而不消耗 token，也可恢复原输入重新调用当前 AI 配置；支持全选/全不选与批量删除。只保存用户输入和结果/审核草稿，不保存 API key、自定义请求头或网络凭据。

### 网址分析与规则导入

完整规则生成必须提供 HTTPS 站点首页、一个章节页和同一本书且列有该章节的目录页；章节 HTML 和目录 HTML 可分别自动读取或手工粘贴。每份 HTML 样本最多 240,000 字符。开始请求 AI 前先在本机历史记录保存全部原始表单输入；校验成功的 schema_version=2 JSON 在进入审核页前立即持久化。自动取样只用 HTTPS、最多 3 次同 origin 重定向；按页面 charset 解码并正确处理 GBK，不运行样本脚本，不复用 WebView 登录态。本地样本预览支持滚动查看。动态脚本、验证码、登录墙或 HTML 不完整时提示用户另给有权提供的静态 HTML，不伪造 selector、不绕过访问限制。完整生成返回 schema_version=2，样本页类型必须是 chapter。

完整生成后必须通过 SiteProfile 校验，并分别预览章节和目录；目录结果必须包含用户提供的章节链接。任一预览失败都不能保存该次生成结果。编辑或导入 JSON 后同样须审核。启用时用户确认精确 HTTPS origin；若运行时导航跨 origin，展示实际目标并由用户确认，不自动信任整个域。授权提示固定在网页下方横条中，不覆盖 WebView；横条出现时只压缩网页可视高度，网页仍可翻动和点击。GET 可授权后继续打开；表单提交需授权后返回原页重新提交。用户提供的示例站点只是形态参考，不代表已验证或已授权：`https://shu9999.com/`、`http://www.xbotaodz.info/`、`https://www.chinatnt.net/`、`https://www.bqg227.cc/`、`https://www.bqg5555.com/`、`https://www.xdianding.cc/`。HTTP-only 地址不符合合约，不得自动升级。

### 广告规则与授权管理

- 内置站点名称为“书页”。内置 URL 广告规则使用全局开关；AI 生成、经用户审核保存的规则使用当前站点独立开关，两个开关互不替代。
- AI 候选只可来自 App 在本机静态章节/目录 HTML 中实际观察到的证据：DOM selector 仅从带广告标记的 id/class 提名，并逐条绑定其实际出现的 chapter/catalog 类型及精确样本 URL；资源候选仅为本地样本中观察到的精确 HTTPS 资源 URL。候选默认不采纳；用户审核并保存后规则默认关闭。规则只由 App 固定执行器处理，不接受 AI 生成的 JavaScript、CSS、正则或 XPath；不改变 crawler、下载或正文提取。动态广告无法保证拦截。
- chinatnt 试点样本页为 `https://www.chinatnt.net/book/23319/12022949.html`，只作该流程试点；不能据此生成 chinatnt 站点硬编码规则，也不代表已验证。
- 授权白名单按时间从新到旧显示站点名和时间；旧记录时间未知。支持单项删除及按站点批量删除；首页、样本页和内置站点 origin 受保护。升级时旧 AU文学 profile 的额外授权 origin 与时间记录会迁入“书页（自定义授权）”。

### 下载设置

“下载设置”支持并发 1–32（默认 3）、系统 SAF 选择 TXT 文件夹和“恢复默认”；默认输出 `Download/NovelShell`。Android 9 以下使用 SAF 目录时无需额外申请全盘写权限；默认旧系统路径仍需旧存储权限。更换目录影响新任务，现有断点保留其输出授权；旧 URI 无法访问时回退当前目录。完整章节已下载但 TXT 导出失败的任务保留在书架，可点击重试导出。

## 3. SiteProfile v1/v2 合约

规范：`site-profile.schema.json`；虚构示例：`examples/site-profile.json`。未知字段拒绝。v1 保持根键 `schema_version/site/book/catalog/chapter/sample`；既有存储 v1 配置仍可校验和读取，不静默丢弃。缺少 `download` 的旧配置视为下载关闭，编辑或重新生成 v2 才能启用通用下载。内置 ShuPage 保持 schema_version=1，其下载继续走 legacy 专用流程。

- origin 只允许精确 HTTPS DNS origin，不允许凭据、通配、路径或隐式扩大；运行时的跳转链接须被当前 allowlist 覆盖。
- selector 只允许受限 tag、`#id`、`.class`、简单复合和空格后代选择器；不允许任意 JS、属性 selector、伪类、XPath、正则或执行内容。章节 `title/content` 必须非空；`paragraph` 可空，空值表示使用整个 content 容器并保留 `<br>`/块文本分隔。
- v2 必须含 `download={enabled:boolean,catalog_url:selector,max_catalog_pages:1..200,max_chapters:1..20000}`，且 `sample.page_type=chapter`。启用下载要求非空 `catalog.item/title/url` 和 `chapter.title/content`。
- `book.catalog_url` 仍是书籍页的目录链接 selector；`download.catalog_url` 是从当前书页/章节页整页查找该书目录链接的 selector，可空表示用户从目录页开始，不能固化样本书的目录 URL。selector 未命中时 App 只尝试少量精确的“查看更多章节 / 全部章节 / 完整目录”链接文案，不替代真实样本验证。目录 `container` 页面级，`item` 在 container 内，item 的 `title/url` 相对 item，且允许 selector 命中 item 自身；`next_page` 页面级，只表示目录翻页。章节 `paragraph` 相对 `content`。
- 章节纯净阅读实际使用 chapter title/content/paragraph/previous/next。HTML 样本预览和通用解析由 jsoup 对静态 HTML 做有界非执行解析，不等价于浏览器 DOM，也不运行脚本；必须把差异和失败显示为限制，不宣称浏览器级验证。

## 4. 当前支持范围与安全限制

- 自定义 SiteProfile 支持 WebView 同 origin 浏览与基于章节规则的纯净阅读/前后章导航。完整生成需要首页、章节样本和对应目录样本；不能用单个首页样本推断正文规则。
- v2 通用下载只处理普通静态 HTML，支持目录分页、去重、并发 1–32、暂停续传及 SAF 文件夹；目录入口最多跟随 5 次，并在已读取同源候选页中选择目录条目较多者。章节续页只合并同 origin/路径/查询/扩展名及数字章节 ID 下按 `_2`、`_3` 连续编号的页面，跳号、循环和续页跳转不匹配会让该章失败而不保存半章。旧下载引擎断点不续传；确认后可删除断点并重下，既有 TXT 不修改。动态脚本、登录或访问限制不支持，且不会绕过。读取仍受 Profile allowlist、目录页数和章节数上限约束。
- 内置 ShuPage 的整本 TXT 下载继续使用旧 DOM/同源 JS bridge（`window.book`、`window.book_data.chapter_list`、`.all_site_list tr`、`.entry-content` 等），仅适用于 builtin profile。bridge 的 run id 可被当前站点脚本观察；若站点自身脚本被恶意控制，可能伪造目录/章节回调。不得声称其能防御已被攻陷的受信站点。API 密钥不进入网页。
- 阅读 WebView 会加载用户信任站点本身；外链脚本/资源仍可能被页面加载，不能把 WebView 说成资源沙箱。
- 广告拦截包括内置 URL 规则与 AI 生成的站点规则。内置规则用全局开关，AI 生成且经用户审核保存的规则用当前站点独立开关；自 1.2.0 起的内置层只读取 URL 元数据，按精确广告主机、有限路径/查询键及用户取消后记住的 exact HTTPS origin 处理资源/广告跳转。AI 候选受精确样本页与本机静态章节/目录 HTML 证据约束；用户可显式同意对当前 exact chapter/catalog sample 重新加载一次，最多观察 64 条、最长 120 秒的 HTTPS 非主框架请求，且主页面加载完成后继续 10 秒。运行期 URL 原文只留内存供 candidate-ID 映射，AI 只看到不含 query key/value 的 hint；运行期资源 query 不发送 AI，但常规解析输入中的章节/目录样本 URL（包括其 query）与 HTML 仍会发送。百分号编码路径、常见凭据标记/明显 opaque host/path 会被拒绝。自定义 host/path 短秘密不能完全识别，禁止在登录态或个人标识页面使用。用户审核并保存候选后，原始 exact URL（包括 query）才保存在本机站点规则，不进解析历史。WebView 请求可能来自 iframe，接口不提供 initiator/导航代次，故不能证明其由顶层文档直接发起；API 23 模糊 String 回调不采集。页面 URL 以 100ms 轮询作 best-effort 作用域核对，极短 SPA 路由变化可能漏检。资源/DOM 规则保存后默认关闭，且精确绑定样本页，只交给固定 App 执行器。广告规则不进入 SiteProfile，不接受 AI JS/CSS/regex/XPath，不读取响应正文，也不改变 crawler、下载或正文提取；动态广告无法保证拦截。普通第三方资源、正文、站内导航和下载保持原流程；未知外站仍先走底部授权横条。
- 1.3.0 的 AI API 设置支持最多 20 条本机配置历史，可新增、切换、修改及删除；密钥与自定义头作为 AES-GCM 密文保存，密钥由 Android Keystore 管理，非秘密元数据仅保存在 App 私有文件。旧版单配置首次访问时迁移为“默认配置”；启动时以历史 active 项恢复活动设置。新增配置不复制其他配置的自定义请求头。删除当前配置后先切换到最近的剩余配置；删除最后一项会清空活动 API 设置并留下防迁移复活标记。配置编辑时密钥留空表示保留该项已有密钥；若历史文件无法读取，用户可确认清空并重设。
- 1.3.1 修正完整规则生成的 selector 报错：错误现在显示具体字段和被拒 selector；AI 提示明确给出 `h1`、`.style_h1`、`p.style_h1`、`#article p` 等允许示例，并禁止属性 selector、组合符和伪类。受限 selector 语法本身未放宽。
- 1.3.2 处理模型把可见书名文本误填到可选 `book.title`、`book.author`、`book.description` 或 `book.catalog_url` 的情况：应用只清空这些无法验证为 selector 的可选书籍字段，并在审核页显示提示；目录和章节必需 selector 不会自动修改。
- 目标 APK 尚需在实体设备验证 WebView、Android Keystore、文件夹持久授权、恢复默认与下载/续传流程；当前构建环境没有可用 ADB/模拟器。任何 Profile 示例均只说明合约格式，不声称真实站点通过验证。

## 5. ShuPage 基线与来源

ShuPage 上游：`https://github.com/osnxdjek/ShuPage`，已核实 MIT 许可和 2026 年版权声明。基线代码保留在 `app/`，`LICENSE` 与 `NOTICE.md` 应随分发保留。其固定 DOM/JS bridge 是 ShuPage 站点专用，不是通用书源标准；AI 规则必须始终作为数据而非 JavaScript。

## 6. 构建与发布

`bash build.sh` 手工使用 API 23、Build Tools 29.0.3、Java 8 字节码、aapt、D8、zipalign、apksigner 构建。当前 Android App 目标版本为 1.5.0（versionCode 14），显示名称为“说客”，项目英文名为 NovelShell，内置站点名称为“书页”，App 图标为独立扇贝图案，默认构建产物 `build/NovelShell.apk`，交付 APK 按 `NovelShell-v1.5.0.apk` 命名。versionCode 继续递增，以兼容覆盖此前已交付的版本。本地随机签名 keystore 与密码保存在被忽略的 `build/`，非可移交发布证书。Git 提交用源码 ZIP 的 ZIP 根就是仓库根，不含外层目录或 `.git`，解压到本地克隆后可检查并提交；仅保留 Android 源码/资源、构建脚本、测试、SiteProfile 协议与示例、Skill、必要的产品说明和第三方许可证，排除旧 Python 原型、临时审核材料、历史工作日志、`build/`、APK、缓存、密钥及任何本地 API 配置/凭据。源码包与 Skill 分别按 `NovelShell-source-v1.5.0.zip`、`novel-site-analysis-SKILL-v1.5.0.md` 命名。

## 7. 上游参考

- [ShuPage 项目页](https://github.com/osnxdjek/ShuPage)
- [ShuPage README](https://raw.githubusercontent.com/osnxdjek/ShuPage/main/README.md)
- [ShuPage 工作日志](https://raw.githubusercontent.com/osnxdjek/ShuPage/main/WORK_LOG.md)
- [ShuPage MainActivity.java](https://raw.githubusercontent.com/osnxdjek/ShuPage/main/app/src/main/java/com/shu9999/reader/MainActivity.java)
- [ShuPage DownloadCheckpointStore.java](https://raw.githubusercontent.com/osnxdjek/ShuPage/main/app/src/main/java/com/shu9999/reader/DownloadCheckpointStore.java)
- [ShuPage 当前仓库树](https://api.github.com/repos/osnxdjek/ShuPage/git/trees/main?recursive=1)
