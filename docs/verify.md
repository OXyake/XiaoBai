# 验收矩阵

在 `core 1.04-volmotion (vc94)` + `player 6.17-duck` + `hardware 0.18-stream-sync` 上实测。
「注入」指 `am startservice -a com.xiaobai.core.COMMAND_V1 --es text "<句子>"`，
等价于 ASR 出文本之后的链路；**它绕过了 KWS/ASR**，所以唤醒率与识别延迟不在本表内。

> **当前状态（2026-12-16）**：本表实测于上列旧版；当前装机为 core `1.35-sleeplogs` (vc125) / player `6.21-alivekey` / hardware `0.19-sleepdim`，**未在其上整表重跑**。2026-12-16 已单独复验的行：面板 `search_music`（返回候选并起播）、提示音响度（greet_1 -15.9 / wake_cue -16.5 LUFS）、看门狗 `status` RC=0、八进程在线、`steward-v1.json` `hourly=false`。整表重跑待 loop-20261216 §七 #2/#3 部署后一并执行。

## 已通过

| 项 | 输入 | 观察到的结果 |
|---|---|---|
| 时间 | 公子小哥现在几点 | `ROUTE kind=time`，播报「9点2分」 |
| 日期 | 公子小哥今天几号 | 「今天是2026年11月30日」 |
| 天气（带城市） | 公子小哥深圳天气 | `source=network`，17–24 度 |
| 天气（不带城市） | 公子小哥明天天气 | `source=cache`，13–23 度 |
| 电量 | 公子小哥还有多少电 | 「100%，正在充电」 |
| 音量三态 | 静音 / 取消静音 / 音量大一点 | `mute→level 3`、`unmute→level 7`、`volume_up→9` |
| 点歌 | 公子小哥唱两只老虎 | `state 2`，时长 37.8s |
| 下一首 | 下一首 | 切到 214.8s 的另一首 |
| duck | 放歌中问「现在几点」 | `gain 0.64→0.32→0.64`，`state 2` 不断 |
| 暂停/继续/停止 | 暂停 / 继续 / 停止 | `state 3 / 4 / 6`，位置冻结与继续正确 |
| 打断 | 故事中说「别说话」 | 立即 `kind=stop`，`state 6`，**音量不变** |
| 本地故事 | 公子小哥讲小红帽 | 60.4s 本地音轨 |
| 在线故事 | 公子小哥讲个故事 | 467s（B 站流） |
| 睡眠定时 | 1分钟后停止播放 | `SLEEP_TIMER armed`，60 秒整 `fired` |
| 转头右 | 公子小哥向右转头 | `motion_right` + `MOTION_CUE cue=turn_right face=137 sent=true` |
| 转头回正 | 转回来 / 回原位 | `motion_center` + `cue=turn_center sent=true`，**无 CHAT_TOOL** |
| 面板音量 | `POST action=volume&q=7` | `level 7`，`mixer{master:28, lineout:14}` |
| 面板转头 | `POST action=turn&dir=right` | `motion_right` + `MOTION_CUE` |
| 面板播放/停止 | `POST action=play/stop` | `state 2 → 6` |
| 唤醒窗口 | 唤醒后 9.3s 裸说「播放两只老虎」 | 接受（`wake=false`） |
| 窗口关闭 | 19s 后裸说「两只老虎」 | `kind=ignore` |
| 看门狗 | `watchdog.sh status` | rc=0，8 个 xiaobai 进程 |

## 未覆盖 / 不可本地验证

- **真实唤醒与识别**：唤醒率、误唤醒、KWS→唤醒 ~2s、ASR 3–4s 都需真人喊话。
- **流媒体实际出声响度**：只测了文件 -15.0 LUFS，没测解码输出。
- **头部机械角度**：只验到串口帧写入 `sent=true`，没测实际物理角度。
- **`media_alive=false` 分支**：说话期间歌自然放完 → 自动下一首，代码在，从未触发。
- **在线曲库搜索**：`?action=search_music` 仍返回 `501 search_list_unavailable`。
