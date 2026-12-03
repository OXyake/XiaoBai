# 开发进度：公子小哥本地优先助手

更新：2026-11-09（CST）。以源码、工具输出和读回证据为准，不以先前计划或测试数量推算完成比例。

## 当前结论

**现有 Android 代码已覆盖一部分本地播放、文本路由、知识和定时功能；候选 APK 已构建，但新版尚未安装/现场验收。完整“独立工作 + 离线语音 + 缓存系统 + 互动运动”尚未完成。**[2][5][6]

本轮只新增/完善文档、保留原计划和脱敏证据，执行本地主机产物只读核验、已有本地回归复验与设备信息读取；没有部署新 APK、重启、发送音频/表情/电机动作或开启新功能。文档阶段开始记录的52个源码/测试/资源指纹未改变。[24]

## 1. 已有实现和真实测试

### 主机回归

已从原进程 `proc_f116fdbfd247` 读取完整结果：命令 `/opt/xiaobai-venv/bin/python -m unittest discover -s tests -p 'test*.py' -q`，退出码 0，**Ran 240 tests in 139.885s / OK**。这是历史真实执行，不是本轮重新运行，也不是硬件/外部API验收；shell 输出含非交互任务控制警告，不能宣称输出无警告。[5]

当前本轮仅做发现清单，仍为 240 项；清单 [evidence/test-inventory.json](evidence/test-inventory.json) 明确 `discovery_only=true`，不能拿发现成功替代执行成功。

测试中 Android 系统、网络、vendor SDK、实际音频/硬件边界使用显式替身；主要跑真实 Java/Python 路由和调度代码。范围包括：

- `test_standalone_regressions` 26 项、`test_brain_regressions` 37 项：端侧/电脑文本路由和失败降级，分开报告。
- `test_steward_regressions` 22 项与 `test_device_boot` 22 项：生活管家和真实 shell 的主机故障注入；不是端侧时钟/冷启动验证。
- `test_emotion_policy` 29 项：15码白名单、错误码/否定/QA优先级；真实画面未证明。
- `test_offline_tts_regressions` 6 项、PlayerService 生命周期/触摸/音量/音乐衔接相关回归：token、代际和异步所有权。
- QA 全条目路由输出 **QA_ROWS=320 QA_ALIASES=679 FAILURES=0 REQUESTS=0**。679 是一个测试循环的问法数，不是另外 679 个单元测试，也不是声学识别。[5][18]

以上数字都包含在 240 项中，不重复相加。不另行把四个定向回归/重复运行当新增测试总数；它们没有代替全量验收。另一个历史进程 `proc_26a573deec61` 的219项通过结果单独保存在 [evidence/host-regression-219-separate.txt](evidence/host-regression-219-separate.txt)，没有该次源码/清单快照；不能按通知抵达顺序覆盖240项记录，或把两次总数相加。

本轮收到旧快照复核后，重新运行已有的联合边界回归 **12项 / 9.989s / OK**，以及 `VerifiedTls` **6项 / 7.061s / OK**；它们仍是240项中的定向复验，不是新增18项，也没有重跑全量。[25][26]

### 本地知识、声音和表情

320 条静态儿童 QA、679 个 `keywords` 问法在真实文本路由的 host harness 中命中自己的答案，socket 替身没有发生请求；通用情绪按 15 码 allowlist 接入，音乐屏显增加标题选脸逻辑。[5][18][19]

历史原厂 TTS 对照：应用 UID、无网络组条件下 `voice=xiaocao` 完成码 0、生成 109984-byte WAV；误用 `xiaocaoNeutral` 声音名称产生 24006/无 WAV。检查了输出 PCM；**这是合成证据，不是安装后的扬声器出声/首声音延迟验收**。[9][10]

### 候选 APK

本轮只读核验 `player/build/xiaobai-player.apk` 为 119125 bytes，SHA-256 `c2c90d665cede3bd38a88538ffcd2b7d4c4eaacc1f6f281b877026ffcca09bf2`，`apksigner verify --verbose --min-sdk-version 19` 退出 0、v1=true。历史 15个 Java 源文件与编译 class 对照仍与当前源码 hash 一致；这不证明 DEX 正在设备常驻执行。[6][20]

设备安装文件是另一个 hash，最新候选尚未安装；旧 `apk/xiaobai-player.apk` 也不是当前候选。README 已纠正版本/安装路径提醒。[2][6]

## 2. 历史设备写入与本轮读取

- QA、小时提示/闹钟/识别失败提示、受限 mixer/audio_profile 曾按授权部署并读回 hash/权限；部分本地资源已在本体。**资源文件成功不等于新版应用加载和实际播放成功。**[7]
- 最新启动恢复脚本的历史最终写入/模式/只读挂载已读回，本轮 hash 相符；脚本主机非阻塞回归通过。真正重启后的启动、夜间音量、屏幕与服务恢复仍待测。[2][5][8]
- 本轮系统盘点得可见 RAM 708.64 MiB、`/data` 空闲 722.64 MiB；共享 vfat 约 4.05 GiB 空闲。因此原建议缓存预算需重新设计，不能写“已预留2GiB”。[2][3][4]

## 3. 独立复核：按源码快照对齐，不按通知顺序覆盖

收到独立代码复核 `deleg_18c5c6ee`，旧快照结论为**不通过**：10个本地集成场景中9个观测到故障，涉及语音会话报时插入、旧LLM抢播、夜间音量竞态/冷启动跨8点、午夜闹钟日期、旧响应表情白名单、故事/百科被音乐抢路由和双触摸提示覆盖。原始结果已保留，不删除失败记录。[24][27]

该报告中的 `PlayerService`、`StandaloneBrain`、`DeviceSteward` hash 与当前源码不同；当前文件已存在相应修复。重新运行现有12项联合测试，覆盖上述故障边界，全部通过；这只证明当前本地替身场景未重现，不把旧复核改写成“新版独立审查通过”。[24][25]

旧报告提到的 trust-all TLS 同样属于旧快照：当前源码使用实例级 `VerifiedTls` 并保留hostname验证；6项复验包含不可信证书/错主机名拒绝、真实JDK环回TLS和SDK19编译。它们不是本体HTTPS/WSS握手、已安装版本或公网接口验收。[26][28]

第二批独立复核 `deleg_9411c0e1` 的两份旧快照原始探针也已保留。**不能因整份文件hash不同就撤销所有缺陷**；对仍与当前方法相符的合同做了同一快照补充复验。[31][32]

本轮补充9个既有审核场景：**3通过、6失败**，基础设施无错误、52份生产源码/测试/资源hash不变。通过对照为实际搜索音乐URL/标题情绪、TTS同步启动失败提示及双触摸提示；失败对应5类现存缺陷：旧host响应绕过校准运动gate、在途音量与报时争播、旧音频结束丢失135表情、未知百科结束丢失136表情、TTS异步错误/超时无失败提示。TTS状态释放通过，但不能替代用户可感知失败反馈。[29]

这些是现有审核场景复验，不是新增单元测试ID，不与历史240项相加；12项联合与6项TLS通过记录仍然成立，也不能盖掉上述失败。[25][26][29] 逐项定位/观测见 [evidence/review-reconciliation.json](evidence/review-reconciliation.json)。[24]

8份入口文档已由 `deleg_b5d05646` 独立只读验收通过，结果绑定其记录的文档hash；这里只完成文档目标与证据分层，验收后的缺陷补充不冒充被原审查批准。[30]

**发布门槛仍未关闭**：当前源码有上述待修缺陷且尚无新的独立代码批准；候选尚未安装，真实声画/触摸/音量/重启待测。此次复核结果只更新文档和下一步，不授权自动修复、重新构建、安装或设备动作。[24][29]

## 4. 必须保持未完成的事项

### 阻塞：离线声学链路与唤醒前隐私

目前 `EarManager` 先上传 VAD 音频给 host，失败才直连公网 ASR，文本 wake 判断在转写之后；未完成“先本地唤醒，后授权云上传”。有限缓存/QA 不能解决这个输入依赖。API19 native ASR 依赖和授权需验证，尚无本机完整离线方案。[11][12][23]

### 新目标：空闲居中、互动转动

用户本轮确认：空闲保持校准物理中心，互动要有受控转动，结束安全回同一中心。当前 `turnInteractive()` 抑制自动动作只是校准前临时措施；显式方向和旧 host 响应仍有原厂入口，不是全局运动 gate。统一中心/限位/速率/保护/取消回中未完成，本轮没有开启运动。[11][13][14]

### 缓存、天气和媒体

- 本体共享 SQLite/LRU/容量/WAL/同键合并/失败冷却/断电恢复未实现；端侧 playlist 仅内存 URL，不是完整允许下载的媒体缓存。[11]
- Java 天气不传指定城市、无本体时效缓存；电脑按日复用含“当前气温”的文案不满足15分钟当前天气/60分钟预报目标。默认城市配置、接口时间/来源、过期明确时间仍待做。[11][15]
- 端侧 TTS 没有通用合成文件缓存/分段队列；电脑缓存键还缺模型/语言/格式/采样率/版本等字段，不能标为 M11 完成。[14]
- 导入目录、媒体许可元数据、受限下载、持久化队列/断点、分段自创故事未完成。[11][14]

### 对话、管理页与恢复

单轮 system+user 请求不是完整多轮上下文；function-call/结构化回复/真实工具结果、独立按需搜索和提供者能力探测尚未实现/验收。[11][14]

电脑网页的 token 机制不等于原计划本体管理后台；8766 固定硬件 CGI 也不是完整鉴权/CSRF管理页。冷启动、断网启动、应用回滚、内存/FD长稳、真实语音回声和扬声器/屏显均待现场验收。[13][14][17]

## 5. 后续入口与暂停项

### 5.1 文档阶段建议（由第6节最新导入计划补充）

- **先关闭当前修复的发布门槛**：以当前源码快照重新独立审查，核对候选版本一致性；获得具体授权后再安装/真实出声/音量/触摸/屏显/重启。旧快照失败和当前定向通过均已记录，不混为同一版本；任何新失败记录原错，不绕过。
- **再补输入/隐私/运动安全前置**：本地唤醒/有限声学指令；中心与保护校准后才启用互动转动。
- **随后做共享缓存与正确天气时效**：不重复请求、不串城市、不把陈旧数据当当前；再扩展多轮/工具/搜索、本体管理页。
- 原部署修复、生活管家、情绪屏显、QA实机验收和运动校准保持待办，本轮文档完成不会替它们打勾。

全量映射：[android-milestones.md](android-milestones.md)。目标：[development-goals.md](development-goals.md)。现场清单：[acceptance.md](acceptance.md)。复核快照对照：[evidence/review-reconciliation.json](evidence/review-reconciliation.json)。文档整理完成不等于代码审查、部署或整机验收完成。

## 6. 用户最新调整：先导入可完成部分

用户随后授权“先把能完成的导入机器人、剩余失败场景逐个讨论”。这改变了此前只读文档阶段的范围，不追溯改写旧证据。

重新读回确认320条百科/679问法、21段基础提示和5个故事共27个文件已在机器人，hash全部与本地一致，未重复覆盖相同资源。[33]

现有候选APK、当前已安装APK备份与记录共3个文件已存入root私有目录 `/data/local/xiaobai-releases/20261109-124238-staged-not-installed/`；hash/权限/大小读回通过。**只存放备选，不安装、不启用新版**，安装文件和常驻进程保留；没有播放、电机或重启操作。[34]

因为当前APK没有已验证的逐功能开关，不能把通过部分与旧响应转头等失败路径直接拆开启用。建议先讨论运动权限/校准边界，再验证基础版风险隔离，之后才安装和逐项现场验收；其他失败逐个讨论，不擅自全改。完整最新计划见 [safe-import-next-steps.md](safe-import-next-steps.md)。[24][29]

## Sources

[2] file:///root/work/xiaobai-ai/docs/evidence/device-profile-readonly.txt — 机器人只读系统与存储盘点
[3] file:///root/work/xiaobai-ai/docs/evidence/storage-and-kernel-readonly.txt — 机器人内核、挂载及本地音频资源
[4] file:///root/work/xiaobai-ai/docs/evidence/reconciliation-calculations.json — 容量与QA计数的程序化计算
[5] file:///root/work/xiaobai-ai/docs/evidence/host-regression-240.txt — 240项主机回归真实进程输出
[6] file:///root/work/xiaobai-ai/docs/evidence/artifact-readonly-verification.json — 当前主机APK与签名只读核验
[7] file:///root/work/xiaobai-ai/docs/evidence/deployed-resources-readback.txt — 历史资源部署hash及权限读回
[8] file:///root/work/xiaobai-ai/docs/evidence/boot-final-write-readback.txt — 最终启动脚本历史读回
[9] file:///root/work/xiaobai-ai/docs/evidence/native-tts-verified.json — 历史原厂本地TTS WAV检查
[10] file:///root/work/xiaobai-ai/docs/evidence/tts-no-inet-player-context.json — 历史应用UID无网络组TTS对照
[11] file:///root/work/xiaobai-ai/player/src/com/xiaobai/player/StandaloneBrain.java — 端侧路由、ASR、天气、媒体与LLM源码
[12] file:///root/work/xiaobai-ai/player/src/com/xiaobai/player/EarManager.java — 端侧采集与host优先/公网ASR兜底源码
[13] file:///root/work/xiaobai-ai/player/src/com/xiaobai/player/PlayerService.java — 播放、代际取消、音量和状态源码
[14] file:///root/work/xiaobai-ai/brain.py — 电脑辅助路径、TTS缓存及HTTP控制台源码
[15] file:///root/work/xiaobai-ai/weather.py — 电脑辅助天气定位和按日缓存源码
[17] file:///root/work/xiaobai-ai/device/DEPLOYMENT.md — 既有启动/硬件服务部署说明
[18] file:///root/work/xiaobai-ai/device/data/qa-corpus-sources.md — 320条儿童QA语料来源与边界
[19] file:///root/work/xiaobai-ai/device/data/emotion-map.md — 原厂表情枚举与15码白名单静态依据
[20] file:///root/work/xiaobai-ai/docs/evidence/source-apk-consistency.json — 15个Java源文件与历史编译产物一致性
[23] file:///root/work/xiaobai-ai/docs/evidence/offline-asr-feasibility.md — 历史API19离线ASR可行性审查（不是设备验收）
[24] file:///root/work/xiaobai-ai/docs/evidence/review-reconciliation.json — 历史独立复核与当前源码快照对齐
[25] file:///root/work/xiaobai-ai/docs/evidence/current-boundary-recheck.txt — 当前源码12项联合边界回归复验
[26] file:///root/work/xiaobai-ai/docs/evidence/current-tls-recheck.txt — 当前VerifiedTls六项主机TLS与SDK19复验
[27] file:///root/work/xiaobai-ai/docs/evidence/historical-readonly-review.json — 旧源码快照独立复核10场景原始结果
[28] file:///root/work/xiaobai-ai/player/src/com/xiaobai/player/VerifiedTls.java — 当前实例级证书链与TLS协议验证实现
[29] file:///root/work/xiaobai-ai/docs/evidence/current-residual-review-recheck.json — 当前源码九场景补充复验：三通过六失败
[30] file:///root/work/xiaobai-ai/docs/evidence/independent-document-review.json — 八份入口文档独立验收（非发布许可）
[31] file:///root/work/xiaobai-ai/docs/evidence/historical-independent-owner-probes.json — 第二批旧快照生活管家与兼容响应独立探针
[32] file:///root/work/xiaobai-ai/docs/evidence/historical-independent-intent-boundaries.json — 第二批旧快照文字路由与声画独立探针
[33] file:///root/work/xiaobai-ai/docs/evidence/safe-resource-readback.json — 基础百科、21提示、5故事当前设备文件读回
[34] file:///root/work/xiaobai-ai/docs/evidence/safe-staging-verification.json — 新版备选包和旧版备份本体私有目录读回（未安装）
