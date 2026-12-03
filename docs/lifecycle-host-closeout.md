# 生命周期主机回归收尾

## 最终结果

最终证据目录：`releases/lifecycle-host-closeout/verified/`。

| 测试入口 | 实际运行 | 通过 | 跳过 | 进程退出码 |
|---|---:|---:|---:|---:|
| tests/ | 286 | 286 | 0 | 0 |
| offline-core/tests/ | 58 | 58 | 0 | 0 |
| module-api/tests/ | 9 | 9 | 0 | 0 |
| weather-module/tests/ | 48 | 48 | 0 | 0 |
| 合计 | **401** | **401** | **0** | **0** |

`XIAOBAI_TEST_APK=1` 已开启。`verified/results.json` 保存实际命令、Python/JDK 版本、逐项结果、耗时及日志 SHA-256；逐项清单数量与 unittest 总数一致。最终运行前后以及交付打包时再次核验的源码/测试/JAR 指纹一致，`all_passed=true`、`source_unchanged=true`。

生命周期定向共有 **41 项**：原播放器生命周期 8 项，加生产 Java 生命周期 33 项；本轮新增 **7 项**，已计入主测试 286 项，定向复跑不重复加总。其余测试数量增长来自同期天气/路由整合，不计为本轮新增生命周期测试。

## 本轮修改

仅修改测试与工具，未编辑生产 Java、天气接线或 `test_local_router.py`。

- `tests/java/lifecycle/CoreLifecycleHarness.java`：从反射调用旧版 `AudioEvents(CoreService)` 调整为执行生产 `connectModules()`，由生产代码创建带正确 epoch 的监听器。保留生产签名 `AudioEvents(CoreService,int)`。
- `tests/test_production_lifecycle.py`：注册 7 个新场景，添加天气传输边界替身，对齐新依赖；编译和执行均使用已有、固定摘要的 Android JSON JAR，移除继承的简化 JSONObject 替身；补齐 `SharedPreferences.contains()`。加入类级 cleanup，编译失败也清理临时目录。
- `tools/run_host_regression.py`：隔离运行各测试入口，持久化原始日志、逐项清单、源文件/JAR 指纹和退出码；源码变化、跳过、清单数量不符或测试失败均不标记全通过。
- `tools/check_lifecycle_mutations.py`：仅在临时源码副本上移除保护，要求目标测试因指定 Java 行为断言失败，编译/初始化错误不算检测成功。

## 新增 7 项回归

| 场景 | 验证内容 |
|---|---|
| core-stale-connected | 旧连接通知不恢复 ready、不重置重试预算；当前连接正控正常 |
| core-stale-event | 相同输出 token 下旧连接的开始/失败/拒绝/完成事件不影响新输出；当前事件仍生效 |
| core-stale-loss | 已排队的旧连接断连任务不停止新会话、不释放新 WakeLock、不调度重连；当前断连正控正常 |
| core-reconnect-backoff | 1/2/4/8/16 秒退避、重复断连去重、最多 5 次重试、旧音频与硬件会话关闭 |
| core-reconnect-success | 成功连接重置预算；保持用户关闭监听的设置；后续重试重新从 1 秒开始 |
| core-reconnect-destroy | 销毁取消重连；已出队任务及迟到通知不再建立连接、不占麦克风或 WakeLock |
| core-connected-capabilities | PLAY/SPEAK 能力必须同时具备；通知保持监听设置 |

## 失败复现与负向证据

1. `before/main.log`：原主测试 279 项，10 项失败，均因旧 `AudioEvents(CoreService)` 构造器反射初始化；底座/模块/天气当时全部通过。
2. `integrated-focused/lifecycle.log`：天气接线落盘后暴露 `SharedPreferences.contains(String)` 替身缺失，随后补齐。
3. `integrated-pass/lifecycle.log`：新接线依赖对齐后，41 项定向通过，源码稳定。
4. `integrated-mutations/results.json` 与 9 份原始日志：移除连接 epoch、重试预算、退避、去重、预算重置、销毁保护及能力组合检查后，9/9 被目标行为断言检出；生产源码保持原样。这 9 次是预期失败的负向验证，不计入 401 项通过总数。
5. `focused/`、`final/`、`integrated-final/` 的运行期间有其他 agent 更新天气/路由文件，工具如实记录 `source_unchanged=false`，这些结果保留为过程记录；最终验收只采用 `verified/`。

## 天气依赖对齐说明

已针对实际落盘的 `CoreService.queryWeather/WeatherEvents` 编译复验：

- WeatherClient 替身涵盖 Listener、connect、ready、request、query、cancel、close，显式记录传输状态；request 只构造不透明测试请求，不复制天气算法。
- `JSONObject/JSONArray/JSONException` 来自 `weather-module/tests/lib/android-json-0.0.20131108.vaadin1.jar`，SHA-256：`dfb7bae2f404cfe0b72b4d23944698cb716b7665171812a0a4d0f5926c0fac79`。
- `WeatherContract`、`WeatherDates` 作为真实生产编译输入。
- 天气 provider/Binder 真实性由独立天气边界测试负责；生命周期 harness 不声称执行真实 WeatherClient 传输或联网取天气。
- CoreService、CoreController、CoreState、LocalRouter、MicCapture、PlayerService、OfflineTts、LocalPlaybackEngine 均直接编译生产文件。Android 调度、音频、ASR/JNI 与模块传输为显式替身。

## 交付文件与复验

`releases/lifecycle-host-closeout/delivery-receipt.json`：数量、摘要与范围。

`releases/lifecycle-host-closeout/changes.diff`：本轮四个文件完整补丁。

`releases/lifecycle-host-closeout/verified-files/`：本轮修改文件副本；`original/` 保留两个测试文件的修改前版本。工程未提供 Git 元数据，因此没有提交号。

```sh
cd /root/work/xiaobai-ai
# 每次使用新目录，工具拒绝覆盖既有证据。
/opt/xiaobai-venv/bin/python tools/run_host_regression.py \
  --output releases/lifecycle-host-recheck-$(date +%Y%m%d-%H%M%S) --apk
/opt/xiaobai-venv/bin/python tools/run_host_regression.py \
  --output releases/lifecycle-focused-recheck-$(date +%Y%m%d-%H%M%S) --suites lifecycle
/opt/xiaobai-venv/bin/python tools/check_lifecycle_mutations.py \
  --output releases/lifecycle-mutation-recheck-$(date +%Y%m%d-%H%M%S)
```

本轮是主机回归与已有 APK 构建测试验收，未执行设备安装、重启、物理录音/发声/屏幕/电机验收，也未更新历史发行 APK 交付声明。
