# 离线底座与播放器生命周期修复交付

## 交付位置

工程：`/root/work/xiaobai-ai`。

构建产物：`releases/lifecycle-fix-20261109/`。
测试与签名原始日志：`releases/lifecycle-fix-validation/`。
改动前相关文件备份：`releases/lifecycle-fix-baseline/`。

## 修复内容

- `CoreService`：STARTED 后清除启动等待标记；暂停回复经过回声冷却后恢复麦克风；重复 STARTED 保持暂停状态。
- `CoreState/CoreController`：输出终态只消费一次，完成后迟到的 prepared、失败与重复完成保持静默。
- `CoreService`：销毁时先发送 STOP，再关闭模块会话；断连时释放 WakeLock、停止采集并使旧识别结果失效。
- `CoreService`：duck 任务绑定输出代次；执行器拒收与销毁竞态清除解码占用和 PCM；原生识别返回 null 按空结果处理。
- `MicCapture`：快速停启等待旧录音线程释放后再启动新线程，避免同时占用录音设备；抑制采集时解除已有 duck。
- 本地音乐/故事按指定曲目更新下一项游标。工作区同期口语路由与天气模块变更予以保留；最终测试覆盖了合并后的状态。
- `PlayerService`：10 秒准备超时；启动/暂停异常执行清理；reset 异常后仍执行 release；销毁后直接播放保持静默；重复 prepared 保持暂停。
- `PlayerService + OfflineTts`：异步错误与超时播一次本地失败提示；同步错误避免双播；取消、替换和迟到回调保持静默；旧响应的选定表情保留。
- `LocalPlaybackEngine`：重复 prepared 与已取消超时不影响当前播放；release 异常不打断状态清理。
- 构建脚本增加 `javac -parameters`：最小匿名类样例复现 JDK21 与 D8 8.2 对未命名合成参数的兼容问题，该选项解决转换失败。播放器脚本支持 `XIAOBAI_BUILD_DIR`，独立输出目录须为新路径。
- 天气打包回归从实际缓存提取温湿度断言，消除旧缓存数值写死导致的失败。

## 回归结果

| 测试入口 | 项数 | 结果 |
|---|---:|---|
| `tests/` | 279 | 全通过 |
| `offline-core/tests/`，开启真实 APK 构建 | 35 | 全通过 |
| `module-api/tests/`，开启真实 APK 构建 | 9 | 全通过 |
| 合计 | **323** | 全通过，无跳过 |

新增的 **26 项**生命周期测试已包含在 279 项中，不重复计数。
入口：`tests/test_production_lifecycle.py`。
Java 驱动：`tests/java/lifecycle/CoreLifecycleHarness.java`、`PlayerLifecycleHarness.java`。

测试直接向 javac 传入生产 Java 文件路径，不复制生产方法、不替换生产源码。Android 时钟、主线程队列、MediaPlayer、AudioRecord、Binder 传输及厂商 JNI 接口使用显式替身；状态机、控制器、底座服务、播放器服务、OfflineTts 包装和播放适配器执行真实代码。定时任务通过可控队列推进，录音竞态通过 latch 控制。

同一组回归对改动前相关源码运行：26 项中 22 项失败、4 项通过；当前代码 26 项全部通过。原始结果保留在 `baseline-regression.log`，用于证明新增测试确实能发现这些缺口，而非仅检查源码字符串。

## 构建与复验命令

环境：OpenJDK 21.0.13、Android SDK platform 19、build-tools 34.0.0、Python 3.13；完整 Python 主测试使用 `/opt/xiaobai-venv/bin/python`。

```sh
cd /root/work/xiaobai-ai
/opt/xiaobai-venv/bin/python -m unittest discover -s tests -p 'test*.py' -q
XIAOBAI_TEST_APK=1 python -m unittest discover -s offline-core/tests -v
XIAOBAI_TEST_APK=1 python -m unittest discover -s module-api/tests -v

# 每次使用新的输出目录；模型和 ARM 原生库为已有构建输入。
MODEL_DIR=/root/.hermes/cache/scratch/xiaobai-offline-core-api19-20261109-143323/models/sherpa-ncnn-streaming-zipformer-zh-14M-2023-02-23
NATIVE_LIBRARY=/root/.hermes/cache/scratch/xiaobai-offline-core-api19-20261109-143323/native-api19/lib/libxiaobai_asr.so
OUT="$PWD/releases/lifecycle-rebuild-$(date +%Y%m%d-%H%M%S)"
python offline-core/build.py --model-dir "$MODEL_DIR" --native-library "$NATIVE_LIBRARY" --output "$OUT/core"
python module-api/build_provider.py --provider audio --output "$OUT/audio"
python module-api/build_provider.py --provider hardware --output "$OUT/hardware"
XIAOBAI_BUILD_DIR="$OUT/legacy-player" bash player/build.sh
```

## 产物校验与范围

四个 APK 均已实际构建，API19 v1 签名与 DEX035 核验通过，签名者一致。底座和模块的源文件哈希已与构建输入快照核对。产物 SHA-256、大小、签名摘要见 `releases/lifecycle-fix-20261109/delivery-receipt.json`。

- 模块部署组合：`core/xiaobai-offline-core.apk`、`audio/xiaobai-local-audio.apk`、`hardware/xiaobai-local-hardware.apk`。
- 传统播放器候选：`legacy-player/xiaobai-player.apk`。它与 audio 模块使用相同包名 `com.xiaobai.player`，两者选择其一；不要把传统播放器当作模块组合的第四个组件安装。
- 原 `player/build/` 与历史 APK 未覆盖。
- 本轮未做 ADB 安装、机器人重启、物理录音/发声/屏幕/电机验收；生产 Java 主机回归不等同于设备实测。
- 此交付覆盖上述生命周期与构建问题，并非历史全部功能缺口的完成声明。原生识别库沿用已有 ARM 构建输入，本轮验证其打包与摘要，不宣称重新编译原生引擎。
