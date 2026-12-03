# 实体按键 → 离线核心：主机源码交付

## 结论与操作范围

项目：`/root/work/xiaobai-ai`。

- 新增独立 `input-module`，核心通过既有签名 Binder 模块协议发现输入 provider；硬件模块保持纯屏显/软件音量接口。
- 定向主机测试 **27/27**：输入传输 13、核心按键 11、既有 Binder 边界 1、架构隔离 2。
- 核心和输入模块：API19 `javac -Werror` 编译通过，D8 输出 DEX035。未构建 APK、未执行 ADB、未安装、未访问设备。
- 本轮没有编辑 TTS、音频 provider 源码、硬件源码、任何部署脚本或设备配置。共享 module-api 有增量扩展，下次重建其他 provider 会包含更新后的共享源码；本轮没有重建这些 provider。
- 用户明确收敛范围后，仅跑定向验证；未执行全量回归。此前执行过核心 Android 合同 2 项及按键定向测试 24 项，不叠加到最终 27 项计数。

最终证据：`releases/physical-input-host-fix/host-final/results.json`、`commands.json` 和各项 `.log`。`source_unchanged=true` 限于报告列出的冻结输入，不代表其他并行任务的全树指纹。

## 核对与范围补充

初始目录盘点未出现 `input-module/`；本任务读取的原始 `module-api/build_provider.py` 只含 audio/hardware。当前 input provider、精确 vendor release 白名单及 input-module 均由本任务新增。用户指出构建脚本扩展后已说明并列出额外文件。

`tools/run_host_regression.py` 曾增加 input 目录指纹，已恢复为任务前字节；不计入最终源码改动。无 Git 元数据，交付使用任务前副本、unified diff 和 SHA256 清单。`CoreState.java` 的任务前内容依据本轮首次完整读取重建，仅回撤本任务新增的一行 `hasOutput()`；此来源在 delivery.json 单独标注。

## 输入权限和协议

链路：

```text
系统实体 release 广播
  → 动态 receiver，要求发送者 android.permission.DEVICE_POWER
  → LocalInputService：动作白名单 / 排除 sticky / 防抖
  → 当前同签名 Binder 会话的 ILocalEvents（oneway）
  → ModuleClient：session/version / 输入队列上限
  → CoreService.InputEvents：epoch / capability / 严格字段 / 新鲜度与序号
  → CoreController：停止或静默唤醒
```

- 原厂动作只允许 `com.gowild.action.clickUp_action`，且只存在于独立输入模块。注册时 `broadcastPermission="android.permission.DEVICE_POWER"`，由 Android 检查**发送者**。没有给本应用申请该系统权限，也没有用 receiver 中的 `Binder.getCallingUid()` 冒充广播发送者身份。
- 单独的 `com.xiaobai.input.WAKE_V1` 动态入口要求发送者持有 `com.xiaobai.permission.LOCAL_MODULE`。该签名权限沿用现有 audio manifest 定义，假定现有同签名模块已正确配套；缺依赖时保持未连接。
- 模块服务本身要求 LOCAL_MODULE；发现时要求唯一 provider、enabled/exported、协议版本、权限匹配、包签名相同。每个 Binder 调用继续检查权限和 UID 签名；单一会话所有者与死亡清理由现有 LocalModuleService 执行。
- 收到原厂广播只转为 `INPUT_PRESS`。额外参数完全不解包；模块生成 kind/sequence/elapsed_ms。不转发原始 Intent、文本、URL、文件描述符或命令。
- 输入事件严格六字段：`version:int, session:String, op:int, kind:int, sequence:long, elapsed_ms:long`。op=INPUT；kind 为 PRESS/STOP/WAKE。CoreService 保持非 exported，没有新增核心外部命令入口。
- 接收两端各做 300 ms 防抖；序号单调增加，被防抖丢弃的序号也消耗；单调时钟新鲜度上限 750 ms。未来、负时间、重复和逆序事件丢弃。
- 上述时间戳代表输入模块收到回调的时刻，不是 MCU 采样时刻。模块之前的系统队列延迟未被此新鲜度检查测量。
- ModuleClient 仅输入通道限制为最多 32 个待处理回调，并筛选小型原始类型。音频/硬件原有回调策略保持原样。

系统权限测试采用可区分 DEVICE_POWER 与 LOCAL_MODULE 的框架 double，实际注册代码参与编译/运行；这证明代码使用正确权限参数，不等于设备 PackageManager 已确认真实原厂发送者权限。

## 行为和生命周期

- 空闲 PRESS：只有监听已开启、ASR 资源就绪且音频实际传输就绪，才静默开启 18 秒对话窗口。
- 输出准备、播放/暂停、天气等待或已有对话窗口中的 PRESS：停止当前交互，不顺带播提示或重开窗口。
- 显式 STOP 与资源/监听就绪无关；仍沿用 controller stop 的取消路径。
- 已签名 WAKE 也是受监听和资源门控的静默唤醒；先取消旧代际，旧 ASR、媒体和天气结果保持失效。
- 按键路径不调用 `setListening`、不写监听偏好、不新开 AudioRecord、不获取唤醒锁。
- 输入丢失仅重建输入连接，不连带重建音频/硬件。最多五次退避：1/2/4/8/16 秒；同一故障只留一个重试任务。旧 epoch 与已退役连接回调无效。
- 服务销毁：注销两类 receiver、关闭会话、清除重试；迟到输入和 UI stop 均不再变更状态。模块断连期间事件不缓存，不跨会话重放。
- no motor：无电机协议扩展、vendor motion 广播、串口、shell、root 或网络入口。

## 构建边界保留

`module-api/build_provider.py` 新增 `--provider input`，延用冻结输入、签名与 API19 校验。仅当 provider=input 时，扫描前精确去掉 `com.gowild.action.clickUp_action` 字节，再执行原有禁用子系统检查。

hardware 原有 `com.gowild` 全禁约束及其他 provider 的 vendor action 禁止约束均保留。没有泛化为整个 vendor 命名空间放行。APK 打包入口已接线，但本轮只编译/生成 DEX，没有运行 APK 打包/签名步骤。

## 复现（仅主机）

在现有项目根目录，选择新的输出目录：

```sh
/opt/xiaobai-venv/bin/python input-module/verify_host.py \
  --output releases/physical-input-host-fix/host-recheck
```

依赖：现有项目测试夹具、JDK21、Android SDK19 和 build-tools 34.0.0。脚本只运行四组定向测试及核心/输入 AIDL、javac、D8；没有部署分支。

另交付 `releases/physical-input-host-fix/source.zip`：冻结的核心/输入 Java、共享 module-api Java/AIDL、Manifest、构建辅助、增量测试及 standalone `compile_host.py`。解压后 `python compile_host.py --output /绝对路径/新目录` 可独立验证两目标的 API19 编译/DEX；不依赖 ARM JNI、ASR 模型或音频资源。该独立编译不执行运行时 ASR 或全套测试。

完整核心 APK 构建仍依赖现有 `offline-core/build.py` 的模型、ARMv7 ASR 库、内容资源与开发签名材料；本次未复制这些大体积运行时依赖或签名密钥到源码压缩包。

## 最终额外文件清单

相对项目根目录，生产代码/构建改动：

1. `input-module/AndroidManifest.xml`（新增）
2. `input-module/src/com/xiaobai/input/LocalInputService.java`（新增）
3. `input-module/verify_host.py`（新增，定向验证）
4. `module-api/src/com/xiaobai/module/InputGate.java`（新增）
5. `module-api/src/com/xiaobai/module/LocalProtocol.java`
6. `module-api/android-src/com/xiaobai/module/LocalModuleService.java`
7. `module-api/android-src/com/xiaobai/module/ModuleClient.java`
8. `module-api/build_provider.py`
9. `offline-core/src/com/xiaobai/core/CoreService.java`
10. `offline-core/src/com/xiaobai/core/CoreController.java`
11. `offline-core/src/com/xiaobai/core/CoreState.java`

测试/文档：

12. `module-api/tests/test_physical_input.py`（新增）
13. `module-api/tests/java/InputTransportHarness.java`（新增）
14. `tests/java/lifecycle/PhysicalInputHarness.java`（新增）
15. `tests/test_production_lifecycle.py`（新增 InputGate 编译输入及 11 个 input case 接线）
16. `docs/physical-input-host-bridge.md`（本文件）

交付证据均在 `releases/physical-input-host-fix/`：任务前副本、冻结源码、日志、补丁、source.zip、SHA256 与 delivery.json。未改动旧的发布候选或音频部署清单。

## 设备侧保留项

- 真实原厂发送者的包/UID、DEVICE_POWER 授予状态及按键事件名称；若权限不符，不放宽 sender 约束。
- 按键在屏显覆盖、前后台、睡眠和冷启动时的送达；停止声压与时延、防抖参数是否符合实体手感。
- 输入主线程、核心主线程或同步 Binder/JNI 阻塞时的可用性。桥接本身不是独立硬件紧急停止，也没有加入线程栈诊断或进程重启。
- 独立 APK 打包签名、安装及实机联调仍待后续操作；本轮没有设备成功声明。
