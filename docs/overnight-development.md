# 今晚自主开发与真机交付

用户最新指示：晚上自行开发，普通修复/替换/测试无需追加询问；遵循现有标准，所有功能需要上机测试。

## 项目与边界
- 根目录 `/root/work/xiaobai-ai`，无 git；保留快照，勿重置/覆盖既有改动。
- 唯一机器人：`adb -s 192.168.124.47:5555`，Android API19，ARMv7。
- 当前架构：离线语音核心 + 本地音频APK + 本地硬件/屏显APK + 可选联网天气APK。核心/音频维持无 INTERNET 权限。不恢复旧host音频上传链路。
- 不改变头部校准/保护/运动状态，不自动开启电机。此次重点是语音、音乐、故事、多天天气；无需固件/分区改动。
- 所有安装先备份APK和静止私有数据，核对同签名、设备侧返回码、已安装文件hash；不卸载绕过安装错误。
- 区分主机回归、真机文字注入、真机文件ASR、实际麦克风与人耳听感。不得以finished或TTS完成冒充所有层通过。
- 低内存主机约4GiB：串行构建/回归，不加载大型ASR模型，不大量并行编译。

## 当前产物/位置（以文件实况为准）
- 新音频：`releases/voice-weather-final/audio/`；新硬件：`releases/voice-weather-final/hardware/`，均已构建未安装。
- 天气旧候选：`releases/weather-20261109-candidate-2/`；`weather-module/HANDOFF.md`记录接口。后续weather模块有独立复验，构建前核对输入一致性。
- 核心天气接线正在由当前会话子任务完成，写CoreService/Controller/LocalRouter/Decision及专项测试。其他生命周期与天气复验子任务已结束，结果可能写在releases或tests中。
- `device/tests/release_modules.py --release RELEASE --install APK...`：四模块同签名部署，自动备份/读回。adb pull使用-Z及300秒超时。另有不带--install的临时live备份模式。
- `releases/voice-weather-final/backup-20261109-214619/journal.json`：三个已安装应用的live备份。安装仍需脚本重新静止备份。
- `device/tests/build.py --core CORE_BUILD_DIR --output NEW_DIR`：真实核心同签名instrumentation；`DeviceAcceptance`已补音乐/故事控制与事件断言、支持command/expect/expect2/wait_ms、pcm文件输入。
- `device/tests/generate_final_asr.py`：合成语句，不是现场人声；`releases/voice-weather-final/synthetic-asr.json`有7项真机JNI结果。
- 小星星曾被识别为“小心下”；不要硬映射模糊音，报告误识。播放音乐正常；两只老虎出现“播播放”，七天出现“七天天天气”，核心接线任务正在加有界口语规范。
- 原始恢复脚本仍启动旧PlayerService，当前CoreBootReceiver在用户启用监听后自行开机启动；需要验证服务恢复和监听持久状态，别轻率改系统启动脚本。

## 继续顺序
1. 读取最新交付和测试文件，核对是否有活动开发者，避免并行编辑/安装。当前会话写`releases/voice-weather-final/active-owner.json`租约；未到expires_at时，不做任何共享写/设备操作，本次调度只记录跳过。
2. 核心接线合入后：主测试、offline-core/tests、module-api/tests、weather-module/tests串行跑，APK构建测试可设`XIAOBAI_TEST_APK=1`。保留全部失败日志，修复回归，不简单删断言。
3. 最终源码冻结重建四模块、instrumentation。核心命令参照weather-module/HANDOFF.md；模型可用releases/local-modules-20261109-201749-candidate-2/core/assets/models；native库路径见同HANDOFF。
4. 安装并核对4个包路径/hash、服务/PID，运行instrumentation带断言：音乐、暂停/继续、下一首/上一首、停止、5种故事；天气明天/后天/3天/7天、城市日期来源、七天分段/长度限制、失败取消与下一轮。
5. 文件ASR经真正CoreService到播放器链路，注明合成人声；实机麦克风开启/稳定性/自回声检查。若没有现场人声，不捏造通过；留下精确待测项。谨慎少量短音频，结束停止播放，保留可用本地监听。
6. 检查音量/屏显/报时电量等现有承诺功能逐项上机；纯软件读回不等于实测响度。冷启动/断网/重连长稳可在应用范围内验证，有破坏风险时保留待测并报告。
7. 结果写`releases/voice-weather-final/OVERNIGHT-REPORT.md`，逐项通过/失败/待测及证据；最后给用户简洁中文报告。

不以计划/模拟数据/过期文档标成已部署。已有交付通过后不要反复重装；剩余缺口一次解决一项，全部自动化可验证项通过后结束本夜任务。
