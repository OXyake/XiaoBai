# 任务说明：P1 业务闭环（核心点歌意图路由打通 + 和风天气2小时逐小时契约对齐）

## 角色与模型
你是负责 P1 业务闭环开发的子代理（模型：antigravity/gemini-3.8-flash）。

## 核心任务
1. **核心模块点歌意图路由正式接入 `com.xiaobai.bilimusic`**：
   - 查看 `offline-core/src/com/xiaobai/core/LocalRouter.java`、`CoreService.java`、`CoreController.java` 以及 `bili-music/` 模块。
   - 在 `LocalRouter` 中，当用户说出具体歌名（如“播放周杰伦晴天”、“放一首孤勇者”、“我想听青花瓷”），且本地没有该歌曲时，不再回复“小哥本地没有该歌曲”，而是生成专用的点歌决策 `Decision("music_query", wanted, "", 104, woke)`。
   - 在 `offline-core` 中新增或接入轻量点歌中继客户端（`MusicClient`），当收到 `music_query` 时，异步调用已在设备安装常驻的 `com.xiaobai.module.BILI_MUSIC_V1`（`com.xiaobai.bilimusic`）。
   - 将解析返回的 `readyTrack.streamUrl`（若是 B 站由本地代理转译，若是 Navidrome/网易云/QQ 音乐为直链）交由播放器（`com.xiaobai.player.PLAY`）播放。
   - 播放时向硬件模块发送开心表情（104）与律动提示（gentle_sway）；停止/完成时发送待机表情（102）与安全回中（turn_center）。
2. **和风天气“未来2小时逐小时预报”契约与路由彻底收口**：
   - 查看此前发现的阻塞点：核心端 `WeatherClient.validateHourly` 校验的字段（`start_at_ms/end_at_ms`、`hours[].time_ms/temperature_c` 等）与已装和风 `QWeatherEngine` 输出的字段（`kind/at_ms/temp_c`）存在不一致。
   - 统一双方协议契约，确保数据模型完全对齐。
   - 补齐 CoreService 中的 2 小时逐小时播报文本格式化与语音生成。

## 严格限制与约束
- **严禁执行 ADB 命令**：你是纯主机端开发子代理，严禁触碰机器人真机，安装与真机联调由主代理负责。
- **目录隔离**：你的工作成果与修改记录保存在 `/root/work/xiaobai-ai/releases/p1-business-closeout/`，修改的代码需提供清晰的 patch 或完整源码副本。
- **Android 4.4 (API 19) 兼容**：纯 Java 7 语法，不使用 Java 8 高版本特性。
- **完备的测试**：编写脱机单元测试，验证点歌意图路由、瀑布中继、天气小时契约解析。
- 输出详细的交付报告：`/root/work/xiaobai-ai/releases/p1-business-closeout/REPORT.md`。
