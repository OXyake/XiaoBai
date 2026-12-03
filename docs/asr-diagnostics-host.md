# ASR 有界数值诊断：主机源码与候选准备

## 交付边界

工作目录 `/root/work/xiaobai-ai`；证据根目录 `releases/asr-diagnostics-host/`。
本轮仅主机源码编辑、合成输入/替身测试、API19 编译与 DEX035 候选准备。未查询或连接设备，未录音、播音、部署、安装或启动设备应用；未生成 APK、未签名、未读取签名凭据。旧发布目录保留。

约 9 秒 decode 是调查目标，不是本轮设备实测结论。本轮不宣称提速、实时性、识别率或根因已确认。

## 实现和隐私最小化

- 新增包内 `AsrDiagnostics`，只接受数值和布尔值，无 PCM、识别文字、异常内容、task、epoch、token、用户/设备标识、路径或日历时间输入。无外部 IPC/导出接口、文件写入、上传、后台 timer/worker。
- 7 组时间直方图各 16 桶 + 1 组 RTF 8 桶，共 120 个 long；另有 8 个数组计数和 4 个 long 字段。数值载荷固定 1056 字节，不含对象头/数组引用及临时日志字符串。不保留逐段记录，空间和每次计数计算量固定。
- 计数最大 1,000,000,000，饱和后不回绕；服务实例生命周期累计，重建实例即重置，无持久化。队列字段是现有事件计数的限幅快照，不是新增调度状态。
- 日志为 `ASR_DIAG v=1` 固定数值字段，最大少于 2048 ASCII 字符。既有每结果 `ASR_QUEUE` 日志被聚合替代；实例创建后至少 60000ms 才允许首条，此后至少间隔 60000ms。仅在既有结果回调末尾轮询，无定时器、无结束强制输出。短会话或 native 一直未返回时可能没有汇总。
- 日志格式化/输出在 controller 与 service monitor 外。计数器用独立短临界区，内部不回调业务对象。仅增加测量开销；不声称开销为零。日志仍进入既有系统日志设施，其留存由系统管理；本模块不管理外部日志保留。
- 本次隐私约束针对新增诊断，不代表整个应用既有 STATE/天气日志已完成隐私清理。

## 字段与边界

所有时间字段单位为毫秒，时间测量使用 `elapsedRealtime()`；CPU 使用 `currentThreadTimeMillis()`。负时长/回退时钟值跳过。音频长度向上取整到毫秒；RTF×100 向上取整，避免把略超阈值归入较快桶。

7 组时间桶的**闭上界**：

```
10,50,100,250,500,1000,2000,4000,6000,8000,9000,10000,12000,20000,60000,+overflow
```

每个字段是逗号分隔的桶计数，不是逐段的时长值。

| 字段 | 含义 |
|---|---|
| `audio_ms` | 实际尝试 decode 的 PCM 样本长度/16；包含 VAD 已有 padding，不含 native 300ms 补尾 |
| `wait_ms` | 采集结束到 worker run 开始，包括等待槽和 executor 排队；也统计 worker 跳过 |
| `decode_ms` | 仅 `NativeAsr.decode()` 调用的墙钟耗时，包括其同步锁等待/JNI 转换/native 工作；不是独立的 C++ DecodeStream 阶段 |
| `decode_cpu_ms` | 同一调用前后当前 worker 线程 CPU 差值；不是进程/多线程 CPU 合计 |
| `worker_ms` | worker 入口至 PCM finally 清零后，含校验、decode 和清零；不含后续统计、post 或主线程等待 |
| `main_ms` | Decoded 对象准备交接时到主线程回调入口；包含 post/队列延迟，不含回调内部锁等待和路由 |
| `age_ms` | 原采集结束到主线程回调入口；是观测年龄，不替代后续原有有效期检查 |
| `rtf_x100` | decode 墙钟/PCM 音频时长×100；闭上界为 `25,50,100,200,400,800,1600,+overflow` |
| `called_skipped_error` | worker 正常调用返回、门控跳过、捕获 RuntimeException/LinkageError；正常返回包括 null/空文字，不是识别成功率 |
| `delivered`, `discarded` | 结果经过原有交付门控与被挡住的回调数；交付不等于 router 接受命令 |
| `cpu_missing` | decode 已测到而线程 CPU 时钟失败/回退的计数；不混作 0 CPU |
| `queue` | 现有 accepted/replaced/expired/stale/completed 顺序；stale 等可能是阶段事件，不是互斥 utterance 结局 |

worker 统计在 post 前完成，即使销毁清掉主线程回调仍记录本实例数值；销毁后没有额外日志输出。执行和回调分线程计数，单条累计快照可能包含已经开始/完成的下一段，字段不保证一一配对。持续卡在 native 的调用直到返回才产生耗时统计。本轮没有引入 watchdog、强制中断或 native 内部分阶段埋点。

### 如何辅助区分约 9 秒 decode

- `decode_ms` 集中于 `(8000,9000]` 或 `(9000,10000]`，而 `wait_ms/main_ms` 较低：慢点主要落在 decode 调用范围。
- `wait_ms` 高而 `decode_ms` 低：重点检查排队/等待槽；`main_ms` 高则关注主线程交接。
- `decode_cpu_ms` 接近 `decode_ms`：支持当前 worker CPU 工作占主导的假设；CPU 显著低时可能是等待、调度竞争或其他线程工作，不据此单独归因。
- `audio_ms` 与 `rtf_x100` 可区分长输入和高处理倍率；都是总体分布，未存储逐段关联数据。
- CPU/RTF 都不是降频、温度、模型层瓶颈的直接证据。JNI 源码未变，CreateStream/AcceptWaveform/DecodeStream/Finalize 的独立耗时仍未观测。

## 行为不变证据

仅生产 `CoreService.java` 新增旁路测量和日志替换，新增独立 `AsrDiagnostics.java`。
`MicCapture.java`、`PcmVad.java`、`CoreController.java`、`CoreState.java`、`LocalRouter.java`、`NativeAsr.java`、`native_asr.cc` 及 AndroidManifest 的哈希与前置快照一致。

- 监听默认值/偏好、录音 drain、VAD 分段和 duck 原因不变。
- 一在途一最新等待、12s 等待与20s结果的半开有效期不变。
- epoch/取消/播放门控、有效结果优先路由、PCM 清零时机与 native close 的 worker 顺序不变。
- 没有新增条件用诊断数值决定识别、路由、有效期或取消。
- 测试边界适配仅增加生产源码编译输入和 CPU 时钟替身；未修改既有业务断言。

## 最终验证

以 `verified-release/summary.json` 与 `timing-release/summary.json` 为最终证据；此前目录是迭代记录。

| 套件 | 通过 | 跳过 |
|---|---:|---:|
| 新增诊断 | 12 | 0 |
| ASR capture/timing | 36 | 0 |
| 生产生命周期 | 44 | 0 |
| 验收工具主机源码/联测 | 92 | 0 |
| runner mock | 3 | 0 |
| offline-core（含真实 API19 编译） | 79 | 4 |
| **独立用例合计** | **266** | **4** |

另跑 ASR 36 项×3轮，9/9 时序变异触发预期断言，不叠加为独立用例。4 项是显式 opt-in APK 打包测试；本任务停在候选准备。

诊断测试覆盖：所有桶闭上界/溢出、RTF量纲与边界、时钟回退、计数饱和、4线程20000次更新及并发快照、日志限频/数值白名单/业务锁外输出、200ms等待+9000ms decode+6000ms线程CPU+700ms主队列的分离、取消/跳过/异常/null/CPU测量失败/销毁路径。测试中 native、Android、IPC 使用明确替身；不等同于设备行为或 native 性能验证。

## 候选准备

`candidate/` 包含冻结源码、classes、DEX、命令日志、模型/资源/native 输入指纹与 `receipt.json`。

- API19 Java 编译与 D8/DEX035 通过；DEX 含 ASR_DIAG，不含旧 ASR_QUEUE。
- DEX SHA-256：`cd246ecb704d3e93389c06780afe5e6000072ab68b828b461859bdf1bfe1ef06`。
- 已有 ARM32 native 输入 SHA-256：`979d267dfa343eed83228fc8b45f6714cc2952333751485a719fc57c81b35dea`。仅指纹/ELF检查，未重建，未验证其 native 源码构建来源。
- `apk_built=false`, `signed=false`, `installed=false`, `device_contact=false`。
- 资源/native 为现有主机文件引用；后续打包前须重新核对指纹。这里没有交付签名 APK 或设备运行步骤。

工作区无 Git 元数据，`changes.patch`、`baseline-sha256.json`、`before/` 与 `delivery.json` 记录差异及来源。

### 主机复现

在项目根目录，输出选择新的路径：

```sh
flock /tmp/xiaobai-host-tests.lock /opt/xiaobai-venv/bin/python tools/verify_asr_diagnostics.py --output /tmp/asr-diagnostics-check-NEW
flock /tmp/xiaobai-host-tests.lock /opt/xiaobai-venv/bin/python tools/verify_asr_timing.py --output /tmp/asr-timing-check-NEW --repeat 3
flock /tmp/xiaobai-host-tests.lock /opt/xiaobai-venv/bin/python tools/prepare_asr_diagnostics.py --output /tmp/asr-candidate-NEW --model-dir LOCAL_MODEL_DIR --native-library LOCAL_NATIVE_LIBRARY
```

依赖工作区现有模型/合成内容、JDK21、Android SDK API19/build-tools34.0.0、固定 JSON jar；工具不下载输入。
