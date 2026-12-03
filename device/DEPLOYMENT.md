# Android 4.4 本地启动恢复与受限 mixer

本文件保留原子任务实现说明：当时仅创建主机文件，没有执行 ADB、远程写入、remount 或重启。随后主代理的历史资源/最终启动脚本部署已读回，见 `../docs/progress.md`；文件部署不等于新版APK/真实重启验收。前一阶段仅文档整理与只读核验；用户随后要求分批导入，目前只完成已有基础资源读回和候选/旧版备份的私有目录存放，**未安装、未启用候选、未重启**，见 `../docs/safe-import-next-steps.md`。

最新头部目标是空闲保持校准物理中心、互动允许受控转动、正常结束安全回同一中心；本文件的“启动不发电机广播”是开机保护，并不表示永久禁止互动运动。校准/限位/保护/回中尚未验收，不能直接恢复原厂自动转头，见 `../docs/development-goals.md` 和 `../docs/hardware-map.md`。

## 精确目标和权限

- `device/install-recovery.sh` → `/system/etc/install-recovery.sh`，root:root，0755。
- `device/hardware/cgi-bin/mixer` → `/data/local/xiaobai-hardware/cgi-bin/mixer`，root:root，0755。
- `device/hardware/cgi-bin/audio_profile` → `/data/local/xiaobai-hardware/cgi-bin/audio_profile`，root:root，0755；仅允许固定step范围和固定麦克风配置，逐项读回。
- `device/data/xiaobai-qa.json` → `/data/local/tmp/xiaobai-qa.json`，root:root，0644；只读答案资源，不放凭据。
- `/data/local/xiaobai-hardware` 和 `cgi-bin` 必须 root:root，0755，应用不可写；该 docroot 不放任何其他 CGI、链接或敏感文件。
- 无须也禁止 chmod 666 `/dev/snd/*`、给应用 root 或 audio 组。
- 保留原启动脚本/权限/hash，安装后恢复 `/system` 只读，读回验证；再由主代理真实断电启动验证。

## 启动行为

前台仅设置 TCP ADB 5555、stop/start adbd，然后通过 BusyBox setsid + timeout 120 分离有限后台任务并 exit 0。不在 init 前台调用 pm/am。

后台尽早修复 gifSP.xml 的两项 true→false；保持其他 XML 和文件归属。最多等待 sys.boot_completed，整体硬上限 120 秒，每个 Binder/硬件调用单独 timeout 2 秒。完成后禁用五个包和两个精确接收器，启动现有 8080 网页服务以及只绑定 127.0.0.1:8766 的硬件服务；检查 `/proc/*/cmdline` 避免重复启动相同命令的 httpd。启动 PlayerService，再发 -1→144→102，4 秒后有限重试一次。**不发 turn_center 或任何自动电机动作**，保留用户手动朝向；没有电机校准、EEPROM 保存或测试 JNI。

这个 BSP 的标准 volume_music 键不可靠，优先读取应用私有 `player_settings.xml` 的 `volume_step`；合法 3..15，0..2 映射为3；私有值缺失/异常才读系统键，再回退10/15。北京时间22:00–07:59启动硬件先限制为3，08:00恢复由端侧服务管理。开关13→19严格先于Lineout和Master，随后逐项读回。MIC1 amp=4/7、ADC=5、MIC1_G stage=5为暂定防削波配置，不保证远场效果；音频HAL路由可覆盖增益，应用在启动/开播时通过受限`audio_profile`接口再应用并验证。

日志 `/data/local/tmp/xiaobai-boot.log` 每次启动覆盖，任务有限，无凭据。无线 root ADB 5555 是用户明确要求的维护口，应仅在可信隔离 LAN 使用。

## 接口

根进程命令：`/system/xbin/busybox httpd -p 127.0.0.1:8766 -h /data/local/xiaobai-hardware`。

- 仅 GET，REMOTE_ADDR 必须严格等于 127.0.0.1。
- `/cgi-bin/mixer?step=N`，原样十进制 N=3..15，拒绝重复/额外参数、URL 编码、前导零、注入串。
- Lineout=floor(N*31/15)，Master=floor(N*63/15)，开关13和19开启；逐项检查退出码，并验证最终读回。
- 成功 `{"ok":true,"step":8,"lineout":16,"master":33}`；无 query 只读返回 `{"ok":true,"lineout":...,"master":...}`。
- 非法400、远程403、方法405、硬件/锁异常503；仅固定 JSON 错误，不回显参数、shell、路径。
- 每个 tinymix 有1秒硬上限；原子目录锁拒绝并发而不等待。普通退出/TERM清锁；冷启动检测硬件httpd尚未运行时会用rmdir清理空残留锁，再启动监听。运行中的CGI被SIGKILL可能残留锁，主代理需确认没有正在处理的CGI再清理，避免误删活锁。
- 支持 `Master Playback Volume: 49` 等精确名称数字输出；13/19 按 `Audio Spk Switch: On` / `Audio speaker out: On` 验证。未知格式故障关闭。

root 服务不会区分不同本地应用；权限只限这个固定音量范围，不是认证通用 root。不要通过8080或远程后端代理该端口。

## 主机复现

`python3 tests/test_device_boot.py`

仅在 scratch 临时目录执行真正 shell、BusyBox timeout/httpd 和持久化假 tinymix；包含原损坏 sed 的运行时复现（sh -n仍返回0），不访问真实声卡。`XB_*` 环境变量为可信主机测试注入，不映射任何HTTP参数。生产启动不设置这些覆盖变量。
