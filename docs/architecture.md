# 架构

G02 是 2014 年的单核 Android 4.4 机器人：没有 Google 服务、厂商云已停服、
`com.gowild.voiceserver.man` 会泄漏内存把系统拖死（已 `pm disable`）。
所以整套系统按「本地优先、云端兜底」重做：五个小包各管一段，用广播/Intent 通信，任何一段挂掉都能自愈。

```
 麦克风 ──► voice (VAD / KWS / ASR 流回收)
              │  文本
              ▼
           core  ──路由──► 本地意图 ──► hardware (ALSA 音量 / 表情 / 头部串口)
              │  │                     player   (儿歌 / 故事 / 流媒体 / 提示音)
              │  └──兜底──► 云端 LLM / TTS（iFlytek 离线合成 + Yunxia 音色）
              │
     input ────┘ 头部按键（按 1 次唤醒，按 2 次互动）
```

## 包职责

| 包 | 职责 | 关键点 |
|---|---|---|
| `com.xiaobai.core` | 会话状态机、意图路由、duck 决策、云端对话、TTS 合成、睡眠定时、8080 面板 CGI | 唯一持有「现在在干什么」的状态；`FOLLOWUP_MS = 9000`；`Decision` 有 kind 白名单 |
| `com.xiaobai.player` | 本地音频播放、流媒体解码、说话时叠加第二路音频 | `speakOver()` 必须补发 `STARTED`，否则时间线丢弃整条事件 |
| `com.xiaobai.hardware` | ALSA 音量、表情帧、头部串口 `/dev/ttyS3` | 音量 = lineout(0–31) 与 stream(0–15) 同比例；头部到预设后**绝不能发 STOP**，否则失去保持力矩 |
| `com.xiaobai.input` | 头部按键 → 事件广播 | 按 1 次唤醒、按 2 次互动 |
| `com.xiaobai.voice` | 采集、VAD、KWS、ASR 音频流回收 | 麦克风有 -2865 DC 偏置，VAD 必须减帧均值，否则底噪 3000 RMS 压不住 |

## 关键设计

**duck（说话压歌）**：说话时把歌曲增益降到 0.32，说完回 0.64；播放器 token、进度、`active` 都不动。
`keepMedia` 必须在 `begin()` **之前**取——`begin()` 会清 media 标志。

**9 秒 follow-up 窗口**：正常说完后 `awakeUntil = max(awakeUntil, now + 9000)`，
窗口内裸句（不带唤醒词）直接接受；超窗回 `kind=ignore`。`wasMedia || !success` 不续窗。

**静音三态**：`mute`（降到 3 档）/ `unmute`（回 7 档）/ `hush`（只停输出，不动音量）。
`hush` 必须排在 `mediaStop` 之前，否则「别说话」会被当成「停止播放」。

**响度模型**：一条档位标尺 —— 说话、儿歌、提示音全部 -16 LUFS ±1.5、峰值 ≤ -1 dBFS，
各流按同比例跟随总音量。资产先做 loudnorm 再进包，不靠播放时拉增益。

**看门狗**：`/data/local/xiaobai-watchdog/watchdog.sh`，`run.lock` 保证单实例；
`status` 返回 1 表示 loop 没跑，用 `setsid sh watchdog.sh loop` 拉起。改脚本后必须重新拉起。

## 设备上的运行时文件

| 路径 | 内容 |
|---|---|
| `/data/local/www/` | 8080 面板静态页与 CGI（`/cgi-bin/api`） |
| `/data/local/tmp/prompts/` | 43 条预渲染提示音（0ms 物理响应） |
| `/data/local/xiaobai-watchdog/` | 看门狗脚本与锁 |
| `/data/app-lib/com.gowild.voiceserver.man-1/` | iFlytek `libmsc.so` 与 `xiaocaoNeutral.jet`（离线 TTS） |
| `/dev/ttyS3` | 头部串口，9600 波特，写帧前必须 `stty 115200` |

## 已知硬限制

- Android 4.4：无 `isStreamMute`（API 23）、无 v2 签名、无 `sha256sum`。
- 单核 + `governor=performance`：ASR 稳定 3–4 秒，压不下去。
- 厂商云已停：任何 `com.gowild.voiceserver.man` 的网络等待都会卡死 UI，必须禁用。
