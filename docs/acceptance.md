# 验收清单：本地优先、独立运行与互动运动

更新：2026-11-09（CST）。本轮只整理清单与只读核验，以下未打勾项**没有已通过证据**；不自动执行安装、重启、断网、录音/播音或电机测试。

## 证据格式和停止规则

每次记录：场景ID、设备/应用/资源版本hash、日期/时区、网络条件、真实输入、事件日志和观察、成功/失败/未测、附证据路径、恢复步骤。音频开始时间、现场声音与画面必须分开，模型声称成功不算工具结果。模拟/主机API替身、真实公网接口、Android引擎探针、物理整机逐层列出。[1]

有未校准电机、错误常驻版本、无法确认授权/许可、回滚备份不完整或不可恢复的设备状态时停止对应现场阶段。不是为了通过清单而给出危险原厂裸角度。

## A. 主机/文件证据（不是整机通过）

- [x] 历史全量主机回归真实输出 240项、139.885s、退出0、OK；网络/系统/native/硬件边界替身已标明。[5]
- [x] 320条QA/679问法文本路由零socket请求；不把它算离线语音识别。[5][18]
- [x] 15码情绪枚举与资源静态核对，主机 policy 测试通过；不冒称目测了15个动画。[5][19]
- [x] 候选 APK 的 API19 v1签名只读核验，15源文件与历史编译结果对照；不冒称已安装/常驻。[6][20]
- [x] 历史 QA/提示/硬件CGI文件部署读回；最终启动脚本/权限/只读挂载读回。[7][8]
- [x] 历史应用 UID无网络组原厂 `xiaocao` 生成 WAV；这不是物理播音。[9][10]
- [x] 本轮 Android版本/CPU/内存/存储/挂载/当前包文件只读盘点。[2][3][4]
- [x] 旧独立复核失败结果与当前源码hash对齐，保留10场景/9故障观测；不把旧版结论直接套到当前，也不删除历史失败。[24][27]
- [x] 当前源码已有12项联合边界回归定向复验通过，覆盖取消/会话/DND/闹钟/故事百科/白名单/触摸；不是实机验收。[25]
- [x] 当前 `VerifiedTls` 6项主机TLS/hostname负控及SDK19编译复验通过；不是设备公网握手。[26][28]

### A1. 补充复验中的明确失败（不计为已完成）

8份入口文档已独立只读验收通过，结论限于记录的文档hash，不是候选发布许可。随后按当前生产快照补充复验9个既有审核场景，3通过、6失败，汇总为下列5类未关闭缺陷；不与历史240项相加。[30][29]

- [ ] 旧host响应不能凭裸`turn`字段调用原厂回中/左右转；统一校准、互动许可、保护及取消gate覆盖此路径。当前替身复验仍失败。
- [ ] 在途音量期间周期播报不争抢输出；`volumePending`等硬件任务纳入同一忙碌/所有权规则。当前报时插入复验仍失败。
- [ ] 合法旧响应表情随音频完成保留；当前爱心135结束变104的复验仍失败。
- [ ] 未知百科后备回答保持认真136；当前回答结束恢复104的复验仍失败。
- [ ] TTS异步完成错误和超时给出真实失败提示，不只是释放token和记日志；取消/新轮次不得误播旧失败提示。当前错误与超时两个复验仍失败。

上述真实源位置/输入/观测在 [review-reconciliation.json](evidence/review-reconciliation.json) 和 [九场景结果](evidence/current-residual-review-recheck.json)。[24][29] 现有12项联合/6项TLS通过并未覆盖全部新增失败合同；先保留失败，后续授权修复再独立复核，不在本轮修改代码或现场测试。[25][26][29]

## B. 版本、独立运行与启动

- [ ] 当前源码快照通过新的独立代码质量审查；历史旧快照审查失败与本轮定向复验通过不能互相替代，不提前批准发布。[24]
- [ ] 授权后安装候选单APK；使用 Android4.4非streaming方式，核对包路径、文件hash、UID与权限、常驻进程和实际新版日志；不能误用旧 `apk/` 产物。
- [ ] 关闭局域网助手与其电脑；机器人仍能本地提示/播放/控制，公网可用时自由对话/天气直连成功，host等待不反复拖慢响应。
- [ ] 冷启动自动恢复服务、麦克风、音量、眼睛；不需要电脑shell/浏览器/临时媒体代理，不残留品牌LoadingView。
- [ ] 断网启动仍能进入本地可用状态；联网失败不阻塞本地初始化/停止，不无限重试。
- [ ] 真实应用崩溃后有界恢复；缓存/本地目录/闹钟与必要状态重启保留。
- [ ] 验证应用级回滚（旧签名兼容、私有状态备份/迁移、配置权限、资源版本）；不卸载丢数据、不刷固件。

当前候选与安装hash不同。[2][6]

以上不能仅靠START_STICKY/BOOT_COMPLETED文件存在勾选。[13][16]

## C. 声学输入、唤醒、隐私与打断

- [ ] 在完全断网且电脑关闭的条件下，本体识别唤醒词与约定停止/暂停/继续/音量命令；转写、拒识与每种说法保存测试计数。
- [ ] 低置信度、否定/转述/多意图、电视/音乐/儿童语音、空白/噪声不误触控制。
- [ ] 唤醒识别在本地完成，环境音在未唤醒/未授权前不上传；通过受控代理/连接日志验证实际发送，而非只看唤醒后文本。
- [ ] 上传仅为已授权、有界语音段；原始录音默认不永久保存，调试开关/提示/期限与删除有效。
- [ ] 播放音乐/故事中能唤醒/语音停止；记录总延迟、回声误识别与未命中后duck恢复。
- [ ] GPT/TTS说话阶段能按实际约定打断；现有TTS麦克风抑制是防自说话的降级措施，不代表有AEC或全阶段语音停止。
- [ ] 物理触摸/屏幕停止在识别/网络故障期间仍可工作；按键通过不能替代离线语音通过。

当前声学链路仍host优先/公网ASR兜底，以上为M7及隐私阻塞项。[11][12][23]

## D. 本地控制、声音与音频所有权

- [ ] 完全断网播放基础唤醒/停止/音量/错误提示及本地音乐/故事，确认是真实扬声器音频，不是SDK“started”。
- [ ] 音量调整后Android stream与ALSA读回同步，人在场听出变化，成功/失败反馈正确；充电器切换与HAL路由重建后仍正确。
- [ ] 一次只有一个输出所有者；提示/TTS/闹钟与媒体不同时争播；暂停/继续保留正确player或native token。
- [ ] 上一首/下一首、队列、必要断点与重新启动恢复符合配置；缓存URL失效会重新合法解析，不返回假成功。
- [ ] 播放失败、损坏/缺失文件与存储不足不反馈成功；固定提示仍可用。
- [ ] 停止不等GPT/下载/ASR/TTS；所有阶段取消后晚音频/工具/表情/回中任务丢弃；服务重建后旧owner失效。
- [ ] 同一服务内接受新用户命令也取消旧轮次，不仅STOP/销毁；暂停/继续不能误销毁已有播放器。主机12项通过不代替实际并发场景。[25]

### 生活管家专项（整机仍待测）

- [ ] 语音唤醒、有效追问和等待云端回答时，报时不得插入仍有效的会话；真实会话窗口与音频owner一致。
- [ ] 22点进入夜间低音、8点恢复持久化白天音量；首次周期tick跨8点、在途调大/晚硬件写入、服务重建均遵守最新策略。
- [ ] “明天/后天”按命令接收时的北京时间解析，午夜/校时不复用旧tick日期；设置/取消和保存失败反馈正确，重启状态保留。
- [ ] 小时提示/闹钟只有对应真实音频的完成才计为播报成功；无关媒体完成、被打断、缺文件或播放失败不冒充成功。

这些新增专项源于真实旧快照故障与当前联合复验，仍需按正确候选版本实测，不能勾选为完成。[24][25][27]

## E. 缓存、配额与真实提供者

- [ ] 新鲜天气数据及对应语音缓存命中时天气/GPT/TTS请求计数均为0；过期时重新请求并原子更新。
- [ ] 改城市、天气类型/来源/时区不串数据；未配置城市不根据历史擅定；接口生成时间、抓取时间、有效期均可查询。
- [ ] 当前天气/预报按提供者合理TTL处理（初始目标15/60分钟）；旧缓存显式时间，不能继续称“当前”；旧预警不能断言无预警。
- [ ] 同文本同完整声音配置复用文件；换提供者/模型/声音/语言/语速/格式/采样率/版本不串缓存；全文/短句不错误截断复用。
- [ ] 用户导入或许可允许的媒体有ID/来源/作者/校验/缓存策略/断点；重启目录保留，未完成下载不命中。
- [ ] 共享配额覆盖可清理文件、固定保留上限、SQLite/WAL、日志和临时下载；LRU跳过播放/下载，空间不足拒绝下载但控制/提示存活。
- [ ] 同键并发合并，401/429/超时有冷却/并发和费用限制；异常JSON/下载中掉电/损坏缓存恢复，无无限循环。
- [ ] 每种provider用真实接口核对文本、流式、tool-call/结构化输出/搜索能力及权限；不支持时明确降级，不拿替身通过当真。

容量测试必须按盘点的实际分区重设；2GiB不是既有配额，shared FAT不能存凭据/可执行代码。[2][3][4]

## F. 对话、搜索与画面

- [ ] 常见静态问候/百科白名单本地回答；模糊相似/否定/追问不错误复用别的问题，个人信息与动态问答不自动长期缓存。
- [ ] 真实多轮上下文可以完成代词/追问，新偏好只在明确要求时写入并可查看/删除；网络失败不假装完成业务。
- [ ] 播放/天气等工具由本体验证执行，模型“播放成功”不是完成；拒绝任意URL、文件、Shell与裸电机字段。
- [ ] 问候/控制不搜索，天气/媒体走专用接口；确需实时资料时真正获取来源/时间，管理页显示链接；网页注入不能改配置/泄密。
- [ ] 监听/思考画面在本地及时变化；说话动画随真实音频开始/结束，失败/取消立即收回。
- [ ] 音乐/故事标题、旋转黑胶、动态音浪和情绪实际可见，不被原厂眼睛顶层盖住；暂停/失败不继续假装播放，结束正确退出。

现有音浪是合成动画，不是音频FFT证据；真实声音/层级和故障视觉必须现场核验。[21][22]

## G. 头部：空闲居中、互动转动

以本轮用户直接要求为准。**完整规则不是“永久禁转”，也不是“恢复旧左右晃动”。**

- [ ] 有人在场确认真实物理中心；记录同一坐标系下的有效中心位置、反馈、可达左右范围/速度、加速度/时长、失电行为和机械保护。
- [ ] motion默认关闭；配置/校准缺失、错误、保护状态不可信时拒绝动作，所有显式/host/模型/自动路径都经过同一gate。
- [ ] 开机/空闲/休眠不无故摆头或被原厂错误回正拉歪；校准中心稳定保持，检查触摸/轻碰后的安全行为。
- [ ] 互动中有限受控转动与声音/表情协同；优先保证听音，不能每轮重复强制转动；不存在真实上下轴则不做物理点头。
- [ ] 正常互动结束安全回校准中心再空闲；新轮次取消旧回中，旧回调不会抢头。
- [ ] 停止/受阻/异常/超时首先停止驱动，不强行回中，不把保护分支no-op冒充保护仍有效；有看门狗/驱动停止与恢复证据。
- [ ] 原厂与新控制器不争抢电机；没有声源定位证据时不宣称朝说话者自动准确转向。

当前自动互动不动仅校准前临时抑制，原厂方向入口仍在，不能勾选统一运动安全。[11][13][14]

## H. 管理、安全与长稳

- [ ] 本体管理页后端/静态资源本地提供；电脑/浏览器关掉不影响运行。
- [ ] 鉴权/CSRF有效，导入限大小/目录/权限，密钥从不返回前端/静态资源/日志；仅本地或受控LAN、不开放公网。
- [ ] 私密配置对正确应用UID可读、其他应用不可读；shared FAT无敏感代码/凭据；旧原厂危险导出接收器不绕过限制。
- [ ] 本体对实际ASR/LLM提供者保留证书链、hostname和TLS1.2+验证；坏证书/错主机名失败关闭。主机TLS通过与实际API19网络栈验收分开。[26][28]
- [ ] 长稳测试注明实际时长和负载，统计应用/ASR/player/native/子进程合计峰值RAM、FD、线程、CPU、存储，确认无持续增长。
- [ ] 性能测量区分识别结束→动作、缓存命中→真实出声、用户说完→实际停止和云首段全链路，不宣传“0ms整个响应”。

## 当前交付结论

只有A类主机/文件/探针证据可确认。B–H仍待真实验证或实现；当前源码独立批准也未关闭，不得把此清单写成“机器人已完整独立离线运行”。阶段实现映射见 [android-milestones.md](android-milestones.md)。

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
[16] file:///root/work/xiaobai-ai/player/AndroidManifest.xml — Android API19组件和权限声明
[18] file:///root/work/xiaobai-ai/device/data/qa-corpus-sources.md — 320条儿童QA语料来源与边界
[19] file:///root/work/xiaobai-ai/device/data/emotion-map.md — 原厂表情枚举与15码白名单静态依据
[20] file:///root/work/xiaobai-ai/docs/evidence/source-apk-consistency.json — 15个Java源文件与历史编译产物一致性
[21] file:///root/work/xiaobai-ai/player/src/com/xiaobai/player/VisualizerView.java — 黑胶与合成音浪绘制源码
[22] file:///root/work/xiaobai-ai/player/src/com/xiaobai/player/MusicActivity.java — 媒体屏显窗口与停止入口源码
[23] file:///root/work/xiaobai-ai/docs/evidence/offline-asr-feasibility.md — 历史API19离线ASR可行性审查（不是设备验收）
[24] file:///root/work/xiaobai-ai/docs/evidence/review-reconciliation.json — 历史独立复核与当前源码快照对齐
[25] file:///root/work/xiaobai-ai/docs/evidence/current-boundary-recheck.txt — 当前源码12项联合边界回归复验
[26] file:///root/work/xiaobai-ai/docs/evidence/current-tls-recheck.txt — 当前VerifiedTls六项主机TLS与SDK19复验
[27] file:///root/work/xiaobai-ai/docs/evidence/historical-readonly-review.json — 旧源码快照独立复核10场景原始结果
[28] file:///root/work/xiaobai-ai/player/src/com/xiaobai/player/VerifiedTls.java — 当前实例级证书链与TLS协议验证实现
[29] file:///root/work/xiaobai-ai/docs/evidence/current-residual-review-recheck.json — 当前源码九场景补充复验：三通过六失败
[30] file:///root/work/xiaobai-ai/docs/evidence/independent-document-review.json — 八份入口文档独立验收（非发布许可）
