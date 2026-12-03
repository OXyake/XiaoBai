# Android 硬件与所有权映射

更新：2026-11-09（CST）。分开标注源码接口、历史文件/引擎证据和现场效果；本轮不发送任何音频、表情或电机动作。

## 音频采集

- 实现：`EarManager`，Android `AudioRecord`，16kHz/16bit/mono；环形预录、帧均值消 DC、饱和减法、噪声上限、长短句 VAD、音频 HAL 异常重开。[12]
- 调度：播放媒体时允许收音并 duck；TTS 和回声冷却期间丢弃相应帧。因此现有路径不是经过 AEC 验证的全阶段语音打断。[12][13]
- 当前离线识别：没有已验收本机模型；原厂 CAE 资源的发现不证明当前自定义应用已接入本地唤醒。[23]
- 待测：真实 PCM 削波率、噪声、远场、儿童发音、音乐回声、TTS 期间打断、未唤醒环境音是否会上传。

## 音频输出

- 唯一应用输出所有者：`PlayerService` 管理 MediaPlayer 与 `OfflineTts` 的 utterance token/interaction generation。[13]
- 本地文件：`/data/local/tmp/prompts`、`/data/local/tmp/stories`；本轮快照列出五个故事文件，存在不等于可听、许可或内容准确性已验收。[3]
- 原厂本地 TTS：`common.jet`、`xiaocaoNeutral.jet` 资源，实际 `voice_name=xiaocao`。历史在应用 UID 且无网络组的引擎探针生成 WAV 成功；`xiaocaoNeutral` 当声音名称则 24006。WAV 生成与实际喇叭播放是不同验收。[9][10]
- 当前 TTS 资源和加载路径是现有 vendor 集成，不迁移/再分发专有库或假称已有长期可用授权；需记录来源与许可。[11][13]

## 音量与麦克风增益

- 接口：root BusyBox httpd 仅监听 `127.0.0.1:8766`；固定 `mixer` 与 `audio_profile` CGI，普通应用不能借此执行任意 root 命令。[17]
- 音量：Android `STREAM_MUSIC` 与 ALSA 双层同步；开关 13→19 在 Lineout/Master 设置之前，数值逐项读回。[13][17]
- 现有 step 范围 3..15、夜间限制 step=3 是实现行为，不是“可静音/声压安全”认证。MIC1=4、ADC=5 等参数只是暂定，HAL 可覆盖，应以路由切换后的读回及录音为准。[17]
- 权限：不 chmod 666 声卡、不让播放器拥有 root、不向 8080 转发 8766。root 服务不区分不同本机应用，只提供固定受限能力，不冒称完整身份鉴权。[17]

## 屏幕与表情

- 原厂 `com.gowild.action.face_gif` 的 `status` 由复制的枚举及分发资源核对；通用情绪允许 15 个码，不把结束/时钟/家电/拍照码当情绪。[19]
- `EmotionPolicy` 返回白名单或不发出哨兵；`PlayerService` 校验并保持本次选定表情。[13][19]
- 音乐/故事：`MusicActivity` + `VisualizerView` + `FactoryMoodIcon`；悬浮窗口、标题、黑胶、动态音浪与标题启发式情绪。音浪由数学谐波生成，**不是实测音频 FFT/波形**，不能以此证明声画精确同步。[21][22]
- 待测：实际画面、遮挡/层级、暂停画面、音频失败收回、停止恢复、常驻旧版是否刷新。

## 触摸与停止

- 动态接收 `com.gowild.action.clickUp_action`，触摸播放停止/本地唤醒，双触摸有独立提示所有权；媒体 UI 点击发 `ACTION_STOP`。[13][22]
- 主机测试只能验证回调/路由，不证明物理触摸可靠、停止声压或延迟达标。

## 头部动作与中心

目标：**空闲锁定校准物理中心；互动允许受控转动；正常结束安全回到同一中心**。用户最新补充优先，当前不立即改变电机行为。

- 现有接口：`com.gowild.action.turn`、`com.gowild.action.turn_center`；源码出现原厂逻辑值不代表实际角度，不能照数值宣称安全范围。[11][13]
- 当前 `turnInteractive()` 暂不发自动动作，但显式方向路由、旧 host 响应 `turn` 等仍能触及原厂广播；没有统一 `motion_enabled` 默认关闭的校准控制器。[11][13][14]
- 已复制系统 APK 有历史修改；文件 hash 不证明 MCU 过流/受阻保护仍有效。重启无电机广播也不证明所有 runtime 动作入口安全。
- 后续必须统一坐标系、记录用户物理中心、校准范围/速度/时间、单一所有者和故障停止反馈。不要只恢复旧版左右轮转、换一个 center 档位或把保护分支一律 no-op 当完成。
- 上下轴和声源定位能力均未验收，第一版只定义经过证实的动作预设。

详细运动/现场门槛见 [development-goals.md](development-goals.md) 与 [acceptance.md](acceptance.md)。

## Sources

[3] file:///root/work/xiaobai-ai/docs/evidence/storage-and-kernel-readonly.txt — 机器人内核、挂载及本地音频资源
[9] file:///root/work/xiaobai-ai/docs/evidence/native-tts-verified.json — 历史原厂本地TTS WAV检查
[10] file:///root/work/xiaobai-ai/docs/evidence/tts-no-inet-player-context.json — 历史应用UID无网络组TTS对照
[11] file:///root/work/xiaobai-ai/player/src/com/xiaobai/player/StandaloneBrain.java — 端侧路由、ASR、天气、媒体与LLM源码
[12] file:///root/work/xiaobai-ai/player/src/com/xiaobai/player/EarManager.java — 端侧采集与host优先/公网ASR兜底源码
[13] file:///root/work/xiaobai-ai/player/src/com/xiaobai/player/PlayerService.java — 播放、代际取消、音量和状态源码
[14] file:///root/work/xiaobai-ai/brain.py — 电脑辅助路径、TTS缓存及HTTP控制台源码
[17] file:///root/work/xiaobai-ai/device/DEPLOYMENT.md — 既有启动/硬件服务部署说明
[19] file:///root/work/xiaobai-ai/device/data/emotion-map.md — 原厂表情枚举与15码白名单静态依据
[21] file:///root/work/xiaobai-ai/player/src/com/xiaobai/player/VisualizerView.java — 黑胶与合成音浪绘制源码
[22] file:///root/work/xiaobai-ai/player/src/com/xiaobai/player/MusicActivity.java — 媒体屏显窗口与停止入口源码
[23] file:///root/work/xiaobai-ai/docs/evidence/offline-asr-feasibility.md — 历史API19离线ASR可行性审查（不是设备验收）
