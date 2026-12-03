# 公子小哥 能力升级计划（v1，2026-11-23）

> 状态：仅方案，不落地。等机器人头部确认后再进入实施。
> 原则：**规则优先、离线兜底、开关集中、可一键回滚、旧功能零改动。**

---

## 1. 现状接口基线（这些“不许破坏”）

| # | 接口 | 位置 | 契约 | 依赖方 |
|---|---|---|---|---|
| 1 | 口令注入 | `am broadcast -a com.xiaobai.core.COMMAND_V1 -n com.xiaobai.core/.CommandReceiver --es text "<口令>"` | 纯文本，任意来源 | 我用 adb 测试、后续 Hermes 推送 |
| 2 | 识别结果入口 | `CoreService:419 controller.accept(text, revision, now, wallClock, battery)` | 一句识别文本 → 一条 Decision | 讯飞 ASR / 本地 ASR |
| 3 | 意图路由 | `LocalRouter.route(raw, active, media, nowMs, batteryPercent)` | 纯函数式，返回 `Decision`，同时可能排队一个 media fallback | CoreController |
| 4 | Decision 契约 | `Decision.java` | `knownKind()` 白名单：daily_text/daily_sleep/ignore/wake/reply/story/music/stop/pause/resume/next/previous/volume_up/down/set/sleep/steward/time/battery/weather/weather_query/music_query/story_query/motion_left/right/center | 新增 kind 必须同时改这里，否则抛 IllegalArgumentException |
| 5 | 媒体回调 | `CoreController.musicResult(token, success, message, face)` | 异步、带 token 校验，过期结果丢弃 | MusicClient |
| 6 | 天气回调 | `CoreController.weatherResult(token, speech, face)` / `waitingForWeather(token)` | 同上 | WeatherClient |
| 7 | 音频源 | `music_config.json`（`/data/data/com.xiaobai.bilimusic/`） | `bili_enabled` 等开关 + 源顺序 Navi→本地→B站→网易→QQ | MusicSourceRouter |
| 8 | 播放态探针 | `dumpsys activity service com.xiaobai.player/.LocalAudioService` | `state/playing/position_ms/duration_ms/url` | 我验收用 |
| 9 | 遥测/推送 | `dumpsys activity service com.xiaobai.core/.LocalAudioService` + `controller.announce(text, now, alarm)` | announce 走 TTS 播报，不改变听写状态 | 内部 |
| 10 | 闹钟/提醒 | `StewardCommand` + `/data/data/com.xiaobai.core/files/steward-v1.json` | 绝对/相对时间、列表、取消、勿扰；**已实现** | — |
| 11 | 本地问答 | `LocalQa` + `QaKnowledge`（512 条上限，关键词=完整问句） | 数据-only 百科索引；**注意：类存在但未接入路由，当前等价于“没有本地问答”** | 未接线（可复用素材） |
| 12 | 硬件通道 | `ModuleClient` 队列（pending≤8，重放 150ms/截止 5000ms） | 松耦合，模块不在也不丢状态 | 头部/表情/音量 |
| 13 | 看门狗 | `/data/local/xiaobai-watchdog/watchdog.sh`，`PAUSE` 文件 | 20s 轮询，core 60s / module 120s / audio 180s 冷却 | 开机 install-recovery.sh --postboot |

**已知易碎点**：Decision.kind 白名单是硬校验；`musicResult` 的 token 必须与 `musicPending` 一致；改 `music_config.json` 后必须 `chown 10062:10062` + `chmod 660` + force-stop 才生效。

---

## 2. 改造一：LLM 兜底对话（P0）

**定位**：不是替换规则，是“规则没命中时”的最后一道网。规则命中的一切路径完全不变。

**挂点**：`LocalRouter.route()` 返回 `decision.kind == "ignore"`（或不含行为的 fallback）时，不再直接静默，转交新组件 `LlmBridge`。

**流程**
1. `accept(text)` → route → 若 ignore 且 `llm_enabled=true` 且 `text` 长度 ≥2 且非噪声 → 请求 LLM
2. 流式请求，**首字预算 1.5s**、整句预算 4s：首字到达即播“嗯，小哥想想”避免静默；超 4s 未说完 → 打断并走现有敷衍句。**不重试、不排队**
   > 实测（2026-11-23，newbee 中转）：`raccoon/sn-sensenova-6-8-flash-lite` 首字 2.26s（最快）、`0xyake/deepseek-v4.1-flash` 3.8s、`sn-glm-5-3` 6.4s、`auto/deepseek-v4.1-flash` 22s 无输出（推理型）、`xingchi|agentrouter gpt-6.1` 全 504。**结论：newbee 中转不可用；供应商定为智谱 GLM（2026-11-23 用户指令：取消星火方案），讯飞星火不再评估。**
3. 成功 → 结果走 **现有** `Decision("reply", 文本, "", face, woke)` 通道输出（复用 TTS、表情、听写状态机，不新增输出通路）
4. 结果长度硬截断 80 字，超过按句号截断；过滤年龄不适内容（关键词黑名单 + 拒答句兜底）

**新增接口（全部内部，不对外）**
- `LlmBridge.ask(String text, long token, Callback cb)` — 单飞（in-flight ≤1），新问题顶掉旧请求
- 回调 `CoreController.llmResult(token, ok, text)` — 与 `musicResult` 同款 token 校验模式

**配置**（新文件 `/data/data/com.xiaobai.core/files/voice-config.json`，热加载，缺省文件=全关）
```json
{ "llm": { "enabled": true,
           "url": "http://192.168.124.200:8790/chat",
           "max_chars": 60, "read_timeout_ms": 4500, "connect_timeout_ms": 1500 },
  "selftest": "" }
```
密钥**不进 APK、也不进设备**：设备只连局域网内的主机代理 `services/llm_proxy.py`（`192.168.124.200:8790`），密钥留在主机 `/root/work/xiaobai-ai/secrets/zhipu.json`（0600）。配置里 `selftest` 写一句问题，服务启动后会自己问一遍，用于无人值守回归。

**实测对比（2026-11-23，同一提问，流式首字）**

| 供应商/模型 | 首字 | 关闭思考 | 结论 |
|---|---|---|---|
| zhipu `glm-4.5-air` | 0.32–0.97s | 支持 | 最快最省，可用 |
| zhipu `glm-5` | 0.56–0.59s | 支持 | 人物感最好（“奥特曼打怪兽”）|
| zhipu `glm-4.5-flash` | **p50 0.52s**（尾部 9s 偶发）| 支持 | **免费档，默认主力**；需配超时回落 |
| zhipu `glm-4-flash` / `glm-4-flash-250414` | 0.28–0.68s | 支持 | 极快但答得生硬，只适合兜底 |
| zhipu `glm-5.2` / `glm-4.7` | 0.77s | 支持 | 可用 |
| zhipu `glm-5.3-flash` | **8.55s** | **不支持（强制思考）** | 语音场景不可用 |
| zhipu `glm-5.4` | — | — | 当前 key 无权限 |
| newbee `sn-sensenova-6-8-flash-lite` | 2.26s | — | 仅为兜底 |
| newbee `auto/deepseek-v4.1-flash` | 22s 无输出 | — | 推理型，禁用 |

**降级阶梯**：LLM 通 → 本地 `LocalQa` 命中（**需先接线，是可选项**）→ 规则敷衍（reply/daily_text）→ 静默。任何一层失败都不影响下一层。

**落地实现（2026-11-23 已跑通）**

- 主机代理 `services/llm_proxy.py`：`POST /chat {"q","max_chars"}` → `{ok,text,model,ms}`；流式取“第一句完整话”，句号优先、2.9s 后才允许逗号截断，末尾去 markdown/断尾。
- 主模型 `glm-4.6`，失败再试一次免费 `glm-4.5-flash`：免费档在共享额度下**频繁 429（错误码 1302）**，实测 6 次里 4 次限速，不能当主力；`glm-4.6` 稳定 **1.6–2.2s** 出整句，免费档仅作兜底。
- 设备侧：`VoiceConfig`（热加载）+ `LlmBridge`（单线程单飞）+ `CoreController.ChatPort`；只在 `LocalRouter.isUnknownReply` 时接管，先亮 104 笑脸 + “让小哥想想…”，云端 token 不匹配即丢弃（用户已说下一句/喊停）。
- 实测（真机，`adb logcat -s XiaobaiCore`）：`CHAT_ASK` → `CHAT_DONE ok=true ms=2215 len=24` → 播报“嗯…太阳光跑到天上被空气挡了一下，就变成蓝色啦！” → `播放完成` → 回到待机。
- 构建：`offline-core/build.py` 新增 `--allow-network`（默认仍禁止联网，纯离线底座不受影响）。

**上云/留端划分（结论）**

| 能力 | 归属 | 理由 |
|---|---|---|
| 唤醒词、VAD、离线 ASR | 端 | 0ms 响应，断网可用 |
| 问候/笑话/夸奖/电量/时间日期/头部动作/表情 | 端（LocalRouter + 预渲染音频） | 高频、要求 0ms，云端只会更慢 |
| 音乐/故事/闹钟/音量/记事 | 端 | 本地模块+断点续播已稳定 |
| 天气 | 端发起、云取数（既有 WeatherModule） | 数据必须在线，但失败可回退“不知道” |
| 知识问答 / 闲聊 / 讲道理 / 编故事开头 | **云**（智谱 GLM） | 长尾无限，规则永远覆盖不全 |
| 语义纠错（把“我想听那个啥”映射到具体歌名） | 云（后续，P1） | 需要理解力，端侧规则做不到 |
| 儿童安全过滤 | 双层：端侧黑名单 + 云端 system prompt | 端兜底不能只靠云 |

---

## 3. 改造二：播报打断（P0）

**现状**：采集线程在播报时仍在跑（`CoreService:1080` 注释确认“包括我们说话时”），唤醒检测有独立线程，`mic.speaking` 标志可用。所以不需要改采集架构。

**改法**：播报中检测到**唤醒词**（不是普通说话）→ `controller.stop()` 停播 → 开听写窗口 → 回“在呢”。只在 `mic.speaking == true` 分支生效，非播报期逻辑一行不动。

**已知风险（必须实测）**
- 无硬件 AEC，机器人自己的声音可能触发唤醒 → 假打断。缓解：播报前 300ms 免疫窗口 + 能量门槛（`SpeechGate.MEAN_FLOOR` 量级）+ 仅对预渲染提示音做白名单抑制；上线前测**每 10 次播报的误触发次数**，>1 次则默认关闭
- 开关：`voice-config.json` → `"bargeIn": { "enabled": false }`

---

## 4. 改造三：主动推送（P1，我们独有优势）

**目标**：机器人在没人喊它时开口（天气提醒、日程、我这边 Hermes 的定时任务）。

**接口（复用现有两条，不新建协议）**
- 入：`COMMAND_V1` 广播（接口 #1）—— Hermes cron 直接 `adb`/HTTP 打过来，`text` 走正常口令
- 出：`announce(text, now, alarm)`（接口 #9）—— 不改变听写状态，播完回 idle

**约束**：仅 `enabled=true` 且在非勿扰时段（复用 Steward 的 quiet 判定）；单条 ≤60 字；每日上限 10 条；与闹钟响铃互斥。

---

## 5. 改造四：表情动图（P1，视觉）

- 资源放 `/data/local/xiaobai-faces/<name>/` 帧序列（PNG），由 `SceneActivity` 按状态循环播放
- 只加“说话/思考/眨眼”三个动画，idle 保持现有静态脸 `lastFace=102`（防止黑屏回归）
- 失败回退：读不到帧 → 立刻用现有静态图，**不允许白屏或黑屏**
- 开关：`voice-config.json` → `"faces": { "animated": false }`

---

## 6. 需要你拍板的三个决策点

**A. LLM 走哪条链路**（涉及密钥位置与延迟）
- A1 设备直连 newbee（`ai.newbee.bond`）：改一处配置，但 API key 落在设备上
- A2 本机起一个 30 行代理（只放行固定 model + 限流），机器人连 `192.168.124.x`：密钥不出本机，需确认**机器人和这台主机在同一网段可达**
- 我倾向 A2；A2 不可达时退回 A1 + 独立受限 key

**B. 打断的默认开关**：误触发实测合格再默认开，还是先默认关、你手动开

**C. 推送是否允许我这边主动开口**（Hermes 定时任务直接对机器人说话）

---

## 7. 兼容性硬规则（写进代码注释，评审时逐条对）

1. 现有 `Decision.kind` 一个都不删、不改语义；新 kind 如需新增，必须同时进 `knownKind()` 白名单
2. 所有新功能默认**关闭**，且必须“关闭时行为与今天逐字节一致”
3. 新功能不得改变 `accept()` 的同步语义：路由仍在主线程同步返回，网络调用一律异步 + token 校验 + 过期丢弃
4. 任何新回调统一 `token == pendingToken` 才执行，防串话
5. 不允许新增长连接、常驻线程 >1；不引入新依赖（无 okhttp、无 Gson：用现有手写 JSON）
6. 音量路径不碰：下限 3、单次一档、结束强制解除静音，保持现状
7. 头部路径不碰：`STOP` 帧 `55 AA 00 03 01 03 01 0D` 依然禁止随手发
8. 每次改动都必须先落一个 `releases/<name>/` 产物 + 保留上一版 APK 作回滚点

---

## 8. 验收矩阵（每条都要跑）

| 场景 | 口令/操作 | 断言 |
|---|---|---|
| 旧功能回归 | 停止→小白小白→讲白雪公主的故事 / 播放儿歌 / 播放音乐 / 电量 / 天气 / 时间 | 日志 `点歌已解析`、`source=bilibili`；播放态 `position_ms` 递增 |
| 本地故事 | 讲小红帽的故事 | 走本地 TTS，`muted:false` |
| 规则优先 | 你叫什么名字 / 讲个笑话 | 不经过 LLM（日志 `llm_skip=rule`） |
| LLM 兜底 | 为什么天是蓝的 | `llm_ms<600`，回复 ≤80 字；断网时静默/敷衍，不卡 600ms 以上 |
| 打断 | 播长故事时喊“小白小白” | ≤1s 停播并回“在呢”；10 次误触发 ≤1 |
| 闹钟 | 十分钟后提醒我喝水 | 到点响铃；勿扰时不响（现有逻辑） |
| 推送 | 本机触发 announce | 开口播报，播完回 idle，听写状态不变 |
| 看门狗 | kill core | 60s 内自动拉起，PAUSE 文件存在时不拉起 |
| 断电重开 | 重启设备 | 头部回中、表情正常、音量 ≥3 |

---

## 9. 回滚

- 每个改动独立 APK 产物，`adb install -r` 上一版即回
- 配置开关全关 = 今天的行为（无需回滚 APK）
- 保留 `releases/story-online-20261123`、`auditfix-20261123` 两个基线包

---

## 10. 排期（确认头部后再排死）

1. **第 1 批**：voice-config.json 骨架 + LlmBridge + 开关（含代理 A2 验证）→ 半天开发 + 半天实测
2. **第 2 批**：打断（含误触发实测）→ 半天开发 + 半天听测
3. **第 3 批**：推送 + 表情动图 → 1 天
4. 每批结束跑一遍 §8 全表，再进下一批

---

## 11. 等你回去确认的（前置阻塞项）

- 头部机械零点：当前 `turn_center` 校准是否仍然准确（歪没歪）
- 手动转头后是否还能保持住（保持力矩是否正常，没有被机械力拉偏）
- 串口 `/dev/ttyS3` 上电后是否有异常日志
- 这决定我改不改头部相关代码；**头部没确认前，§2/§3/§4/§5 都不碰头部路径**
