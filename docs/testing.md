# 真机验证

构建产物必须真机验收。adb serial 等环境信息在机器本地私有配置（见根 AGENTS.md），不在本仓库。

## 导航与点击

- **不要肉眼估坐标 tap**（误差可达 ±150px）。首选 `adb shell uiautomator dump`——Compose 对话框/菜单/设置页都能 dump 出 text+bounds，取 bounds 中心点击；像素法（PIL 行聚类）兜底
- 底部手势条区域（长屏 y>2350）起手的 swipe 会把应用划回桌面；列表滚动用屏幕中部
- 新装应用不一定自动上桌面（launcher 抽屉里），验证桌面名/图标时注意

## 文本输入

- 用 AdbIME 广播而非 `input text`（后者常只上屏首字符）：`am broadcast -a ADB_INPUT_TEXT --es msg '...'`；先 `settings get secure default_input_method` 确认没被输入法抢占，必要时 `ime set com.android.adbkeyboard/.AdbIME`；清空 `ADB_CLEAR_TEXT`
- shell 里的 `#` 会被设备端 shell 当注释，URL/色值注入要注意转义（外层双引号包整条命令）

## 动画与渲染验收

- **先查 `settings get global animator_duration_scale`**：为 0 时所有动画瞬完，连拍/录屏全抓不到
- 抓动画用设备端连拍（`input tap ...; for i in 1..18; do screencap ...` 一条 shell），逐帧算区域均值
- **截图验收一律以像素数据为准**（PIL 在 dump 坐标处取样、亮度分段），AI 看图工具可能返回错误内容，只当参考

## 常见坑

- Chromium 错误页按 host 缓存：同 host 二次导航不发请求，「下载/网络没反应」可能只是撞了缓存，换 host 重试
- 设置落盘验证用 `run-as <pkg> cat shared_prefs/settings.xml`（commit 同步写，读到即真）；绕 UI 配置也可直接改 settings.xml 后 force-stop
- 部分设备 `pm revoke` 被拒（SecurityException），改运行时权限走系统设置页：`am start -a android.settings.APP_NOTIFICATION_SETTINGS --es android.provider.extra.APP_PACKAGE <pkg>`
- CDP 远程调试默认关（安全纵深），`am start --ez remote_debug true` 临时开启
- 下载链路 e2e：本机起 `python3 -m http.server` + `adb reverse tcp:PORT tcp:PORT`，页面放 `<a download>` 真实触发下载监听

## 模拟器验收注意（Pixel_XL_API_28 / 无真机时）

- 截图 1080 宽 → 设备 1440 宽，点击坐标要乘 4/3；页面滚动/弹窗出现后位置会变，每次先截图再算坐标
- 系统 WebView 是 Chromium 69：`requestFullscreen` 无前缀不可用，页面要兜底 `webkitRequestFullscreen`；`adb shell input text` 输入 URL 会丢 `:` 和 `//`，分段输入后点 IME 的 Go（实机可用 AdbIME 广播）
- 无定位提供者、无摄像头/麦克风：定位永远无 fix，`getUserMedia` 返回 `NotReadableError`——只验证「授权弹窗→允许/拒绝→页面收到回调」，结果本身是环境限制
- **DownloadManager 要求网络为 VALIDATED**：模拟器若连不上外网（`dumpsys connectivity` 里 `everValidated{false}`），
  所有下载任务永久停在 pending，连系统自带 Gboard 的下载也一样。离线跑通下载的办法（仅测试环境）：
  本机起一个恒返回 204 的小服务 + `adb reverse tcp:2040 tcp:2040`，把 `captive_portal_http_url` 指过去并关掉 HTTPS 探测，重连 Wi-Fi 触发重新校验：
  ```sh
  settings put global captive_portal_http_url 'http://127.0.0.1:2040/generate_204'
  settings put global captive_portal_use_https 0
  svc wifi disable; svc wifi enable   # 等 10s 后 everValidated{true}
  # 测完还原
  settings delete global captive_portal_http_url
  settings delete global captive_portal_use_https
  ```
- `adb root` 重启 adbd 会**清空所有 reverse 转发**，之前 `adb reverse --list` 为空时先补回来（下载/本地页面全走 reverse）
- 失败的 TLS 导航（如 https 打 400/断连）后，模拟器 WebView 有时「JS 在跑但画面全白」，force-stop 重启应用即恢复，不是应用渲染 bug
- 注入 CSS/重载的瞬间偶发坏 tile 黑块（截图里一块纯黑、内容其实已生效），再重载或等待重绘即恢复；
  验收隐藏效果不要只看这一帧，用布局位移（后续元素上移）和 `settings.xml` 的 `adblock_custom` 交叉确认
- 验收 HTTPS-only 回退时，看本机 http.server 日志最直接：升级请求是 TLS ClientHello 被当 HTTP 解析 → `code 400, message Bad request version`，
  随后紧跟一条正常 `GET ... 200/304` 即回退成功（页面 console 的 `location.protocol` 也可从 logcat 的 `PuffJS` 看到）

## 验收清单（UI 改动）

1. uiautomator dump 量化关键 bounds（如对话框「内容底→按钮顶」间隙，正常=textPadding）
2. 长短两种内容状态各看一遍（短内容是否被撑大、长内容是否可滚到底）
3. 像素取样确认视觉特征（滚动条/高亮/颜色联动）
4. 每一步截图存 `test-evidence/<日期>-<改动>/`，交付时列路径

## 浏览器能力回归点

用 `python3 -m http.server` + `adb reverse` 起本地页面，逐项验证：

- **文件上传**：`<input type=file>` 点击 → 系统选择器出现 → 选文件后页面 `files[0].name` 正确
- **全屏视频**：`video.requestFullscreen()` → 横屏全屏且系统状态栏隐藏，返回键退出全屏并恢复竖屏
- **摄像头/麦克风/定位**：`getUserMedia` / `geolocation.getCurrentPosition` 首次触发系统授权弹窗；
  允许后出画面/坐标，拒绝后页面收到 error 回调（不可静默挂起）
- **页面内查找**：菜单「页面内查找」输入词 → 高亮首个命中，上一处/下一处可循环
- **停止/分享/外部打开**：慢页面（http.server 挂大文件）点停止立即结束；分享拉起系统分享面板；
  外部打开拉起浏览器 chooser
- **HTTPS-only**：开启后访问 http:// 站点地址栏应变 https；https 不可用时应自动回退 http 并正常加载（只回退一次）
- **退出清理**：开启「退出时清理」→ 退出应用 → `run-as <pkg> ls shared_prefs` 与 WebView 数据目录应无残留
- **标签上限**：页面脚本循环 `window.open` → 最多 30 个标签并提示；无手势弹窗被直接拒绝
- **下载提示**：代理/SS 模式下点下载 → Toast「系统下载不走代理」，下载本身仍尝试进行
- **SS 互通**：对真实 shadowsocks-libev 服务端（aes-256-gcm / chacha20-ietf-poly1305）建连，
  能正常出网——长度块必须 AEAD 加密（`SsCipher.seal` 分帧），旧版明文长度前缀会被服务端断开
- **广告元素隐藏**：本地页面准备通用选择器命中的块（如 `#Ad_windows`、`#MyMoveAd`）和普通内容块；
  加载后广告块不占位、内容块保留 → 菜单「对本网站禁用广告」重载后广告块出现 → 再开启恢复隐藏
- **手动元素屏蔽**：菜单「屏蔽广告元素」→ 底部提示条 → 点目标元素 → Toast；重载后仍隐藏，
  `run-as <pkg> cat shared_prefs/settings.xml` 可见 `adblock_custom={"<host>":["<selector>"]}`；
  设置→广告拦截→手动屏蔽列表可删除，删除后重载元素恢复；提示条上的「取消」可退出取词
- **路径级规则**：JVM 单测 `AdBlockEngineTest` 覆盖 `||host/path`、`*`/`^` 通配与 `@@` 例外；真机可用本地
  `/path/ad.js` 页面确认命中（控制台/服务器日志看请求是否发出）
- **注入广告联盟**：本地 `www/injector.html` 复刻 40 个 `opacity:0.01` 固定层 + 「跳转到
  `24gc.qiq15od.com:8005/cc/…`」按钮。验证两点：①点 AD-JUMP 后 3 秒 URL **不变**（主框架被
  `shouldOverrideUrlLoading` 取消，否则会整页跳走）；②点 OK-JUMP 正常进入 `/ok.html`（不误伤）。
  主机用 `www.guobayu.com` hosts 映射到本地时，页面 css 自检行应显示 `HIDDEN`（站点级元素隐藏生效）
- **补充规则恒生效**：`puff_extra.txt` 与在线 EasyList 合并解析；JVM 单测覆盖真实抓包域名（带
  `:8005/:9179` 非标准端口）与 `||mh-ys.cc/models/uummhip_` 路径，并断言不误拦站点主文档
- **真实站点 A/B**：对 `mh-ys.cc` / `www.xiyilou.com` / `www.guobayu.com/SEO/6191.html`，
  用设置→「本站不拦截广告」开关（或 debug 包 `run-as` 改 `adblock_allowlist` 后重启）切换过滤，
  同一页面/滚动位置对比：关闭时顶/底 banner 出现，开启后消失且正文与图片正常。模拟器 TCP 外网可用
  （ICMP 不通不代表断网，可用 `toybox nc <ip> 80` 验证）。
- **失败与弹窗后退**：起始页搜索进入结果页后，底部后退箭头应为深色可点，点按回到起始页（起始页不是
  WebView 历史项，由 `TabManager.homeInHistory` 兜底）；`target=_blank` 打开的新标签后退箭头可用，
  点按后该标签关闭、回到来源标签（`popupOpeners` 兜底）。用 `www/popup-test.html` 的 OPEN-BLANK 验证，
  看 uiautomator dump 中后退按钮父容器 `enabled="true"` 与标签角标回到 1。
- **独立播放器**：设置→常规打开「使用独立播放器播放」后，点击网页里的「第N集」/「全集」/「立即播放」
  （`window.open`）/ 页内播放按钮，应直接弹出内置播放器（标题、剧集 chip、下载键）；只有单个播放链接的
  页面不应出现"单集 chip"；剧集页需解析时显示「正在解析视频…」，失败回退打开原页面。关闭开关后同一操作
  恢复普通网页跳转。本地夹具 `www/series.html`（第1集/第2集/全集 + 立即播放）、`www/ep1~3.html`、
  `www/public.html`（单链接）、`www/hls.html`（m3u8）。注意：原生 `<video controls>` 的播放键
  真实点按不会产生 click（Chromium 媒体控件吃掉），脚本用 video 上的 `touchend` 兜底（位移 ≤12px）；
  验证时直接点视频画面，或 `document.querySelector('video').click()`。画面为 `TextureView`，
  模拟器上可用 `adb emu screenrecord screenshot <hostDir>` 抓宿主机合成结果确认真的出画（不再有
  SurfaceView 半屏黑块）
- **真实剧集站（配置探针）**：`mh-ys.cc` 这类站点把 m3u8 放在 `window.player_aaaa.url`、播放器在 iframe 里
  用 hls.js 拉流，隐藏 WebView 抓不到请求。回归时打开任意剧集页点「第N集」：应立刻出现播放器并在
  「正在解析视频…」后（冷启动最长约 12.5 s）开播，chip 选中被点那集（不是当前页那集）且按集数升序
  （推荐位/其它剧的「第N集」不应混入）；播放器内连续切集不应一直转圈（旧解析结果会因 session 失效被丢弃），
  失败显示错误文案与「重试」。排查直接看 设置→日志（无需 logcat）。
  多线路细节：分类页卡片角标「更新至N集/已完结」**不是**播放入口，点卡片应直接进详情页（无播放器、
  无解析失败）；在详情页/列表页点「第N集」时，chip 必须只取**被点链接所属线路**（如 `207136-1-*`
  与 `207136-2-*` 不能混），首 chip 选中被点那集。播放器按视频宽高比自动切横/竖屏，关闭后恢复系统
  自动旋转（`dumpsys window` 或截图宽高确认）。横屏下顶部栏（×/标题/下载）必须可见可点（16:9 画面
  在矮容器里要等比缩放，不能溢出盖住顶栏，点 × 应关闭并回竖屏）。控制条：倍速菜单 0.5×–2× 切换后
  播放速度实际变化（暂停时改速下次播放生效）且切集保持；快退/快进 10 s 后时间与画面同步；多集时
  上一集/下一集只跳同线路相邻集，首集「上一集」、末集「下一集」为禁用态；任何操作应重新计时 3.5 s
  再隐藏控制条，倍速菜单打开时不自动隐藏
- **播放器下载与本地回放**：播放器点下载 → Toast「已开始下载」→ 菜单「下载」可见「下载中 x% / 已完成」；
  点已完成条目用内置播放器播放（`file://`，MediaController 可拖动）；删除条目后行消失，`adb shell
  run-as <pkg> ls files/../..`（或 `/sdcard/Android/data/<pkg>/files/Movies/puff/`）里文件同时删除。
  直链 mp4 走 `HlsDownloader.startDirect`（不依赖系统 DownloadManager），HLS 走 `start`
- **模拟器媒体解码坑**：本地 mp4 需服务器支持 Range（python `http.server` 不支持，NuPlayer 会报
  "cannot play this video"；用支持 206 的简易 node 服务器 + `adb reverse`）；本模拟器 DownloadManager
  对任何 URL 都停 0%，系统下载路径的验证不要依赖它
- **日志页**：设置→更多→日志：最近的记录按时间倒序显示（新的在上），停留期间解析/下载等操作产生的
  日志会实时刷新；「复制」写入剪贴板；「清空日志」后列表为空且 `run-as <pkg> ls files/logs` 为空；
  保留天数选择 1/3/7/14/30 会立即落盘（`settings.xml` 的 `log_retention_days`），改小后本次启动的
  清理即生效。未捕获异常可在 `puff-*.log` 里看到 `E/Crash`
- **关于页**：显示版本号与构建时间（`BuildConfig.BUILD_TIME`），「使用说明」段落完整可滚；
  版本号 300ms 内连点 6 次仍能解锁隐藏功能（回归彩蛋未被新文案挤掉）
- **自动版本号**：连续两次 debug 打包，第二次 APK 的 versionName 构建号 +1、versionCode 更大
  （`aapt dump badging` 或 `dumpsys package`），旧包在装新包应能正常升级；release 构建的
  versionName 必须恰为基础版本（不含构建号），`scripts/release.sh` 的 sed/断言按 `baseVersion*` 工作。
  产物文件名自动带版本：`app/build/outputs/apk/{debug,release}/puff-<versionName>-<buildType>.apk`，
  文件名与 `aapt dump badging` 的 versionName 必须一致（发版脚本按该规则取包，改名规则漏改会直接拦截）
