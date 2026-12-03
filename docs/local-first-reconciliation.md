# 公子小哥：计划对照、开发目的和进度更新

2026-11-09（CST）｜文档交付，不是部署完成报告。

## 这份计划有帮助，但不能照搬成现状

最有价值的内容是“四条本地优先路径”、缓存时效/完整键/共享配额、全轮取消、实际工具结果、音频状态与运动安全，以及把主机测试、真实API和实机分开。已将它们改成后续行为要求和验收项，而不是把建议命令/目录当作已经实现。[1]

这台机器人已核实为Android4.4.2/API19/ARMv7，应继续使用原生Java服务；可见RAM约708.64MiB、`/data`空闲约722.64MiB，不能按“1GB/8GB”宣传值承诺内存余量或在`/data`预留2GiB缓存。[2][3][4]

## 完善后的开发目的

让「公子小哥」在机器人本体长期运行，主人直接用口语/触摸交互，不需要电脑、手机或浏览器常开。

- 停止、暂停、继续、切歌、音量和固定反馈在本体执行；先做真实动作，再给对应结果反馈。
- 本地音乐/故事/白名单知识/有效天气与TTS缓存先使用，缺失才合法联网补充；日常闲聊不逐句搜索。
- 自由对话和必要通用识别可用公网服务；独立工作不是把GPT装到机器人，也不等于所有功能断网可用。
- 离线唤醒/有限声学控制必须独立解决；答案缓存不能代替听懂语音。
- 自然中文、可爱小男孩角色、即时音量反馈；声音、眼睛、音乐标题/黑胶/音浪随真实状态变化。
- 能取消迟到结果，能在故障/存储不足/云超时时降级；缓存受限、隐私可管理、应用可回滚。

完整目标：[development-goals.md](development-goals.md)。

## 头部最新要求已经修正

用户本轮补充：**“头部在空闲的时候 锁定居中，如果在互动时间还是要有转动互动的”。**

因此终态不是永久禁转：

1. 空闲/休眠保持用户确认的物理正中，不随机摆头、不回到歪斜原厂档位。
2. 互动中允许校准范围内低速、短时、可取消的转动；默认监听期不动以免影响收音。
3. 正常互动结束安全回同一校准中心，然后锁定；新互动取消旧回中回调。
4. 停止/受阻/故障先停驱动，不为了回中顶住阻力；没有实测声源定位不承诺自动转向讲话者。

当前`turnInteractive()`只做表情、不发自动电机指令，是校准前临时措施；显式方向和旧host响应仍有原厂动作入口，**没有完成统一运动gate和安全校准回中**。本轮没有操作或重新启用电机。[11][13][14]

## 开发进度：可以确认的部分

- **主机回归**：已取回历史完整进程输出，240项、139.885s、退出0、OK；系统/网络/vendor/音频边界替身已标注。不是本轮重新执行，也不是整机验收。[5]
- **知识路由**：320条问答/679个问法逐项进入自己的文本回答，socket请求0；不是679个额外测试、不是离线ASR。[5][18]
- **表情**：真实原厂枚举/资源核对15码白名单；聊天与媒体标题情绪映射已有主机覆盖，现场眼睛/音乐屏显待测。[5][19]
- **本地TTS**：历史无网络组应用UID探针生成WAV成功，纠正`voice_name=xiaocao`；SDK生成音频不证明最新应用真正从喇叭出声。[9][10]
- **候选APK**：API19 v1签名核验通过，15份Java源码与历史编译结果对照一致；**候选未安装**，安装文件hash不同。[2][6][20]
- **资源/启动脚本**：历史QA、小时/闹钟提示、受限硬件CGI、最终启动脚本hash与权限有读回；冷启动执行、最新声画与夜间音量仍待现场验收。[7][8]

完整证据：[progress.md](progress.md)、[evidence/](evidence/)。

## 独立复核已核对：旧失败保留，当前批准不冒充

独立代码报告 `deleg_18c5c6ee` 对旧快照判定不通过：10场景中9个故障观测。其三份核心源码hash与当前文件不同，不能按晚到通知将旧报告直接当成当前结论；原始结果与快照比较均已留档。[24][27]

本轮只读运行已有当前源码的12项联合边界回归和6项TLS/SDK19回归，分别 **OK**；它们是240项中的复验，不增加全量测试总数。当前文件含相应修复，未在本轮修改业务源码/测试、重新构建或部署。[24][25][26]

当前源码仍没有新的独立代码批准，候选未安装/实机验收；局部回归成功不能宣布机器人已全部离线运行，也不能自动进入安装。完整定位、时效与运动保护等需求继续保持未完成。

### 后续独立结果与当前仍复现的缺陷

第二批 `deleg_9411c0e1` 也是旧快照不通过；但**文件hash不同不代表其中每个缺陷都已修复**。已保留两份原始探针结果，并用当前文档阶段的同一源码快照逐项复验相关场景。[31][32]

9个补充场景实际执行完成：**3通过、6失败**；无夹具基础设施错误，52份源码/测试/资源指纹未改变。这不是新增9项单元测试，不与历史240项或12/6项复验相加；失败必须留在验收记录中。[29]

当前有5类未关闭缺陷（TTS类覆盖2个失败场景）：

- **旧响应转头**：普通host响应仍可发原厂回中/左右转，未经过统一校准、互动许可与保护gate。
- **音量/报时争播**：在途音量不计入`isMediaBusy()`，周期报时仍可能插入。
- **旧音频结束表情**：合法爱心135随音频返回后，结束恢复成104。
- **未知百科表情**：policy选认真136，云端后备回答结束仍恢复104。
- **TTS异步失败提示**：完成错误/超时虽然归还token与拾音状态，却没有如实失败提示；同步启动失败提示通过。

以上定位与真实替身观测在 [review-reconciliation.json](evidence/review-reconciliation.json) 和 [补充复验结果](evidence/current-residual-review-recheck.json)。当前在线音乐URL分类/标题情绪和双触摸提示已通过补充对照；不能把旧失败、已修复与仍复现混为一谈。[24][29] TLS仍以6项专门复验为据。[26]

### 文档交付与代码发布分别验收

`deleg_b5d05646` 对8份入口文档独立只读验收通过；该结论对应记录的文档hash，只表示目的/阶段/证据/缺口没有越界，不是代码批准。其验收后发现的上述当前缺陷已作为文档补充记录，发布许可仍为`false`。本轮没有自动修复业务代码、安装、重启或操作机器人。[30][29]

## 仍不能标为完成的重点

1. **输入与隐私**：当前先把VAD音频上传host，失败直连公网ASR，wake判断在转写后；本地唤醒/断网有限指令/API19native依赖和唤醒前上传门控未完成。[11][12]
2. **互动运动**：校准中心、统一坐标系/限速/限位/保护/取消回中未验收。[11][13]
3. **共享缓存与天气**：本体SQLite/LRU/水位/同键合并/失败冷却未实现；Java天气没传指定城市，电脑按日缓存当前气温不满足15/60分钟时效。[11][15]
4. **媒体/TTS**：端侧playlist是内存URL，不是许可明确的持久文件目录；断点/分段故事/端侧完整声音键与语音文件缓存未完成。[11][14]
5. **完整服务交付**：有界多轮历史、真实工具循环、按需搜索、本体完整鉴权/CSRF管理页、冷启动/回滚/长稳均待实现或实测。[11][14][17]

不依据240个已有测试写“完成百分之多少”，新要求必须有新失败测试和真实证据。

## M0–M15简明状态

- M0盘点：系统/容量/链路已核实；硬件能力/中心/保护待现场。
- M1配置协议：部分实现，严格完整配置/动作门控待补。
- M2固定语音：部分实现与文件/探针证据；新APK物理出声待验收。
- M3共享缓存：本体核心未实现。
- M4播放器：核心部分实现、主机通过；队列断点和实机待验收。
- M5硬件运动：表情/音量部分实现；校准保护/互动态转动待完成。
- M6状态取消：代际和回调部分覆盖；全路径主动取消/有界执行/完整状态待补。
- M7离线唤醒/ASR：阻塞，不以文本QA冒充声学完成。
- M8天气：部分实现，端侧城市/正确TTL/时间来源待补。
- M9对话工具：单轮路径已有；多轮/工具/真实能力待补。
- M10按需搜索：未实现完整策略与提供者。
- M11TTS缓存分段：部分电脑缓存/本地引擎；端侧通用缓存/分段待补。
- M12媒体故事：静态故事/在线路由部分实现；许可目录/下载/断点/分段待补。
- M13本体管理页：完整后台未完成，电脑面板不能替代。
- M14自启动回滚：脚本/回调部分有证据；新APK冷启动与真实回滚待验收。
- M15完整交付：待真实API、声学、运动、断网/关电脑、故障恢复和长稳验收。

逐阶段现有类、拟新增模块、真实测试和门槛：[android-milestones.md](android-milestones.md)。清单：[acceptance.md](acceptance.md)。

## 建议实施顺序（文档阶段；以末尾最新导入计划为补充）

先以当前源码快照关闭独立代码审查与候选一致性的发布门槛，再经具体授权进行实机验收；之后做本地唤醒/上传隐私门控与运动校准保护。随后统一缓存、天气时效、合法媒体/TTS复用；最后扩多轮/工具/搜索/本体管理页及长稳回滚。

不在本轮执行以上实施步骤；不擅自安装、重启、刷机、开放公网、购买订阅或迁移系统。原文已按文件hash完整保留，当前目标与实际证据分别落盘。

## 用户后续授权与本次有限导入

上述文档复核阶段不部署；用户随后要求先导入能完成部分，再逐个讨论失败，因此仅进行了资源读回和非激活存放，不把后来的动作混写成前面的文档审批。[30][34]

320条百科/679问法、21段基础提示和5个故事已在本体，共27个文件hash一致，无需重传；没有据此声称旧应用已加载新增功能或真正离线出声。[33]

新版候选、旧版备份与记录已存入root私有目录，3个文件完成hash/权限/大小读回；**新版未安装/启用，原安装文件和进程未被替换**。不是把失败路径一起上线。[34]

后续改为：先逐项讨论和隔离未校准转头、主动报时争播等风险，形成可明确控制开关的基础版；独立通过后再按授权安装和现场验收，不自动修复剩余失败。最新详细计划见 [safe-import-next-steps.md](safe-import-next-steps.md)。[24][29]

## Sources

[1] file:///root/work/xiaobai-ai/docs/reference/local-first-original-plan.md — 用户提供的本地优先开发计划（原文）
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
[24] file:///root/work/xiaobai-ai/docs/evidence/review-reconciliation.json — 历史独立复核与当前源码快照对齐
[25] file:///root/work/xiaobai-ai/docs/evidence/current-boundary-recheck.txt — 当前源码12项联合边界回归复验
[26] file:///root/work/xiaobai-ai/docs/evidence/current-tls-recheck.txt — 当前VerifiedTls六项主机TLS与SDK19复验
[27] file:///root/work/xiaobai-ai/docs/evidence/historical-readonly-review.json — 旧源码快照独立复核10场景原始结果
[29] file:///root/work/xiaobai-ai/docs/evidence/current-residual-review-recheck.json — 当前源码九场景补充复验：三通过六失败
[30] file:///root/work/xiaobai-ai/docs/evidence/independent-document-review.json — 八份入口文档独立验收（非发布许可）
[31] file:///root/work/xiaobai-ai/docs/evidence/historical-independent-owner-probes.json — 第二批旧快照生活管家与兼容响应独立探针
[32] file:///root/work/xiaobai-ai/docs/evidence/historical-independent-intent-boundaries.json — 第二批旧快照文字路由与声画独立探针
[33] file:///root/work/xiaobai-ai/docs/evidence/safe-resource-readback.json — 基础百科、21提示、5故事当前设备文件读回
[34] file:///root/work/xiaobai-ai/docs/evidence/safe-staging-verification.json — 新版备选包和旧版备份本体私有目录读回（未安装）
