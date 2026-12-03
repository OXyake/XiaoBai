# XiaoBai · 公子小哥

Gowild G02（公子小白）智能机器人上自建的一套**离线优先**语音系统装机包。

设备：Gowild G02 / Android 4.4.2（API 19, armeabi-v7a）/ 单核 / 无 Google 服务。
目标形态：**完全免手动的物理语音交互** —— 喊名字唤醒、说完 9 秒内可直接接下一句、
放歌时说话只压低歌曲（duck）不打断、高频问题（时间/天气/电量/儿歌/转头）全部本地 0 延迟响应。

> 仓库里放的是**当前正在设备上运行的五个 APK**（从设备 `/data/app/` 直接拉取，附 sha256），
> 不是源码快照。源码与构建脚本在开发机上，按需再整理。

## 当前装机矩阵

| 组件 | 包名 | 版本 | versionCode | 大小 | 职责 |
|---|---|---|---|---|---|
| core | `com.xiaobai.core` | `1.04-volmotion` | 94 | 41.5 MiB | 路由、会话状态、duck、云端对话、离线 TTS |
| player | `com.xiaobai.player` | `6.17-duck` | 27 | 52 KiB | 本地音频、流媒体、说话叠加 |
| hardware | `com.xiaobai.hardware` | `0.18-stream-sync` | 23 | 52 KiB | 音量/ALSA、表情、头部串口 |
| input | `com.xiaobai.input` | `0.1-local-input` | 1 | 28 KiB | 头部按键事件 |
| voice | `com.xiaobai.voice` | `1.3-stream-reclaim` | 4 | 84 KiB | VAD、KWS、ASR 音频流回收 |

装机时间：2026-11-30。sha256 见 [`packages/SHA256SUMS`](packages/SHA256SUMS)，
结构化清单见 [`packages/manifest.json`](packages/manifest.json)。

## 目录结构

```
packages/            五个已装机 APK + manifest.json + SHA256SUMS
docs/install.md      装机步骤与常见失败
docs/verify.md       功能验收矩阵（真实实测结果）
docs/architecture.md 组件职责、数据流、IPC 契约
PLAN.md              已完成 / 下一步 / 未验证项
```

## 快速装机

```bash
adb connect 192.168.124.47:5555
adb push packages/core/com.xiaobai.core-1.04-volmotion.apk /data/local/tmp/core.apk
adb shell 'pm install -r /data/local/tmp/core.apk'
adb shell am force-stop com.xiaobai.core   # 必须：否则旧 dex 继续跑
adb shell 'su 0 busybox rm -f /data/local/tmp/core.apk'   # 必须：/data 只有 ~300MB
```

其余四个包同理，顺序 `input → voice → hardware → player → core`，完整命令见 `docs/install.md`。

## 关键约束（踩过的坑）

- **v1 签名**才能装（Android 4.4 不认 v2/v3）。
- 装完必须 `am force-stop`，系统会由看门狗拉起，但旧进程不主动退。
- `/data/local/tmp` 每留一个 core 包就是 41MB，装第三次就会 `INSTALL_FAILED_INSUFFICIENT_STORAGE`。
- 设备 shell 缺 `sha256sum/head/tail/wc/unzip/timeout`，一律走 `/system/xbin/busybox`。
- 音量下限 3/15（lineout 6），每次改音量都要显式解除静音。

## 状态

- 已交付：唤醒→对话、duck、9 秒 follow-up 窗口、静音/取消静音、转头本地化、离线儿歌、天气、故事、睡眠定时、8080 面板、看门狗。
- 未完成与未验证项：见 [`PLAN.md`](PLAN.md)。

## 来源与许可

五个包是在 Gowild 原厂固件基础上改造的产物，其中 `com.xiaobai.core` 内含
iFlytek（讯飞）离线合成库与音色资源，`com.xiaobai.voice` 基于原厂采集/唤醒组件。
**这些第三方组件版权归各自权利人**，本仓库只作为个人设备维护记录，不构成再分发授权。
其余自研部分可视为 MIT。

## 源码与测试（2026-12-03 合入）

本仓库现在同时存放**源码**与**已构建包**，不再分两个仓：

- `offline-core/` — 离线语音核心（ASR/KWS/本地路由/管家命令），含 `build.py`、`package_assets.py`
- `player/`、`voice-module/`、`hardware-module/`、`input-module/`、`weather-module/`、`module-api/`
- `bili-music/` — Navidrome 随机播放源
- `tests/`、`offline-core/tests/` — 生产生命周期与核心单测（未安装任何东西，纯主机侧）
- `tools/fixloop/` — `guard.py`（红项快照比对）/ `next.py`（一次一项认领）
- `docs/` — 审计、修复循环契约、pcm_vad 计划、现场验收脚本、证据

不含：`releases/`（13 GB 构建中间产物）、`config.json`、`secrets/`、keystore、`.so/.onnx` 二进制。构建时按 `docs/acceptance-runbook-20261203.md` 的入参复跑。

### 本次变更（管家复合句）

- `offline-core/src/com/xiaobai/core/StewardCommand.java`：新增 `COMPOUND` 守卫，`明天七点提醒我吃药，然后删除所有闹钟` 这类复合句整句拒识（回「请说完整的管家指令。」），不再出现"删了闹钟却回已保存"的欺骗性反馈
- `offline-core/tests/StewardHarness.java`：8 条负向 + 1 条正向（绝对时间提醒仍工作）
- `AndroidManifest.xml`：versionCode 94 → **95**，versionName `1.05-stewardguard`
- 包：`packages/core/com.xiaobai.core-1.05-stewardguard.apk`（sha256 `4373f69e…`，**已构建未安装**）
- 证据：`docs/evidence/steward-compound-20261203.txt`；计划：`docs/pcm-vad-plan.md`；现场脚本：`docs/acceptance-runbook-20261203.md`
