---
name: hyperwatchlink-adapt
description: 把面向 ColorOS 的 WatchLink（LSPosed 模块）适配到 HyperOS 并接通华为手表的完整过程：宿主 ABI 反编译取证、ROM 抽象与双包名、私有广播鉴权、诊断日志白名单、小米时钟桥接与延后、桌面小组件与控制中心磁贴绘制、CI 签名发版。用于继续适配 HyperWatchLink、排查「手表不提醒/不震动/不延后」、或把同类 ColorOS 模块移植到 HyperOS 时加载。
---

# HyperWatchLink：ColorOS 模块 → HyperOS 适配

参考实现：`wenhelinlu/WatchLink` fork，本地 `D:\Work\AndroidStudioProjects\HyperWatchLink`。
主交接文档是仓库里的 `HANDOFF.md`；本 skill 是可复用的**方法**，按「先决事实 → 取证 → 抽象 → 接入 → 验证 → 展示 → 发版」使用。

真机环境：Redmi K90 Pro Max / HyperOS 4 / Android 17；HUAWEI WATCH 5；
华为健康 17.0.10.330；小米时钟 18.28.0（versionCode 1306002800）。

技术栈：Gradle 9.6.0 · AGP 9.5.0 · Kotlin 2.4.20 · JDK 17 · compileSdk/targetSdk 37 · minSdk 26
· `io.github.libxposed:api:102.0.0`（compileOnly）+ `service:102.0.0`（implementation）。
身份：applicationId `io.github.wenhelinlu.hyperwatchlink`，namespace `io.github.watchlink`（未改）。

## 0. 五条先决事实

1. **宿主内部 ABI 以真机 APK 反编译为准，绝不信二手示例。**
   我按公开模块示例推断小米时钟，猜了四轮；反编译只花十几分钟就看到真值。
2. **双包名永远接受。** ColorOS 与 HyperOS 两套包名在 `fromPackage` / `matchesIdentity` /
   `isReminderProcess` / `SenderVerifier` **全部**放行。ROM 检测在某个宿主进程里失败一次就会
   退化成 `UNKNOWN`，任何只认一套包名的地方都会静默失效。
3. **零后台是硬约束**：不轮询、不常驻、无前台服务。需要「实时」时用「点按才查」。
4. **看不见的错误第一嫌疑是白名单。** 所有诊断事件名必须在 `DiagnosticEvents` 里，
   否则被过滤器静默丢弃——表现为「日志里什么都没有」。
5. **尺寸/视觉类问题要量像素，不要凭肉眼。** 见 §7.3，我因此误判过三轮。

## 1. 过程总览

| 阶段 | 关键动作 | 产出 / 验收 |
|---|---|---|
| 取证 | `adb pull` 宿主 APK，dexlib2 探针列类/方法/字段 | 真实符号表，不再猜 |
| ROM 抽象 | `RomFamily` 检测 + `TargetProfile` 包名表 | 两套 ROM 同一入口 |
| 接入 | `WatchLinkModule.onPackageReady`、`installEarly` 诊断、RemotePreferences | `PACKAGE_READY` / `ADAPTER_GATE` 可见 |
| 桥接 | 小米时钟 `handleAlarm` / `dismissAlarm` / `snoozeAlarm` | 手表震、关、延后三者生效 |
| 验证 | 真机操作 + `logcat -s WatchLink` 事件链 | `HYPEROS_CLOCK_ACTION_APPLIED` |
| 展示 | 桌面小组件 + 控制中心磁贴（共用缓存） | 截图 + 像素测量 |
| 发版 | 升版本 → clean → 构建 → tag → CI 出 Release | `WatchLink-<ver>.apk` + `SHA256SUMS` |

## 2. 取证：宿主符号（最贵的一步）

```powershell
# 拉 APK 并探针（项目已依赖 smali-dexlib2:3.0.10）
adb shell pm path com.android.deskclock    # → /data/app/.../base.apk
adb pull <path> .apk-analysis/deskclock.apk
# 用 dexlib2 一次性探针列出 target 的类/方法签名/字段
```

临时目录 `.apk-analysis/`、`.apk2/`、`.apk3/` 已在 `.gitignore`。

**小米时钟 18.28.0 实测契约**（与公开示例不符的两处加粗）：

| 符号 | 事实 |
|---|---|
| `AlarmService#handleAlarm(Alarm, boolean)` | **private** |
| `com.android.deskclock.Alarm` | **只有 public 字段** `id`/`time`/`label`/`enabled`/`skipTime`，无 getter |
| `AlarmService.getCurrentAlarm()` | 「正在响铃」的唯一权威判据 |
| `AlarmHelper.dismissAlarm` / `snoozeAlarm` / `enableAlarm` / `setNextAlert` / `getAlarmTimeForSnooze` | 可用 |

**四条由此而来、必须记住的宿主行为**：

- ⚠️ **不要用 provider 的 `enabled` 判断「正在响铃」**：小米时钟在响铃瞬间就把该行禁用（或把 `time`
  推到下一次），会把「正在响」判成「已结束」，完全压制提醒。
- ⚠️ **`snoozeAlarm` 尾部异常是误报**：它先完成 `saveSnoozeAlert` + `setNextAlert` + AlarmManager
  注册，**之后**才在 `setWakeAlarm` 抛 `InvocationTargetException`（无关机闹钟能力的设备必然发生）。
  此时延后已生效。捕获后先校验副作用（实例 `time` 是否前移，或 `getCurrentAlarm()` 是否已不返回它），
  确认生效就记 `HYPEROS_CLOCK_SNOOZE_TAIL_IGNORED` 并上报 `APPLIED`。
- ⚠️ **延后时长没有参数**：`snoozeAlarm(Context, Alarm, int)` 的 `int` **不是**分钟数。真正时长在方法内读：
  `FBEUtil.getDefaultSharedPreferences(ctx).getString("snooze_duration", "10")`（String，分钟）。
  修复：调用期间临时改写该 key，`finally` 恢复。恢复是同步的、早于下次响铃，用户设置无残留。
- ⚠️ **`snooze_delay=0` 会把强提醒降级成普通通知**：统一用 `HuaweiReminderService.SNOOZE_MINUTES`（5）。

## 3. ROM 抽象与双包名

`RomFamily`（`alarm/probe/RomFamily.java`）：`pureDetect()` 是可测的纯函数，探测
`ro.mi.os.version.code` / `ro.miui.ui.version.name` / `ro.build.version.oplusrom`；`current()` 带缓存。

`TargetProfile`（`alarm/probe/TargetProfile.java`）包名表：

| Target | ColorOS | HyperOS |
|---|---|---|
| CLOCK | `com.coloros.alarmclock` | `com.android.deskclock` |
| CALENDAR | `com.coloros.calendar` | `com.android.calendar` |
| HEALTH | `com.huawei.health` | 同左（跨 ROM 唯一） |
| WIRELESS_SETTINGS | `com.oplus.wirelesssettings` | `com.android.settings` |
| UMS | `com.oplus.pantanal.ums` | — |
| MY_DEVICES | `com.heytap.mydevices` | — |

规则：

- `fromPackage` / `matchesIdentity` / `isReminderProcess` / `isHealthDaemonProcess` /
  `isMyDevicesCardsProcess` / `SenderVerifier` **遍历所有已知包名**，null 安全。
- 鉴权语义不放松：要保证的是「这是真实宿主包且 UID 匹配」，不是「猜对厂商」。
- `supported()` 为 false 的宿主解析到**永不安装的占位包名**（能力失败必须关闭，不能半装）。
- 同一个错误我犯过两次：只修 `fromPackage`，忘了 `isReminderProcess`——**改包名匹配要全文件搜**。

## 4. LSPosed 接入要点

- 入口：`WatchLinkModule extends XposedModule`，在 `onPackageReady(PackageReadyParam param)` 取
  `param.getPackageName()` 作 hostPackage（不要用 `isFirstPackage()` 门控）。
- "HyperOS 不早退"：`PACKAGE_READY` / `ADAPTER_GATE` 诊断先于任何 early return。
- `installEarly()`：进入包时立刻 `DiagnosticJournal.installEarly()`。
- 配置走 LSPosed `RemotePreferences`，组名 `watchlink_settings_v1`（`WatchLinkPrefs.GROUP`）。
- 宿主 ↔ 应用是**点对点认证的有序广播**（`DailyAlarmWire.route(action, package)`），
  `BroadcastOptions.makeBasic().setShareIdentityEnabled(true)`（API 34+），5s 超时，
  `SenderVerifier` 校验包名 + UID。
- 华为电量/状态的按需查询入口：`HealthHostControl.send(owner, QUERY, callback)`。
  `HEALTH` 进程内的 `:PhoneService` 是权威数据源；**不要绕道蓝牙读电量**（需厂商私有 GATT/SPP）。

## 5. 诊断日志（先通日志再谈功能）

- `ProbeLog` 只在 `DiagnosticJournal.install()` 之后落盘，而安装要 `Context`（在 `installReminder`
  里才拿到）→ **没走到安装点就没日志，没日志就不知道为何没走到**。修复：`installReminder` 最开头
  bootstrap；新增 `REMINDER_INSTALL_BEGIN` 作第一条事件；pre-install 缓冲。
- **事件名必须在 `DiagnosticEvents` 白名单**，否则静默丢弃。已踩两次：`SETTINGS_BACKUP_*`、
  `WIDGET_*`、`TILE_*` 都曾漏加。加事件必须同时进白名单，并用测试锁定（`DiagnosticEventsTest`）。
- 日志过滤：`adb logcat -d -s WatchLink`；按进程：`pidof com.android.deskclock` + `--pid=`。
- 调试探针（如临时 Activity）用完必须删源码，并 `aapt2 dump` 确认没进包。

## 6. 华为侧桥接要点

- 强提醒走 `ExternalPhoneService` + `com.huawei.synergy.NOTIFY_MSG`；`snooze_delay` 字段必须写。
- `alarm_clock_msg_from_device`（`HealthAlarmBridge`）：只处理 `action=1/2`（延后 / 关闭），
  **没有**「手表新建闹钟 / 手表闹钟响铃」事件 → 手表闹钟同步手机不可行（用户已确认不需要）。
- **HyperOS 倒计时实况窗**：小米时钟 18.28.0 的计时状态不在 Provider，而在设备保护默认 prefs
  `com.android.deskclock_preferences`（`FBEUtil.getDefaultSharedPreferences`）：`timestate`(0停/1运行/2暂停/3响铃)、
  `endtime`(墙钟 epoch ms)、`duration`(ms)、`timerremained`(暂停时=endtime-now 的 ms)。
  时钟进程内监听这 4 个 key（80ms 去抖），用 `HyperOsTimerState` 转成既有 `Countdown`（RUNNING 的 value 要换成
  `elapsedRealtime` 截止点 = nowElapsed + (endtime-nowWall)）；`TimerCards` 需传入 HyperOS 时钟包名
  `com.android.deskclock`（关闭卡片也一样，`LiveWindowWire.fromIntent` 校验 ROM 时钟包名）。
  活动期间按 `TimerCards.nextUpdate()` 调度 tick，空闲零轮询；`HEALTH_READY` 时 replay。
  华为实况窗不插值：默认低频 cadence（60s/30s）进度条不会动 → HyperOS 用 `new TimerCards(pkg, true)` **逐秒**
  刷新（RUNNING 每 1000ms），文案 `剩 mm:ss · 预计 HH:mm 结束`、capsuleTitle `倒计时 · 剩 mm:ss`（弦月窗逐秒跳）。
- **胶囊/弦月窗只显示 `capsuleTitle`**（单行）：计时卡片的 capsuleTitle 要写有用信息
  （如「倒计时 · 剩 00:45」「倒计时 · 已暂停」），不能只写「倒计时」。
- **HyperOS 倒计时到点强提醒**：到点 `timestate` 直接回 0，prefs 判断不了响铃。Hook
  `com.android.deskclock.alarm.alert.AlarmService.onStartCommand`（public；action `com.android.deskclock.TIMER_ALERT`）
  作为响铃开始；Hook public static `com.android.deskclock.util.AlarmHelper.dismissTimer(Context)` 作为响铃结束
  （通知栏/语音助手/手表停止都走它；`am broadcast -a action.timer_dismiss -p com.android.deskclock` 可触发）。
  `snooze_delay` 必须非 0：`openIntent` 只在 `validSnooze(snoozeMinutes)` 时写该字段，给 0 会被华为降级成普通通知
  →「手表只关闭实况卡、不震动」。固定 `snoozeMinutes=HuaweiReminderService.SNOOZE_MINUTES`（5）+
  `openIdentifier=dailyIdentifier(run,reminder,1)`。手表 `STATUS kind=DISMISS` → 反射 `dismissTimer.invoke(null, app)`
  → END；`kind=SNOOZE` → 停铃 + `startService(TimerService)` 重开计时：
  `putExtra("timer.intent.extra", ms)` + `timer.intent.extra.duration=ms`（`onStartCommand` 取剩余毫秒，
  `time=now+extra`，随后 `startTimer`）。延后时长默认 300000ms(5 分钟)；`countdown_restart_on_snooze` 开启时用
  记录的原 `duration`。真机：`DAILY_HEALTH_SNOOZE source=CLOCK` → `HYPEROS_TIMER_ACTION kind=SNOOZE duration_ms=300000`
  → `HYPEROS_TIMER_RING_END reason=WATCH_SNOOZE` → `HYPEROS_TIMER_RESTART` → 新 `CARD op=CREATE`，prefs `timestate=1`。
  日志：`HYPEROS_TIMER_RING`、`HYPEROS_TIMER_ACTION kind=…`、`HYPEROS_TIMER_RESTART duration_ms=…`、
  `HYPEROS_TIMER_RING_END reason=PHONE_DISMISSED|WATCH_DISMISS|WATCH_SNOOZE|TIMEOUT|DISABLED|CLOSED`、
  `DAILY_HEALTH_OUTBOUND`（到点）/`DAILY_HEALTH_CLOSE_OUTBOUND`（停铃）。
- 电量：`DeviceBatteryInfo` 路径，事件 `HEALTH_WATCH_BATTERY_QUERY_SENT` / `HEALTH_WATCH_BATTERY_UPDATED`。
- **实况文本先剥 HTML，再按字符预算截断**：有的应用（淘宝外卖实测）把 `Html.toHtml()` 输出塞进
  `miui.focus.param`，形如 `<font color="#FF5500">…</font>`。`sanitizeText` 只合并空白+截断，
  标签会原样上手表并吃掉 title 48 / text 120 的预算 → 尾部丢失。
  纯 Java 的 `LiveTextHtml.toPlain()`（live 层跑 JVM 单测，不能用 `android.text.Html`）在
  `LiveWindowPayload.sanitizeText` 与 `HyperOsFocusParser.string()` 两处调用。
- **外卖/配送要用 `EVENT_DELIVERY`，不能映射成 `EVENT_PICK_UP`**：PICK_UP 会 `compactPickupLine`
  把标题/正文压到 10 个表宽单元格以保护取餐码，「预计 12:30 送达 骑手已取餐」会被截成
  「预计 12:30…」。`express`/`parcel`（取件码）才留 PICK_UP。
  参考同类项目 WristKit（`Mengchuxia/WristKit`）的 `XiaomiLiveRelay.clean()` 同样是
  `INLINE_FORMAT` 正则 + HTML 还原，并把外卖归 DELIVERY。
  回归入口：应用「状态与诊断 → 功能测试 → 外卖实况测试（模拟淘宝）」，载荷 `LiveTestScenarios`
  走真实解析链路下发（create→6s update→14s close），日志 `HEALTH_LIVE_TEST ... scenario=TAKEOUT`。
- **弦月窗/胶囊读的是 `capsuleTitle`（及 `capsuleContent`），不是卡片标题**。`HyperOsFocusParser`
  曾把 `baseInfo.title` 同时填给两者，外卖卡标题只是品牌（「淘宝闪购」）→ 弦月窗只显示品牌名。
  正确来源：`param_island.bigIslandArea.imageTextInfoLeft/Right` 的 `textInfo`、`ticker`；
  都没有且标题只是 appLabel 品牌时，对 `EVENT_DELIVERY` 把正文提升为 `capsuleTitle`、品牌降为 `capsuleContent`。
  **弦月窗是单行、可滚动显示 `capsuleTitle`**（华为 WATCH 5 用户确认），`capsuleContent` 不在那里出现；
  需要同时看到主副文案时折叠为 `主文案 · 副文案`（`HyperOsFocusParser.joinCapsule`）。长度上限最终定为
  **32 字**（`LiveWindowPayload.MAX_CAPSULE_TITLE_LEN = MAX_CAPSULE_CONTENT_LEN = 32`）：旧的 20/24 是
  ColorOS SmartEdge 移植遗留，会截掉正常的 27 字句子、让滚动看不到；120/正文长度又太长，弦月窗是扫一眼的表面，
  整段话滚过手腕不合适。合计 >32 时只保留主文案、两半各自仍受 32 字约束，超出硬截（完整内容在卡片 title/text）。
  brandOnly 分支不折叠被降级的品牌。PICK_UP 仍独立按 10 格压缩。
  回归：外卖实况测试样例弦月窗为 27/25 字长句（`LiveTestScenarios`），都在 32 内。

## 7. 手机端展示：桌面小组件 + 控制中心磁贴

### 7.1 数据链路

```
华为健康 :PhoneService（权威）
  ↓ HealthHostControl.QUERY（有序广播，5s 超时，身份校验）
WatchLink 应用 → WatchStatusCache（SharedPreferences，含测量时间戳）
  ↓                         ↓
WatchBatteryWidget     WatchBatteryTileService
```

- `WatchStatusCache.Snapshot{connected, watchName, battery, charging, measuredAt}`；`battery<0` = 未测量。
- 两个界面**共用缓存**；应用内任何 `healthCommand` 成功都顺带写入并刷新两者。
- **零后台**：小组件 `updatePeriodMillis=0` 点按才刷；磁贴 `onStartListening` 从缓存重绘、`onClick` 才查询。
- 空配置/未测量时显示 `--`，绝不编造数字。

### 7.2 小组件（`WatchBatteryWidget` + `res/layout/widget_watch_battery.xml`）

- 纵向：顶部 `widget_watch_icon` + 完整设备名；下方 52dp 环形 + 说明文字。
- 环是**预生成矢量** `ring_000.xml … ring_100.xml`（21 档 @5%，每档把底轨+弧线合成一张图；由脚本算
  arc path 生成，勿手改）。`RING_RADIUS_FRACTION = 0.50`，`ringBucketIndex(level)` 取最近档。
- 配色：>20% 绿 `ring_ok #38C172`，≤20% 橙 `ring_low #F5A524`；阈值与 `isLowBattery` 共用并测试锁定。
- 环内只放数字（无 %）；`TEXT_CENTRE_Y`/`CORNER_MARK_*` 见代码。
- 主题：**不要依赖 `values-night`**。RemoteViews 由 launcher inflate，`-night` 解析到宿主配置，
  HyperOS 桌面保持 light → 会用浅色底。最终改为一套中性浅色半透明（`widget_surface_*`）。
- 系统原生组件的毛玻璃是私有 launcher blur，RemoteViews 请求不到；只能半透明渐变+描边近似。

### 7.3 磁贴（`TileIconRenderer` + `WatchBatteryTileService`）⚠️ 多次返工

HyperOS 小磁贴**只画图标**（`setLabel`/`setSubtitle` 不渲染）→ 数字必须画进位图。

| 参数 / 结论 | 值 / 原因 |
|---|---|
| `SIZE_DP` | `72`（216px @480dpi），实际显示仅约 160px 圆盘；按 24dp 渲染会被放大 3 倍发虚 |
| `fitInsideIcon` 上限 | `0.72`；`0.86` 会显得被裁切；**必须求解不能循环** |
| 求解式 | `scale = min(maxW/inkW, maxH/inkH)` 一次到位 |
| 字距 | `paint.setLetterSpacing(-0.06f)` 收紧，缓解宽度瓶颈 |
| 颜色 | 白色数字；HyperOS 在 `STATE_ACTIVE` 强制 tint 主题色、`INACTIVE` 染灰，**颜色分级在磁贴做不到** |
| 状态 | `STATE_ACTIVE`（可读优先）；未连接才 `INACTIVE` |
| 形状 | 数字 + 右下角小手表符号 `CORNER_MARK_RADIUS=0.115`、`INSET=0.135`、`SHIFT=0.035` |
| 环形方案 | 24dp 内环与大数字不可共存，三种组合真机否决（大圈挤数字 / 小圈穿数字 / 分层都小） |

**最贵教训**：`getTextBounds` 返回整数像素，迭代 `textSize *= 0.96` 在接近上限时不收敛——
每次跑满 16 次，`textSize` 恒等于初值 × 0.96¹⁶，数字停在圆盘 39%。我三轮回复「明显变大」都是错觉。
**结论：能解析求解就别迭代；视觉结论要量像素（PIL 裁图+量高度占比）。**

磁贴相关测试：`WatchBatteryRingTest`（档位/阈值/两界面一致）、`TileIconRendererTest`（文本/钳制/tint）。
纯逻辑可测；Canvas 绘制不引入 Robolectric，靠真机截图验证。

## 8. 配置备份（`SettingsBackup*`）

- 纯 Java 编解码（`SettingsBackup.encode/decode`），格式由 JVM 单测锁定；`hasExportableValue` 拒绝空配置。
- 导出直写下载目录：`MediaStore.Downloads` + `RELATIVE_PATH = Download/HyperWatchLink`，三步缺一不可：
  `insert(IS_PENDING=1)` → 写字节 → `update(IS_PENDING=0)`；失败要 `delete` 那条 pending 行。
- 导入严格：只认已知 key+类型，未知记 ignored；范围钳制复用 UI clamp；单次 `commit()`。
- 刻意排除 `wechat_silent_takeover_enabled`、`updated_at`。

## 9. 构建、发版与 CI

```powershell
$env:ANDROID_HOME="$env:LOCALAPPDATA\Android\Sdk"; $env:ANDROID_SDK_ROOT=$env:ANDROID_HOME
$env:JAVA_TOOL_OPTIONS="-Duser.language=en -Duser.country=US"   # javac 英文报错
.\gradlew.bat clean --no-daemon              # 改版本号后必须 clean，且不要和 assemble 写在同一命令
.\gradlew.bat test --no-daemon               # 605 tests（当前基线）
.\gradlew.bat assembleRelease --no-daemon
aapt2 dump badging app\build\outputs\apk\release\app-release.apk | Select-String '^package:'  # 确认版本已更新
apksigner verify --print-certs app\build\outputs\apk\release\app-release.apk                    # SHA-256 dfb9422f…
git tag vX.Y.Z && git push origin vX.Y.Z     # 触发 CI release
```

- 版本号在 `app/build.gradle.kts`（versionCode 每次 +1）。
- 签名：`keystore.properties`（本地，gitignore）→ env `WATCHLINK_STORE_FILE/PASSWORD` 等；
  密钥 `D:\Work\AndroidStudioProjects\NerdControl-release\release.jks`（别名 `nerdcontrol`），**仓库外，必须备份**。
- CI（`.github/workflows/build.yml`）：**不用** `android-actions/setup-android`；SDK 步骤与验签步骤用
  `shell: bash --noprofile --norc {0}`；`apksigner`/`aapt2` 从 build-tools 最高版本解析；release job 加 `--rerun-tasks`。
- actions 版本：`checkout@v7`、`setup-java@v6`、`setup-gradle@v6`、`upload-artifact@v6`（v4/v5 仍有 Node20 弃用告警）。
- 产物：`WatchLink-<version>.apk` + `SHA256SUMS`；更新器契约由 `ReleaseContractTest` 锁定，指向本 fork Releases。

## 10. 故障速查

| 症状 | 根因 | 修法 |
|---|---|---|
| 时钟进程一条日志都没有 | ROM 检测失败退回 ColorOS 包名，`fromPackage` 返回 null 早退 | 双包名全放行；先让诊断早早 install |
| `HYPEROS_CLOCK_SYMBOLS_UNAVAILABLE` | 按示例猜符号（private 方法/getter） | 反编译真机 APK 写真实签名 |
| 符号对但仍不提醒 | 用 `enabled` 判「正在响」 | 用 `getCurrentAlarm()` 同实例判据 |
| 测试按钮能震、真闹钟不震 | `snooze_delay=0` 降级普通通知 | 固定 `SNOOZE_MINUTES=5` |
| 手表点延后无反应 | `snoozeAlarm` 尾部抛异常被当成失败 | 校验副作用后再报 `APPLIED` |
| 延后不是设定时长 | `int` 不是分钟，时长读 `snooze_duration` prefs | 临时改写 key，`finally` 恢复 |
| 日志里某个功能全空白 | 事件名没进 `DiagnosticEvents` 白名单 | 补白名单 + 测试锁定 |
| R8 `Missing class <own class>` | 增量构建 `compileReleaseJavaWithJavac` 空跑 | `--rerun-tasks` 或 clean |
| 应用内更新下完不装、反复从头下载 | 装的是调试/自签名版（如 adb 装的 debug 包），下载的 release APK 与已装签名不一致；`downloadReleaseApk` 把签名异常当节点失败，6 个候选各下整包一遍 | 调试版前置拦截（`BuildConfig.DEBUG`）；`AppUpdater` 固定官方证书指纹 `dfb942…`，已装版本不含官方指纹时抛 `NonRetryableUpdateException` 立即中止并提示卸载后装正式版 |
| 手机「方向锁定」莫名被自动解除 | **调试时用的 `adb shell monkey -p … -c LAUNCHER 1`** 会清掉旋转锁定（HyperOS 实测）；`am start -n 包/Activity` 冷启动健康不会。模块不写旋转设置 | 真机启动测试改用 `am start` 或手点图标，别用 monkey；恢复：`settings put system accelerometer_rotation 0` + `accelerometer_rotation_inner 0` 后确认 `dumpsys window` 的 `mUserRotationMode=USER_ROTATION_LOCKED` |
| 改完版本号 APK 还是旧号 | 增量缓存 | 先 `clean` 再构建，用 aapt2 badging 核对 |
| `clean` 与 `assemble` 同命令失败 | Gradle 任务顺序 | 分两条命令执行 |
| CI SDK 步骤 0 秒失败无日志 | GitHub `shell: bash` 隐含 `-eo pipefail` | `shell: bash --noprofile --norc {0}` |
| CI `aapt2: command not found` | 裸调用未解析路径 | 从 build-tools 最高版本取 |
| CI 报 Node 20 deprecation | actions 版本旧 | 升到上面列出的版本 |
| `screencap` 得到几 KB 黑图 | 设备锁屏 | `dumpsys window \| grep isKeyguardShowing` 先确认 |
| 磁贴数字小/糊 | 位图按 24dp 渲染被放大 3 倍；或收缩循环不收敛 | `SIZE_DP=72`；改求解式 |
| 磁贴图标颜色不是自己画的 | HyperOS 强制 tint | 磁贴放弃颜色分级，改白色+ACTIVE |
| 小组件在深色桌面显示白底 | `-night` 解析到 launcher（light）配置 | 用中性浅色半透明一套 |

## 11. 已调研、明确不做的方向（别重做调研）

- **融合设备中心显示手表**：`com.milink.service/com.miui.circulate.world.CirculateWorldActivity`
  设备列表来自白名单子系统（MiCar / Camera / AppleWatch / MiWear），全部受
  `BIND_CONTINUITY_LISTENER_SERVICE` 私签保护；手表只作为标准蓝牙设备配对
  （`HUAWEI WATCH 5-925 [DUAL]`，厂商 UUID `82ff3820-…`），电量需厂商私有 GATT/SPP。
  要硬做只能 Hook `com.milink.service` 插卡片（新增作用域、点击无真实通道、更新易碎）。
- **手表闹钟 → 手机**：华为不下发该事件；且反写小米时钟 provider 受
  `miui.permission.ACCESS_ALARM_PROVIDER` 保护（实测 SecurityException）。

## 12. 仓库速查

- `HANDOFF.md`：交接与全部坑（最全）；`HYPEROS-ADAPTATION.md`：HyperOS 适配记录；
  `BUILDING.md`：构建；`CI-SIGNING-SETUP.md`：签名 secrets。
- 关键目录：`xposed/`（82 文件，桥接与 hook）、`alarm/probe/`（RomFamily、TargetProfile）、
  `diagnostics/`、`widget/`（4 文件）、`setup/`（备份与 prefs）、`validation/`（HealthHostControl 等）。
- 敏感文件：`keystore.properties`、`ci-secrets.tmp`、`log/`、`.apk-analysis/`、`*.jks` 均已 gitignore；
  提交前 `git diff --cached --name-only | Select-String 'keystore|\.jks|^log/'` 应无命中。
