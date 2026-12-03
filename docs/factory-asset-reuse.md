# 原厂系统包可复用资产盘点（驱动 / 接口 / 服务）

只读分析。**未刷机、未改设备、未发送任何电机或音频命令。**
采集对象：`/home/sun6i_android_fiber-g02_v1.1.5_20161209.img`（原厂 v1.1.5 / 2016-12-09）与
`/root/work/xiaobai-ai`（已推送安装包）。

日期：2026-11-12 CST

---

## 0. 结论先行

原厂包里**有价值的是驱动与协议，不是应用逻辑**。可安全复用的是：

| 类别 | 可复用 | 风险 |
|---|---|---|
| MCU 串口协议（头部/功放） | **高价值，已完整还原** | 低（只写不读） |
| 内核驱动节点 | 中（已全部加载并 0777） | 低 |
| GPIO 检测节点 | 中 | 低 |
| ALSA 直采（CAE 路径） | 高（延迟） | 中（与 AudioFlinger 争用） |
| 原厂 TTS 资源 | 已被现有代码使用 | — |
| 原厂应用类（可视化） | 高（现缺） | 中（依赖旧栈） |

**不可复用**：整包刷入。会同时重写 `/system` 并清空 `/data`，摧毁整套 xiaobai 栈与标定。

---

## 1. 镜像里到底有什么

- 分区：单 `system` ext4（`system.raw.img`，576M），另有 `preinstall/`。
- 厂商应用仅 2 个：`app/GowildGif.apk`、`app/GowildPackageInstaller.apk`。
- `preinstall/`：`GowildVoice_gongban.apk`（49M，含讯飞 SDK/CAE/多套 .jet 音色）、`DragonFire.apk`、`VideoTest.apk`。
- `FactoryTest.apk` 内含 `libet_jni_io.so` —— 直接读写 `/dev/ctrl`、`/dev/irda`、`/dev/irremote`。
- 内核模块 `vendor/modules/`：`gpiocontrol.ko`（注释「控制马达转动的IO口 狗尾草」）、`power_control.ko`（功放 PA20）、`gpio_detection.ko`、`hxd019.ko`（红外）、`keymini.ko`（音量键）。

### 1.1 现系统上这些驱动都在，且世界可写

`lsmod` 实测已加载：`gpiocontrol`、`power_control`、`gpio_detection`、`hxd019`。

真机 `init.rc` / `init.sun6i.rc` 实测赋权：

```
chmod 0777 /dev/ctrl          ← MCU 控制通道
chmod 0777 /dev/ttyS3         ← MCU 串口 @115200
chmod 0777 /sys/class/GpioDetection/gpio_rw
chmod 0666 /sys/class/pa_mute/pamute  ← 功放静音（当前值 0=未静音）
chmod 0777 /dev/fpga_cmd /dev/fpga_config /dev/i2c_operator_device
chmod 0666 /dev/i2c-0..3
chmod 0777 /dev/snd/pcmC0D0c pcmC0D0p pcmC1D0p pcmC2D0c pcmC2D0p pcmC3D0c pcmC3D0p
```

**结论：驱动层无需从原厂包里"取回"，它们已经在跑且无权限障碍。**真正缺的是上层应用不会用。

---

## 2. 头部转动：协议已完整还原（最高价值）

来源：`GowildGif.apk` 反编译
`com/ijaves/data/SystemPort$AirClean.*`、`com/gowild/gif/GowildSerial.*`、
`com/gowild/gif/DeviceTurnReceiver.convertCount()`、`MainApp` 串口初始化。

### 2.1 物理层

- 设备：`/dev/ttyS3`，**115200 8N1**（`SerialApi.open("/dev/ttyS3", 0x1c200, 0x400)`；开机先写 `+++`）
- 走通道 3，帧定长 8 字节

### 2.2 帧格式

```
55 AA 00 03 CMD VALUE CS 0D
 0  1   2  3   4     5   6  7
```

- `55 AA` 帧头；`00 03` 原厂硬编码常量
- `CMD`：`0x01` 开关、`0x02` 标记/档位、`0x04` 校准
- `CS`：`0x02`/`0x04` 用 `b2^b3^b4^b5`；`0x01` 是硬编码常量（on=0x03, off=0x01）

开关与居中（逐字节抄自 smali，非推算）：

```
set_on()            55 AA 00 03 01 01 03 0D
set_off()           55 AA 00 03 01 03 01 0D
set_mark(2) 居中    55 AA 00 03 02 02 03 0D   ← 设备版
set_mark(4) 居中    55 AA 00 03 02 04 05 0D   ← 固件版
```

### 2.3 角度→档位（`convertCount` 原厂表）

```
45..135 → 2 (中心区)      10..44 → 3     0..9 / 350..359 → 4
315..349 → 5              225..314 → 6   135..224 → 7
```

### 2.4 歪头的根因已定位

| 版本 | `turnToCenter()` |
|---|---|
| 原厂镜像 | `set_mark(4)` |
| 设备上现装 | `set_mark(2)` |

`set_on()` → sleep 50ms → `set_mark(n)` → 延时 1000ms。部署版把回中档位从 4 改成 2（且物理中心被重标定），这就是"回中歪"的直接成因。

### 2.5 已有可用工具

`/root/work/xiaobai-ai/device/hardware/mcu_frame.py` —— 编码/解码器，`--self-test` 全绿
（帧比对直接抄 smali 硬编码，含 256 值 XOR 自检）。

### 2.6 广播契约（无需碰串口，最稳的一条路）

`com.gowild.gif/.DeviceTurnReceiver` 在 manifest 注册且无 `android:exported=false`，
当前 `com.gowild.gif` 处于**启用**状态，可直接发隐式广播：

```
com.gowild.action.turn            extra: count(int), source
com.gowild.action.turn_center / turn_left / turn_random
com.gowild.action.turn_calibration / turn_add / turn_subtract / turn_save
com.gowild.action.turn_power_on / turn_power_off
com.gowild.action.motor_init / motor_angle_cmd   ← TestReceiver
```

---

## 3. 功放 / 喇叭 / 音量

| 能力 | 现系统状态 | 备注 |
|---|---|---|
| `pa_mute`（PA20 功放静音） | 节点存在、0666、值 0 | 真静音最快路径，现无人使用 |
| ALSA mixer `13`/`19` | 已由 `HardwareMixer` + CGI 使用 | 开关 |
| `Lineout volume control` 0..31 | 已用 | 与 master 不同步是既有缺陷 |
| `Master Playback Volume` 0..63 | 已用 | 同上 |
| `STREAM_MUSIC` 0..15 | 已用 | 非真实音量 |
| 出厂喇叭档位曲线 | `etc/phone_volume.conf` `[PHONE_SPEAKER] spk_gain=25,26,28,29,31,31` | 可作校准参照 |

`Horn` 类只做 `MediaPlayer` + `setStreamVolume(STREAM_MUSIC, max)`，没有额外硬件路径 —— 音频输出这块**原厂没有比现有更好的接口**。

---

## 4. 麦克风 / 离线唤醒

- 原厂走讯飞 CAE：`libcae.so`（`/dev/i2c-2`、`/dev/i2c-3` 做回声消除参考）+ `AlsaRecorder` 直采。
- 卡 3、96 kHz、2ch，绕过 AudioFlinger（文档记录）。
- 现状：`EarManager` 用 `AudioRecord`/`AudioSource.MIC` 16 kHz 单声道，无 AEC 参考。
- **可复用**：`preinstall/GowildVoice_gongban.apk` 里的 `libcae.so`、`.jet` 音色、讯飞 SDK。
- 风险：CAE 与 AudioFlinger 争用同一 PCM，必须互斥；96 kHz 待实测。

---

## 5. 屏幕 / 表情 / 可视化

- 表情：`com.gowild.action.face_gif`（现在仍在用）。
- **音乐可视化只存在于 `com.gowild.voiceserver.man`**（`MediaShowActivity`/`MusicShowView`/`Visualizer`），
  而该包被 `install-recovery.sh` 开机 `pm disable` → 播放音乐时屏幕无动态。
- 这条路要么重新启用该包（整栈风险），要么把 `MusicShowView` 的绘制逻辑搬进 `com.xiaobai.player`。

---

## 6. 明确不可复用 / 需谨慎

| 项 | 原因 |
|---|---|
| 整包线刷 | 重写 `/system` + 清空 `/data` |
| `IFlytekService` | `init.sun6i.rc` 有 service 但镜像内无该二进制，开机必 exec 失败（悬空） |
| 禁用整个 `com.gowild.gif` | 会带走 `DeviceTurnReceiver` |
| 开机无条件发 `turn*` | 破坏用户物理标定 |

---

## 7. 建议优先级

1. **头部回中**：先用广播验证 `turn_center`，再决定是否把 `set_mark(2)` 改回 4（或建立校准控制器）。
2. **夜间静音**：用 `pa_mute`，比把音量压到 step 3 更彻底。
3. **音乐可视化**：搬 `MusicShowView` 进 player，避免启用旧栈。
4. **麦克风**：只在实测确认延迟瓶颈后才引入 CAE 直采。

## Sources

镜像与反编译为本次只读产物：`/tmp/gifx/out/...`、`/tmp/gv/out/...`、`/tmp/dg/o/...`。
基线：`/root/fw/device_backup/现系统基线与根因.md`、`/root/fw/device_backup/state/lsmod.txt`、`/root/fw/work_init.sun6i.rc`、`/root/fw/boot_out/ramdisk/init.rc`。
