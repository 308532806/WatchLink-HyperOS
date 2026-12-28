# WatchLink-HyperOS

面向 **Xiaomi HyperOS 4（Android 17，小米 18 `OS4.0.6.0.XEQCNXM` 等机型）↔ 华为手表** 的轻量、零后台 LSPosed 协同模块。

本项目基于 [wenhelinlu/WatchLink](https://github.com/wenhelinlu/WatchLink) 的 HyperOS 适配分支（源自 [maimaiguanfan/WatchLink](https://github.com/maimaiguanfan/WatchLink)），并结合小米 18（澎湃 OS 4）真机诊断与 [308532806/WatchLink](https://github.com/308532806/WatchLink) 上积累的省电优化做了针对性增强：

- 独立包名：`io.github.watchlink.hyperos`（可与原版及 `wenhelinlu/WatchLink` 共存）
- 应用内「检查更新」与国内 CDN 镜像均指向本仓库 Releases，内置正式签名与 SHA-256 校验

## 已适配与增强的能力（HyperOS 4）

| 模块 | 状态 | 说明 |
| --- | --- | --- |
| 小米时钟闹钟双向同步 | 可用 | 已核对小米 18 `com.android.deskclock 18.33.0` 符号（`AlarmService#handleAlarm` / `AlarmHelper` / `Alarm`）全部匹配 |
| 小米时钟倒计时 | 可用 | 支持实况窗读秒、到期强提醒与表端停止/再次计时 |
| 焦点通知 · 超级岛 → 实况窗 | 可用 | 适配 `notification_focus_protocol=3` 与 `miui.focus.param`（无需额外作用域） |
| 游戏前台静默推送 | 已适配 | 基于小米 18 实测键值监听 `gb_boosting` / `screen_game_mode` / `JOYOSE_GAME_SCENE`（事件驱动零轮询） |
| 充电与电量双向提醒 | 已增强 | 已接入 HyperOS 旁路供电识别（`key_security_side_road_charge_state`），避免旁路供电误报充满 |
| 通知管理 / 入睡联动 / 后台净化 | 可用 | 支持免打扰与静默推送、连发防轰炸、通知同步清理、短时断连暂存、桌面电量小组件与快捷磁贴 |
| 四项后台省电与降唤醒优化 | 已融合 | 闲置跳过实况源刷新、小组件周期检查放宽至 30 分钟、电量查询防抖合并、通知清理改为 10 分钟稳态轮询 + 指数退避 |
| 配置导入 / 导出与自更新 | 可用 | 支持本地 JSON 配置备份恢复与内置签名校验自更新 |

> 注：小米设备原生支持双设备蓝牙通话切手表音频，且澎湃 OS 原生支持多任务锁定华为运动健康（`locked_apps`），因此本仓库不注入多余的通话 HFP 或桌面清后台钩子。

### 后续可继续扩展项

- 小米日历强提醒（`com.android.calendar 18.0.2.6` 已提取 DEX，可按需接入 `AlertActivity` / `BaseAlert` / `DismissAlarmsService`）
- 小米设置 Wi-Fi 自动同步（`com.android.settings`）

## 快速开始

1. 从本仓库 [Releases](https://github.com/308532806/WatchLink-HyperOS/releases) 下载 `WatchLink-<version>.apk` 安装（若此前装过 Debug 构建请先卸载再装正式签名版）。
2. 在 LSPosed（API 101 / 102）中启用模块，勾选：
   - **华为运动健康**（`com.huawei.health`）
   - **小米时钟**（`com.android.deskclock`）
3. 在澎湃 OS 设置中将「华为运动健康」与「HMS Core」设为自启动 + 省电无限制，并在最近任务中锁定华为运动健康。
4. 勾选作用域后**强停一次华为运动健康和小米时钟（或重启手机）**使 Hook 注入生效，打开本应用按需开启功能即可。

## 致谢与许可

- 原版项目：[maimaiguanfan/WatchLink](https://github.com/maimaiguanfan/WatchLink)
- HyperOS 适配基础：[wenhelinlu/WatchLink](https://github.com/wenhelinlu/WatchLink)
- 本项目沿用 **GPL-3.0** 开源协议。
