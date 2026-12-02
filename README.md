# 顺职课表 · Shunzhi Timetable

面向顺德职业技术学院学生的 Android 原生课表客户端：周视图课表、上课提醒、成绩查询、校园公告、离线校园地图与自选配色，所有数据只留在本机。

![Android](https://img.shields.io/badge/Android-8.0%2B%20(API%2026)-3DDC84?logo=android&logoColor=white)
![Java 17](https://img.shields.io/badge/Java-17-ED8B00?logo=openjdk&logoColor=white)
![Material Design](https://img.shields.io/badge/Material%20Design-3-757575?logo=materialdesign&logoColor=white)
![License](https://img.shields.io/badge/License-MIT-blue)

- 包名：`cn.edu.sdpt.kebiao`
- 当前版本：`1.11.17`（versionCode `11117`）
- minSdk 26 / targetSdk 34 / compileSdk 34

---

## 功能特性

### 已实现

| 功能 | 说明 |
|---|---|
| 课表查询 | 两种视图：**周视图网格**（周一至周六六列，按节次纵向排布）与**按天列表**；左右翻周，周次信息与「周日另有 N 门」提示集中在 weekMeta |
| 上课提醒 | 由系统 `AlarmManager` 精确闹钟触发，**不依赖 App 进程存活**；开机、改系统时间、改时区、覆盖安装后自动重排全部闹钟 |
| 成绩查询 / 教学计划 | 学业中心页：成绩列表、成绩分析、教学计划、学分统计 |
| 学校公告、活动列表 | 学生公告（列表 + 详情）、活动列表（列表 + 详情 + 我的报名）、综合测评 |
| 校园地图 | osmdroid 渲染，离线标记点 + 瓦片缓存，无需地图 API Key |
| 自选配色 | 18 套精选配色 + 自定义渐变调色板（双色 / 三色，色相 · 饱和度 · 明度三滑块），选择结果存本地 |
| 应用内更新 | 检查新版本、下载 APK、**强制更新**（旧版本不保留可用状态）；安装前校验版本号与签名 |

### 开源版已移除

以下功能在完整版中存在，**开源版已把相关代码整体删除**（不是隐藏入口，是真的不在仓库里）。这是取舍，不是缺失：

| 已移除 | 移除原因 |
|---|---|
| 开发者调试模式 | 调试面板包含接口抓取、协议字段打印、手动重放等内部工具，只在特定校内环境下有意义，公开后只剩攻击面；且它靠一个内置口令解锁，口令材料（PBKDF2 盐与派生值）一旦公开等于口令公开 |
| 宿舍热水器蓝牙控制 | 依赖逆向得到的厂商私有 BLE 指令集与设备侧固件行为，无法在通用环境复现与验证，也无法保证不同批次设备的安全性 |
| 活动签到 / 签退 | 涉及真实考勤状态写入，服务端状态判定存在延迟与不一致（历史版本多次在此处打补丁）；考勤属于学校强业务，不适合由第三方客户端代劳 |

> 说明：对应的源文件（`ui/DevDebugActivity`、`ui/HotWaterActivity`、`hotwater/` 整个包，以及它们的布局与 drawable）、`AndroidManifest.xml` 里的组件注册，还有只为它们服务的**蓝牙与定位权限声明**（`BLUETOOTH`、`BLUETOOTH_ADMIN`、`ACCESS_FINE_LOCATION`、`BLUETOOTH_SCAN`、`BLUETOOTH_CONNECT`）都已一并删除。安装这个版本时，系统不会向你索要任何蓝牙或定位权限。

---

## 截图

图片放在 `docs/screenshots/` 目录下，文件名与下表对应：

| 课表周视图 | 按天列表 | 成绩查询 |
|---|---|---|
| ![课表周视图](docs/screenshots/schedule-week.png) | ![按天列表](docs/screenshots/schedule-day.png) | ![成绩查询](docs/screenshots/grade.png) |

| 校园地图 | 自选配色 | 深色配色 |
|---|---|---|
| ![校园地图](docs/screenshots/campus-map.png) | ![自选配色](docs/screenshots/theme.png) | ![深色配色](docs/screenshots/theme-dark.png) |

---

## 技术栈

工程按「框架」与「库」两类区分，避免把依赖当成架构。

### 框架（决定代码组织方式）

| 项 | 版本 / 说明 |
|---|---|
| Android 原生 | 平台 SDK，无跨平台层、无 Web 壳 |
| Java 17 | `sourceCompatibility` / `targetCompatibility` 均为 `VERSION_17`；**全工程 0 个 `.kt` 文件，不使用 Kotlin** |
| Material Design | `com.google.android.material` 组件体系（MaterialCardView、Chip、TextInputLayout 等），配合自定义 `Theme.Kebiao` 与 `?attr/kb_*` 品牌属性 |
| 界面实现 | 传统 View 体系 + XML 布局；**未使用 Jetpack Compose** |

### 库（第三方依赖）

| 库 | 版本 | 用途 |
|---|---|---|
| `androidx.appcompat:appcompat` | 1.6.1 | AppCompatActivity、兼容层 |
| `androidx.core:core` | 1.12.0 | 核心兼容工具 |
| `androidx.activity:activity` | 1.8.2 | Activity 结果 API（AppCompat 传递依赖所需，不可删） |
| `androidx.recyclerview:recyclerview` | 1.3.2 | 列表视图 |
| `androidx.swiperefreshlayout:swiperefreshlayout` | 1.1.0 | 下拉刷新 |
| `androidx.work:work-runtime` | 2.9.1 | 后台任务（课表同步、更新检查） |
| `com.google.android.material:material` | 1.11.0 | Material 组件 |
| `com.squareup.okhttp3:okhttp` | 4.12.0 | 网络请求，`CertificatePinner` 承担证书锁定 |
| `org.osmdroid:osmdroid-android` | 6.1.18 | 离线地图渲染 |

### 构建工具链

| 项 | 版本 |
|---|---|
| Gradle | 8.7（见 `gradle/wrapper/gradle-wrapper.properties`） |
| Android Gradle Plugin | 8.4.2（见根 `build.gradle`） |
| JDK | 17 |

仓库镜像在 `settings.gradle` 中配置为**国内镜像优先、官方源兜底**（aliyun → google → mavenCentral），换到可直连 Google Maven 的机器上同样可构建。

---

## 快速开始

### 环境要求

- Android Studio（任一支持 AGP 8.4 的近期版本）
- JDK 17 或更高
- Android SDK Platform 34（`compileSdk 34`）及对应 Build-Tools

### 1. 克隆

```bash
git clone https://github.com/xiaoxuanzz/shunzhi_timetable.git
cd shunzhi_timetable
```

### 2. 用 Android Studio 打开

`File → Open` 选择仓库根目录，等待 Gradle Sync 完成。首次同步会自动下载 AGP 与依赖。

### 3. 创建 `local.properties`（必须）

仓库**不包含** `local.properties`，需要自己创建在项目根目录，写上本机 SDK 路径：

```properties
# Windows 示例（冒号与反斜杠需要转义）
sdk.dir=C\:\\Users\\<你的用户名>\\AppData\\Local\\Android\\Sdk

# macOS / Linux 示例
# sdk.dir=/Users/<你的用户名>/Library/Android/sdk
```

Android Studio 打开工程时通常会自动生成这一行；命令行构建则必须手动创建，否则 Gradle 报 `SDK location not found`。

### 4. 命令行构建

```bash
./gradlew assembleDebug
```

> **注意**：本仓库**不包含 Gradle Wrapper 的 `gradle-wrapper.jar`，也没有 `gradlew` / `gradlew.bat` 脚本**（`gradle/wrapper/` 下只有 `gradle-wrapper.properties`，用于固定版本号）。因此上面这条命令需要满足以下任一条件：
>
> - 本机已安装 Gradle 8.7，改用 `gradle assembleDebug`；
> - 用 Android Studio 自带的 Gradle 发行版构建（IDE 内点 Run / Build 即可）；
> - 先执行一次 `gradle wrapper --gradle-version 8.7` 生成 wrapper，之后才能用 `./gradlew`。

产物路径：`app/build/outputs/apk/debug/app-debug.apk`

### 5. 签名说明

`release` 构建读取项目根目录的 `keystore.properties`：

```properties
storeFile=release.keystore
storePassword=******
keyAlias=******
keyPassword=******
```

- 文件存在 → 使用该配置签名；
- 文件不存在 → **自动回退到 debug 签名**（`signingConfigs.debug`），保证没有密钥环的机器和 CI 也能出包。

这不是占位逻辑，是真的回退：`build.gradle` 里 `signingConfig` 直接按 `keystore.properties` 是否存在做三元判断。注意回退签名的 release 包**无法覆盖安装**正式签名的包，发布前请务必配好 `keystore.properties`。

`release` 开启 R8 混淆与资源收缩（`minifyEnabled true` / `shrinkResources true`），`debug` 不混淆以便看 logcat。

---

## 项目结构

```
shunzhi_timetable/
├── app/
│   ├── build.gradle                    # 版本号、签名、依赖
│   └── src/main/
│       ├── AndroidManifest.xml         # 权限与组件注册
│       ├── java/cn/edu/sdpt/kebiao/
│       │   ├── KebiaoApp.java          # Application 入口，全局初始化
│       │   ├── core/                   # 22 个类：领域模型 + 不依赖 UI 的纯逻辑
│       │   ├── data/                   # 3 个类：校内接口封装与数据模型
│       │   ├── net/                    # 2 个类：HTTP 客户端与证书锁定
│       │   ├── notify/                 # 6 个类：闹钟排程、通知、后台任务
│       │   └── ui/                     # Activity、自定义 View、自绘弹窗
│       └── res/                        # 布局、drawable、主题（values/themes.xml）
├── docs/                               # 开发记录、截图
├── gradle/wrapper/                     # 仅 properties，无 jar
├── build.gradle                        # 顶层，声明 AGP 版本
├── settings.gradle                     # 仓库镜像与模块包含
└── gradle.properties
```

### 各包职责

| 包 | 职责 |
|---|---|
| `core/` | 领域核心，不含界面代码。课表数据模型（`Course` / `Schedule` / `Occurrence` / `Period` / `BigPeriod`）、课表解析（`ScheduleParser`）、配色体系（`Skin` / `SkinTable` / `Palette` / `HeaderTint`）、加密与令牌（`Crypto` / `TokenStore` / `Sm2` / `Jwt`）、配置与仓库（`Config` / `Repo`）、日志（`Logx`）、自动登录（`AutoLogin`）、更新器（`Updater`） |
| `data/` | 校内业务接口的封装层。`CampusApi` 汇总教务、学工、公告、活动等接口调用；`Models` 定义接口返回的数据结构；`XgBridge` 是学工 WebView 桥（当前已停用） |
| `ui/` | 全部界面层。各 `*Activity` 对应一个业务页；`ScheduleGridView` 是自绘的课表网格；`KbDialog` / `UpdateDialog` / `AboutDialog` 是统一风格的自绘弹窗（不走系统 `AlertDialog`） |
| `notify/` | 提醒与后台。`ReminderScheduler` 按节次排精确闹钟，`ClassAlarmReceiver` 接收闹钟并发通知，`BootReceiver` 处理开机 / 换时区 / 覆盖安装后的重排，`Notify` 构建通知，`SyncWorker` / `UpdateWorker` 是基于 WorkManager 的后台任务 |
| `net/` | 网络底座。`ApiClient` 组装请求与拦截器，`Net` 配置 OkHttp 客户端与 `CertificatePinner` 证书锁定 |

---

## 权限说明

下表取自 `app/src/main/AndroidManifest.xml`，逐条对应。

| 权限 | 用途 | 不授予的后果 |
|---|---|---|
| `INTERNET` | 访问学校教务 / 学工接口，检查应用更新，加载地图瓦片 | 无法登录，无法拉取课表、成绩、公告，地图空白 |
| `POST_NOTIFICATIONS` | 上课提醒以通知形式弹出（Android 13+ 需运行时授权） | 闹钟仍会触发，但通知不显示，等于没有提醒 |
| `RECEIVE_BOOT_COMPLETED` | 开机后重新登记全部上课闹钟（系统重启会清空 `AlarmManager` 中的闹钟） | 重启手机后所有上课提醒静默失效，直到下次手动打开 App |
| `WAKE_LOCK` | 闹钟触发瞬间短暂唤醒 CPU，保证通知能发出来 | 深度休眠状态下提醒可能延迟到下次唤醒 |
| `SCHEDULE_EXACT_ALARM` | 申请精确闹钟（Android 12+ 起需要，用于 `setExactAndAllowWhileIdle`） | 退化为非精确闹钟，提醒时间可能偏差数分钟到数十分钟 |
| `USE_EXACT_ALARM` | 精确闹钟的另一条授权路径（Android 13+，面向闹钟 / 日历类应用） | 与上一条相同；两条都不可用时排程自动降级为 `setWindow`，再降级为 `set` |
| `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` | 引导用户把 App 加入电池优化白名单，避免国产 ROM 后台清理杀掉提醒 | 部分 ROM 上闹钟与后台同步被系统限制，提醒可能漏发 |
| `REQUEST_INSTALL_PACKAGES` | 应用内更新下载完 APK 后拉起系统安装器（Android 8+ 按应用授权） | 更新包能下载但无法安装，只能手动去文件管理器装 |
| `WRITE_EXTERNAL_STORAGE`（`maxSdkVersion=28`） | 校园地图 osmdroid 将瓦片缓存写入应用外部私有目录，仅 Android 9 及以下需要 | Android 9 及以下设备瓦片无法落盘，每次进图都要重新下载 |

**没有蓝牙与定位权限**：开源版把宿舍热水器模块整体删除了，`BLUETOOTH`、`BLUETOOTH_ADMIN`、`ACCESS_FINE_LOCATION`、`BLUETOOTH_SCAN`、`BLUETOOTH_CONNECT` 五条声明与对应的 `<uses-feature android:name="android.hardware.bluetooth_le">` 也一并移除。安装时系统不会就此向你索要任何授权。

---

## 隐私与安全

这一节说明数据流向与防护手段，均为当前代码的实际实现。

### 凭据存储

- 令牌、Cookie、记住的学号密码统一由 `core/TokenStore` 读写，**它是全 App 唯一允许触碰凭据的地方**。
- 加解密由 `core/Crypto` 完成：密钥在 **Android Keystore** 中生成，`KeyGenParameterSpec` 默认即为不可导出，明文密钥任何时刻都不进入 Java 堆——解密运算发生在 TEE / TrustZone 内部。
- 算法为 **AES-256-GCM**：自带完整性校验，密文改一个 bit 就解密失败；GCM 的 AAD 绑定字段用途标签，防止「把课表密文当令牌用」或「把 A 周数据搬到 B 周」这类同文件内的字段重放。
- IV 由 Keystore 自己生成（Android Keystore 拒绝外部传入 IV），与密文一起存储。
- 密钥与应用签名绑定：换签名重打包后 Keystore 条目直接不可见。
- 解密失败一律按「未登录」处理，**绝不回退到明文**。
- 极少数定制 ROM 上 Keystore 不可用时，退回到「本机随机 seed 派生密钥」路径，同样不落明文。

### 传输

- `res/xml/network_security_config.xml` 全局禁止明文（`cleartextTrafficPermitted="false"`）。
- 信任锚只保留**系统内置 CA**——用户自行安装的 Charles / mitmproxy 证书不参与校验；`debug-overrides` 同样只信任系统 CA，避免「debug 能抓、release 不能」造成的判断偏差。
- 对校内域名（`authserver.sdpt.edu.cn` / `ydjw.sdpt.edu.cn` / `xg.sdpt.edu.cn`）在 `net/Net.java` 中用 OkHttp `CertificatePinner` 做**证书指纹锁定**，中间人无法用自己的证书伪装成学校服务器。

### 数据留存

- 课表、成绩、公告、配色、提醒设置全部只存本机。
- `AndroidManifest.xml` 中 `allowBackup="false"`、`fullBackupContent="false"`，并在 `res/xml/data_extraction_rules.xml` 里把 cloud-backup 与 device-transfer 的 `root` / `file` / `sharedpref` / `database` 四个域全部排除——**不做云备份，也不做换机迁移**。
- 卸载即清除，没有服务端副本。
- 日志只记录状态与错误码，**不打印任何令牌、密码、Cookie 明文**（`TokenStore` 明确约定 `toString` / `describeState` 不输出凭据）。

### 应用内更新

更新通道被劫持也无法装进恶意包：下载完成后先在本地校验「能否解析为 APK → versionCode 是否更高 → 签名证书是否与本机应用完全一致」，任一条不通过直接删除文件，不交给安装器。

---

## 免责声明

- 本项目是**非官方**的第三方客户端，由个人开发维护，与**顺德职业技术学院**无任何隶属、合作或授权关系，不代表学校立场。
- 项目仅供**学习与交流**使用，用于学习 Android 原生开发、HTTP 接口封装、本地加密存储等工程实践。
- 使用本应用访问学校系统时，**账号的使用风险由使用者自行承担**，包括但不限于因异常访问频率、多端登录、自动化登录导致的账号被限制或锁定。
- 学校接口可能随时变更，变更后部分功能可能失效。
- 请遵守学校的信息系统使用规定。因使用本项目产生的任何直接或间接后果，作者不承担责任。

---

## 开源协议

本项目采用 [MIT License](LICENSE) 发布。

```
Copyright (c) 2026 xiaoxuanzz
```

你可以自由使用、修改、分发本项目的代码，包括商业用途，只需保留原始版权声明与许可声明。

---

## 致谢

- [Android Open Source Project](https://source.android.com/) — 平台与 AndroidX
- [Material Components for Android](https://github.com/material-components/material-components-android) — 组件与主题体系
- [OkHttp](https://square.github.io/okhttp/) — 网络层与 `CertificatePinner`
- [osmdroid](https://github.com/osmdroid/osmdroid) — 开源地图渲染
- [shields.io](https://shields.io/) — README 徽章

## 联系方式

- 仓库：[github.com/xiaoxuanzz/shunzhi_timetable](https://github.com/xiaoxuanzz/shunzhi_timetable)
- 问题反馈：[Issues](https://github.com/xiaoxuanzz/shunzhi_timetable/issues)
- 作者：xiaoxuanzz

提交 Issue 时请附上机型和 Android 版本，**不要贴出学号、密码、Cookie 或任何令牌内容**。
