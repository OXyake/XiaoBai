# 小白 Android 4.4 / API19 / ARMv7 真端侧离线 ASR 可行性

## 结论：PARTIAL；没有已验证可在这台机器人运行的通用离线 ASR

- **发现了值得移植的小中文完整 ASR，而非只推荐重型 SenseVoice**：`sherpa-onnx-streaming-zipformer-small-ctc-zh-int8-2025-04-01`，实际模型 + tokens **26,355,706 bytes / 25.135 MiB**。已使用既有 `/opt/xiaobai-venv` 的真实 sherpa-onnx 2.0.1 在 **x86_64 host 单线程**运行，三个公开真实录音均输出中文句子；峰值 RSS **124,432 KiB / 121.52 MiB**。这是 host 推理证据，**不是机器人端运行成功、实时性或儿童问答准确率证明**。
- **直接使用公开 Android 预编译包不可行**：下载并用真实 GNU readelf 检查 ARMv7 `.so`，确认 ONNX Runtime 缺少 `DT_HASH`，而且带 API27 编译标记并导入 API23 才有的符号；JNI 的 API21 / Gradle minSdk21 不能替依赖保证兼容。Android GNU hash 支持实际从 API23 起，并非“Android5/API21 就一定支持”。[1][3][12] Bionic 标明被导入的 atfork / stdio 变量自 API23 提供。[21]
- **当前短时阻塞是 API19 native toolchain / runtime backport，不是模型文件太大**。`/opt/android-ndk` 不存在，SDK 下无 NDK，PATH 无 C/C++ compiler / CMake / Ninja / qemu-arm。SDK 有 `platforms/android-19/android.jar`，只能证明 Java SDK 存在，不能编译 ASR ARM native runtime。未下载巨大的 NDK，未编译 ARM ASR，未尝试加载到设备。
- **原厂是本地 CAE 唤醒 + 云端听写，未发现可复用的完整本地 ASR 声学资源**。`gongzi.jet` / `xiaobai.jet` 由 CAE 消费；`libmsc.so` 存在、Java 有 buildGrammar API，不等于本地 ASR 模型/许可证存在。
- **仅 KWS 不满足“听懂数百儿童问题”**。固定主题词命中可做离线科普点播/引导问答；真正的百题口语问答仍需完整 ASR，或者明确收窄成经过测试的有限短语 grammar + 拒识。无网、无 LLM 的答案检索/TTS 可成立，但语音输入这一环尚未在设备验收。

## 只读边界与问题分解

2026-11-09 09:28 CST 开始；本次只读生产文件，所有下载、工具提取、脚本与日志均在本目录；未执行 ADB、服务操作、硬件动作，未读取配置/credential 文件。模型仅匿名公开下载，未运行已存的大型 SenseVoice。

| 问题 | 可观察验收 | 本次结果 |
|---|---|---|
| ARMv7 + API19 runtime 是否直接兼容？ | ELF 架构、HASH、native API note、AAR minSDK | 公开 ONNX/ncnn/Vosk 均有 API19 blocker |
| 既有原厂资源能否提供本地识别？ | 资源清单 + 实际调用链 | 唤醒 CAE + 云 ASR；无已证明本地 ASR 模型 |
| 小模型是否能真实识别中文？ | 有限 host 真实录音推理 + RSS | CTC 三个录音成功；仅 host |
| KWS / grammar 能否替代百题理解？ | 区分主题命中、受限短语与全文转写 | KWS 不能替代，受限 grammar 需独立验证 |

## 实际二进制证据

工具原先缺失，匿名下载 Debian binutils 的小包及两个依赖，**仅 `dpkg-deb -x` 到 scratch，没有系统安装**。实际使用：

```text
tools/usr/bin/x86_64-linux-gnu-readelf --version
GNU readelf (GNU Binutils for Debian) 2.44
```

对下载文件和原厂复制件运行 `readelf -h -d -n -A --dyn-syms --wide`，完整输出见 `readelf-*.txt`，程序化提取见 `binary-audit.json`。

| 文件 | 实际 bytes | ELF / hash | native Android note | 明确风险 |
|---|---:|---|---|---|
| v2.0.1 `libonnxruntime.so` | 15,359,592 | ELF32 ARMv7；只有 GNU_HASH，无 HASH | API27，NDK r27d | API19 linker 无法查找；`__register_atfork@LIBC`、`stderr@LIBC` 另需 API23 |
| v2.0.1 `libsherpa-onnx-jni.so` | 3,381,796 | ELF32 ARMv7；HASH + GNU_HASH | API21，NDK r30 | 依赖上面的 ORT；导入 `rand` / `rand_r`，必须以 API19 sysroot 重编译检查 |
| ncnn v2.1.15 `libncnn.so` | 2,570,608 | ELF32 ARMv7；两种 hash | API21，NDK r28c | 不是 API19 build；不能用 CPU 架构匹配替代 OS ABI 验证 |
| ncnn `libsherpa-ncnn-jni.so` | 575,432 | ELF32 ARMv7；两种 hash | API21，NDK r28c | 依赖 ncnn，导入 `rand` / `rand_r`；需要重编译 |
| Vosk 0.3.47 `libvosk.so` | 8,279,808 | ELF32 ARMv7；两种 hash | API21，NDK r23b | `rand` / `rand_r` / `signal` / stdio symbols；官方 issue 有 KitKat 加载失败报告 |
| 原厂 `libmsc.so` | 2,861,704 | ELF32 ARMv7；SYSV HASH | 无 note | 架构/hash适配旧机，不证明本地 ASR 功能、模型或授权 |
| 原厂 `libcae.so` | 1,055,356 | ELF32 ARMv7；SYSV HASH | 无 note | CAE 唤醒/增强音频，不输出全文听写 |

`libonnxruntime.so` 实际摘要：

```text
Class: ELF32
Machine: ARM
(GNU_HASH) 0x1304
UND __register_atfork@LIBC
UND stderr@LIBC
Android description data: 1b 00 00 00 72 32 37 64 ...
Tag_CPU_arch: v7
```

`1b 00 00 00` 解析为 API27 编译目标。**note 是编译声明，不单独证明在 API27 已实际运行**；这里还用缺 HASH / 导入符号给出独立 API19 不兼容证据。Bionic 官方 map 标注 `__register_atfork`、stdio 变量 introduced=23。[21]

AAR / Java 层实际证据：

```text
vosk-android-0.3.47.aar/AndroidManifest.xml:
<uses-sdk android:minSdkVersion="21" />
javap org.vosk.Recognizer: major version: 52; public void setGrammar(java.lang.String)
javap com.sun.jna.Native (5.13.0): major version: 50
原厂 voiceserver.apk: sdkVersion:'19'; targetSdkVersion:'19'
```

Java class major52 表示 Java8 字节码，需 Android 转 dex/desugaring；**不是 minSDK，也不证明 native `.so` 可加载**。sherpa-onnx v2.0.1 示例设 minSdk21，native 脚本 android-21；当前 ORT 依赖的实际编译目标更高。[1][3] ncnn 示例和 native 脚本也设21。[2][4]

## 本地资源发现

- `/opt/xiaobai-venv`：sherpa-onnx **2.0.1**、numpy **2.5.4**；可 import `OfflineRecognizer`、`OnlineRecognizer`、`KeywordSpotter`。没有独立 Python `onnxruntime` 包；sherpa native wheel 自带推理路径，host 实测可用。host 架构 x86_64，不能将 Python wheel 搬到 Android ARMv7。
- `/root/work/models` 只有 SenseVoice 目录及大压缩包：`model.int8.onnx` **239,233,841 bytes / 228.15 MiB**，FP32 **937,617,178 bytes / 894.18 MiB**，tar **1,047,870,769 bytes**。本次未加载。FP32 单文件超过用户提供的可见708MiB RAM与剩余727.465MiB `/data`；int8文件虽能放下，不代表峰值RAM/CPU可接受。
- 原厂资源：`gongzi.jet` **928,659 bytes**、`xiaobai.jet` **912,258 bytes**；另有 TTS common / voice jets。`SpeechHandler.java:332` 用对应 jet 调 `CAEEngine.createInstance`；`CAEEngine.java:58-80` 回调是角度/通道/power/CMScore/beam和音频，没有听写文本；`SpeechPlugin.java:106-128` 明确 `engine_type=cloud`、`domain=fariat`。
- 扫描指定 `firmware_system`、`firmware_extracted`、decompiled_voice assets 未发现 ASR common.jet / BNF / 已构建 grammar。没有覆盖未提供的设备 `/data`；**不能据此断言设备所有位置绝无资源**。本次未使用原厂 license/app identifier，也没有验证任何 SDK 离线授权。

## 真正 host smoke 输出

可重复命令（已有工具和模型已在本目录；无需再次下载）：

```bash
OPENBLAS_NUM_THREADS=1 OMP_NUM_THREADS=1 /opt/xiaobai-venv/bin/python /root/.hermes/cache/scratch/xiaobai-offline-asr-feasibility/host_smoke.py kws
OPENBLAS_NUM_THREADS=1 OMP_NUM_THREADS=1 /opt/xiaobai-venv/bin/python /root/.hermes/cache/scratch/xiaobai-offline-asr-feasibility/host_smoke.py ctc
```

脚本限制单线程、768MiB 虚拟地址空间、70/80秒 CPU limit；两种模型独立顺序进程，避免模型共驻。完整真实输出：`host-smoke-kws.log`、`host-smoke-ctc.log`；JSON 带 `device_test:false`。

```text
MODE kws EXIT 0
HOST_ONLY x86_64 sherpa 2.0.1 threads=1
KWS_INIT_SECONDS 0.5786
3.wav 8.030s => ["文森特卡索", "法国"] decode=0.2690s
4.wav 4.599s => ["蒋友伯", "女儿"] decode=0.1609s
5.wav 4.153s => ["周望军", "落实"] decode=0.1515s
6.wav 3.546s => ["朱丽楠", "见面会"] decode=0.1313s
synthetic_silence_control => []
peak_rss_kib: 76368

MODE ctc EXIT 0
HOST_ONLY x86_64 sherpa 2.0.1 threads=1
CTC_INIT_SECONDS 1.4682
0.wav 16000Hz 5.612s decode=0.3301s
对我做了介绍那么我想说的是呢大家如果对我的研究感兴趣呢
1.wav 16000Hz 5.153s decode=0.4409s
重点呢想谈三个问题首先呢就是这一轮全球金融动荡的表现
8k.wav 8000Hz 4.524s decode=0.5123s
深入的分析这一次全球金融动荡背后的根源
peak_rss_kib: 124432
```

KWS 共7个真实样本和1个显式合成静音负控，前3个样本无关键词命中；这不是“8项准确率测试全通过”。CTC 只断言三段真实语音有非空转写；没有 ground-truth CER、儿童音频、远场噪声或百题 intent 验证。禁止把 host 时间外推成 sun6i 实时速度。

## 最小资源 / RAM / API floor 比较

下面资源大小是已下载文件的真实加总；RAM标“host实测”或“官方估计”，**没有设备RAM实测或真实最低RAM保证**。`resource-calculations.json` 保存计算。

| 路线 | 最小已知资源 | runtime / RAM | API floor与判断 |
|---|---|---|---|
| 原厂 CAE +固定主题KWS | 一个wake jet约0.9MB，libcae约1.06MB；两者不能算完整ASR | 当前只静态检查，RAM未测 | 原厂APK SDK19；已有旧机适配证据，但QA识别未证明 |
| sherpa KWS 3.3M mobile int8 | encoder+decoder+joiner+tokens **4,733,039 bytes / 4.514MiB**；需要keywords短文件 | 当前JNI+ORT 17.873MiB；合计约22.387MiB；host RSS74.58MiB | JNI声明21，当前ORT目标27且缺HASH；API19不可直接使用 |
| **小中文 Zipformer CTC 完整ASR** | model+tokens **25.135MiB**；公开tar **21,264,113 bytes**，贪心识别不需bbpe.model | 当前JNI+ORT合计43.008MiB；host RSS121.52MiB | 同一runtime blocker；最值得做小规模API19移植验证 |
| sherpa-ncnn CPU完整ASR | runtime两个.so共3,146,040 bytes；兼容ncnn模型本次未下载/未测 | 模型和RAM待选型，不套用ONNX模型大小 | 公开.so和示例目标21；API19需要源码重建，但可避开ORT复杂依赖 |
| Vosk small-cn +有限grammar | 官方中文small模型 **42M** | 官方small模型一般约 **300Mb runtime memory**；libvosk约8.28MB | 下载AAR minSDK21/native21；KitKat rand/signal失败已公开，不能直接称支持19 |
| 已有SenseVoice int8 | **228.15MiB**模型，FP32894.18MiB | 设备峰值RAM/速度未测；本次刻意不跑 | 同样runtime ABI问题，且比小CTC重，不应首选 |

Vosk模型大小与一般RAM估计来自官方页，不是本机测量。[18] Vosk KitKat兼容issue持续有符号加载失败反馈，只表示可移植需要工程修改，不是已经支持。[19]

## 真正可推进的端侧路径（仍属建议，未完成设备安装）

1. **优先短 spike：小CTC ASR + API19 native runtime**。需要额外提供支持API19的NDK，例如r25系（具体本机尚无），在scratch以 `armv7a-linux-androideabi19` 全量重建所选ORT版本、sherpa JNI与依赖，`--hash-style=both`，不要仅改 app minSdk 或 JNI 链接参数；ORT也必须重建。选兼容该模型opset/IR的ORT版本，按实际模型operators做reduced build；是否能成功需要编译和测试，不能保证最新ORT只换target就支持19。
2. **低依赖替代：源码重建 sherpa-ncnn CPU版**。同样 API19 sysroot、SYSV/both hash、禁Vulkan、单线程/关闭不需要的OpenMP、静态C++ runtime；须使用对应ncnn格式的小中文模型，不能直接载入下载的ONNX文件。它避免ORT移植，但仍要检查`rand`、`signal`、stdio、C++ TLS等导入，不能把公开API21包直接安装。[2][4]
3. 完整ASR接本地数百QA词表/同义问句路由、有限状态上下文和拒识，本地TTS回答，不接网络/LLM。topic KWS可辅助唤醒/紧急停止，但不能充当问句理解。有限grammar必须包含真实问句变体和未知词拒识；强制选最近已知短语会把域外问题答错。
4. 设备验收需另授权：先API19 loader smoke，再本地WAV→文本，再录音→QA→本地TTS，在无网络UID/禁止socket条件下验证，测peakRSS/CPU/RTF和儿童远场准确率；模型一次加载，限制并发，先1线程、短句上限、超时拒答，不能挤占继续运行的原有服务。

**不应采用的“捷径”**：只降低manifest minSDK；只给JNI加hash-style而不重建ORT；把能import的host wheel当ARM Android包；把已有CAE jets或TTS jets当完整中文ASR资源；拿几十/数百关键词命中宣传“听懂所有儿童问题”。

## 文件与阻塞

本目录包含：`RESULT.md`、`binary_audit.py`、`host_smoke.py`、`binary-audit.json`、`binary-summary.txt`、readelf/javap日志、host两次真实smoke日志与JSON、inventory/resource计算、公开构建脚本/文档/发行metadata、ARMv7库、小CTC与小KWS模型、scratch readelf工具。未修改生产文件。

公开发行 metadata 支撑下载候选和压缩包大小：ONNX、ncnn、KWS。[5][6][7] ASR发行与小中文transducer文档用于筛选小模型。[8][9] 本次小CTC模型下载与使用说明来自公开发行和官方CTC文档。[15][17] KWS说明来自官方页。[16] 实际AAR / Java类检查对象为Vosk及JNA公开artifact。[10][11] scratch readelf依赖是公开Debian包。[13][14] API19的ONNX GNU_HASH失败也有公开报告，但本次以自己的readelf输出为主要证据。[20]

遇到并已恢复：HuggingFace匿名模型lookup返回401，改用公开GitHub release；readelf工具缺依赖，scratch提取libctf-nobfd/libsframe；AAR目录条目提取错误和临时脚本缩进错误，修复为独立脚本后实际运行exit0。**未解决：没有NDK/native build工具，不能在十分钟内交付API19 ARM ASR二进制；禁止设备操作，故没有任何端侧运行验收。**

## Sources

[1] https://raw.githubusercontent.com/k2-fsa/sherpa-onnx/v2.0.1/android/SherpaOnnx/app/build.gradle
[2] https://raw.githubusercontent.com/k2-fsa/sherpa-ncnn/master/android/SherpaNcnn/app/build.gradle
[3] https://raw.githubusercontent.com/k2-fsa/sherpa-onnx/v2.0.1/build-android-armv7-eabi.sh
[4] https://raw.githubusercontent.com/k2-fsa/sherpa-ncnn/master/build-android-armv7-eabi.sh
[5] https://api.github.com/repos/k2-fsa/sherpa-onnx/releases/tags/v2.0.1
[6] https://api.github.com/repos/k2-fsa/sherpa-ncnn/releases/latest
[7] https://api.github.com/repos/k2-fsa/sherpa-onnx/releases/tags/kws-models
[8] https://api.github.com/repos/k2-fsa/sherpa-onnx/releases/tags/asr-models
[9] https://k2-fsa.github.io/sherpa/onnx/pretrained_models/online-transducer/zipformer-transducer-models.html
[10] https://repo.maven.apache.org/maven2/com/alphacephei/vosk-android/0.3.47/vosk-android-0.3.47.aar
[11] https://repo.maven.apache.org/maven2/net/java/dev/jna/jna/5.13.0/jna-5.13.0.aar
[12] https://android.googlesource.com/platform/bionic/+/master/android-changes-for-ndk-developers.md?format=TEXT
[13] https://deb.debian.org/debian/pool/main/b/binutils/libctf-nobfd0_2.44-3_amd64.deb
[14] https://deb.debian.org/debian/pool/main/b/binutils/libsframe1_2.44-3_amd64.deb
[15] https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/sherpa-onnx-streaming-zipformer-small-ctc-zh-int8-2025-04-01.tar.bz2
[16] https://k2-fsa.github.io/sherpa/onnx/kws/pretrained_models/index.html
[17] https://k2-fsa.github.io/sherpa/onnx/pretrained_models/online-ctc/zipformer-ctc-models.html
[18] https://alphacephei.com/vosk/models
[19] https://api.github.com/repos/alphacep/vosk-api/issues/832
[20] https://api.github.com/repos/k2-fsa/sherpa-onnx/issues/3800
[21] https://android.googlesource.com/platform/bionic/+/master/libc/libc.map.txt?format=TEXT
