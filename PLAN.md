# 计划与状态

最后更新：2026-12-04（core `1.06-duckadv` / player `6.21-alivekey` 装机后）

## 里程碑

| 阶段 | 内容 | 状态 |
|---|---|---|
| M0 基础 | 系统能跑、语音链路通、离线 TTS 出声 | ✅ 完成 |
| M1 交互 | 唤醒、9 秒 follow-up 窗口、duck、暂停/继续/停止、打断 | ✅ 完成 |
| M2 内容 | 天气、时间、电量、离线儿歌、本地故事、在线故事、睡眠定时 | ✅ 完成 |
| M3 一致性 | 统一响度（-16 LUFS ±1.5 / TP ≤ -1 dBFS）、提示音归一 | 🟡 主体完成，8 条提示音仍偏 1–4 dB |
| M4 运维 | 8080 面板、看门狗、装机流程、仓库 | 🟡 面板功能齐、视觉待改 |

## 本轮已修（1.04-volmotion / vc94）

- **「转回来」不再走云端**：`转回来 / 转回去 / 回原位 / 回到中间` 进入本地 `MOTION` 入口，
  直接 `motion_center` 并下发 `turn_center`，不再先播 2–3 秒「没听明白」。
- **静音可逆**：`静音/关闭声音` → `kind=mute`（落到下限 3 档）；`取消静音/打开声音/恢复声音` →
  `kind=unmute`（回升 7 档）。顺带把 `别说话/闭嘴/安静一点/别吵` 拆成 `hush`：
  **只停当前输出，不动音量**，文案也从「停止播放」改成「好，小哥不说了」。
- 新增意图种类的三处同改（路由 / `Decision.knownKind` 白名单 / `dispatchBody`）已写进开发侧技能文档，
  漏中间那处的现象是「没听明白」，与正则不匹配完全一样。

## 本轮已修（1.06-duckadv / vc96、player 6.21-alivekey、音乐屏 v1.6）

- **#2 曲尾不接下一首（根因）**：`LocalModuleService.publish()` 转发事件时按白名单重建 Bundle，
  `media_alive` 这个键被丢掉，核心永远读到默认 `true` → 语音结束去 `RESUME` 一个已经没播放器的歌
  → `REJECTED` → 失败脸 120。修法三层：①白名单补 `media_alive`；②`mediaAlive()` 以 `duration-1200ms`
  判死；③核心记 `duckResumeToken`，被 `REJECTED` 时按「歌已播完」走 `autoNext()`。
  实测：说话期间曲尾 → `COMPLETE ducked=true` 后 0.7s `AUTO_ADVANCE kind=music next=music_query`，
  新歌起播、无失败脸；歌中说话仍同 generation 续播，不误切。
- **#1 在线曲库搜索**：`/cgi-bin/api` 的 `search_music` 不再是 501，进程内读 `music_config.json`
  取 Navi 凭据（不回显、不落日志），md5 salt token 调 `search3.view` 返回 `{id,title,artist,duration}`；
  面板音乐卡新增搜索框与结果按钮，点选走 `play&source=navi`，实测起播曲目与结果一致（211.3s「儿歌」）。
- **#5 音乐屏 480×320 重叠**：`SpectrumView` 把频谱限制在上方内容区、底部独立 footer
  （曲名 16–28px + 截断 + 进度条），`maxRadius` 同时受宽高约束，柱长封顶不再压到曲名。
- 诊断日志保留：`COMPLETE`/`COMPLETE_STALE`/`AUTO_ADVANCE`（tag `XiaobaiCore`），
  `media_alive=`（tag `LocalAudioEvents`）。

## 待办（按优先级）

| # | 事项 | 验收标准 | 阻碍 |
|---|---|---|---|
| 1 | 在线曲库搜索 | 面板「搜索」能返回候选并起播；`?action=search_music` 不再是 501 | ✅ 2026-12-04：CGI 直连 Navi `search3` 返回 `items[]`，面板可点选起播 |
| 2 | `media_alive=false` 自动下一首 | 说话期间歌放完 → 说完自动接下一首，不静默 | ✅ 2026-12-04：`media_alive` 被 ABI 白名单丢弃是根因，已透传并实测接歌 |
| 3 | 8 条提示音响度回正 | 全部落入 -16 LUFS ±1.5 | `ability_1/-17.3`、`alarm_ring/-17.3`、`hourly_21/-20.3`、`stop/-19.0`、`turn_center/-18.9`、`turn_left/-18.5`、`turn_right/-17.5`、`vol_down/-18.7` |
| 4 | 流媒体实际出声响度复测 | Navidrome / B 站出声 ≈ -16 LUFS | 只测过文件（-15.0），没测过解码后 |
| 5 | 面板 v5 视觉缺陷 | 唱片/波形在 480×320 不重叠、标题不截断 | ✅ 2026-12-04：音乐屏 v1.6 分区 + 底部曲名进度条，像素实测不重叠 |
| 6 | 离线曲库扩充 | 儿歌 ≥ 8 首，全部 -16 LUFS | 目前只有 2 首 |
| 7 | 唤醒/识别延迟 | KWS→唤醒 < 1.5s、ASR < 3s | 实测 2s / 3–4s，受单核 + governor=performance 限制 |
| 8 | 长时误唤醒率 | 客厅电视环境跑满 1 天，误接受 < 5 次 | 9s 窗口只在短测里验过 |
| 9 | B 站源稳定性 | yt-dlp 不再 412 | 需要 cookie 或换解析路径 |

## 已知取舍（不是缺陷，是决定）

- **duck 而不是停歌**：说话时歌曲增益降到 0.32，说完回 0.64，进度/播放器状态不动。
- **unmute 固定回 7 档**，不记忆静音前档位：上/下调是相对量，核心记不住绝对档位，
  记下来必然错；要精确就「音量调到 N」。
- **唤醒窗口延长到 9 秒**，而不是每句都喊唤醒词。窗口只对「正常说完」续期。
- **静音确认音很轻**：`mute` 先把音量落到 3 再说「安静啦」，等于听不见——
  这是可接受的，因为静音本身就是确认，恢复靠 `unmute`。