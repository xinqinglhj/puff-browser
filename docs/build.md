# 构建与发布

## 铁律

**`./gradlew clean assembleDebug --no-daemon`** —— 本机（PVE 容器）增量构建容易出玄学失败，一律 clean + no-daemon，别省这几分钟。

## 构建类型（2026-09-27 起）

| | 包名 | 桌面名 | 说明 |
|---|---|---|---|
| debug | `com.felix021.puff.dev` | Puff Nav dev | `applicationIdSuffix` + debug sourceSet 覆盖 `app_name`（7 语种） |
| release | `com.felix021.puff` | Puff Nav | 无混淆（个人应用，minify 关闭） |

- 两者**同签名**（puff 专属 key），可并存互不覆盖
- debug 包 `am start` 必须用全类名：`com.felix021.puff.dev/com.felix021.puff.MainActivity`（`.MainActivity` 简写会按 applicationId 展开而报错）

## 版本号（2026-11-26 起）

- **基础版本**写在 `app/build.gradle.kts` 的 `val baseVersionCode` / `val baseVersionName`，release 构建原样使用，发版脚本只改这两行
- **每次 debug 打包自动升级**：构建号记在项目根 `.gradle/puff-build.properties`（gitignore，`clean` 不删），
  `assembleDebug` 递增 `count`，`versionName = "<base>.<count>"`；`versionCode = 1_000_000 + 2020-01-01 起的秒数`，
  跨 clean/换机也单调，避免「降级安装失败」。`bundle`/`*Package` 任务同样视为打包
- 打包时把 `BUILD_TIME`（`yyyy-MM-dd HH:mm`）写入 `BuildConfig`，关于页展示；
  IDE 同步/单测等非打包任务不递增、沿用上次记录
- **产物文件名自动带版本**（`applicationVariants` 改 `outputFileName`；AGP 8.7 的
  `VariantOutput` 新 API 还没有该字段）：debug 为
  `app/build/outputs/apk/debug/puff-<base>.<count>-debug.apk`，release 为
  `app/build/outputs/apk/release/puff-<base>-release.apk`；发版脚本按同一规则取包并校验
- 发版脚本按 `baseVersion*` 写入并用 aapt 断言 APK 的 versionCode/versionName 与入参一致

## 签名

- puff 专属独立 key（**不与其他项目共享**），凭据在机器本地私有仓库（见根 AGENTS.md 的「本机构建环境」），主仓库只含路径逻辑、无凭据
- 可用环境变量 `PUFF_CONFIG_DIR` 重定向配置目录，缺省 `~/.config/puff-browser`
- **不要换 key**：签名变了，已装设备「升级」会变成卸载重装、清空用户数据

## 分发

GitHub 仓库 `puff-browser/puff-browser`（公开，org 仓），release APK 直接分发；项目主页 <https://puff-browser.github.io>（仓库 `puff-browser/puff-browser.github.io`）提供 APK 下载与镜像加速入口。发布前自查：无硬编码凭据/私有主机名，字符串资源完整。

## 发版流程

一条命令：`./scripts/release.sh <version>`（如 `1.0.1`），它会依次：

0. 前置强约束：工作区必须干净，否则直接拦截退出
1. 写基础版本号（`baseVersionCode = major×10000+minor×100+patch`，`baseVersionName = 入参`）
2. `clean assembleRelease` + aapt **强断言**：包名必须恰好是 `com.felix021.puff`（带 `.dev` 等后缀的包直接拦截）、versionCode/versionName 与入参一致——防止把 debug 包当正式包发出去、或版本没生效发了旧包
3. 真机 smoke（装→启动→起始页渲染→卸载，不影响设备上的 dev 包）；多台设备在线时用 `ADB_TARGET=<serial>` 指定目标，否则拦截
4. 提交版本号、打 tag `v<version>`、推 main 与 tag
5. `gh release create` 上传 `puff-nav-v<version>.apk`（第 2 步校验过的同一个 APK，拷贝后再 `cmp` 比对），notes 用 `--generate-notes` 后在网页上补改

手动场景（脚本不可用时）按同样顺序执行即可；要点：**smoke 不过不发包，tag 必须与发布 APK 同一 commit**。
