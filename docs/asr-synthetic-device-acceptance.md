# 当前核心：修复验收工具后的设备文件验证

## 已核实

- 核心版本 `dc46e5f54333…`，本轮保持五个生产 APK 原样；修复后的测试 APK `8cf3cbfa98f3…` 已核验源码/核心冻结输入、签名、备份、安装与安装文件读回。
- 父代理独立复跑验收专项 **92/92**；子代理报告的177项属于更大主机范围，不与92相加。
- 两项合成语音均通过真实生产VAD、JNI ASR、控制器和独立音频模块 STARTED 事件，**2/2例、每例3断言**。运行时隔离环境麦克风，不是房间人声样本。

| 合成输入 | VAD段数/样本数 | ASR_QUEUE elapsed_ms | VAD事件→音频STARTED |
|---|---:|---:|---:|
| 唤醒短句 | 1 / 22528 | 2536 | 2570ms |
| 公子小哥，播放音乐 | 1 / 35840 | 3471 | 3503ms |

唤醒回复观察到播放完成；音乐选择“小星星”并启动，测试清理时停止，未验完整曲目或人耳。上述时间不含真人发声、采集与等待VAD的时间，也不是总体p95；样本时长不同，未作旧新版同输入性能对照，不能据此宣称ASR已加速。

## 恢复与待解决

08:46读回：前台核心PID14030，enabled=true，真实输入轨位置2434944→2632704，五个生产APK哈希再次一致；两个远端合成WAV临时文件核对hash后移除，主机保留原样本。未操作电机、混音器增益、天气probe或网络配置。

恢复真实麦克风后，ASR_QUEUE仍有9244–9346ms识别任务。输入未标注，现有计数缺乏样本数、排队时间及音频统计，不判定一定是噪声或CPU故障。下一步增加限频、仅聚合数值的本地诊断，不保存/上传环境PCM或转录，也不先改识别阈值。

真人唤醒、实体按键、人耳与冷启动仍待验。文件输入证明软件链路，不提升为这些体验验收。

## 证据

相对 `releases/asr-device-candidate-20261110/`：
- `acceptance-parent-test.log`、`acceptance-install.json`
- `wake-vad-device-1.txt`、`music-vad-device-1.txt`及各自commands.json
- `post-fixture-metrics.log`（只提取ASR_QUEUE等指标，不保留转录）
- `synthetic-device-acceptance-summary.json`（程序核对两例、延迟与结果hash）
- `post-acceptance-restoration.json`、`device-delivery-current.json`
