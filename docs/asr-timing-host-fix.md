# ASR 五项时序修复：主机源码交付

## 交付结论

五项审查缺口已在生产 `CoreService.java` / `MicCapture.java` 修复，交付供父代理源码复核。没有连接设备、APK 构建/安装、真人录音、实际播放、网络模型请求或电机操作。PcmVad 整句策略、controller/router、天气生产代码保持原样。

交付根目录：`releases/asr-timing-host-fix/`。

## 五项修复与对应证据

| 审查问题 | 生产处理 | 定向验证 |
|---|---|---|
| 停止前 PCM 晚到后被标为新输入 | 真实采集实现 `EpochListener`；阻塞 read 前取得 epoch，read 返回记录 elapsedRealtime；跨 epoch 丢帧并重置 VAD。完成段携带原 epoch 到入队、worker、结果阶段。保留无元数据立即注入入口供历史 instrumentation | `late-pre-stop`、`read-cancel`，以及既有停止/关闭/断连/销毁、新段恢复场景 |
| 天气首块 TTS 未使既有 ASR 失效 | 每次非媒体 `expectOutput` 都推进 capture epoch，立即清零等待 PCM；在途 JNI 持有的 PCM 仅在 worker finally 清零。停止和 cancelOutput 同样失效；音量/暂停/继续也建立新输入边界 | `weather-first-speech`、`weather-after-cooldown`；验证 TTS 完成及冷却结束后旧结果仍不路由，新段可处理 |
| 等待/结果无年龄上限 | 等待预算 12000ms，采集结束到结果提交 20000ms，均为半开区间 `< budget`。入口、worker 开始、主线程交接、结果路由重新检查单调时间；等待槽自有计时器，替换移除旧计时器 | `pending-expiry`、`worker-age`、`handoff-age`、`pending-replacement-age`、`input-age`、`result-age-boundary`、`result-age-expired` |
| pending 挤掉已识别有效结果 | latest-wins 仅用于等待槽；先让有效当前结果经过 controller，再按更新后的 revision/epoch/回声状态清理或交接等待段。空结果和被 router 忽略的非空结果仍交接下一段 | `result-fairness`、12 轮连续有 pending 的 `continuous-results`、`stop-fairness`、`wake-fairness`、`ignored-result-handoff` |
| A 的 ASR 完成使仍在讲话的 B 解除 duck | 分开 VAD talking 与在途/等待任务原因；主线程合并求值，按媒体 token 与 capture epoch 约束；VAD 提交段后再释放自己的原因 | `vad-duck-owner`、`real-vad-duck`、`old-epoch-duck`，既有 token 过期测试 |

### 锁与所有权

- 嵌套锁顺序统一 controller → service。`decoded` 在 service 锁外执行 controller.accept；`onDestroy` 同顺序。采集线程和 worker 读取 controller revision 后才进入 service 锁。
- 主线程回调延迟期间仍占用在途槽，防止额外结果无限入队。最多一个在途、一个最新等待；每段至多 96000 short，二槽 PCM 内容最多 384000 字节（不含 VAD/JNI 内部或临时帧）。
- 超期不强行中断 native、不提前清零 native 正在读取的数组、不释放仍在 native 的槽、不并发启动第二个 native、不提前 close。close 保持同 worker 顺序。
- 新增日志仅有 accepted/replaced/expired/stale/completed 聚合计数及耗时；未新增 PCM/识别全文日志。计数是内部事件计数，不作为识别率。
- `lock-order` 用真实已排队 Decoded 回调与持 controller 锁的取消线程验证顺序；逆序变异有明确死锁断言。

## 测试结果

最终工作区验证：`verified-4/summary.json` 及同目录日志。

| 范围 | 结果 |
|---|---|
| 原 ASR 采集套件 | 16 通过 |
| 新 ASR 时序套件 | 20 通过 |
| ASR 合计重复运行 | 36 项 × 5 轮 = 180 次通过；非 180 个独立用例 |
| 生产生命周期 | 44 通过 |
| offline-core discovery | 83 项：79 通过、4 项 opt-in APK 构建跳过 |
| 真实 Android API19 编译 | 通过，包含于 offline-core；非 APK 交付 |
| 原实现五类反证 | 5/5 精确断言失败，`red-replayed/summary.json` |
| 独立变异 | 9/9 捕获；每个检查精确断言文本，不以编译错误/普通超时替代 |

9 个变异：入队重标 epoch、跨 epoch 保留 VAD、TTS 不失效、等待计时器不清零、worker 不查年龄、结果不查年龄、有 pending 不处理结果、ASR 清 VAD duck 原因、反向获取锁。变异仅发生在证据目录复制件。

### 现有测试适配说明

- `AsrCaptureHarness` 三个原 latest-wins 场景的首段结果改为空：继续验证真实采集、最新等待内容、64 次替换和主队列延迟；有效结果优先语义由新公平性测试单独断言。历史首段有效结果被丢弃的期望与新合同相反。
- `WeatherIntegrationHarness` 更新私有 Decoded 反射参数以带上元数据，并在可接收输入前等待 251ms 冷却。`stop-chunks` 使用真实 physicalStop：TTS 时采集门控关闭，历史直接注入 ASR 完成的方式不代表实际语音打断。天气等待期间的语音停止/换指令仍保留。此项是测试入口适配，不是天气生产修改。
- 早期 `red.log` 有一项测试因过早停采集漏过目标交错；`red-confirmed.log` 与最终独立重放 `red-replayed/` 才是五项旧实现反证。中间 verification 目录保留迭代痕迹，最终结论以 `verified-4/` 为准。

## 父代理复跑

在原工作区根目录：

```sh
flock /tmp/xiaobai-host-tests.lock /opt/xiaobai-venv/bin/python tools/verify_asr_timing.py --output /tmp/asr-parent-full --repeat 5
flock /tmp/xiaobai-host-tests.lock /opt/xiaobai-venv/bin/python tools/replay_asr_timing_red.py --output /tmp/asr-parent-red
```

输出目录须是新路径。全量 offline-core 依赖工作区已有内容/合成 WAV/构建辅助材料。

`source.zip` 为冻结、保留相对路径的源码交付，含生产核心与模块依赖、ASR/生命周期测试边界、API19 编译入口、旧实现五项反证、变异工具和精简证据。包含固定 JSON jar；不含模型、APK、密钥、录音或大型内容资源。依赖 Python 3、JDK（当前验证 JDK 21）、`/opt/android-sdk` 的 API19 和 build-tools/34.0.0。

解包后在解包根目录执行：

```sh
flock /tmp/xiaobai-host-tests.lock python tools/verify_asr_timing.py --focused-only --output /tmp/asr-parent-frozen --repeat 1
flock /tmp/xiaobai-host-tests.lock python tools/replay_asr_timing_red.py --output /tmp/asr-parent-frozen-red
```

冻结包复跑覆盖 ASR 36、生命周期 44、API19 合同 2、9 变异、旧实现 5 反证。源码 hash、包 hash、包内清单和解包复跑日志见根目录 `summary.json` / `manifest.json` / `frozen-verification/`。

## 验证边界

12s/20s 是逻辑有效期，不是 JNI 执行耗时或端到端实时性承诺。等待计时器由主线程 Handler 执行；线程阻塞时物理清零会延后，但交接/执行门口重新按 elapsedRealtime 判过期，过期段不进入后续处理。监听期间已有 wake lock；关闭监听/停止立即清等待。

本次主机 native/Android/IPC 为显式替身；生产 CoreService、MicCapture、PcmVad、controller/state/router 直接编译运行。尚未验证设备 native 延迟、麦克风声学识别率、人耳 duck 效果、冷启动或实际 APK 运行。TTS 期间仍关闭麦克风输入，未声称全双工语音打断。父代理复核后另行决定构建与设备验收。
