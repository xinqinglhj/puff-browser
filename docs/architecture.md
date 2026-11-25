# 架构

单 Activity（`MainActivity`）+ Jetpack Compose，无多模块拆分。命名空间 `com.felix021.puff`。

## 顶层

- `PuffApp` — Application，持 `AppContainer`（手工 DI：settings/广告/历史等仓库单例）
- `MainActivity` — 唯一 Activity；`BrowserController` 门面在此构造；处理 remote_debug intent、通知权限结果转发
- `ui/BrowserController` — UI 层与 browser/data 层之间唯一门面，Activity 重建时复用

## browser/（WebView 引擎）

- `TabManager` — WebView 池（每标签一个 WebView）、标签会话恢复（`TabSessionStore`）、下载监听、JS 桥与 nonce 注册、页面权限结果路由、`onTrimMemory` 回收后台 WebView、页面内查找、全屏视频、文件选择回调。Activity 销毁时无条件 `destroyAll()`（语言切换会重建 Activity）。「仅 HTTPS」升级与失败回退也在此（per-tab 记录，地址栏输入/链接点击/会话恢复共用一套逻辑）。广告隐藏 CSS 按标签记录已注入内容（`commitVisible`/`onPageFinished` 双回调去重），元素取词选择器按 host 持久化在 `adBlockCustom`（每站上限 100 条）
- `WebViewFactory` — WebView 统一配置：UA 预设解析、页面缩放（CSS zoom）、暗色强制、桌面模式、混合内容/第三方 Cookie 隐私开关
- `BrowserWebViewClient` — 广告拦截（子资源 `shouldInterceptRequest` 返回空响应；主框架导航命中规则时在 `shouldOverrideUrlLoading` 直接取消，防注入脚本的点击劫持跳转）、下载触发（→ `util/Downloader`）、链接点击触发 HTTPS 升级（记录/回退由 `TabManager` 管理）
- `BrowserChromeClient` — 页面 alert/confirm、`<input type=file>`、全屏视频、摄像头/麦克风/定位授权
- `MediaResolver` — 剧集页媒体解析：不可见 WebView 加载目标页，`shouldInterceptRequest` 抓首个 m3u8/mp4（命中即返回空响应并销毁），`onPageFinished` 兜底读 `video.currentSrc`；`window.open` 播放器转进子 WebView 继续嗅探；20 s 超时
- `BrowserWebViewClient` — 另负责「独立播放器」媒体嗅探：`shouldInterceptRequest` 命中 `MediaUtils.isMediaUrl` 时通知 `TabManager.onMediaRequest`（只取地址，不中断加载）
- `NativeBridge` — 注入页面的 `PuffBridge` JS 桥（下载、凭据保存、自动填充、`videoIntent` 播放/剧集意图）；每个回调校验 per-document nonce，跨域 iframe 拿不到 nonce 即拒绝；`standalonePlayerEnabled` 还要求回调标签是前台标签，开关状态每次点击实时读取
- `JsScripts.kt` — 注入脚本资产（eruda 开发者工具、字体/缩放 CSS、带 nonce 的下载与凭据钩子、手势触发的自动填充、元素取词覆盖层、`videoIntent` 播放按钮点击钩子）
- `AdBlockEngine` — EasyList/EasyList China 匹配：域名 + 路径级（`*`/`^` 通配）拦截与例外（`@@`），通用/多域元素隐藏（`##`，支持 `~` 排除与 `#@#` 例外，选择器清洗后分块注入），内置规则资产 + 手动更新
- `AdBlockRepository` — 规则加载/在线更新：assets 预置（两份 EasyList）之外**恒定追加 `puff_extra.txt`**（EasyList 未收录的轮换广告域名、站点注入脚本路径、隐形劫持层站点级隐藏），在线更新后仍生效；解析结果按「来源 + 补充规则哈希」缓存到 filesDir

## data/

- `SettingsRepository` — 唯一设置源：`StateFlow<BrowserSettings>`，SharedPreferences 写盘用 **commit 而非 apply**（部分 ROM 上 apply 丢数据）。所有设置项在 `BrowserSettings` data class 上加字段 + 读写两处登记
- `ProxyRepository` — 规则代理（JSON 持久化在 settings.proxyJson）：模式（直连/固定出口/按规则）、出口列表、规则列表、AutoProxy/gfwlist 导入
- `SsCrypto` / `SsTunnel` — Shadowsocks 支持：AEAD 加解密（标准分帧：长度块也 AEAD 加密）+ 本地 SOCKS5 隧道（出口类型 SS 走它）。仅 TCP CONNECT，无 UDP/插件；系统下载走 DownloadManager，**不经过**代理，命中代理配置时入口会提示
- `PasswordStore` — 已保存密码，Android Keystore AES-GCM 加密（`security/CryptoBox`）
- `DownloadStore` — 应用内下载记录（JSON 存 SharedPreferences `downloads`，`StateFlow<List<LocalDownload>>`）：HLS 分片进度（段数）或直链进度（KB）、完成/失败状态；删除记录时一并删本地文件
- `BookmarkRepository` / `HistoryRepository` / `TabSessionStore` / `UaPresets` / `SearchEngines`

## ui/

- `AppRoot` → `BrowserScreen`（地址栏/底栏/菜单/起始页）+ 标签/书签/历史/密码/下载/设置页面；设置二级页栈在 `SettingsScreen` 内（`SubPage` 枚举：常规/显示/网站/更多/关于等）。独立播放器 `PlayerOverlay` 盖在整个页面栈最上层（`BrowserController.player` 非空即显示，`BackHandler` 关闭），下方网页保持原状可返回
- `ui/screen/PlayerScreen.kt` — 独立播放器：顶部关闭/标题/下载，中部平台 `VideoView` + `MediaController`（支持 mp4、HLS/m3u8 与本地 `file://`），底部剧集 `FilterChip` 横排；解析中转圈、失败文案；播放中保持屏幕常亮
- `ui/screen/DownloadsScreen.kt` — 下载中心：应用内下载（`DownloadStore` 进度/完成，点击用独立播放器播放，删除同时删文件）与系统 DownloadManager 条目（查询系统状态、可删除）两段列表
- `ui/screen/Settings*` — 每主题一个文件；通用行组件在 `SettingsCommon.kt`（`SettingItem`/`SwitchItem`/呼吸灯高亮）
- `ui/component/` — 跨场景复用组件，**新 UI 先看这里有没有现成的**：
  - `AppDialog` 全应用统一对话框壳（text 槽自动滚动+滚动条）
  - `StepSlider` 带两端 +/- 步进键的离散滑块
  - `TriangleThumb` 双三角滑块 thumb（上倒三角/下正三角夹轨道）
- `Theme.kt` — 主题色系统：预设 ACCENTS + 自定义色相（`accentColorScheme`）

## 隐藏功能

- 代理出口的 SS 类型默认隐藏；关于页版本号 300ms 内连点 6 次解锁（`unlockSs` 持久化）。以后隐藏功能统一挂这个开关体系

## util/

- `Downloader` — 系统 DownloadManager 封装；入口处有通知权限 gate（`NotifPermission`：首次下载先解释再请求系统授权，拒绝则本会话不再问、下载照常）；
  API≤28 需存储权限（拒绝时退化到应用私有目录）；代理模式下提示系统下载不走代理。显式公共下载目录只在 API≥29 使用（API<29 的 DownloadProvider 会以 "Path appears to be invalid" 拒绝，导致永远 0%）
- `HlsDownloader` — 应用内视频下载（进度进 `DownloadStore`，文件落 `Android/data/<pkg>/files/Movies/puff/`）：
  `start` 处理 HLS（主播放列表选最高码率、AES-128 分片解密、`EXT-X-MAP`、TS/fMP4 合并）；
  `startDirect` 处理 mp4 等直链（流式落盘，不依赖系统 DownloadManager）
- `MediaUtils` — 媒体地址判定（m3u8/mp4/webm/mkv/mov/flv 等，含 `isHls`），供嗅探、解析器与下载共用
