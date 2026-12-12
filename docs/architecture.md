# 架构

单 Activity（`MainActivity`）+ Jetpack Compose，无多模块拆分。命名空间 `com.felix021.puff`。

## 顶层

- `PuffApp` — Application，持 `AppContainer`（手工 DI：settings/广告/历史等仓库单例）；启动时初始化 `util/AppLog`、安装未捕获异常兜底、按 `logRetentionDays` 清理旧日志
- `MainActivity` — 唯一 Activity；`BrowserController` 门面在此构造；处理 remote_debug intent、通知权限结果转发
- `ui/BrowserController` — UI 层与 browser/data 层之间唯一门面，Activity 重建时复用

## browser/（WebView 引擎）

- `TabManager` — WebView 池（每标签一个 WebView）、标签会话恢复（`TabSessionStore`）、下载监听、JS 桥与 nonce 注册、页面权限结果路由、`onTrimMemory` 回收后台 WebView、页面内查找、全屏视频、文件选择回调。Activity 销毁时无条件 `destroyAll()`（语言切换会重建 Activity）。「仅 HTTPS」升级与失败回退也在此（per-tab 记录，地址栏输入/链接点击/会话恢复共用一套逻辑）。广告隐藏 CSS 按标签记录已注入内容（`commitVisible`/`onPageFinished` 双回调去重），元素取词选择器按 host 持久化在 `adBlockCustom`（每站上限 100 条）
- `WebViewFactory` — WebView 统一配置：UA 预设解析、页面缩放（CSS zoom）、暗色强制、桌面模式、混合内容/第三方 Cookie 隐私开关
- `BrowserWebViewClient` — 广告拦截（子资源 `shouldInterceptRequest` 返回空响应；主框架导航命中规则时在 `shouldOverrideUrlLoading` 直接取消，防注入脚本的点击劫持跳转）、下载触发（→ `util/Downloader`）、链接点击触发 HTTPS 升级（记录/回退由 `TabManager` 管理）
- `BrowserChromeClient` — 页面 alert/confirm、`<input type=file>`、全屏视频、摄像头/麦克风/定位授权
- `MediaResolver` — 剧集页媒体解析：不可见 WebView 加载目标页（屏蔽图片提速），三条路并行取地址：`shouldInterceptRequest` 抓首个 m3u8/mp4（命中即返回空响应并销毁）、加载后 0.8/1.6/2.5/4/6/8/10/12.5 s 定时探针、`onPageFinished` 立即探针；探针读 `window.player_aaaa.url` 等播放器全局配置（对象或 JSON 字符串）、`video/source` 源、内联脚本里的媒体地址（兼容 `\/` 转义），并进入同源 iframe 查找；`window.open` 播放器转进子 WebView 继续嗅探；15 s 超时用主线程 Handler 计时（隐藏 WebView 从不 attach，`View.postDelayed` 不会执行）。每次 `resolve` 有独立 session，切集/关闭后旧 WebView 的请求与探针回调一律丢弃
- `BrowserWebViewClient` — 另负责「独立播放器」媒体嗅探：`shouldInterceptRequest` 命中 `MediaUtils.isMediaUrl` 时通知 `TabManager.onMediaRequest`（只取地址，不中断加载）
- `NativeBridge` — 注入页面的 `PuffBridge` JS 桥（下载、凭据保存、自动填充、`videoIntent` 播放/剧集意图）；每个回调校验 per-document nonce，跨域 iframe 拿不到 nonce 即拒绝；`standalonePlayerEnabled` 还要求回调标签是前台标签，开关状态每次点击实时读取
- `JsScripts.kt` — 注入脚本资产（eruda 开发者工具、字体/缩放 CSS、带 nonce 的下载与凭据钩子、手势触发的自动填充、元素取词覆盖层、`videoIntent` 播放按钮点击钩子）。`videoIntent` 两道闸：目录卡片角标「更新至N集/已完结」不算播放入口（直接普通导航进详情页）；剧集提取以「被点链接」的路径为基准做「同线路前缀 + 纯数字尾号」匹配，多线路详情页（如 `207136-1/2/3-*`）不会把其它线路的集数混进来，按集数去重升序
- `AdBlockEngine` — EasyList/EasyList China 匹配：域名 + 路径级（`*`/`^` 通配）拦截与例外（`@@`），通用/多域元素隐藏（`##`，支持 `~` 排除与 `#@#` 例外，选择器清洗后分块注入），内置规则资产 + 手动更新
- `AdBlockRepository` — 规则加载/在线更新：assets 预置（两份 EasyList）之外**恒定追加 `puff_extra.txt`**（EasyList 未收录的轮换广告域名、站点注入脚本路径、隐形劫持层站点级隐藏），在线更新后仍生效；解析结果按「来源 + 补充规则哈希」缓存到 filesDir

## data/

- `SettingsRepository` — 唯一设置源：`StateFlow<BrowserSettings>`，SharedPreferences 写盘用 **commit 而非 apply**（部分 ROM 上 apply 丢数据）。所有设置项在 `BrowserSettings` data class 上加字段 + 读写两处登记。`logRetentionDays`（默认 3 天，1–90）控制启动时日志清理跨度
- `ProxyRepository` — 规则代理（JSON 持久化在 settings.proxyJson）：模式（直连/固定出口/按规则）、出口列表、规则列表、AutoProxy/gfwlist 导入
- `SsCrypto` / `SsTunnel` — Shadowsocks 支持：AEAD 加解密（标准分帧：长度块也 AEAD 加密）+ 本地 SOCKS5 隧道（出口类型 SS 走它）。仅 TCP CONNECT，无 UDP/插件；系统下载走 DownloadManager，**不经过**代理，命中代理配置时入口会提示
- `PasswordStore` — 已保存密码，Android Keystore AES-GCM 加密（`security/CryptoBox`）
- `DownloadStore` — 应用内下载记录（JSON 存 SharedPreferences `downloads`，`StateFlow<List<LocalDownload>>`）：HLS 分片进度（段数）或直链进度（KB）、完成/失败状态；删除记录时一并删本地文件
- `BookmarkRepository` / `HistoryRepository` / `TabSessionStore` / `UaPresets` / `SearchEngines`

## ui/

- `AppRoot` → `BrowserScreen`（地址栏/底栏/菜单/起始页）+ 标签/书签/历史/密码/下载/设置页面；设置二级页栈在 `SettingsScreen` 内（`SubPage` 枚举：广告拦截/代理/开发者/隐私/日志/关于），搜索跳转与呼吸灯高亮见 `SettingsSearch.kt`。独立播放器 `PlayerOverlay` 盖在整个页面栈最上层（`BrowserController.player` 非空即显示，`BackHandler` 关闭），下方网页保持原状可返回
- `ui/screen/PlayerScreen.kt` — 独立播放器：顶部关闭/标题/下载，中部 `MediaPlayer` + `TextureView` + Compose 自绘控制条（播放/暂停、进度拖动、快退/快进 10 s、倍速 0.5×–2×（切集保持）、多集时上一集/下一集、缓冲圈、3.5 s 自动隐藏；按视频宽高比适配，`file://` 本地播放同样支持）；`TextureView` 在应用窗口内绘制，避免 `VideoView`/SurfaceView 独立 surface 合成异常导致整块黑屏；底部剧集 `FilterChip` 横排（按集数排序）；解析中转圈、失败文案 + 重试；播放中保持屏幕常亮。视频就绪后按宽高比自动切横/竖屏（>1.05 用 `SCREEN_ORIENTATION_SENSOR_LANDSCAPE`，否则 `SENSOR_PORTRAIT`），播放器关闭时恢复 `SCREEN_ORIENTATION_UNSPECIFIED` 跟随系统旋转（manifest 已声明 `configChanges`，旋转不重建 Activity）。画面容器只给 `aspectRatio`、让它在容器内取最大等比尺寸（横屏容器比 16:9 矮时自动按高度约束），容器再 `clipToBounds()`，避免画面外框溢出盖住顶部关闭栏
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
- `AppLog` — 应用内运行日志：按天落盘 `filesDir/logs/puff-yyyy-MM-dd.log`，同时镜像 logcat（tag `Puff`）；单线程写盘、行截断 1200 字符；`revision` StateFlow 供日志页实时刷新；启动时按保留天数删旧文件；未捕获异常同步落盘。关键链路（解析、播放、下载、WebView 错误、页面 console 警告/错误）均已接入
