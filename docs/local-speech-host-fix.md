# LocalSpeech 动态 TTS：主机修复交付

## 当前故障证据优先

用户最新报告：又像卡住，唤醒按键无反应；ADB 秒回，PID 5372 存在，mic 打开状态存在；家长已暂停安装与播音诊断。

- 上述信息来自用户，本任务未在设备上复核，尚未获得对应线程栈、ANR 或事件队列证据。
- ADB 响应、进程存在和麦克风打开只证明各自状态，不证明主线程、按键分发、识别或 Binder 回调仍有进展。
- 本次 TTS 候选未安装；此次卡住现象与 TTS 初始化之间的因果关系未确认。
- 本任务设备操作为 0：未连接 ADB、未执行设备 shell、未安装、未播音、未重启、未改变监听或麦克风状态。
- 后续优先保留已有故障时间线与原始日志；设备取证继续遵循用户当前暂停要求。本交付不启动采集、诊断或恢复脚本。

## 交付结论

**源码修复及主机回归完成；设备动态合成、真实 PCM、实际音色与卡住现象仍待独立验证。**

项目根目录：`/root/work/xiaobai-ai`。

本任务改动：

1. `player/module-src/com/xiaobai/player/LocalSpeech.java`
2. `module-api/tests/test_local_speech.py`（新增 20 项）
3. 本说明及 `releases/local-speech-host-fix/` 下的证据、源码快照、补丁和未安装构建产物。

`LocalAudioService`、旧播放器 `OfflineTts`、Manifest、协议、核心监听、按键、电机和设备配置均保持本任务开始时的实现。仓库目录没有 Git 元数据，使用任务前源码副本与 unified diff 交付。

## 源码确认的初始化缺口

本机已有原厂 SDK 反编译文件显示以下链路（只读检查，未修改原厂文件）：

1. `SpeechUtility.createUtility()` → 构造器 → `b()` 登录。
2. `com.iflytek.cloud.a.g.b.a()` → `com.iflytek.cloud.a.g.a.a()`。
3. `com.iflytek.cloud.b.c.a(Context, ...)` → `a(Context, a)`，直接调用
   `((ConnectivityManager) context.getSystemService("connectivity")).getActiveNetworkInfo()`。
4. 登录路径未捕获此处的 `SecurityException`。独立音频模块没有 `ACCESS_NETWORK_STATE`，原版 `LocalContext` 又将系统服务查询直接交给底层 Context。

定位文件位于 `/root/work/decompiled_voice/app/src/main/java/`：

- `com/iflytek/cloud/SpeechUtility.java`：61–89、139–148、194–209。
- `com/iflytek/cloud/a/g/b.java`：51–80。
- `com/iflytek/cloud/a/g/a.java`：18–35。
- `com/iflytek/cloud/b/c.java`：35–51、87–99。
- `android/net/ConnectivityManager.java`：311–313，API19 的 `IConnectivityManager` 构造器。

`force_login=true` 只影响 SDK 主进程判断，不消除网络状态查询。单独返回空系统服务也会在 SDK 的直接解引用处触发异常。

主机证据：保存的原版 LocalSpeech 在 `test_context_query` 中抛出 `SecurityException: ACCESS_NETWORK_STATE`，见 `original-context-red.log`。这是按原厂调用形态构造的 Android 权限边界复现，不是设备异常栈；本轮没有取得真实设备初始化栈。

## 修复内容

### 1. Context 局部离线适配，保留权限边界

仅对 SDK 使用的 `LocalContext.getSystemService(CONNECTIVITY_SERVICE)` 返回 API19 本地 `ConnectivityManager` 对象，其服务接口是进程内代理：

- 活跃网络与指定网络查询返回空；全部网络查询返回空数组。
- 未知调用明确抛出异常，避免把写操作误报成功。
- 没有系统 Binder、全局服务替换或 Manifest 权限扩张；其他系统服务正常委托。
- `getApplicationContext()` 保留包装对象；两种广播注册重载与注销成对保持静默。

兼容范围限定为已检查的 Android 4.4/API19 与该 SDK 调用集合。隐藏构造器或 SDK 行为变化会留下错误日志；未宣称通用 Android 新版本适配。

### 2. 初始化完整性和重试

- 检查 utility 返回值、`MSC.isLoaded()`、synth 返回值与每个参数设置结果。
- 仅在完整配置后发布 synth 与反射方法；参数阶段失败清理部分实例。
- 复用进程级 DexClassLoader，防止重试/服务重建换 loader 后发生 JNI 所属关系冲突。
- 新建实例初始化时若发现原厂 APK 路径/长度/mtime/native 目录标识变化，报错而非在当前进程替换 loader；未增加自动重启。已初始化实例不实时检测包更新。
- 公共构造器保留原厂资源固定路径，新增包内构造器只用于主机临时资源注入。

### 3. 终态与诊断

- 保留内部 job 序号和对外 generation 的分离，取消/替换后忽略旧回调。
- 空白文本立即失败；同步结束后避免遗留 deadline。
- stop 的反射/JNI 异常记录后继续清理；合成返回码、完成错误码、超时记录阶段。
- 日志标签 `XiaobaiLocalSpeech`；示例 `stage=utility error=SecurityException`、`stage=native error=IllegalStateException`、`stage=render code=24006`。
- 解包反射异常的根类型；不将待朗读文本、原厂异常消息或路径写入新增诊断日志。

### 保留的限制与源码建议

`render()` 仍同步进入原厂初始化/合成 API，deadline 在 SDK 调用返回后才加入同一 Handler；**这些保护不覆盖 SDK 调用本身卡住、主线程卡住或 stop 调用卡住**。此次没有把“抛异常”修复扩张成线程调度改造。

针对当前无响应现象，后续源码设计可评估专用串行 TTS worker、请求级初始化 deadline、结果投递与取消 generation；JNI 永久阻塞还需要进程级隔离设计。先用已有故障证据确定阻塞点，再决定是否做这类变更。该建议未实施、未部署。

原厂 `SpeechUtility`/`SpeechSynthesizer` 为进程内单例，仍假设独立音频服务只有一个活动 LocalSpeech 所有者。`MSC.isLoaded=false` 后不通过创建新 loader 强行恢复 JNI；正确 ABI、库文件和登录状态仍是运行前提。

## 主机验证

最终命令（仅主机）：

```sh
/opt/xiaobai-venv/bin/python tools/run_host_regression.py \
  --output releases/local-speech-host-fix/host-final --apk
```

| 套件 | 通过数 |
|---|---:|
| main | 297 |
| offline-core | 66 |
| module-api（包含新增 20 项） | 29 |
| weather | 146 |
| 合计 | **538** |

最终结果 `all_passed=true`、`source_unchanged=true`，无跳过。原始日志、逐项清单及前后源码指纹：`releases/local-speech-host-fix/host-final/`。

测试实际编译并执行生产 LocalSpeech；厂商接口 double 在独立 JAR 中，由 DexClassLoader 的主机 double 加载，未预填 synth 跳过 initialize。覆盖离线查询、动态初始化、utility/null/JNI 错误、native 未就绪、synth/null、参数失败清理及重试、服务重建 loader 复用、同步/异步合成错误、超时、取消、同 generation 替换、重复回调和文件交接。

测试生成的是受控字节文件，用于回调/文件边界断言，**不是语音 PCM**；未在主机执行 ARM 原厂 JNI。原版反证测试只对其实际 Context 边界操作，构造器兼容代码不改写生产源码。

过程证据保留：

- `red.log`：仅加入资源注入接缝时，19 项中 17 项失败；没有以编译失败冒充故障检出。
- `original-context-red.log`：任务前原版源码，1 项 Context 查询复现失败。
- `host/`：首轮发现冗余 cast 导致 API19 `-Werror` 失败，随后已修复。
- 首轮同时检测到 `device/tests/run_acceptance.py`、`offline-core/tests/WeatherIntegrationHarness.java`、新增 `tests/test_acceptance_runner_failfast.py` 的外部变化；本任务未编辑或回滚这些文件。最终 main 从 294 增至 297，新增的这 3 项不归属本 TTS 修复。

## API19 构建与交付

```sh
/opt/xiaobai-venv/bin/python module-api/build_provider.py \
  --provider audio --output releases/local-speech-host-fix/audio
```

构建通过 javac 严格警告、D8/DEX035、打包、对齐与 v1 签名验证。SDK19 构建采用冻结源码并验证指纹；没有新增网络/录音权限。

- 候选：`releases/local-speech-host-fix/audio/xiaobai-local-audio.apk`
- APK SHA256：`f3457d94ff36ec1106a89806b0f27abc9089c75e0dae1745f923770728f43ca9`
- 修复源码 SHA256：`3554efe7f27b067c2f72077804773880cad66e368ae798e5977285216186801f`
- `installed=false`；版本号保持 5，仅作为主机验证候选，不修改现有部署清单。
- 原源码：`releases/local-speech-host-fix/before/`
- 补丁：`releases/local-speech-host-fix/source.patch`
- 修复源码与测试快照：`releases/local-speech-host-fix/source/`
- 汇总：`releases/local-speech-host-fix/delivery.json`

交付与故障证据分层：主机通过、APK 构建通过、未安装、无新设备证据；保持用户暂停安装与播音诊断的决定。
