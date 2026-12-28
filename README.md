# WatchLink-HyperOS

面向 **Xiaomi HyperOS 4（Android 17，小米 18 等机型）↔ 华为手表** 的轻量、零后台 LSPosed 协同模块。

本项目基于 [wenhelinlu/WatchLink](https://github.com/wenhelinlu/WatchLink) 的 HyperOS 适配分支（其源自 [maimaiguanfan/WatchLink](https://github.com/maimaiguanfan/WatchLink)），并融合了我们在 [308532806/WatchLink](https://github.com/308532806/WatchLink)（ColorOS 17）上实测沉淀的**省电低唤醒优化**与**双设备蓝牙通话切手表音频**等跨 ROM 能力。

- 独立包名：`io.github.watchlink.hyperos`（可与原版及 `wenhelinlu/WatchLink` 共存）
- 应用内「检查更新」与国内 CDN 镜像均指向本仓库 Releases，内置正式签名与 SHA-256 校验

## 已适配与融合的能力（HyperOS 4）

| 模块 | 状态 | 说明 |
| --- | --- | --- |
| 小米时钟闹钟双向同步 | 可用 | 支持 `com.android.deskclock` 响铃推送手表，以及表端关闭 / 延后反控手机 |
| 小米时钟倒计时 | 可用 | 支持实况窗读秒、到期强提醒与表端停止/再次计时 |
| 焦点通知 · 超级岛 → 实况窗 | 可用 | 解析 `miui.focus.param` 并同步至华为手表实况窗（无需额外作用域） |
| 双设备蓝牙通话切手表音频 | 已融合 | 在运动健康 `:PhoneService` 清除 HFP 已连设备计数（`0x1C 0x01 XX → 00`），解决已连蓝牙耳机时手表无法切入通话音频 |
| 通知管理与静默推送 | 可用 | 支持免打扰/静默/就寝静默推送、连发防轰炸、通知同步清理、短时断连暂存 |
| 电量双向提醒 / 入睡联动 / 后台净化 | 可用 | 均运行于华为运动健康进程内，附带桌面电量小组件与快捷磁贴 |
| 四项后台省电与降唤醒优化 | 已融合 | 闲置跳过实况源刷新、小组件检查降至 30 分钟、电量查询防抖合并、通知清理改为 10 分钟稳态轮询 + 指数退避 |
| 配置导入 / 导出与自更新 | 可用 | 支持本地 JSON 配置备份恢复与内置签名校验自更新 |

### 后续按真机日志补充项（小米 18 / HyperOS 4）

- 小米日历强提醒（`com.android.calendar` 新版符号契约）
- 小米设置 Wi-Fi 自动同步（`com.android.settings` 钩子适配）
- HyperOS 4 上滑清后台保活（待结合小米 18 真机系统进程日志确认）

## 快速开始

1. 从本仓库 [Releases](https://github.com/308532806/WatchLink-HyperOS/releases) 下载 `WatchLink-<version>.apk` 安装。
2. 在 LSPosed（支持 Modern Xposed API 101 / 102）中启用模块，至少勾选：
   - **华为运动健康**（`com.huawei.health`）
   - **小米时钟**（`com.android.deskclock`，如需闹钟/倒计时同步）
3. 在 HyperOS 系统设置中为「华为运动健康」与「HMS Core」开启自启动并将省电策略设为「无限制」。
4. 重启已勾选宿主后打开本应用按需开启开关，设置完直接关闭应用即可（零常驻后台）。

## 致谢与许可

- 原版项目：[maimaiguanfan/WatchLink](https://github.com/maimaiguanfan/WatchLink)
- HyperOS 适配基础：[wenhelinlu/WatchLink](https://github.com/wenhelinlu/WatchLink)
- 本项目沿用 **GPL-3.0** 开源协议。
