# PcmVad 短语音吞样本：主机复现与修复

## 结论与范围

生产 `offline-core/src/com/xiaobai/core/PcmVad.java` 已最小修复。实际编译、执行该 Java 类，以真实 TTS 合成 WAV 作为输入，落盘实际返回的分段 WAV；未使用替代 VAD 或伪造 ASR 结果。

本次复用并固定已有的 7 个 Edge TTS 合成 WAV（`zh-CN-YunxiNeural`，16kHz、16bit、单声道），逐一核对原始 SHA-256。没有重新调用在线合成服务，也没有录制现场人声。负控与边界信号由测试现场写成真实 WAV 后再经 Java WAV 读取器输入生产实现。

全部操作在主机；未连接设备，未运行 ADB、部署、重启、录音、播放或硬件控制。未启用 APK 构建。

## 根因与最小修改

旧实现结束候选段时要求 `voiced >= 8000`：16kHz 下等于 **500ms 的高于 stop 门槛的有声样本**，并非 WAV 总时长，也不包含预录或尾部静音。短命令中的清辅音、弱音和停顿不累计进 `voiced`。真实候选段已经触发 `talking`，最后却在该门槛被丢弃。

修改为命名常量 `MIN_VOICED_SAMPLES = 2560`，即 **160ms 有声样本**。3200 样本（200ms）的候选门槛对混合短读帧下“下一首”的 3168 个有声样本仍过高；160ms 留出余量，并以精确 140/160ms 边界和 32/96/128ms 脉冲负控约束行为。

保留：
- 原有普通/媒体触发阈值、stop/peak/噪声估计；
- 5 次调用 warmup、4 帧 pre-roll、逐帧 DC 去除；
- 长短句尾静音规则、最大段长、reset 和参数校验；
- 仅有声样本参与最短时长判断，预录和尾静音不计数。

生产差异仅新增常量和说明，并替换最终放行条件。详见 `releases/pcm-vad-short-host-fix/PcmVad.patch`。

## 同一批 WAV 的前后结果

按实际麦克风调用形式，每帧 512 个样本，`media=false`：

| 合成文本 | 结束前有声样本 | 修复前输出段数 | 修复后输出段数 | 修复后各段样本数 |
|---|---:|---:|---:|---|
| 下一首 | 3584 | 0 | 1 | 12288 |
| 上一首 | 4096 | 0 | 1 | 11264 |
| 继续播放 | 5632 | 0 | 1 | 13824 |
| 公子小哥，播放音乐 | 6144 / 4608 | 0 | 2 | 14848 / 14336 |
| 公子小哥，播放两只老虎 | 6144 / 3584 / 3584 | 0 | 3 | 15360 / 11776 / 9728 |
| 未来七天天气怎么样 | 7680 / 2560 | 0 | 2 | 17920 / 8704 |
| 明天天气怎么样 | 8704 | 1 | 1 | 19968 |

三个短命令均精确断言：只输出一段、逐样本等于原输入对应区间的 DC 校正 PCM、保留超过 90% 的原声能量。实际保留能量比例分别为 0.999996、0.999992、0.999999。

## 回归与反证

`offline-core/tests/test_pcm_vad_wav.py`：**14 项测试通过，包含 49 次实际 WAV 输入运行**。

- 7 个固定 TTS 文件，3 个短命令 PCM 完整性；
- 前置静音、256/320/137-512-79-320 混合短读、尾部不足一帧；未使用的缓冲区以大值填充，防止越过 `count` 读取；
- 静音、恒定 DC、低幅随机噪声、带 DC 的随机噪声；
- 单点 click、32/96/128ms 高幅短音，普通/媒体双模式合计 **16 次核心负控全部零输出**；
- 精确 140ms 不放行 / 160ms 放行，12 次间隔 click 不累计；
- 媒体模式仍保留更高触发门槛、warmup 瞬态丢弃、reset 清空旧段后接受新段；
- 两段独立短音各输出一次、长语音/DC 去除、持续高能量有界输出。

修复前的同版测试：14 个测试方法、23 个失败断言/子测试，负控保持通过；日志为 `red-final.log`。修复后为 `green.log`。最初探索性 `red.log` 留作诊断，正式前后比较采用 `red-final` 与 `green`。

`tools/check_pcm_vad_mutations.py` 在独立副本中执行四种变异，**4/4 均编译成功并因预期行为断言失败而被检出**：恢复 500ms、错误地把总段长作为有声时长、删除最短时长判断、降低媒体触发门槛。生产源码哈希在变异检查前后相同。

扩大主机回归：

| 套件 | 发现测试 | 通过 | 跳过 | 进程退出码 |
|---|---:|---:|---:|---:|
| offline-core | 80 | 76 | 4 | 0 |
| lifecycle | 52 | 52 | 0 | 0 |
| 合计 | 132 | 128 | 4 | — |

4 项跳过都是 opt-in APK 构建测试。现有严格汇总器将跳过也计为 `all_passed=false`，因此汇总器退出码是 1；两个 unittest 子进程均为 0。未为消除跳过而扩大任务到 APK 构建。扩大回归已包含上述 14 个 WAV 测试，勿重复相加。套件执行期间记录的源码哈希保持一致，API19 源码编译检查通过。

## 重跑

从项目根目录执行：

```sh
python3 -m unittest discover -s offline-core/tests -p test_pcm_vad_wav.py -v

# 保存修复后输入、真实输出 WAV 和每次运行 JSON；输出目录须为新路径。
XIAOBAI_PCM_VAD_EVIDENCE=/tmp/pcm-vad-green-new \
  python3 -m unittest discover -s offline-core/tests -p test_pcm_vad_wav.py -v

# 用保存的旧生产源码复现相同行为失败。
XIAOBAI_PCM_VAD_SOURCE="$PWD/releases/pcm-vad-short-host-fix/before/PcmVad.java" \
  python3 -m unittest discover -s offline-core/tests -p test_pcm_vad_wav.py -v

python3 tools/check_pcm_vad_mutations.py --output /tmp/pcm-vad-mutations-new

python3 tools/run_host_regression.py --suites offline-core lifecycle \
  --output /tmp/pcm-vad-host-new
```

依赖 Python 标准库与 JDK；固定 WAV 回归无需网络、Android SDK 或设备。扩大回归使用已有 Android SDK 与本地依赖。

## 证据、边界和工作区说明

证据根目录：`releases/pcm-vad-short-host-fix/`。

- `summary.json`：程序聚合的前后结果、负控、变异和套件统计。
- `red-final/`、`green/`：输入 WAV、真实输出 WAV、命令及结果 JSON；TTS 前后输入哈希一致。
- `mutations/results.json`：四个变异的编译与预期断言证据。
- `host-regression/results.json`、各套件日志和源码清单。
- `before/PcmVad.java`、`PcmVad.patch`、`final-source/`、`task-files-sha256.json`：旧源码、最小差异、最终任务文件快照和哈希。
- `scope-audit.json`：按任务开始时的同一组路径重新计算差异。

共享工作区在任务期间还有其他源码变化，包括输入模块、生命周期和主机 runner 文件；本任务未编辑或回滚这些变化。扩大回归验证的是当时共享工作区状态。本任务的生产源码修改仅为 `PcmVad.java`，新增内容仅为 VAD 主机测试、固定样本、变异检查脚本、文档和证据。工作区没有 Git 元数据，故使用明确文件快照和 SHA-256 而非提交号。

这是 **VAD 分段证据**，不是现场麦克风、ASR 识别准确率或设备时延验收。长合成句仍可能按现有尾静音规则分成多段；此次未调整分段停顿策略。160ms 以上的持续高能非语音仍可能被能量型 VAD 放行，有限负控不代表所有环境噪声零误报。warmup 和 DC/能量计算仍有帧边界依赖；测试覆盖列出的短读组合，不宣称任意分块完全等价。
