# NSJ-WorkCalendar

NSJ工作历·打卡。离线的 Android 工作日历、考勤记录和待办提醒。

本次 Release 标记为 v3.0.0。工程里的 `versionName` 是 `1.0.0`，`versionCode` 是 11。包名 `com.nsj.workcalendar.guard`。

## 功能

- 工作日历：查看班、休、补班，可单独改某一天的班休，支持选择年份。内置 2026、2027 年日历数据。
- 打卡记录：记录上下班打卡，查看漏打卡和月度统计。可选的无障碍检测只读取考勤页面上的记录，不会替你打卡。
- 上下班提醒：按工作日安排闹钟，支持锁屏全屏提醒。
- 备忘和待办：待办、循环规则和提醒。待办提醒使用应用自己的闹钟界面，不调用系统时钟闹钟。
- 桌面小组件：今日简报、今日状态、本周班表、迷你月历、标准月历、大图月历等。
- 备份：可导出、导入本地数据。

数据保存在手机本地，不需要账号。

## 安装

直接安装 Release 里的 `NSJ_todo_v3.apk`。系统需 Android 8.0（API 26）及以上。

若提示未知来源，先允许当前文件管理器或浏览器安装应用。

## 构建

需要 JDK 17、Android SDK 34、Gradle 8.7。源码包没有附带 `gradlew` 和 `gradle-wrapper.jar`，请使用本机已安装的 Gradle。

```bash
gradle testDebugUnitTest assembleDebug
gradle assembleRelease
```

也可以用仓库里的 GitHub Actions：`.github/workflows/build-apk.yml`。该流程目前产出的是 Debug APK。

## 权限说明

应用会申请精确闹钟、通知、开机启动、振动、前台服务、全屏提醒。悬浮窗、使用情况访问和无障碍是可选能力，按你打开的功能决定是否授权。无障碍服务的说明写明：只读取考勤打卡页面记录，不执行自动打卡。

不同厂商系统可能限制后台闹钟和全屏提醒。如果到点只响铃、不弹出界面，检查通知、全屏通知、后台运行和电池优化设置。

## 协议

MIT License。见 [LICENSE](LICENSE)。
