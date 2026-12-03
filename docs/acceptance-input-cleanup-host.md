# 设备验收 instrumentation 输入/清理修复（仅主机交付）

## 交付状态

- 工作目录：`/root/work/xiaobai-ai`。
- 本轮仅执行主机文件处理、Java/Python 测试、Android SDK 编译/打包/签名校验。
- 未连接、查询、安装、启动或操作设备。未运行部署或设备验收命令。
- 生产 `CoreService`、`MicCapture`、`PcmVad` 与模块源码保持原样；旧发布目录保留。
- 新 APK：`releases/asr-device-candidate-20261110/acceptance-fixed/device-acceptance.apk`。
- SHA-256：`8cf3cbfa98f3db92446bef2415b689d20fa823d070d019209870385d206ac9ca`。
- API 19 / DEX 035 / v1、v2 签名 / zipalign 校验通过；`receipt.json` 中 `installed=false`。

## 修复内容

1. **输入先校验**：参数类型、空白值、布尔值、等待时间格式及参数组合在启动服务之前验证。`pcm` 可独立选择文件模式，兼容历史 `command=PCM-fixture`。`wait_ms` 仍钳制在 1000–60000 ms，格式错误直接作为失败结果。
2. **完整 WAV 验证**：校验 RIFF/WAVE、容器精确长度、无符号 chunk 长度、chunk 尾部/奇数 padding、fmt/data 唯一性与顺序。仅接受 PCM16、单声道、16000 Hz、32000 byte/s、block align=2；支持标准 16 字节 fmt 和 cbSize=0 的 18 字节 fmt。支持额外元数据 chunk，但仍验证 data 后的全部结构。data 须非空、偶数字节且至多 `PcmVad.MAX_SAMPLES`（96000 样本）。文件总大小上限保持 256044 字节。
3. **VAD 证据**：先清当前事件，再执行 VAD；`FILE_VAD segments=1` 同时保留在总证据与当前断言窗口。静音或多段结果失败，保持生产分段逻辑，不拼接段。
4. **文件输入隔离**：通过正常 `setListening(false)` 停采集并建立 epoch 边界；在 instrumentation 线程有界等待原采集线程退出。临时替换为无 recorder/worker 的停驻 `MicCapture`，再经正常监听、echo、epoch、时间戳和 `segment(samples, epoch, endedAt)` 门控注入。清理恢复原 capture 对象与监听设置。
5. **天气覆盖完整恢复**：覆盖前快照 city/timezone/latitude/longitude 的存在性和值。指定城市时移除旧坐标，避免新城市配旧坐标。退出时精确恢复原键或删除原不存在键，保留无关键；验证 commit 与读回结果。恢复支持 SharedPreferences 的标准值类型。
6. **逐项清理与故障记录**：停播、capture 恢复、监听恢复、天气恢复、observer 释放和 unbind 分别尝试，聚合清理错误且保留首个执行失败。断连仍保留原 observer 所有者供清理；绑定失败即时返回。主线程 Runnable 内捕获故障并回传 instrumentation 线程，避免异常逃逸造成主线程退出/等待悬挂。仅整体成功输出 `execution=finished`。
7. **PCM 所有权**：文件字节、VAD 输入/临时帧、丢弃段与尚未移交的 PCM 在退出路径清零。成功交给生产 CoreService 后清除 instrumentation 引用，交由生产 worker 清零，避免清理线程把仍在解码的输入提前改成全零。

## 隔离适配的兼容边界

文件模式的 capture 适配仅存在于验收 APK，通过反射访问冻结核心的 `CoreService.mic` 与 `MicCapture.thread`。停驻对象使用从未启动的线程哨兵阻止 recorder 启动；没有修改 `enabled`、epoch 或生产 admission 方法。原采集线程退出期限为 3 秒，echo/gate 等待期限为 5 秒，失败则进入清理并报告失败。

此适配依赖冻结核心的私有字段和 `MicCapture.launch()` 语义，属于有意的测试工具耦合。升级核心后应重跑专属生产源码联测、核对字段及构建回执，不将其当作长期模块 API。

## 主机验证

| 测试组 | 通过项数 |
| --- | ---: |
| 验收专项：既有清理 8 + 新输入/故障 78 + 生产源码联测 6 | 92 |
| ASR capture/timing | 36 |
| 生产生命周期 | 44 |
| runner fail-fast（subprocess mock） | 3 |
| API19 源码/清单边界 | 2 |
| **去重合计** | **177** |

另对 6 项生产联测额外重复两轮，均通过，未叠加到 177。保存的旧验收源码在 7 项选定输入/天气回归中全部失败，新版全部通过。

专属联测执行真实 `DeviceAcceptance`、`CoreService`、`MicCapture`、`PcmVad`，只替换 Android、JNI、IPC 边界；覆盖录音器在文件解码时为零、原监听开/关恢复、禁用/echo/旧 epoch 拦截、在途 worker PCM 所有权。故障测试另用 service double 注入 stop/restore/observer/unbind/commit/主线程异常等。

主机测试不等于设备 Binder/JNI/麦克风、人耳或冷启动通过；这些均未在本轮执行。监听偏好恢复也不作为 instrumentation 退出后设备服务持续存活的证据。

## 证据与复现

- 回归汇总/输入哈希：`releases/acceptance-input-cleanup-host/verification.json`
- 各组日志、修改前快照：`releases/acceptance-input-cleanup-host/`
- 构建回执、冻结输入副本、签名/清单：`releases/asr-device-candidate-20261110/acceptance-fixed/`
- 新源码与测试修改见同目录交付包 `source-and-evidence.tar.gz`；原目录无 Git 元数据，因此提供独立 `changes.patch`。

在项目根目录进行主机复测：

```sh
python3 -m unittest discover -s tests -p 'test_device_acceptance*.py' -v
python3 -m unittest discover -s tests -p 'test_asr_*.py' -v
python3 -m unittest discover -s tests -p test_production_lifecycle.py -v
python3 -m unittest discover -s tests -p test_acceptance_runner_failfast.py -v
python3 -m unittest discover -s offline-core/tests -p test_android_contract.py -v
python3 device/tests/build.py \
  --core releases/asr-device-candidate-20261110/core \
  --output releases/acceptance-rebuild-NEW
```

构建输出目录应为新目录。保留旧 APK 和本次回执用于比对；本交付不附设备执行步骤。
