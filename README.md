# 须须工具箱（xuxutoolbox）

一个本地运行、不联网的 Android 小工具，目前主要功能是**自动跳过 App 开屏广告**。

当前正式版：**1.3.0**（versionCode 12）。安装包与发布说明见 [Releases](https://github.com/gzy-geizen/xuxutoolbox/releases)；历史变更见 [CHANGELOG.md](CHANGELOG.md)。

- 不申请网络权限，不上传任何数据
- 默认「试运行」：只记录候选、不真正点击；确认无误后再关闭
- 内置 155 个 App 的开屏规则（源自 GKD 社区订阅精简，详见「规则来源与借鉴声明」），也支持自己抓取广告页、点一下「跳过」生成规则
- 规则工坊内置**使用说明**，照着顺序做，不用看懂节点树
- 手账风格界面，支持深色模式

## 两个主要功能

### 1. 自动跳过开屏广告

打开 App 出现开屏广告时，自动识别「跳过 / 关闭」并点击。

- 内置约 237 条开屏规则、覆盖 155 个 App（来自 GKD 兼容规则包），没有专属规则的 App 用通用「跳过」兜底。
- 内置贴吧、QQ 浏览器、中国移动、中国广电、12306、迅雷等 App 的专属规则同样保留。
- 严格模式：只用 App 专属规则（含你自建的），不用通用兜底；也可以只对某个 App 单独设置。
- 默认开启「试运行」：只记录候选、不真正点击；确认候选无误后再关闭。
- 点击前会做安全检查：包名、启动时间窗、冷却时间、每窗口点击次数。
- 纯图片广告（无障碍树里没有「跳过」按钮）支持按屏幕比例点击。
- 应用列表里可以逐个 App 关闭跳过；关闭后该 App 不再自动跳过。

### 2. 规则工坊

给没有内置规则、或内置规则不适配的 App 自己做一条规则。

- 点「5 秒后抓取」，立刻切到有开屏广告的 App，5 秒后自动截取当前窗口。
- 回到规则工坊打开这条记录，直接在截图上点平时点「跳过」的位置。
- 程序自动判断匹配方式（文本、描述、控件 ID、区域）和动作（点击节点、按比例点击），确认后保存。
- 图片广告没有可点的「跳过」节点时，会生成「仅区域 + 按比例点击 + 相对屏幕」的规则。
- 支持开关、删除本地规则，导入签名规则包，导出本地规则。
- 内置「使用说明」，按顺序操作即可，不需要看懂节点树。
- 规则只保存在本机，不联网。

两个功能共用同一个无障碍服务；关闭「跳过开屏广告」模块后，规则工坊里的规则不会执行，但服务和工坊仍可正常使用。

### 规则工坊操作步骤

```text
① 打开会出开屏广告的 App，把广告停在屏幕上
          ↓
② 回到 须须工具箱 → 规则工坊 → 点「5 秒后抓取」
          ↓
③ 立刻切回那个 App，广告页留在前台
   （5 秒后自动抓取节点树 + 截图；倒计时期间别切走）
          ↓
④ 回到规则工坊，打开这条抓取记录
          ↓
⑤ 在截图上点你平时点「跳过 / 关闭」的位置
   绿色框 = 程序推荐的候选；下方显示匹配方式与相对比例
          ↓
⑥ 确认动作：能重新定位 → 「点击节点」
            纯图片广告 → 「按比例点击」
          ↓
⑦ 保存规则，先保持「试运行」
          ↓
⑧ 日志出现 dry_run / clicked 且位置正确 → 关闭试运行
```

如果抓取或跳过没生效，按这个顺序检查：

1. 无障碍服务是否在**系统设置**里开启（不是只在本 App 里打开）；
2. 抓取前是否先打开了目标 App 的广告页；
3. 5 秒倒计时期间是否切回了目标 App；
4. 目标 App 是否在「应用列表」里被关闭；
5. 是否保持试运行、日志里有没有 `user.` 规则记录。

最完整、带截图的说明在 App 内：**规则工坊 → 右上角「使用说明」**。

## 功能截图

| 首页 | 跳过开屏广告 |
| --- | --- |
| ![首页](screenshots/home.png) | ![详情](screenshots/detail.png) |

| 规则工坊 | 内置使用说明 |
| --- | --- |
| ![规则工坊](screenshots/studio.png) | ![使用说明](screenshots/help.png) |

## 工作原理

1. 无障碍服务监听窗口事件，只读取当前窗口的控件文字/描述与位置。
2. 规则引擎判断是否存在开屏广告的「跳过 / 关闭」按钮。
3. 安全闸检查包名、时间窗、冷却与每窗口点击次数；命中后由无障碍手势点击。
4. 默认不开网络，规则与日志都只保存在本机。

规则分为两层：

- `app`：针对某个 App 的专属规则，优先匹配
- `generic`：通用兜底规则（严格模式下不参与）

用户可以在「规则工坊」里抓取广告页，直接在截图上点「跳过」的位置，生成一条本地规则。

## 版本记录

- 完整变更日志：[CHANGELOG.md](CHANGELOG.md)
- 每个版本的安装包：[Releases](https://github.com/gzy-geizen/xuxutoolbox/releases)
- 版本号对齐规则：README 顶部的「当前正式版」、git tag（`vX.Y.Z`）、GitHub Release 标题，三处必须一致。

## 环境要求

- Android Studio（或 Android SDK），compileSdk 37、targetSdk 36、minSdk 31
- JDK 21 或更高（本项目在 JBR 25 上构建通过）
- Gradle 9.6.0（仓库自带 wrapper）

## 构建

```bash
# Windows
gradlew.bat :app:assembleDebug

# macOS / Linux
./gradlew :app:assembleDebug
```

产物：`app/build/outputs/apk/debug/app-debug.apk`

单元测试：

```bash
gradlew.bat :app:testDebugUnitTest
```

当前共 227 个 JVM 单元测试。

### Release 签名

仓库**不包含**任何签名文件。要打正式 release 包，请自己创建 keystore，并在根目录放置 `keystore.properties`：

```properties
storeFile=keystore/your.jks
storePassword=******
keyAlias=******
keyPassword=******
```

没有 keystore 时，release 构建会直接失败，避免误把 debug 签名包当正式包发布。

### 规则签名工具

`tools/KeyGen.java` 与 `tools/RuleSigner.java` 可用于生成本地规则签名密钥、给规则包签名。私钥不要提交到仓库。

## 目录结构

```
app/                主应用（Compose UI、无障碍服务、规则引擎）
fakead/             测试桩：模拟开屏广告，用于验证跳过逻辑
gradle/             Gradle wrapper 与版本目录
tools/              规则签名小工具；tools/gkd 为 GKD 规则精简脚本
screenshots/        README 截图
CHANGELOG.md        版本变更记录
app/src/main/assets/rules/gkd-splash.json  内置的 GKD 精简开屏规则（个人自用来源，见声明）
```

## 规则来源与借鉴声明（重要）

本项目的「自动跳过开屏广告」能力**借鉴并兼容**了开源项目 **GKD**（[gkd-kit/gkd](https://github.com/gkd-kit/gkd)）的规则设计思路与选择器语法：

- 本项目**没有复制 GKD 的源代码**，规则解析与匹配由本项目独立实现；
- GKD 使用 GPL-3.0 许可证，本项目代码仍为 Apache-2.0，两者互不包含。

内置的开屏广告规则来自第三方 GKD 规则订阅 **AIsouler/GKD_subscription**（[仓库](https://github.com/AIsouler/GKD_subscription)），经精简后用于本项目：

- 只保留原订阅中分类为「开屏广告」的规则组（157 组 / 237 条，覆盖 155 个 App）；
- 去掉重复规则、纯结构规则等条目；
- **规则版权归原订阅作者所有**，本项目仅按原作者要求注明来源；
- 若原作者不同意再分发，请停止分发并删除 `app/src/main/assets/rules/gkd-splash.json`；
- 需要完整分类与最新规则，请直接使用 GKD 原版及其订阅。

## 隐私与安全

- 不申请 `INTERNET` 权限
- 不读取输入内容、不记录账号密码、不截屏上传
- 抓取记录与规则只保存在应用私有目录，可随时在规则工坊删除
- 无障碍服务只用于判断和点击开屏广告的跳过/关闭控件，可在系统设置中随时关闭

## 免责声明

本项目为个人学习与自用工具，按「现状」提供，不保证适配所有应用与广告形态。使用本工具产生的误点、账号或财产损失，由使用者自行承担。请先保持试运行，确认候选无误后再关闭。

## 第三方与致谢

- Kotlin、Jetpack Compose、kotlinx.serialization 等，遵循各自 Apache-2.0 等开源许可
- 设计思路参考过开源项目 SKIP 的规则组织方式，但**未复制其 GPL 代码**；本项目代码为独立实现
- 规则与选择器兼容能力借鉴自开源项目 **GKD**（GPL-3.0），仅借鉴设计并独立实现，未复制代码
- 内置开屏规则来自第三方订阅 **AIsouler/GKD_subscription**，版权归原作者（见上文「规则来源与借鉴声明」）

## License

Apache License 2.0，见 [LICENSE](LICENSE)。

Copyright 2026 xuxutoolbox contributors.