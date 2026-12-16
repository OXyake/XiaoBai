# 计划与状态

最后更新：2026-12-16（core `1.35-sleeplogs` / player `6.21-alivekey` 装机后；2026-12-15 提示音归一化与 2026-12-16 主机清退已并入）

## 里程碑

| 阶段 | 内容 | 状态 |
|---|---|---|
| M0 基础 | 系统能跑、语音链路通、离线 TTS 出声 | ✅ 完成 |
| M1 交互 | 唤醒、9 秒 follow-up 窗口、duck、暂停/继续/停止、打断 | ✅ 完成 |
| M2 内容 | 天气、时间、电量、离线儿歌、本地故事、在线故事、睡眠定时 | ✅ 完成 |
| M3 一致性 | 统一响度（-16 LUFS ±1.5 / TP ≤ -1 dBFS）、提示音归一 | ✅ 2026-12-15：设备 43 条 + content 13 条提示音归一化（回测 -16.5~-15.8 LUFS，峰 ≤ -3.5 dBFS）；流媒体解码后响度仍待测（#4） |
| M4 运维 | 8080 面板、看门狗、装机流程、仓库 | ✅ 面板 4143-v5 在用（search_music 2026-12-16 复验返回候选并起播）；2026-12-16 主机 brain/llm_proxy/旧网页及 systemd 单元清退，8765/8790 无监听 |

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

## 2026-12-15/16 已交付（loop-20261215 + host-voice-cleanup-20261216）

- **提示音响度归一化**：设备 `/data/local/tmp/prompts` 43 条 + 应用私有 content 13 条 → -16 LUFS（EBU R128），峰 ≤ -3.5 dBFS；备份在设备 `prompts.bak-20261215/`、`content-prompts.bak-20261215/`；`generate_local_prompts.py` 已内置归一化，重跑不会打回低电平。
- **KWS 降优先级实测无收益**（中位 2.15s → 2.14~2.61s，`THREAD_PRIORITY_BACKGROUND` nice=10），如实记录，不再作为延迟优化方向；`POWER_SLEEP`/`POWER_WAKE` 埋点装机（core 1.35-sleeplogs，实测 `idle_ms=120050 limit=120000`、唤醒 `asleep_ms=146520` 亮屏）。
- **语音统一本体本地链路**：`player/src` 的 8765 主机调用（EarManager voice_in / TouchReceiver touch_wake / PlayerService 主机 media URL）全部移除；主机端 brain.py、llm_proxy.py、旧网页、weather.py 及对应 systemd 单元清退；设备 `voice-config.json` `mode=direct` 直连智谱，不依赖主机。防回归守卫 `tests/test_host_voice_removed.py`。
- **主机测试套件**：main 517 OK（清理 57 个主机侧测试后），guard red 133→6，`OK: no regression`。

## 待办（按优先级）

| # | 事项 | 验收标准 | 阻碍 |
|---|---|---|---|
| 1 | 在线曲库搜索 | 面板「搜索」能返回候选并起播；`?action=search_music` 不再是 501 | ✅ 2026-12-04：CGI 直连 Navi `search3` 返回 `items[]`，面板可点选起播（2026-12-16 复验仍通） |
| 2 | `media_alive=false` 自动下一首 | 说话期间歌放完 → 说完自动接下一首，不静默 | ✅ 2026-12-04：`media_alive` 被 ABI 白名单丢弃是根因，已透传并实测接歌 |
| 3 | 8 条提示音响度回正 | 全部落入 -16 LUFS ±1.5 | ✅ 2026-12-15：43 条设备提示音 + 13 条 content 提示音全部归一化（回测 -16.5~-15.8 LUFS，备份 `/data/local/tmp/prompts.bak-20261215/`、`/data/local/tmp/content-prompts.bak-20261215/`） |
| 4 | 流媒体实际出声响度复测 | Navidrome / B 站出声 ≈ -16 LUFS | 只测过文件（-15.0），没测过解码后 |
| 5 | 面板 v5 视觉缺陷 | 唱片/波形在 480×320 不重叠、标题不截断 | ✅ 2026-12-04：音乐屏 v1.6 分区 + 底部曲名进度条，像素实测不重叠 |
| 6 | 离线曲库扩充 | 儿歌 ≥ 8 首，全部 -16 LUFS | 目前只有 2 首 |
| 7 | 唤醒/识别延迟 | KWS→唤醒 < 1.5s、ASR < 3s | 实测 2s / 3–4s；2026-12-15 降优先级实测无收益，受单核推理固有开销限制 |
| 8 | 长时误唤醒率 | 客厅电视环境跑满 1 天，误接受 < 5 次 | 9s 窗口只在短测里验过 |
| 9 | B 站源稳定性 | yt-dlp 不再 412 | 需要 cookie 或换解析路径 |
| 10 | 报时门控 | 无唤醒的「几点/现在时间/星期几」不再播报；唤醒后与 KWS 本地口令（keywords.txt `几点`）仍正常报时 | loop-20261216 §七 #3（owner 2026-12-16 已批，待执行） |
| 11 | 否定音量句不执行 | 「降低音量不要」回确认话术且无 VOLUME_APPLY；正常音量命令不受影响 | loop-20261216 §七 #2（owner 2026-12-16 已批，待执行） |
| 12 | 按头复活 | 物理按头 → `STATE=按键唤醒`；双击 → 彩蛋；24h voiceserver RSS 稳定 | loop-20261216 §七 #4（高风险：厂商包内存泄漏史，带回退判据，需 owner 在场终验） |

## 已知取舍（不是缺陷，是决定）

- **duck 而不是停歌**：说话时歌曲增益降到 0.32，说完回 0.64，进度/播放器状态不动。
- **unmute 固定回 7 档**，不记忆静音前档位：上/下调是相对量，核心记不住绝对档位，
  记下来必然错；要精确就「音量调到 N」。
- **唤醒窗口延长到 9 秒**，而不是每句都喊唤醒词。窗口只对「正常说完」续期。
- **静音确认音很轻**：`mute` 先把音量落到 3 再说「安静啦」，等于听不见——
  这是可接受的，因为静音本身就是确认，恢复靠 `unmute`。
