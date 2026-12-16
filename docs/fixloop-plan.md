# 修复循环执行契约（fixloop）

> 这个文件是循环的**唯一契约**。每次循环启动时先读它，再读 `.fixloop/state.json` 的进度，
> 只做"下一个未完成项"，做完立刻更新状态文件。不要重跑已完成项，不要在同一项上反复重来。

## 零、硬约束（违反即回滚）

1. **只改测试与夹具**：`tests/**`、`offline-core/tests/**`、`tests/java/**`。
   产品源码（`*/src/**`、`*/module-src/**`、`device/**/*.sh`、`install-recovery.sh`）**一律不改**。
   `guard.py src` 会用基线哈希校验，改了就会报 `product source drift`。
2. **不删断言**。只允许三种改法：改期望值/范围、补夹具桩、修夹具注入时序。
   若判断是产品真回归，**不要改测试去迁就**，把项标记 `blocked` 并写清证据。
3. **每次编辑前先快照**：`python3 tools/fixloop/guard.py snapshot <item-id>`。
4. **每次编辑后必须过门禁**：`python3 tools/fixloop/guard.py check`。
   退出码 2 = 回归 → 立刻 `guard.py restore <item-id>`，该项标记 `reverted`。
5. **一次只动一个模块**。不要在同一次编辑里改两个测试文件去"顺手修好"。
6. 机器人本体不动：本循环不部署、不重启、不发语音命令。

## 一、门禁语义

`guard.py` 维护 `.fixloop/baseline.json`：每个用例的状态 + 产品源码哈希 + 两个硬闸门
（`test_production_lifecycle` 44 绿、`test_player_lifecycle` 8 绿）。

- 基线里 PASS 的用例现在 FAIL/ERROR → 回归。
- 基线里**全绿**的模块现在出现任何红 → 回归。
- 硬闸门用例数或状态变化 → 回归。
- 产品源码哈希变化 → 回归（除非该项是 `blocked` 的产品问题，且已获用户批准）。
- 新增用例、本来就红的用例变化 → 不算回归。

## 二、当前基线（2026-12-02）

- `offline-core/tests`：371 tests / 80F / 6E / 4 skip / ~170s
- `tests/test_production_lifecycle.py`：44 OK；`tests/test_player_lifecycle.py`：8 OK

## 三、修复项（按顺序，一次一项）

| # | id | 目标 | 完成判据 |
|---|----|------|----------|
| 1 | `vad-contrast-fixture` | `test_vad_latency_contrast` setUpClass 编译失败：baseline 快照引用已不存在的 `lastVoiced` | 该模块 `Ran > 0`；若仍有断言红，逐条定性写进第 4 节 |
| 2 | `mic-frame-baseline` | `test_mic_frame_stats` 报 "MicCapture has a non-diagnostic change relative to pinned baseline" | 重定基线并注明依据（哪几行是允许的诊断性差异） |
| 3 | `media-jar` | `test_media_search_routing` 编译失败：`JSONObject.opt/isNull` 解析不到 | 该模块 `Ran > 0`，且是**用对 jar** 解决，不是改产品代码 |
| 4 | `stream-epoch` | `test_stream_epoch` setUpClass error（traceback 未取到） | 拿到正文并定性，模块能跑 |
| 5 | `navi-restore` | `test_navi_restore_dispatch` 1 error | 同上 |
| 6 | `navi-music-23` | 23 条：harness 缺曲库桩导致空表越界 | 红数下降或全部定性；不得靠删断言 |
| 7 | `qa-unsupported` | 10 条：期望 `unsupported_ability`，路由器已不产 | 期望按当前路由语义更新并写明理由 |
| 8 | `pcm-vad-9` | trail/preroll 期望与 `PcmVad.java` 常量脱节 | 期望与常量对齐，注明常量来源行号 |
| 9 | `asr-slices` | 7F+1E：用例用字符串切片解析输出，`ValueError: substring not found` | 改为结构化解析，模块 0 红或全部定性 |
| 10 | `triage-rest` | `spoken_routing` 6、`device_controls` 5、`p1_business_closeout` 6、`wake_session` 5，以及 `android_contract`/`core_runtime`/`default_lan_library`/`wake_cache`/`wake_during_media`/`weather_integration` 各 1–2 条 | 每条给出定性；能修的修 |
| 11 | `steward-compound` | `设置明天七点闹钟然后删除所有闹钟` 被策略接受，用例期望拒绝 | 修产品（owner 2026-12-03 批准）：加复合句守卫，整句拒绝，`请说完整的管家指令。` |

## 四、定性记录（循环每完成一项就往这里追加一行）

| 项 | 结论 | 证据 |
|----|------|------|
| vad-contrast-fixture | done：基线重建失效（锚点未匹配→残留 lastVoiced）已修，并补 stop 下限/peak 门限/噪声上限三处历史差异；剩余红为期望漂移（preRoll 512ms + 基线 3.46s 收尾 → 降幅 38%），阈值 50%→35% 并注明依据 | test_vad_latency_contrast.py:47-78（重建），:136-140（段长/耗时），:145-153（降幅）；PcmVad.java:16,22-24；实测 BASE 55296/5357ms vs FIXED 34304/3323ms，idle 9×96000/83700ms → 0；guard check rc=0 red 135→134 |
| mic-frame-baseline | done：旧 pin（e433…，2026-11-10 源）已过期，中间为已部署特性而非本循环回归（Attention/Chunk/FrameListener、marker 门控 AEC/立体声、6 帧 duck、MIC_SOURCE/STEREO 日志）；按当前生产重建并重定哈希，仅反除 MicFrameStats 诊断 | test_mic_frame_stats.py:15-22（重定依据+新哈希），:44,47（补 CHANNEL_IN_STEREO/VOICE_COMMUNICATION 桩），:97-106（当前 suppress 块逆变换），:65（日志注入只打 MIC_DIAG）；MicCaptureStatsHarness.java:74-75,107-111（统计/限频只看 MIC_DIAG 行）；模块 9/9 OK，guard check rc=0 red 134→133 |
| media-jar | done：JSON 已由 vaadin android-json jar 提供；真实失败是夹具漂移——CoreController 新增 Emotion.faceFor 与 Port.cancelOutput(boolean)/volumeSet，夹具未同步。补 Emotion.java 到编译源、Port 桩补两方法；并按现网语义更新 5 处期望（泛化故事先联网、白雪公主带 online: 前缀、笑话走 daily_text），未改产品代码 | test_media_search_routing.py:139-141（Port 桩）、:186（Emotion 源）、:22-27（local 期望，依据 LocalRouter.java:676-679）、:43-45（online: 前缀）、:100-106（daily_text，依据 LocalRouter.java:576-580）；模块 6/6 OK，guard check rc=0 red 135→132 |
| stream-epoch | done：夹具漂移——生产 chunk/openStream 已引用 talkUntil、selfAudio(long)、VoiceClient.finishStream()，夹具未同步导致 javac 3 处 cannot find symbol。仅补夹具桩（字段+自声判定+空实现），未改产品代码 | test_stream_epoch.py:59（finishStream 桩）、:66（talkUntil/wakeAt 字段）、:72（selfAudio 按 CoreService.java:1878-1880 复刻）；模块 6/6 OK，guard check rc=0 red 135→131 |
| navi-restore | done：夹具 Port 未实现 CoreController.Port 的 cancelOutput(boolean) 重载，javac 报 Port 非抽象/未覆盖；仅补夹具桩，未改产品代码 | test_navi_restore_dispatch.py:6（补 cancelOutput(boolean)）；CoreController.java:8,10（接口双签名）；模块 1/1 OK，guard check rc=0 red 135→130 |
| navi-music-23 | done（23/23 OK）：20 条生命周期空表源于 `startMusic` 用预置曲《两只老虎》被 `localNamedMusic` 拦截、`FakeMusic.keywords` 为空；补 `daily/goodbye_0.mp3` 音频桩、对齐 `navidrome:` 前缀与空曲库期望；最后 1 条 ambient 经 owner 2026-12-03 确认「navi-only 提到音乐就直接随机播放」为预期行为，`NaviMusicHarness.routing` 断言改为 `music_query:navidrome:@random`（保留断言，仅改期望）。模块 31/31 OK，guard check rc=0 red 135→57 |
| qa-unsupported | done（10/10 OK）：并非“路由器不再产 unsupported_ability”，而是夹具 Log 桩只放行 4 种 QA 诊断，CoreController 新增的 ROUTE/DUCK_DECIDE 日志直接把断言打断；ability 句仍含“本地百科”。另两处期望漂移：外引号歌名被 fuzzy 音量语法吃掉、语料已增到 345 行 | test_qa_integration.py:29（Log 放行 ROUTE/ROUTE_ECHO/ROUTE_FAIL/DUCK_DECIDE）、:54-57（ability 存活+不泄露 rows）、:97-101（external suffix 记 volume_down，指向 test_device_controls 同类漂移）、:224-226（rows=345 aliases=761 forms=3044，据 device/data/xiaobai-qa.json 实测）、:37（cancelOutput(boolean) 计数）；模块 10/10 OK，guard check rc=0 red 108→98 |
| pcm-vad-9 | done（20 例 18 绿）：期望漂移——生产 pre-roll 环由 4 帧改为 16 帧、warmup 丢弃 5 帧，测试仍写死 1280/2048 前缀；改为运行期从源码常量推导（16 帧/5 帧/2560 尾），并修正容量截断应按 MAX_SAMPLES 截断而非「前缀+语音+5120」。余 2 红为 next.wav 在 137,512,79,320 分帧下 voiced=2553（差 7 样本）未过 2560 门限，用旧触发门限 1800 亦复现，属分帧量化边界非期望漂移，已在 note 定性 | test_pcm_vad_wav.py:94-97（勘定常量）、:150-162（前缀推导）、:202,216,227,320,405,416,419（改推导值）；PcmVad.java:21（preRoll 16 帧）、:26（warmup 5）、:92（lastVoiced+2560）；guard check rc=0 red 135→92 |
| asr-slices | done（8/8 OK）：两处问题——①夹具漂移：生产 DecodeTask 新增 activeCloudSession()/cloudAllowed()/streamSession/cloudPool/decodePool/decodeFitsBudget()/streamEnabled()，夹具全无桩，javac 13 处 cannot find symbol；②期望漂移：云/本地已并行取先返回者，`local_ms` 不再是完整 3078、过期请求不再靠本地 21s 建模。仅补桩与更新期望，未改产品代码 | test_asr_provider_pipeline.py:44-56（桩：streamSession/cloudToken/daemonPool/activeCloudSession/cloudAllowed/decodeFitsBudget，据 CoreService.java:1607-1615,2066,1625-1638）、:100-108（分段验证 stream/cloud 独立计时 + 本地独占 3078，据 CoreService.java:2730-2800 并行取先返回）、:126-130（过期用 endedAt-19000 超 MAX_WAIT_MS=12000，据 CoreService.java:61,2649-2655）、:144-152（stale/空白流关云保原意）；`private void openStream`→`private synchronized void openStream`（CoreService.java:1625）；模块 8/8 OK，guard check rc=0 red 92→84 |
| triage-rest | blocked（8 模块转绿，余 3 处产品侧需决策）：wake_session 为期望漂移（产品一次唤醒允许 2 句闲聊），已按 `CHAT_TURNS_MAX=2` 重写断言且保留“不延长窗口/回声不发声/新会话重置预算”；device_controls「降低音量不要」、default_lan_library「播放晴天」、android_contract 2 条均未迁就测试，留红交用户决策 | test_wake_session.py:85-93（二轮预算断言）、CoreController.java:48,108（2 轮上限）；device_controls:`降低音量不要` 命中 LocalRouter.java:85 `VOLUME_DOWN_ANY.find()`（:428 调用），NEGATED_VOLUME(:97) 只匹配前缀否定；default_lan_library:test_default_lan_library.py:28 期望 navidrome，产品 LocalRouter.java:871-872 明写本地预置优先；android_contract:AndroidManifest.xml:10 INTERNET、Tls12.java:5-6 与 LlmBridge.java:10-11 java.net；实测 device_controls 6/7、default_lan_library 4/5；guard check rc=0 red 135→58 |
| steward-compound | done（52/52 OK）：owner 批准修产品。`StewardCommand` 新增 `COMPOUND` 守卫——连词（然后/之后/接着/顺便/顺手/并且/同时/还要/另外）后 8 字内出现第二个动作动词（删除/取消/关闭/停止/查询/设置/打开…）时整句返回 null，`LocalSteward` 回“请说完整的管家指令。”，不落库、不建闹钟；顺带把 label 的前导连词剥掉；`明天七点提醒我吃药` 从负例移入正例（产品既有提醒能力，避免误伤）。证据：探针 8 条复合句全部 null、提醒句仍 label=吃药；test_steward 52/52、production 44/44、player 8/8；产品改动 1 文件、baseline src 哈希已更新（ff10373→51d75bf）； StewardCommand.java:24-29（COMPOUND）、:61-63（守卫）、:100（label 去连词）、:74-79；StewardHarness.java:44-52（负例扩到 8 条 + 正向提醒断言） |

| loop-20261215 | done：按 owner 本轮指令完成 ①content/prompts 13 条应用私有提示音归一化（设备回测 -16.4~-16.1 LUFS，峰 ≤ -3.5 dBFS，原文件备份 `/data/local/tmp/content-prompts.bak-20261215/`）；②KWS 降优先级（`THREAD_PRIORITY_BACKGROUND` nice=10）并实测唤醒延迟（中位 2.15s→2.14~2.61s，无显著收益，已如实记录）；③POWER_SLEEP/POWER_WAKE 日志埋点（core 1.35-sleeplogs 实测 `idle_ms=120050 limit=120000` / `face=130 sent=1` / `asleep_ms=146520` 唤醒亮屏）；④main 套件夹具按当前生产协议修复：ASR 并行 decode（content copy/唤醒窗口/绝对音量 target）、voice_attention mood/echo 时序、player 提示音 unity gain、CoreVolume 硬件绝对音量协议、boot 脚本 stty/watchdog/httpd 桩与当前启动顺序、QA 语料重复条目合并（345→342 行，761 aliases）等；`python3 -m unittest discover -s tests -p "test_*.py"` → **Ran 570 tests OK** | tests/test_*.py、tests/java/**、module-api/tests/test_hardware_scene.py、device/data/xiaobai-qa.json；产品源 owner 授权改动仅 `offline-core/src/com/xiaobai/core/KwsDetector.java`、`CoreService.java`、`offline-core/AndroidManifest.xml`（vc125/1.35-sleeplogs），已同步 `.fixloop/baseline.json` 当前 src 清单 |
| host-voice-cleanup-20261216 | done：owner 指令移除主机语音调用并清理遗留。实机核对：装机 player 6.21-alivekey 仅含 `LocalAudioService`，core 1.35 与 voice 1.3 APK 均无 `192.168.124.200`/`8765`/`voice_in`/`EarManager`/`StandaloneBrain`；主机调用仅存在于未安装的 `player/src` 遗留源码。已移除 `EarManager` 的 HTTP `voice_in` 主机上传并改为设备内 ASR 交接、移除 `TouchReceiver` 的 `/api/touch_wake` 外呼、移除 `PlayerService` 对主机 `/media/` URL 的识别。随后按 owner“一并清理，保持最优运行”：主机端 `brain.py`、`services/llm_proxy.py`、`start.sh/start.bat`、旧 host `web/{index.html,app.js,style.css}`、`weather.py` 及对应 manifest 依赖已删除；`xiaobai-brain.service`、`xiaobai-llm-proxy.service` 已 disable/stop 并删除 unit（8765/8790 无监听、无进程）；设备 `voice-config.json` 确认 `mode=direct` 直连智谱，不依赖主机代理。测试更新对应去主机化边界并新增防回归 `tests/test_host_voice_removed.py`（含主机遗留文件/单元守卫）；`.fixloop/baseline.json` 当前 src 哈希与已删除测试 ledger 同步。验证：`python3 tools/fixloop/guard.py check` → main 517 tests OK、offline-core 396 tests（6F/4S，历史红项），**OK: no regression（red 133→6）**，RC=0；同时修复 offline-core QA 计数漂移（345→342 行，761 aliases，25006 chars）并删除已废弃测试 ledger 条目 | player/src/com/xiaobai/player/{EarManager,TouchReceiver,PlayerService}.java、tests/test_{capture_regression,ear_boundaries,edge_upload,touch_regressions,companion_boundaries,motion_isolation,host_voice_removed}.py、docs/device-profile.md；删除主机遗留：brain.py、services/llm_proxy.py、start.sh、start.bat、weather.py、web/index.html、web/app.js、web/style.css、tests/test_{brain_regressions,edge_http,weather_regressions}.py；`.fixloop/baseline.json` 当前 src 哈希已同步 |

## 六、本轮产物与待执行

| 文档 | 内容 | 状态 |
|---|---|---|
| `docs/pcm-vad-plan.md` | VAD 2560 门限 chunk 敏感性诊断 + A/B/C 三方案 + host/设备验证协议 | 只计划未动手（owner 指示） |
| `docs/acceptance-runbook-20261203.md` | 到场验收脚本：steward 复合句 + 短口令 + 干扰项，含期望原话与证据采集命令 | **等 owner 到场** |
| `docs/evidence/steward-compound-20261203.txt` | 复合句修前/修后探针原始输出 | 已留证 |
| `releases/steward-compound-20261203/core/` | core APK（versionCode/versionName 见 receipt） | 已构建，**未安装** |

产品源码例外：本轮 `steward-compound` 经 owner 明确批准改产品（`StewardCommand.java` + `AndroidManifest.xml` 版本号）；2026-12-15 loop 又经 owner 指令改 `KwsDetector.java`（降优先级）、`CoreService.java`（POWER_SLEEP/POWER_WAKE 日志）、`AndroidManifest.xml`（1.35-sleeplogs）并重新部署，以下为原说明：
`guard.py` 基线已同步，其余产品文件仍受哈希保护。

## 七、loop-20261216：文档回正 + utility 门控/否定音量 + 按头复活（owner 2026-12-16 批准）

背景：2026-12-16 复审发现三份文档滞后于实机、两项产品缺陷挂账（无唤醒报时、否定音量句执行）、按头事件源因厂商包禁用而物理失效。owner 批准按下表顺序执行。

硬约束：沿用第一节全部纪律（改前 `guard.py snapshot`、改后 `check`、rc=2 立即 `restore`、一次一项、不删断言、凭据不入库）。本轮产品源改动已获 owner 批准，范围限 `offline-core/src/com/xiaobai/core/LocalRouter.java`（#2/#3）及配套版本号；#4 涉及设备侧厂商包操作，必须按静置观察窗纪律执行，窗口内不改代码、不重装。

| # | id | 目标 | 完成判据 | 风险与回退 |
|---|----|------|----------|-----------|
| 1 | docs-resync | 三份滞后文档回正：`PLAN.md`（勾掉已完成的 #1/#3/#5，M3/M4 更新，补 12-15/16 交付项，新增 #10–12 待办）；`docs/offline-feature-checklist.md`（加"当前状态 2026-12-16"头注：G08/G12/G14 已上机，正文保留历史基线）；`docs/verify.md`（加头注：矩阵实测于 1.04 旧版，列出 12-16 已复验行） | 三文件读回核对，每条新声明有证据指针（audit-20261215、第四节定性记录、12-16 实测）；不虚报、不把未装写成已装 | 纯文档，无 |
| 2 | volume-negation | 否定音量句不再执行：`NEGATED_VOLUME` 从"仅前缀否定"扩为"音量/声音短语与否定词任意相邻位置"，在 `volumeUp/volumeDown` 判定之前统一过闸，命中回"好，那音量先不动" | `offline-core_tests::test_device_controls::test_volume_negation_quotes_and_questions` 由红转绿；正例（「降低音量不要」「音量不要调大了」）回 reply 且无 VOLUME_APPLY；负例（「音量大一点」「买了一条大鱼」）行为不变 | 产品改动（owner 已批）；snapshot→check；baseline src 哈希同步 |
| 3 | time-wake-gate | 报时需唤醒：TIME 不再走 utility 放行——无唤醒的「几点/现在时间/星期几」→ ignore；带唤醒（「小白小白现在几点」）与 KWS 本地口令（keywords.txt `几点`）仍正常报时 | 新增 host 用例：no-wake「现在几点」→ignore、woke→time、KWS 口令路径→time；装机后实测：环境话音不再出现无 wake 的 `ROUTE kind=time`，唤醒路径报时正常 | 同上。**实现前置检查**：`几点` 口令走 `onKeyword → text("几点")`，先确认该路径的 wake 标记再改 utility 门控，防止误伤 0ms 本地报时 |
| 4 | headpress-revive | 按头复活：仅恢复 `com.gowild.voiceserver.man`（gif/factorytest 保持 disabled），分三步——A 只读侦察（读 `references/head-press-uart-chain.md`，确认 `clickUp_action` 发送者与 `DEVICE_POWER` 权限，记录 voiceserver RSS 基线）；B `pm enable` + 看门狗加 voiceserver RSS 守卫（阈值+自动处置）；C 24h 内存趋势观察 | 物理按头 → logcat `clickUp_action` → `INPUT_PRESS` → `STATE=按键唤醒`；双击 → `touch_double` 提示音；24h 内 voiceserver RSS 稳定、无冻机 | **高风险**：该包因工厂云失效内存泄漏冻机被禁，泄漏源仍在，恢复=重新暴露。中止判据：RSS 持续增长或冻机征兆 → 立即 `pm disable` 回退并记录。物理按压终验需 owner 在场 |

执行细则：
- #2/#3 同文件，host 侧分别验证后**合并为一次构建部署**（`vc126 / 1.36-utilitygate`），减少装机次数；装机窗口先 `watchdog.sh pause`、装后 `resume` 并确认 status RC=0，dex md5 与构建目录对齐 + `dumpsys` versionName 核对。
- #4 独立于 #2/#3；其 24h 观察窗内不得部署新包（沿用静置观察窗纪律）。
- 每项完成后在下表追加定性行（同第四节格式）。

### 定性记录（执行时追加）

| 项 | 结论 | 证据 |
|----|------|------|
| 1 docs-resync | ✅ 完成（2026-12-16） | PLAN.md 重写（62→73 行，最后更新 12-16，M3/M4 ✅，#1/#3/#5 勾掉，新增 #10–12）；checklist/verify 头注已加；三文件读回核对 |
| 2 volume-negation | ✅ host 侧完成（2026-12-16，待与 #3 合并装机） | `NEGATED_VOLUME` 扩为前缀+尾随否定（「降低音量不要」过闸回"好，那音量先不动"）；新增 `VOLUME_NARRATED`（「他说降低音量」「电视里说降低音量」→ignore）与 `VOLUME_QUESTION`（「降低音量是什么意思」→ignore，收紧到"音量命令短语+紧邻问法"，避免误伤「放大镜为什么能放大东西」「声音为什么有高有低」两条例 QA 语料——曾两次误伤后修正）；`test_device_controls` 7/7 OK；全量 396 例 6F→5F（device_controls 红转绿，余 5 红均为既有定性红）；baseline src 哈希同步（869da4b8→f347f279）；guard check `OK: no regression. red 133 -> 5`，main 517 OK |
| 3 time-wake-gate | ✅ host 侧完成（2026-12-16，待与 #2 合并装机 vc126/1.36-utilitygate） | 前置检查完成：KWS `几点` 走 `onKeyword → text("几点")`，原不置唤醒窗（全靠 utility 放行）——已在 `onKeyword` 几点分支补 `wakeAt` 戳记 + `state.acceptWake()`（无 cue/face，答案即确认），KWS 0ms 报时保留；`LocalRouter` TIME 移出 utility（battery/weather 仍放行）；`test_local_router.testUtilities` idle 断言改 ignore、内容断言移入窗内（64→71 断言，无删）；`test_core_runtime` t=2100 裸「现在几点」改带唤醒形式（该测试考失败处理，非报时门控）；新增 `test_device_controls::time_wake_gate`（idle/media→ignore ×5 短语、addressed→time ×3、KWS 窗内→time ×2）；全量 397 例 5F（均为既有定性红）；baseline 同步（LocalRouter f347f279→a9882834、CoreService 1d2e2076→c1fad8d0）；guard check `OK: no regression. red 133 -> 5` |
| #2+#3 装机 | ✅ 完成（2026-12-16 12:00，vc126 / 1.36-utilitygate） | 构建：模型+原生库从上版 APK 抽取（native_sha256 与 sleeplogs 回执逐字一致 979d267d…），receipt version_code=126、v1 签名 ✓、dex md5 对齐、新守卫常量（是什么意思/说道）进 dex；装机：watchdog pause→pm install -r→`pm path` 指向 com.xiaobai.core-2.apk 且 sha256=构建产物 8871ee0d…→resume→status rc=0→dumpsys versionName=1.36-utilitygate；设备实测（am instrument + logcat ROUTE）：①idle「现在几点」→`ROUTE kind=ignore`（无播报，instrument Missing event 即证据）②「公子小哥，现在几点」→`kind=time out=…11点48分`（assertions=2）③「降低音量不要」→`kind=reply out=好，那音量先不动。`（无 VOLUME_APPLY）④「音量大一点」→`kind=volume_up out=好，声音大一点。`；`device/tests/run_acceptance.py` utilities time 用例同步改带唤醒形式（text() 注入不开窗） |
| 4 headpress-revive | 🔄 A/B 完成（2026-12-16 12:03），C 24h 观察进行中；物理终验待 owner 在场 | A 侦察：接收端 com.xiaobai.input（pid 4278）`clickUp_action` 过滤器健在（requiredPermission=DEVICE_POWER）；发送方 voiceserver dex 独有该串；包内 7 组件曾被单独禁用（含 boot 广播）。B 执行：watchdog.sh 加 `check_voiceserver` RSS 闸（阈值 256MB、超限自动 `pm disable` 回退+记日志、每 20s 采样入 voiceserver-rss.log 滚动 24h；`test_watchdog` 28/28 OK 后推送，md5 对齐 8417c0c7…，loop 重拉 status rc=0）；`pm enable` 包+6 组件（仅 UpdateBroadCastReceiver 保持禁用防厂商固件升级误触发）；`am startservice` robotclient.GowildVoiceService → 进程 22691 起来（RSS 50320KB 基线，49 线程，libstreamer30/libichaudio 已载，/dev/ctrl+/dev/i2c-2 已开；「连接异常」=工厂云失效预期内）；core 麦克风采集不受影响（MIC_DIAG read_errors=0）。C：RSS 采样已落盘，24h 趋势观察至 12-17 12:03；中止判据不变（RSS 持续增长/冻机 → 闸自动 pm disable） |

