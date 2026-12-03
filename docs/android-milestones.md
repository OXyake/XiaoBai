# 本地优先计划：Android M0–M15 实施映射

更新：2026-11-09（CST）。这是对用户原计划的适配，不是在重建一个已经存在的 Python 项目，也不在本轮实施新功能。[1]

## 实施方式与路径规则

- 当前工程 `/root/work/xiaobai-ai`。本体实际实现位于 `player/src/com/xiaobai/player/`，采集/路由和输出由Java代码处理。[11][12]
- `brain.py`、`weather.py`、`web/` 为电脑辅助路径，两条路径要独立验收。[14][15]
- 原计划中的 `src/xiaobai/`、pytest 单元目录、systemd/OpenRC、`doctor` 只是提议，**当前并不存在**。将其行为要求映射到 Java/Android，不复制目录名后宣称完成。
- 后续每个小任务执行：失败测试→确认因需求缺失失败→最小实现→单项通过→主机回归→需求符合性审查→独立代码质量审查→单独真实 API / 实机验收。实现子代理和审查子代理相互隔离。
- 原文点名的 `subagent-driven-development` 本地技能当前不在已安装列表；不假称加载过。可以沿用上述逐任务委派/两阶段审查方法，安装新技能不属于本轮。
- 当前目录不是 Git 仓库，不能伪称已有提交历史。小提交、依赖锁定、发布 manifest 和敏感文件忽略规则列为后续工程化交付。
- 以下“拟新增”的类/文件/测试都是后续目标，不是当前已有或已经执行。

## M0：设备与原工程盘点

**现有映射**：`EarManager`、`StandaloneBrain`、`PlayerService`、`device/install-recovery.sh`、辅助 `brain.py`；产物 [device-profile.md](device-profile.md)、[hardware-map.md](hardware-map.md)。

**当前状态**：系统/架构/容量/挂载/文件版本只读盘点完成；硬件中心、运动保护、上下轴、SDK许可、长稳与资源峰值未完成。[2][3]

**下一步与通过门槛**：形成所有权和能力表，校准前不得开启自动互动运动；说明 host 优先和公网兜底，不把电脑 ASR 性能当本体性能。

## M1：配置与协议

**现有映射**：`StandaloneBrain.loadConfig()`、`PlayerService.applyResponseOnMain()`、`EmotionPolicy`、`AndroidManifest.xml`；辅助配置为电脑 `config.json`，本体另读私密 JSON。[11][13][16]

**当前状态**：部分实现；模型/凭据可从配置读取、表情有白名单，但城市/声音/配额/host地址/运动门控尚未统一严格配置；输出没有原计划的完整字段/段长/未知字段校验。[11][12][13]

旧响应表情白名单绕过在旧快照复核中失败，当前统一输出边界的对应联合测试通过；严格完整协议和新源码独立批准仍未完成，不能把局部白名单当完整安全协议。[24][25]

**拟新增**：`DeviceSettings`、`ReplyProtocol`、纯 JVM 配置/协议失败测试。运动默认关闭，仅校准记录有效且已批准的互动态可启用；日志脱敏、敏感配置权限、非法动作拒绝。

## M2：固定回复与本地语音

**现有映射**：`/prompts/`、`EmotionReplies`、本地唤醒/停止/音量/小时提示；`OfflineTts` 是本地引擎，不是完整语音文件缓存。[11][13]

**当前状态**：已部分实现、主机回调测试通过、部分资源部署读回。[5][7]

原厂引擎有历史无网络组 WAV 成功证据，最新 APK 喇叭出声未验收。[9][10]

**拟新增/门槛**：`PromptCatalog` 统一 `prompt_id+locale+voice_version`、基础包校验/保护/容量；启动/听不清/网络/鉴权/存储/播放失败有不同固定反馈，断网不调用动态 TTS/GPT。

## M3：缓存、时效、配额

**现有映射**：电脑 TTS SHA-256 文件缓存、电脑天气 JSON；端侧内存 playlist 和静态资源。[11][14][15]

**当前状态**：本体共享 SQLite 索引、LRU、同键并发合并、固定容量、WAL/临时文件/日志水位、冷却及断电恢复未实现。现有零散缓存不能标为 M3 完成。

**拟新增/门槛**：`DeviceCache`/`CacheQuota` 和原子下载；城市/类型/来源/时间独立键；不完整文件不命中，播放/下载/固定内容不误清；先验收有限缓存再扩容。`/data` 不安排 2 GiB 下载；媒体卷迁移仅非敏感文件，详见设备盘点。[1][4]

## M4：播放器与单一音频所有权

**现有映射**：`PlayerService`、`OfflineTts`、`HardwareMixer`、`AudioProfile`，真实回调与 generation；`StandaloneBrain.playNext()` 有内存播放列表。[11][13]

**当前状态**：本地/网络播放、停止、暂停/继续、音量、token 生命周期部分实现，主机回归通过；持久化队列/上一首/断点/播放失败真实确认未全部完成，物理效果待测。[5]

**门槛**：固定指令不等网络；真实开始/结束/失败事件；用户停止后旧音频不回来；单一所有者覆盖提示、合成、闹钟、音乐和故事；本地导入与重启断点不依赖电脑。

## M5：硬件与运动保护

**现有映射**：表情 policy、mixer、原厂转头广播、无自动动作的 `turnInteractive()`；[hardware-map.md](hardware-map.md)。[11][13][19]

**当前状态**：表情/音量部分实现；统一 `motion_enabled`、校准范围、速度/加速度/时长限制、保护/看门狗、受阻停止和校准中心回中未完成。

**门槛**：落实“空闲居中锁定、互动受控转动、正常结束回同一校准中心”；停止/故障立即停，不强制顶阻力；禁止未经校准的原厂中心/任意角度入口。有人在场校准后才启用，不在本轮操作电机。

## M6：状态机、本地路由与取消

**现有映射**：`StandaloneBrain.handleIntent()`、`PlayerService.interactionVersion`、owner/token 和 Looper 分发，`DeviceSteward` 定时任务。[11][13]

**当前状态**：文本路由、晚结果丢弃、播放/触摸/服务销毁/夜间竞态主机覆盖；没有统一所有业务有界执行器及主动中止所有外部请求，QA 子串/规范化仍需否定/多意图拒识，完整七态/事件时间线未完成。[5][11]

本轮将旧独立复核按源码hash对齐：当前12项联合复验覆盖新命令取消旧LLM、语音会话不插报时、DND竞态、跨午夜闹钟、故事/百科优先级和触摸提示所有权，全部通过。这个结果不等于所有异步业务或实机都通过，新版独立代码审查仍待进行。[24][25]

**门槛**：`IDLE/LISTENING/THINKING/SPEAKING/PLAYING/OFFLINE/ERROR` 与实际事件一致；全路径停止可取消、迟到音频/表情/回中不生效；“文本停止成功”不能代替语音停止。

### 当前补充复验缺陷与阶段归属

已有12/6项定向通过不等于完整发布通过。第二批旧复核中的相关合同按当前快照补充执行9个场景，3通过、6失败；不是新增9个测试ID，52份生产指纹未改变，当前仍有5类未关闭缺陷。[29]

- **M1/M5**：旧host响应裸`turn`仍绕过统一校准/互动许可/保护gate，发原厂回中或左右转；校准前局部禁自动动作不能替代安全边界。
- **M4/M6**：在途音量未进入周期播报忙碌判断，导致报时与音量确认争播。
- **M2/M4/M6**：TTS异步完成失败与超时仅释放状态，无如实失败提示；取消场景不得被旧错误提示打断。
- **M4/M5/M6（表情恢复）**：旧音频135和未知百科136在结束时丢失，恢复104；需补对应输出所有者测试，不能只测纯policy。

以上是后续修复和验收合同，不在本轮实施。在线音乐真实搜索URL分类/标题选脸和双触提示通过补充对照，5类缺陷未关闭前，当前代码独立批准和安装继续待办。[24][29] TLS以专门6项复验为据。[26] 8份入口文档的独立验收只批准文档层，不批准代码或部署。[30]

## M7：本地唤醒、有限指令与 ASR

**现有映射**：`EarManager` VAD、host 优先 ASR、公网 iFlytek ASR；原厂 CAE 和小中文 CTC 为候选资源/移植方向。[12][23]

**当前状态**：**阻塞**。没有通过本机验收的离线唤醒/有限指令识别。320 条问答是文本路由，不能计入离线声学识别完成。公开 ARMv7 native 包仍有 API19 依赖兼容问题。[5][23]

**门槛**：选择匹配 API19 的完整 native 依赖并核对授权，或复用经过验证的有限语法；本地唤醒先于云上传，低置信度不执行；现场断网停止/暂停/继续/音量和噪声/回声误触发测试。按键是降级，不是通过项。

## M8：天气专用接口与缓存模板

**现有映射**：端侧 `WeatherTask` 直接 wttr.in，不传用户指定城市；辅助 `WeatherService` 有按城市/日期 JSON 缓存。[11][15]

**当前状态**：部分实现；电脑天气失败/每日缓存测试通过，端侧用户城市、15/60分钟时效、接口生成时间/抓取时间/来源/时区/预警时效尚未完成。[5][15]

**门槛**：默认城市由用户配置，指定城市歧义可确认；数据/语音双缓存命中零网络、零GPT、零TTS；旧数据显式标时间，不能播成当前天气。先造失败测试修正每日“当前气温”复用规则。

## M9：GPT 多轮与可验证工具执行

**现有映射**：Java `LlmChatTask` 与电脑 `Brain.chat()` 发送 system+当前 user，现有接口不是多轮记忆/工具执行器。[11][14]

**当前状态**：单轮文本请求部分实现；有界对话历史、真实工具循环、严格工具参数、流式短句、结构化输出、401/429冷却/费用上限尚未验收。

**拟新增/门槛**：`Conversation`/`ToolExecutor`/`ProviderCapabilities`；真实接口探测文本、流式、工具、结构化能力，不支持则本地校验路由降级，不伪造 function-call；工具失败不谎报播放成功，偏好只在明确要求时保存且可删除。

## M10：按需联网搜索

**现有映射**：当前媒体查询不是通用网页搜索，聊天未实现专用搜索策略。[11][14]

**当前状态**：未实现统一搜索提供者、主题时效/来源保存、管理页可点击来源与提示注入隔离。

**拟新增/门槛**：`SearchPolicy`/`SearchProvider`；只有确需实时资料才搜索，音乐/天气走专用业务接口，问候/控制不搜索；网页是数据，不能改配置/读文件/上传凭据。

## M11：TTS完整缓存键与分段

**现有映射**：端侧 `OfflineTts`、电脑 `Brain.synthesize()`；后者 SHA-256 参数包含文本/引擎/声音/速度/音调/音量且原子落盘。[13][14]

**当前状态**：部分实现；缓存位于电脑，文本先截断、提供者模型/语言/格式/采样率/版本未完整入键；端侧没有通用 TTS 文件复用、完整短句分段和有界合成队列。[14]

**门槛**：完整声音配置键，换声音不串旧音频；第一段真实开播，不等全文；取消后的晚 TTS 不出声不转头；播放失败画面收回。

## M12：合法媒体、本地目录与故事

**现有映射**：五个静态故事、`MusicSearchTask` 的内存候选 URL、电脑媒体查询和预生成脚本。[3][11][14]

**当前状态**：本地故事/在线曲目路由部分实现，媒体目录/许可字段、文件校验、允许缓存策略、持久化断点、有效 URL 解析、取消下载/分段自创故事未完成。

“我想听三只小猪”与“听说树懒很慢，为什么……”不再在当前联合替身回归中误入点歌；真实识别、合法源与本地播放器仍单独验收。[25]

**拟新增/门槛**：`MediaCatalog`/`StorySegments`；用户导入或允许缓存的来源，本地文件命中先播，缺失才合法补充，不以免费直链等同许可；重启目录/断点保留，流式与分段可取消。

## M13：本体管理页面

**现有映射**：电脑 `brain.py Handler` + `web/` 有 X-Token 与部分路径/上传限制；设备有 BusyBox 8080 旧页面和 loopback 8766 硬件接口。[14][17]

**当前状态**：原计划完整本体管理页未完成。电脑面板和 root 固定硬件 CGI 不可当作本体带鉴权/CSRF的配置、导入、缓存、提供者、日志、隐私管理后台。

**门槛**：本体本地静态资源与后端、鉴权/CSRF、大小/路径/权限检查、密钥不返前端；浏览器/电脑关闭不影响运行；动作测试必须另获现场允许，不开放公网。

## M14：自启动、恢复与回滚

**现有映射**：`BootReceiver`、`PlayerService START_STICKY` 是Android应用启动/恢复入口。[13][16]

`device/install-recovery.sh` 有有界异步恢复与mixer/私密配置/资源历史部署读回。[8][17]

**当前状态**：脚本文件与权限读回、主机非阻塞/恢复测试通过；新版应用未安装，真正冷启动/断网启动/崩溃恢复/旧版回滚未验收。源码没有可假称为已运行的 `python -m xiaobai doctor`。

**拟新增/门槛**：Android只读诊断入口、版本/资源 manifest、保留旧 APK与私有状态的回滚说明；不刷固件、不卸载丢数据；云失败不阻止启动，根恢复任务有截止时间、不阻塞 system_server。

## M15：端到端交付

**现有映射**：[progress.md](progress.md)、[acceptance.md](acceptance.md)、[evidence/](evidence/)。

**当前状态**：待验收；历史全量主机 `240 tests, OK`，不等于 M0–M15 全通过；本轮只读签名核验及当前12项联合/6项TLS定向复验不能替代新源码独立代码批准和整机测试。[5][24]

**门槛**：源码、依赖锁、配置示例、安装/启动/应用回滚、许可/隐私、硬件能力表；主机/真实API/实机分别记录，通过、失败、未测各自列出。完成关电脑、断网语音、真实声画、运动保护、掉电/存储/长稳之后才可宣布第一版完成。

## 后续优先顺序（建议，未执行）

1. **先关闭当前修复的发布门槛**：旧独立复核已按hash对齐，当前定向测试通过；仍需当前源码的独立代码批准和候选版本一致性。在授权的现场窗口才安装并测试出声、音量、触摸、屏显、冷启动，失败不扩功能。
2. **补齐唤醒与上传隐私门控**：本地有限声学识别/API19移植，先证明只在授权语音段上传；原厂资源/授权不确定就记录阻塞。
3. **校准互动运动**：落实最新空闲/互动态目标，保护/坐标/回中统一。它是安全前置任务，不以恢复旧广播代码跳过。
4. **建立共享缓存和正确天气时效**：空间/原子性/城市/旧数据标时间，然后本地媒体目录与TTS复用。
5. **扩展多轮、工具、搜索和本体管理页**：逐项真实提供者能力测试，最后长稳和应用回滚交付。

负责人默认是实施者；现场观察需要用户在场。没有用户明确给出的日期，不虚构工期或承诺日程。

## Sources

[1] file:///root/work/xiaobai-ai/docs/reference/local-first-original-plan.md — 用户提供的本地优先开发计划（原文）
[2] file:///root/work/xiaobai-ai/docs/evidence/device-profile-readonly.txt — 机器人只读系统与存储盘点
[3] file:///root/work/xiaobai-ai/docs/evidence/storage-and-kernel-readonly.txt — 机器人内核、挂载及本地音频资源
[4] file:///root/work/xiaobai-ai/docs/evidence/reconciliation-calculations.json — 容量与QA计数的程序化计算
[5] file:///root/work/xiaobai-ai/docs/evidence/host-regression-240.txt — 240项主机回归真实进程输出
[7] file:///root/work/xiaobai-ai/docs/evidence/deployed-resources-readback.txt — 历史资源部署hash及权限读回
[8] file:///root/work/xiaobai-ai/docs/evidence/boot-final-write-readback.txt — 最终启动脚本历史读回
[9] file:///root/work/xiaobai-ai/docs/evidence/native-tts-verified.json — 历史原厂本地TTS WAV检查
[10] file:///root/work/xiaobai-ai/docs/evidence/tts-no-inet-player-context.json — 历史应用UID无网络组TTS对照
[11] file:///root/work/xiaobai-ai/player/src/com/xiaobai/player/StandaloneBrain.java — 端侧路由、ASR、天气、媒体与LLM源码
[12] file:///root/work/xiaobai-ai/player/src/com/xiaobai/player/EarManager.java — 端侧采集与host优先/公网ASR兜底源码
[13] file:///root/work/xiaobai-ai/player/src/com/xiaobai/player/PlayerService.java — 播放、代际取消、音量和状态源码
[14] file:///root/work/xiaobai-ai/brain.py — 电脑辅助路径、TTS缓存及HTTP控制台源码
[15] file:///root/work/xiaobai-ai/weather.py — 电脑辅助天气定位和按日缓存源码
[16] file:///root/work/xiaobai-ai/player/AndroidManifest.xml — Android API19组件和权限声明
[17] file:///root/work/xiaobai-ai/device/DEPLOYMENT.md — 既有启动/硬件服务部署说明
[19] file:///root/work/xiaobai-ai/device/data/emotion-map.md — 原厂表情枚举与15码白名单静态依据
[23] file:///root/work/xiaobai-ai/docs/evidence/offline-asr-feasibility.md — 历史API19离线ASR可行性审查（不是设备验收）
[24] file:///root/work/xiaobai-ai/docs/evidence/review-reconciliation.json — 历史独立复核与当前源码快照对齐
[25] file:///root/work/xiaobai-ai/docs/evidence/current-boundary-recheck.txt — 当前源码12项联合边界回归复验
[26] file:///root/work/xiaobai-ai/docs/evidence/current-tls-recheck.txt — 当前VerifiedTls六项主机TLS与SDK19复验
[29] file:///root/work/xiaobai-ai/docs/evidence/current-residual-review-recheck.json — 当前源码九场景补充复验：三通过六失败
[30] file:///root/work/xiaobai-ai/docs/evidence/independent-document-review.json — 八份入口文档独立验收（非发布许可）
