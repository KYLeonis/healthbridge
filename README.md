# Health Bridge

Health Bridge 是一个免费、完全在本机运行的 Android 工具。它读取三星健康的睡眠阶段和带时间戳的心率样本，在你确认后导入本机 Health Connect。你也可以主动开启后台增量同步。

应用通过 Samsung Health Data SDK 读取数据，只向 Health Connect 写入睡眠和心率。APK 无联网权限，关闭应用数据备份。静息心率和 HRV 不在导入范围内。

## 从源码安装

需要一台 Android 10 或以上的真机、三星健康 6.30.2 或以上版本，以及可用的 Health Connect。电脑需要 JDK 17、Android SDK Platform 36、Build Tools 35.0.0 和 ADB。项目自带 Gradle Wrapper。 [三星 SDK 兼容性说明](https://developer.samsung.com/health/data/overview.html) · [Health Connect 安装说明](https://developer.android.com/health-and-fitness/health-connect/get-started)

1. 克隆仓库。

   ```sh
   git clone https://github.com/KYLeonis/healthbridge.git
   cd healthbridge
   ```

2. 下载 **Samsung Health Data SDK v1.1.0**，从 ZIP 中取出 `samsung-health-data-api-1.1.0.aar` 放到 `app/libs/`。如果该目录不存在，先创建它。 [三星官方下载页](https://developer.samsung.com/health/data/overview.html)
3. 选用 JDK 17，并通过 `ANDROID_HOME` 或 `local.properties` 中的 `sdk.dir` 指定 Android SDK 路径。通过 USB 连接手机，开启 USB 调试并允许电脑连接。
4. 构建并安装 debug APK。Windows PowerShell 上把 `./gradlew` 替换为 `.\gradlew.bat`。

   ```sh
   ./gradlew :app:assembleDebug
   adb devices -l
   adb install -r app/build/outputs/apk/debug/app-debug.apk
   adb shell am start -n local.healthbridge/.MainActivity
   ```

5. 在开发测试设备上按照三星文档启用 **Developer Mode for Data Read**。三星要求正式分发使用此 SDK 的应用时申请合作，并登记应用包名和签名。本仓库提供源码，供开发者在自己的设备上构建和测试。 [三星应用开发与分发流程](https://developer.samsung.com/health/data/process.html)

## 手动导入

1. 打开 Health Bridge，点「三星健康读取授权」，授予睡眠和心率读取权限。
2. 点「预览最近 48 小时」，检查预计导入的记录数量、睡眠分期和心率样本。可以用三星 SDK 附带的 DataViewer 核对源数据。 [DataViewer 使用说明](https://developer.samsung.com/health/data/guide/data-viewer.html)
3. 在 Health Connect 中检查该时段是否已有其他应用写入的同一批数据。点「Health Connect 写入授权」，授予睡眠和心率写入权限。
4. 点「确认导入」。首次建议选择「少量测试」，核对确认框中的时间和样本。少量测试最多提交一段已结束的睡眠和一组最多 10 个样本的心率。如果没有足够小的心率组，该选项只导入可选的睡眠。如果整个预览已经在少量范围内，可直接确认。
5. 在 Health Connect 的「数据和访问权限」中查看来源为 **Health Bridge** 的记录。同一份预览可重新提交。界面显示的是 Health Connect 确认的提交数，其中可能包含重复提交的记录。

应用保留三星提供的原始时间戳和时区偏移。心率来自带时间戳的 `SERIES_DATA`，写入时按 Health Connect 的整数 BPM 要求四舍五入。去重基于本应用的源记录标识，其他应用写入的记录、三星源记录删除和睡眠起始时间变更需要单独处理。

## 后台增量同步

后台同步默认关闭。点「启用后台同步」并确认后，WorkManager 约每小时安排一次检查，实际执行时间由 Android 决定。应用从启用时刻开始读取三星健康的新增和更新，通过与手动导入相同的记录标识写入 Health Connect。全部提交获得确认后才推进本地检查点。点「关闭后台同步」即可取消计划。历史数据可通过手动导入处理。 [三星变更读取](https://developer.samsung.com/health/data/guide/hello-sdk/read-changes.html) · [WorkManager 定期任务](https://developer.android.com/develop/background-work/background-tasks/persistent/getting-started/define-work)

## 开发与验证

在 OPPO 国行 ColorOS 17、Galaxy Watch 7 和 Samsung Health 7.1.4.003 上验证，其他设备组合的表现以实测为准。

| 阶段 | 目的与文件 | 验证结果 |
| --- | --- | --- |
| 构建环境 | `gradlew` 和 Gradle 配置 | JDK 17、Gradle 8.13、Android SDK 36 和 ADB 就绪。 |
| 官方样例 | Samsung Health Data SDK v1.1.0 的 DataViewer | 读取到近 48 小时的真实睡眠和心率。 |
| 手动导入 | `MainActivity.kt`、`AndroidManifest.xml` | 授权、预览、确认和少量导入在真机通过。 |
| SDK 接口 | `PersonalBridge.kt` | 使用官方三星 AAR 与 AndroidX Health Connect 1.1.0 编译。 |
| 安装包 | Gradle debug 构建 | 构建、Lint、签名和权限检查通过，ADB 安装和启动成功。 |
| 数据核对 | DataViewer 与系统 Health Connect | 睡眠起止、抽查分期及小批量心率一致。相同数据重复导入后每种记录仍各一条。撤销权限后提交被阻止。 |
| 后台同步 | `BackgroundSync.kt` 和三星变更读取 | 真机验证了后台检查、检查点推进和取消任务。当次没有可导入的新增变更。 |

## 许可证

本项目的原创代码和文档采用 [MIT 许可证](LICENSE)。Gradle Wrapper 保留其 Apache 2.0 许可声明。Samsung Health Data SDK 适用三星自己的许可证，需从官方网站获取。 [Gradle 许可证](https://github.com/gradle/gradle/blob/v8.13.0/LICENSE) · [三星 SDK 下载页](https://developer.samsung.com/health/data/overview.html)

实现依据为三星和 Google 的官方 API。下列第三方项目仅作为架构参考。 [Samsung-Health-Connect-fix](https://github.com/kotabug510-cyber/Samsung-Health-Connect-fix)
