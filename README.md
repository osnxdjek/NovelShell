# 说客（NovelShell）

说客是 NovelShell 项目的中文名。它是一款 Android 小说站阅读壳，支持用 AI 生成/审核版本化的 SiteProfile，并附带可供外部 Agent 使用的小说站分析 Skill。规则只包含受限 CSS selector 数据；不会执行 AI 生成脚本。旧 Python 网页规则原型和临时审核资料属于历史工作材料，不包含在 Android 发布源码包中。

## 功能与当前范围

- Android App：显示名称“说客”，包名 `com.novelshell.reader`，当前版本 1.5.0（versionCode 14），最低 API 23，目标 API 28。保留 versionCode 单调递增以便覆盖此前已交付的版本；项目英文名、包名和技术目录仍为 NovelShell。
- App 图标为独立的扇贝图案，与 ShuPage 的书本图标区分。
- 可浏览用户选定的精确 HTTPS origin；导入或分析生成 SiteProfile 后，必须由用户明确确认 origin 才启用。外部资源可能仍由 WebView 页面加载，WebView 不等同于资源沙箱。
- 运行时跨 origin 跳转不会弹出遮挡网页的对话框；授权提示固定显示在网页下方横条，出现时只压缩 WebView 可视高度，不覆盖网页，因此仍可翻动、点击和继续站内操作。GET 可授权后继续打开；表单提交需授权后回原页重新提交。
- 广告拦截分为两类，开关互相独立：内置 URL 广告规则由全局开关控制；AI 生成且经用户审核保存的规则按当前站点独立开关控制。AI 候选通常来自 App 本机静态章节/目录 HTML；用户也可在分析页明确同意，对当前已授权且与输入完全一致的章/目录页重新加载一次，最长 120 秒、最多 64 条地观察 HTTPS 非主框架请求，主页面加载完成后继续观察 10 秒以尽量收录延迟资源。运行期原始 URL 只在内存用于本地 candidate-ID 映射，AI 只看到不含任何 query key/value 的 URL hint；运行期 query 原文不会发送 AI，但常规分析提交的章节/目录样本 URL（包括用户输入的 query）与 HTML 仍按解析请求发送。百分号编码路径和常见凭据标记/明显不透明 host/path 会被排除。无法识别任意自定义 host/path 中的所有短秘密，请勿在登录态或含个人标识页面启用。若用户勾选并保存候选，原始精确 URL（含 query）会存入本机站点规则；不会写解析历史。回调也可能包含 iframe，WebView 不提供 initiator 或请求代次，不能证明资源由顶层页面直接发起；API 23 模糊 String 回调不采集。DOM selector 与精确资源 URL 规则均绑定对应样本页；候选默认不采纳，审核保存后默认关闭，只由 App 固定执行器执行。规则不接受 AI 生成的 JavaScript、CSS、正则或 XPath，也不改变 crawler、下载或正文提取；动态广告无法保证拦截。SPA 顶层 URL 以 100ms 轮询作 best-effort 作用域核对，极短路由变化可能漏检。Chinatnt 试点样本页 `https://www.chinatnt.net/book/23319/12022949.html` 仅用于试点，不据此编写站点硬编码规则，也不代表站点已验证。
- 授权白名单按时间从新到旧显示站点名和记录时间；旧记录的时间显示为未知。支持删除单条记录及按站点批量删除；首页、样本页和内置站点 origin 受保护。升级时会把旧 AU文学 profile 的额外授权 origin 与时间记录迁入“书页（自定义授权）”配置，内置域仍受保护。
- 规则解析页可生成完整阅读/下载规则，须提供站点首页、一个章节页和同一本书且包含该章节链接的目录页。样本 URL 可自动读取或粘贴 HTML，每份 HTML 最多 240,000 字符；自动读取仅用 HTTPS、最多跟随 3 次同 origin 重定向，不运行样本脚本、不使用登录态，并按页面 charset 正确解码（含 GBK）。本地样本预览可滚动查看。动态脚本页、验证码或受访问限制页面可能需要用户另给可用样本。
- 1.3.1 修正完整规则生成的 selector 报错：错误会显示具体字段和被拒 selector；AI 提示提供 `h1`、`.style_h1`、`p.style_h1`、`#article p` 等允许示例，并明确禁止属性 selector、组合符和伪类。受限 selector 语法本身未放宽。
- 1.3.2 处理模型把可见书名文本误填到可选 `book.title` 等字段的情况：应用只清空这些无法验证为 selector 的可选书籍字段，并在审核页显示提示；目录和章节必需 selector 不会自动修改。
- AI API 设置支持 OpenAI-compatible Responses 或 Chat Completions、流式输出开关、推理强度（默认/低/中/高）、固定 User-Agent 与可选自定义请求头。API 配置历史最多保留 20 条，可新增、切换、修改和删除；删除当前项会切换到最近的其余配置，删除最后一项会清空当前 API 设置。旧版单配置首次读取时自动迁移为“默认配置”；若历史文件无法读取，API 配置历史页提供需用户确认的全部清空重设入口。配置名称、服务地址、模型等元数据保存在本机私有目录；每条配置的 API 密钥与自定义请求头以独立 AES-GCM 密文存入历史文件，密钥由 Android Keystore 管理。激活配置时同步到原有活动设置存储；活动密钥和请求头也继续 Keystore 加密。新增配置不会复制其他 API 的自定义请求头；自定义头逐行填写 `Name: value`，不能覆盖应用管理的 Authorization、Content-Type、Accept 等头；连通性测试只发送小型测试请求，只有用户主动分析时才发送 HTML 样本。
- 点击顶部“站点”直接打开完整设置页：站点规则支持启用、编辑、上/下移动、删除；内置站点名称为“书页”，其规则不可编辑/删除。页面也提供 AI API 与下载设置入口和配置摘要。
- 站点规则设置提供“解析历史”：每次发起完整 AI 分析前，本机保存用户填写的名称、首页/章节/目录 URL 与可选 HTML；成功结果的 SiteProfile JSON 与实际用于验证的章节/目录 HTML 样本，会在审核页打开前以本机私有文件持久化。关闭或取消审核不丢结果，可直接从历史重新审核已存 JSON（不再调用 AI），或恢复原输入重新解析；支持全选/全不选和批量删除。最多保留最近 30 条；历史仅存应用私有目录，不包含 API 密钥或请求头。
- 自定义 Profile v1/v2 均支持同源浏览和基于章节规则的纯净阅读、上一章/下一章；v1 旧配置继续读取，缺少下载字段时视为未启用下载，需编辑或重新生成 v2 才能开启。v2 下载需有章节样本及 `chapter.title/content`；段落选择器 `chapter.paragraph` 可为空，表示提取整个正文容器。
- v2 通用下载使用静态 HTML 和 Profile 规则，支持目录分页、去重、1–32 并发、暂停续传及 SAF 输出；受 `download.max_catalog_pages` 与 `download.max_chapters` 上限约束。导出失败的任务会保留在书架供重试。动态脚本生成的目录/正文、登录或访问限制页面不支持，也不会绕过。旧版 ShuPage 下载继续使用其专用 DOM/JS bridge；该桥仍假设可信站点未被恶意篡改，不能宣称对受控 origin 内任意脚本安全。
- 书籍详情页可能只展示最近章节预览。下载器先使用 `download.catalog_url` 或 `book.catalog_url` 查找完整目录；若旧规则的链接 selector 未命中，会尝试少量精确的“查看更多章节 / 全部章节 / 完整目录”链接文案。入口最多跟随 5 次，并选择抽取条目最多的同源页面，再按 `catalog.next_page` 翻页；超出目录上限不会当作完整目录成功。目录规则仍须用实际完整目录样本验证。所有允许页面均提供底部下载入口；入口缺失或操作失败通常表示 Profile 没有提取到可用目录。
- v2 下载沿 `chapter.next` 读取同 origin、同目录、同查询和同扩展名的数字章节 URL；从无页码后缀开始，只按顺序合并同一章节 ID 的 `_2`、`_3` 等页。遇到下一章 ID 即停止；页码跳跃、循环或续页跳转不匹配会让该章失败，不会把半章标为成功。每章最多 100 页、正文 1,000,000 字符、累计 HTML 10,000,000 字符。旧下载引擎的断点不会用于续传；若当前站点和书目匹配，App 会提示删除旧断点并重新下载，已导出的 TXT 不会被修改。
- 下载设置可调整章节并发数（1–32，默认 3）、选择系统 SAF 文件夹或恢复默认目录。默认输出为 `Download/NovelShell`。更换目录影响新任务；断点优先沿用任务记录的输出位置，位置失效时回退到当前目录。
- Agent Skill：[`skills/novel-site-analysis/SKILL.md`](skills/novel-site-analysis/SKILL.md)。Skill 与 App 共用 SiteProfile v1/v2 合约；完整生成默认输出单个裸 JSON，便于粘贴导入。

用户提供的候选示例站点仅用于说明目标页面类型，不是已验证的 Profile 或授权清单：`https://shu9999.com/`、`http://www.xbotaodz.info/`、`https://www.chinatnt.net/`、`https://www.bqg227.cc/`、`https://www.bqg5555.com/`、`https://www.xdianding.cc/`。App 的 v1/v2 Profile 仅接受 HTTPS origin；HTTP 地址不会自动升级或获信任。

## v1.5.0 GitHub Release 文案

**Title：** 说客（NovelShell）v1.5.0 — 站点 AI 广告证据补全

**Notes：**

```markdown
## v1.5.0

- 运行期 URL 仅在内存用于候选 ID 映射；AI 只收到不含 query keys/values 的 hint，百分号编码路径和明显敏感/opaque host/path 被排除。常规章节/目录样本 URL（含其自身 query）与 HTML 仍按解析请求发送，请勿使用会话令牌或个人数据；自定义 host/path 中的短秘密不能完全自动识别，勿在登录态/个人页面启用。用户逐项勾选并保存后，原始 exact runtime URL（含 query）才写入本机站点规则，不写解析历史；静态候选仍可从解析历史重新审核。
- WebView 回调可能包含 iframe，且没有 initiator/请求代次信息，不能证明请求由顶层页直接发起；API 23 无法确认主框架的 String 回调不采集。未观察到证据时仍可按静态 HTML 解析。
- 已审核的资源 URL 规则只在精确样本页应用；SPA 顶层 URL 以 100ms 轮询核对，极短 pushState 跳转可能落在轮询间隙，因此此能力是尽力而为。
- 运行期 URL 候选和静态候选一样需要逐项审核；保存的精确 URL 规则只在对应已审核样本页生效，默认关闭，不扩展 allowlist，也不影响下载、正文提取或 crawler。
- 不执行模型生成代码；动态广告与误分类仍可能发生，不能保证完整去广告。
```

## SiteProfile 与安全边界

规范与虚构示例：[`site-profile.schema.json`](site-profile.schema.json)、[`examples/site-profile.json`](examples/site-profile.json)。schema 描述 v1 与 v2：v1 保持原字段结构，未带 `download` 的旧配置按关闭下载处理；v2 新增必需 `download={enabled,catalog_url,max_catalog_pages,max_chapters}`。启用下载必须有 `catalog.item/title/url` 与 `chapter.title/content`；目录 `title`/`url` 可直接选中 item 自身（如 `item/title/url` 均为 `a`）。`download.catalog_url` 是在当前书页/章节整页查找目录链接的 selector，可空表示用户从目录页开始；不得固定保存某本样本书的目录 URL。若详情页只含近期章节预览，应检查此 selector 指向的完整目录，并在实际完整目录样本上确认目录 selector；后续按 `catalog.next_page` 翻页。完整生成必须提供首页、章节样本和对应目录样本；App 预览章节及目录抽取，任一失败均不保存生成结果。选择器范围为 `container` → `item` → item-relative `title/url`；章节 `paragraph` 相对 `content`，为空时提取整个内容容器。App 使用 jsoup 对静态 HTML 做有界非执行解析，校验严格 JSON、selector 子集及精确 HTTPS allowlist，不等同于浏览器，也不运行网页脚本。示例域名和规则均为虚构，不能视为真实站点已验证。

## 构建 APK

环境需有 Android API 23、Build Tools 29.0.3、Java（支持 `javac --release 8`）、`jar`、`keytool`、`python3`。若缺 D8/R8 JAR，构建脚本会从 Google Maven 下载。

```bash
bash build.sh
```

脚本手工调用 aapt、javac、D8、zipalign 和 apksigner，生成 `build/NovelShell.apk`；若 `/sdcard/Download/DSH-Go` 存在，则按版本复制为 `/sdcard/Download/DSH-Go/NovelShell/NovelShell-v1.5.0.apk`。源码包和 Skill 交付文件也使用 `NovelShell-source-v<版本>.zip`、`novel-site-analysis-SKILL-v<版本>.md` 命名。随机签名密码和本地 keystore 存在被忽略的 `build/`；此签名用于本地测试，不是可移交/Play 发布证书。需要同一证书更新时，请自行安全保存密钥与密码。可用 `NOVELSHELL_VERSION_NAME`、`NOVELSHELL_VERSION_CODE`、`NOVELSHELL_KEYSTORE`、`NOVELSHELL_KEY_ALIAS`、`NOVELSHELL_KEYSTORE_PASSWORD` 和 `NOVELSHELL_DELIVERY_DIR` 覆盖默认值。

构建/签名通过不代表完成实体设备验证。当前环境没有可用 ADB/模拟器；首次使用仍需在目标设备验证 WebView、Keystore、SAF 及目录授权。

## 仓库与许可

[`LICENSE`](LICENSE) 与 [`NOTICE.md`](NOTICE.md) 保留 MIT 许可及 ShuPage 基线来源信息。Git 提交用源码 ZIP 以仓库根目录为 ZIP 根，解压后可直接复制/合并到本地克隆仓库，再用 Git 检查和提交；不含外层项目/工作区目录，也不含 `.git`。归档仅包含 Android App 源码/资源、构建脚本、协议与示例、测试、Skill、必要项目文档及许可证；不包含旧 Python 原型、临时审核材料、工作日志、`build/`、APK、keystore、签名密码、`api-config.local.json` 或个人 API 凭据。`.gitignore` 已忽略常见构建与本地密钥文件。
