# 实机盘点：Gowild G02

更新：2026-11-09（CST）。本轮只读取系统信息、文件 hash、权限和已有证据，没有安装、重启或发送硬件动作。以下是当前这台设备的证据，不是同型号宣传参数。

## 已证实的系统信息

- `ro.product.model=G02`，Android `4.4.2`，SDK `19`，首选 ABI `armeabi-v7a`、备用 `armeabi`。[2]
- BusyBox `uname` 输出为 Linux `3.3.0`、`armv7l`，设备 `/system/bin/uname` 缺失；缺命令不触发安装。[2][3]
- `/proc/cpuinfo` 显示 ARMv7、`Hardware: sun6i`、NEON/VFP 等特征；`present=0-3`，后一次 `online=0,3`。在线 CPU 随省电/热插拔变化，不能拿某次两核快照断言仅有两个物理核。[2][3]
- `MemTotal=725648 kB`，换算 `708.640625 MiB`；这是系统可见内存，不是拆机测得的芯片标称容量，也不能保证固定可用余量。[2][4]
- `/data` ext4，总容量约 `1009.29 MiB`，盘点时空闲 `722.64 MiB`；`/system` ext4 当前为只读。[2][3][4]
- `/mnt/sdcard` 为 vfat，总容量约 `4.156 GiB`、空闲约 `4.054 GiB`，挂载 `noexec`。路径名称不证明它是可拆卸 SD 卡；应用写权限、开机挂载时机与稳定性尚未验收。[3][4]

**当前状态（2026-12-16）**：上述 `EarManager → 8765` 主机语音链路已从 `player/src` 源码移除（`EarManager` 直接交给本体 ASR，`TouchReceiver` 不再调用 `/api/touch_wake`，`PlayerService` 不再识别主机 `/media/` URL）。当前装机 `com.xiaobai.player` 为 `6.21-alivekey` 模块化播放器（仅 `LocalAudioService`），本身不含 `EarManager`/`StandaloneBrain`/`voice_in`；语音统一走本体 `com.xiaobai.core` 链路。同日已停用并删除主机端 `brain.py`、`services/llm_proxy.py`、旧 `start.sh/start.bat`、旧网页静态资源及对应 systemd 单元；设备 `com.xiaobai.core` 的 `voice-config.json` 为 `mode=direct`，直连智谱，不依赖主机 `8765`/`8790`。以下为 2026-11-09 历史盘点。

## 本体与电脑的当前链路

```text
本体 EarManager：16kHz、16bit、单声道 PCM + VAD
  ├─ 优先 HTTP 上传到 192.168.124.200:8765/api/voice_in
  │    └─ 电脑 ASR / 可选 brain.py / 语音或媒体代理
  └─ host 不可用 → 本体 StandaloneBrain
       ├─ 直连公网 iFlytek ASR（并非离线识别）
       ├─ 本地文本路由、QA、提示/故事、播放与音量
       └─ 直连公网 LLM、天气、音乐 → 本地输出
```

host 优先地址当前硬编码，连接超时 800 ms、读取超时 10 s；`uploadPending` 覆盖 host 和 ASR 兜底，但这不代表所有业务网络线程都统一受限。host 可用时走电脑不等于本体离线能力，host 不可用时存在公网兜底也不等于已验证“关电脑正常工作”。[11][12]

## 版本与文件状态

- 本轮只读时 `pm path com.xiaobai.player` 为 `/data/app/com.xiaobai.player-2.apk`；文件 hash 与 `player/build/xiaobai-player.apk` 不同。[2][6]
- 当前候选 `player/build/xiaobai-player.apk`：`119125 bytes`，SHA-256 `c2c90d665cede3bd38a88538ffcd2b7d4c4eaacc1f6f281b877026ffcca09bf2`；API19 v1 签名通过。不是本轮已安装版本。[6]
- `apk/xiaobai-player.apk` 是另一个较早产物（`12629 bytes`），不能按旧 README 安装它并当作最新修复版本。[6]
- 最新启动脚本 hash `a97800da605da9872d455b2b67b5be98e900d50cb8abaa399a4b5ad404dfce9d`，历史最终读回与本轮只读快照一致，模式 0755；冷启动实际执行仍待测。较早资源读回里的 `bfa7...` 是中间版本，不能混为最终版本。[2][7][8]
- QA 文件 hash `19bae1c9f8322ea238843ac6a00db8e29c36375d58f136f6d43fccb69621f872`，本体读回与源码资源一致；是否由新版常驻应用实际加载、出声尚待测。[2][7][18]
- 私密配置 `/data/local/tmp/xiaobai-config.json` 盘点模式为 0640、root 属主、应用 GID；仅记录权限，不把内容复制到文档或媒体卷。后续升级后的 UID/GID 可读性要重新检查。[2]

## 容量策略：只提议，未应用

用户计划 §3.7 的预算可按 `B=max(0,min(B配置, 0.4×可用空间, 可用空间−预留空间))` 计算；若预留 1 GiB，则 `/data` 下载预算为 0。不可牺牲控制与基础提示来硬凑 2 GiB 缓存。[1][4]

`/mnt/sdcard` 按当前空闲 40% 得约 1.622 GiB 的候选上界，建议先以 512 MiB 非敏感媒体缓存做验收，再依实际容量/权限调节；这不是已分配容量。私有配置、SQLite/WAL、日志、原生库留在私有 ext4 目录并单独计入水位。共享 FAT 不能依赖 chmod 0600 保密，也不适合作为应用代码目录。[3][4]

## 待确认

电机真实中心、动作范围/速度/限位、MCU 保护、回中反馈、上下轴、声源定位、SDK 授权可持续性、应用全部进程峰值 RAM、长时间 FD/线程增长、共享媒体卷可写与冷启动挂载。盘点数据不能关闭这些验收项。

## Sources

[1] file:///root/work/xiaobai-ai/docs/reference/local-first-original-plan.md — 用户提供的本地优先开发计划（原文）
[2] file:///root/work/xiaobai-ai/docs/evidence/device-profile-readonly.txt — 机器人只读系统与存储盘点
[3] file:///root/work/xiaobai-ai/docs/evidence/storage-and-kernel-readonly.txt — 机器人内核、挂载及本地音频资源
[4] file:///root/work/xiaobai-ai/docs/evidence/reconciliation-calculations.json — 容量与QA计数的程序化计算
[6] file:///root/work/xiaobai-ai/docs/evidence/artifact-readonly-verification.json — 当前主机APK与签名只读核验
[7] file:///root/work/xiaobai-ai/docs/evidence/deployed-resources-readback.txt — 历史资源部署hash及权限读回
[8] file:///root/work/xiaobai-ai/docs/evidence/boot-final-write-readback.txt — 最终启动脚本历史读回
[11] file:///root/work/xiaobai-ai/player/src/com/xiaobai/player/StandaloneBrain.java — 端侧路由、ASR、天气、媒体与LLM源码
[12] file:///root/work/xiaobai-ai/player/src/com/xiaobai/player/EarManager.java — 端侧采集与host优先/公网ASR兜底源码
[18] file:///root/work/xiaobai-ai/device/data/qa-corpus-sources.md — 320条儿童QA语料来源与边界
