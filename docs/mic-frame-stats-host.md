# MicFrameStats：极小主机交付

> 最新设备更新：用户明确要求验证后分批加入机器人，已完成两批：QA825ad67f安装并通过设备本地TTS；随后QA+MIC_DIAG9c6fe253安装读回，PID5749前台、监听true、面部保持、两个一分钟纯数值窗口。五包hash核对，其余四包不变。仅真人试喊延后。最新记录：`releases/batched-device-20261110/device-delivery-current.json`。下方主机/候选未安装描述为此前历史。

## 范围

生产代码仅修改 `offline-core/src/com/xiaobai/core/MicCapture.java`，新增同目录 `MicFrameStats.java`。录音参数、生命周期、门控优先级、VAD、ASR、模型、增益、界面与语音输出保持原有逻辑。新增输出仅为每 60 秒至多一次的本地 `XiaobaiCore / MIC_DIAG` 数值聚合。

审查差异：`releases/mic-frame-stats-host/production.diff`。

## 口径

统计在 read 返回且 capture token 仍有效后、epoch 清零及 suppress 判断前读取 `frame[0:n]`；停机失效 read 不计入。只读输入，零 PCM 引用/副本留存；状态全为 primitive，无文件、网络、文本或转录。每帧一趟扫描，无逐帧分配；字符串仅在限频窗口到期生成。

| 字段 | 定义 |
|---|---|
| `window_ms` | 本对象上次输出至本次输出的单调时钟间隔；首窗从构造时起，可含停机间隔 |
| `reads` | 有效 token 下返回的 read 次数，包含零/负返回 |
| `frames` | 正样本数且边界有效的 read 次数 |
| `samples` | 本窗实际参与幅度统计的样本数，含后续 suppress/epoch 丢弃的正数 read |
| `read_errors` | 零/负返回；helper 也防护 null/超数组长度 |
| `suppressed_frames` | 原 suppress 分支实际执行次数，不含先被 epoch 分支截走的帧 |
| `epoch_drop_reads` | 原 post-read epoch 分支实际执行次数，可与 read_errors 重叠；不是 epoch 编号或变更总数 |
| `dc` | 所有测量样本的有符号均值，原始 PCM 单位 |
| `raw_rms` | `sqrt(sum(x*x)/samples)`，包含 DC |
| `ac_rms` | `sqrt(sum_read(sum(x*x)-sum(x)^2/n)/samples)`；每个 read 精确均值去 DC，不模拟 VAD 的整数截断/钳位 |
| `raw_peak` | 原始绝对峰值，`-32768` 的绝对值为 `32768` |
| `rail_ratio` | 恰等于 `-32768` 或 `32767` 的样本数 / samples，范围 0–1；不是近轨比例 |

均值、能量、比例均按样本加权，不是帧均值的平均。空窗幅度字段为零；各窗独立，不是累计快照。

计数饱和上限 `cap=1000000000`；每窗只测量前 cap 个样本，分母及 rails 同步截断，长整数平方和最大约 1.074e18，小于 long 上限。正常 16 kHz / 60 秒窗口约 96 万样本。

## 限频与行为隔离

- 仅在现有 capture 循环各分支末尾 poll；无新线程、定时器或 stop 强制输出。
- 同一个 MicCapture 对象跨 recorder session/stop-start 保留限频状态；到期输出后清空数值窗，延迟 poll 不补发历史窗。
- helper 不访问 listener、VAD 或 epoch 标识。原 captureEpoch/suppress/media 调用次数与顺序保留。
- 格式化/日志的 RuntimeException 就地吞掉，不进入原 micStatus(false)/重启处理；失败尝试也消耗当前窗口。
- 这是数值观察，不是设备性能或真人唤醒修复结论。

## 针对性主机验证

命令（仓库根目录）：

```sh
python -B offline-core/tests/test_mic_frame_stats.py
```

最终结果：**9 tests / OK，3.639 秒，零跳过**。主机临时目录只编译三个相关生产 Java 文件及 Android 边界替身（`javac --release 8`），清理临时产物，无 APK/DEX/签名/设备操作。

覆盖：静音、DC、分数均值、变长读样本加权、污染后缀、输入不变/无引用、双极触轨与全量 full-scale 平方和、计数分母/交叠、计数饱和、60 秒精确边界/回退时钟/延迟不补发/窗口归零。

会话对照：测试精确逆除本次诊断差异，并核对修改前 MicCapture SHA-256 `e433e58d567d244e30b1e397904341b6f7e326e9bb0efe2b28341b5ade022738`，将此基线与候选分别编译；运行真实 MicCapture session 与真实 PcmVad，对比 epoch/普通 listener/日志异常三种轨迹。比较录音创建/参数/read/stop/release、listener 调用顺序、duck、两段输出 PCM SHA-256、样本数、epoch、endedAt、read error sleep 与十次错误处理；轨迹完全一致。另核对跨 session 的日志间距、清零前原始数值及短帧计量。

子任务交付时未扩跑其他主机套件、未做 APK 构建或设备验证。

## 父代理复核与主机集成

已核对两生产文件SHA-256，复跑专属9项通过；通用生命周期和验收编译入口已补入MicFrameStats及所需Log边界替身，原行为断言保留。随后依次通过生命周期44项、ASR采集16项、验收输入78项、清理8项、生产验收链6项，共152项；与专属测试合计161项。证据：`releases/mic-frame-stats-host/parent-review.json`及`parent-integration/summary.json`。

仍仅主机验证，无设备安装/播音/增益修改。幅度统计含被suppress的采集帧，因此与环境噪声区分还需结合门控计数；当前统计不按语段关联，也不用于断言削顶是唤醒失败根因。设备计算开销及真人效果继续待验。
