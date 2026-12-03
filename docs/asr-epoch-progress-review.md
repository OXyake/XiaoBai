# ASR采集候选：取消边界与处理进展复核

## 范围

父代理对照生产`CoreService`、`MicCapture`、`CoreController`与`CoreState`复核了静态审查结论。下列是代码允许的交错，不是设备实测复现；旧测试通过记录保留。`releases/factory-parity-20261110/parent-host-1/`与VAD专项证明其对应断言成立，不覆盖本文缺口。该候选暂不构建交付或安装。

## 待闭合问题与验收

| 问题 | 源码依据 | 最小验收 |
|---|---|---|
| 停止前PCM被晚到入队标成新指令 | MicCapture在VAD完成后直接调用segment；CoreService此时才读controller revision | 停止发生在read/VAD/入队之间；整个冷却结束后旧段仍失效，新采集段可正常处理 |
| 天气第一块TTS未失效既有ASR | weatherResult直接synthesize且revision不变；expectOutput只关闭后续采集 | A在途+B待处理时转入非媒体输出；B立即清零，A返回后零路由，JNI读取期间不改写A |
| 等待/结果没有年龄上限 | DecodeTask只有samples与revision，begin在worker执行时才计时 | 等待槽独立定时清零；worker开跑/主线程交接/结果提交复核单调年龄；超时不释放仍在JNI的槽位 |
| 未识别pending挤掉有效识别结果 | decoded有next时直接提交并返回，跳过result.text | 已识别停止/唤醒后跟噪声仍执行；连续每次有pending也有已完成结果处理机会 |
| ASR完成在下一句话中途恢复媒体音量 | decoded直接duck(false)，无独立VAD talking原因 | B仍讲话、A空结果完成时保持duck；B结束后按解码/等待状态释放；旧token/epoch不影响新媒体 |

## 修复合同

- 真实采集携带不可变capture epoch与单调采集结束时间；跨epoch重置VAD并清除旧帧。兼容的立即注入入口只供现有instrumentation，真实麦克风走带元数据路径。
- 停止、禁用、断连、销毁及每次非媒体输出开始统一失效ASR代际、清等待槽；native持有的PCM仍由worker finally清零。
- 仅等待槽latest-wins；先让有效当前识别结果获得路由机会，再按新revision/epoch/回声状态检查等待段。
- 初步主机策略预算：等待12s、采集结束到结果提交20s，必须显式记录与测试；这是逻辑有效期，不是native执行时间保证。过期不并发启动第二个JNI，也不提前close。
- 分开VAD与解码/等待的duck原因，按有效媒体token和epoch合成最终状态。
- 保持controller→service调用关系，避免service锁内反向获取controller锁；主线程结果处理采用分阶段锁定与路由。

## 工作分配与边界

`deleg_48978d04` / `sa-0-79fcbbf1`是本轮生产源码唯一写者：CoreService、MicCapture、ASR专属测试、必要的生命周期接口兼容。PcmVad整句策略及其验证产物保持原样。所有编译/回归经`flock /tmp/xiaobai-host-tests.lock`串行。

先保存红测与缺陷反证，再修复和重跑ASR/生命周期/offline-core与API19编译，记录输入hash。父代理收到后重新核对差异、结果与证据，之后才决定候选构建。没有安排ADB、设备安装、录音、播音、电机或系统分区操作。天气probe安装继续保持此前暂停状态。
