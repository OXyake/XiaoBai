# pcm_vad 分帧门限：诊断与改造计划

状态：**只出计划，不动手**（owner 2026-12-03 指示：等他在机器人旁边做真人验收再动手）。
基线：`offline-core/tests/test_pcm_vad_wav.py` 2 条失败，其余全绿。

## 1. 实测现象

两条失败都出自短 TTS 语料 `next`（单音节、约 160ms 有声）：

| 用例 | 读块 | 输入采样 | 候选 end | voiced_before_end | 阈值 | 差 |
|---|---|---|---|---|---|---|
| `test_all_seven_pinned_tts_emit_one_complete_segment_with_bounded_delay` | 137 定长 | 27264 | 13761 | **2553** | 2560 | −7 |
| `test_short_tts_with_leading_silence_and_partial_reads` | 137/512/79/320 混合 | 48384 | 18864 | **2495** | 2560 | −65 |

结果是 `segments: []` —— 一段都没有吐出来，等于这句话被整段丢弃（不是截断，是完全没有）。

## 2. 根因（已读 `offline-core/src/com/xiaobai/core/PcmVad.java`）

- `voiced` 是**逐采样**累加（`PcmVad.java:82`），不存在帧对齐丢样，所以不是"少算了几帧"。
- 真正的变量是 `stop` 阈值：`PcmVad.java:79-81`
  `stop = max(min(noise*1.25, 1900), min(peak*.35, 1900), 1500)`，
  而 `peak` 每**读块**才更新一次（`PcmVad.java:73`）。
- 于是同一段 wav，读块 137 时 `stop` 跟得紧、计入 2553；读块 512 时 `peak` 滞后、`stop` 抬高，只剩 2495 计入。
- `MIN_VOICED_SAMPLES = 2560` 是硬闸门（`PcmVad.java:11`、`:99`），差 0.4ms 与 4ms 都被判成"没有人说话"。

**结论：判据对读块大小敏感（chunk-size dependent）。** 这不是音频太短，是同一个声音按不同切法会算出不同的有声长度。

## 3. 三个方案

**A（推荐）让计数与读块解耦**
`voiced` 改用固定绝对下限统计（与 `stop` 的最终下限 1500 对齐），不再用随 `peak` 浮动的 `stop`；`MIN_VOICED_SAMPLES=2560` 保持不变。
- 效果：同一段 wav 任意切块得到同一计数，两条失败自然消除，且不放松对真噪的拒绝。
- 风险：计数会略变大 → 需要跑"咔哒/轻敲/关门"负例确认不误触发。
- 改动面：`PcmVad.java` 一处（计数用阈值），产品行为只在边界处变化。

**B 只降阈值**
`MIN_VOICED_SAMPLES` 2560 → 2400（150ms）。
- 最小改动，两条都过（2400 < 2495）。
- 但 `stop` 仍是自适应的，chunk 敏感性还在，只是余量变大；同时整体灵敏度上升，咔哒声更容易混进来。**治标。**

**C 不动产品，改测试**
把这两条期望改成"无 segment"。
- 代价：真机上单音节口令（"停"、"好"、"嗯"）会被静默丢弃，与"要保证现有功能可用性"冲突。**不采用。**

## 4. 验证协议（host 侧，动手后必须全过）

1. `python3 -m unittest offline-core/tests/test_pcm_vad_wav.py` —— 全绿（含 7 条 pinned TTS、partial reads、click/noise 负例）。
2. `python3 tools/check_pcm_vad_mutations.py` —— 变异测试仍能把改坏的实现抓出来。
3. 打印 7 条 pinned TTS 的 `voiced_before_end` 分布 + 负例（静音、咔哒）的计数，确认新阈值落在两者之间的安全区（要求负例上界 < 正例下界 − 1 帧）。
4. 硬闸门 `tests/test_production_lifecycle.py`（44）、`tests/test_player_lifecycle.py`（8）仍绿。
5. `tools/fixloop/guard.py check` 无回归（先 `snapshot`，rc=2 就 `restore`）。

## 5. 设备侧验收（等 owner 在机器人旁边）

- 单音节口令 1m / 2m / 3m 各 5 次（"停"、"好"、"再说"），要求 **10/10 进**、无吞句。
- 说话中间停 1 秒不截断（保持 SPEECH_TRAIL 行为）。
- 空闲 60 秒不误触发（面板/日志 `segments` 不增）。
- 背景放音乐时说话，仍能进。
- 证据：`adb logcat -d` 中 VAD 段计数 + `/cgi-bin/api?action=status` 快照，见 `docs/acceptance-runbook-20261203.md`。

## 6. 顺序

A 方案 → host 全绿 → 打包 → **等 owner 到场** → 设备侧短口令验收 → 通过后转 `done`，否则 `restore` 快照。
