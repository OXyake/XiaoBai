# 离线核心 ASR 采集饥饿：主机修复记录

## 根因

`CoreService.suppressMic()` 原先把 `decoding` 当作回声抑制条件，导致 `MicCapture` 在解码期间持续重置 VAD、丢弃新帧；`segment()` 的忙标志 CAS 又会清零并丢弃此时完成的新语音段。只删除前一个条件仍会丢段。

## 生产修改

- `CoreService.java`：解码忙状态不再关闭采集/VAD。未就绪、监听关闭、音频模块断连、回复音频及 250ms 回声冷却的门控保留。
- 保留单线程 native 解码，以一个在途任务（含等待主线程消费的结果）和一个最新待处理段限制积压。新的完整段替换旧待处理段，替换时立即清零 PCM。
- 有待处理段时优先处理最新段，忽略被其替代的旧识别结果，避免旧结果推进 controller revision 后把新段误判为过期。**这是最新完整语音段优先，不是逐句无损转写队列。**
- `PcmVad.java`：仅将既有 96000 样本容量提取为包内常量，供入口校验复用。本修复未调整能量、最短语音或尾静音阈值。
- 待处理及在途输入各至多 96000 个 short，合计 PCM 内容上限 384000 字节，不含 VAD、JNI 内部与临时输入分配。
- 停止、关闭监听、断连和销毁通过既有 controller 取消链清零待处理 PCM。worker 开始解码前、主线程交接时均检查 revision/就绪状态；旧结果仍由 controller revision 拦截。
- native 正在读取的 PCM 由 worker 在 finally 中清零，停止流程不并发改写它；native close 继续在同一 worker 上排队。
- 结果入主队列与销毁移除回调使用同一服务锁，销毁显式释放忙标志。空结果、RuntimeException、LinkageError、任务拒收均覆盖清理与后续交接。
- 交接待处理段时保持媒体 duck；流程空闲后释放。

## 定向回归

入口：`tests/test_asr_capture.py`。
Java harness：`tests/java/asr-capture/AsrCaptureHarness.java`。

直接编译生产 `CoreService`、`MicCapture`、`PcmVad`、controller/state/router；Android、JNI、模块 IPC 为主机替身。使用 latch 阻塞首段 native 解码，并把第二段合成 PCM 送入生产采集循环，验证读帧推进、实际分段、保留第二段内容、单 native 调用和最新结果路由。

16 项覆盖：真实采集链路、64 次待处理替换、主线程完成回调延迟、回声门控、停止/关闭/断连/销毁、worker 执行前失效、异常/链接错误/空结果、交接拒收、PCM 容量、完成回调已入队时销毁、停止后新段。

## 主机验证结果

| 范围 | 结果 |
| --- | --- |
| 新增定向回归 | 16 通过 |
| 定向回归重复运行 | 10 轮、160 次执行通过；不计为新增用例 |
| 现有生产生命周期 | 44 通过 |
| offline-core 测试发现 | 83 项：79 通过、4 项 opt-in APK 构建跳过 |
| Android API19 生产编译 | 通过；包含于 offline-core 测试 |
| 原 CoreService 反证 | 同一采集测试在“解码期间保持采集门控开放”断言失败 |
| 4 个独立变异反证 | 全部捕获：重新以解码关闭采集、忙时丢段、先路由旧结果、销毁遗留忙标志 |

复现命令（仓库根目录）：

```sh
python -m unittest discover -s tests -p test_asr_capture.py -v
python -m unittest discover -s tests -p test_production_lifecycle.py -v
python -m unittest discover -s offline-core/tests -v
```

重复运行、变异断言及输入文件 SHA-256 收据：`docs/evidence/asr-capture-host-verification.json`。

仅主机验证；未运行设备连接、安装、采集或控制命令。未执行真实 native ASR、真实麦克风声学验收或 APK 部署；不据此声明设备识别率和端到端延迟。
