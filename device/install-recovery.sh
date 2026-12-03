#!/system/bin/sh
# Host tests inject absolute command/path wrappers; production uses these defaults.
SYS=${XB_SYSTEM_BIN:-/system/bin}
BB=${XB_BUSYBOX:-/system/xbin/busybox}
PREFS=${XB_PREFS:-/data/data/com.gowild.gif/shared_prefs/gifSP.xml}
LOG=${XB_BOOT_LOG:-/data/local/tmp/xiaobai-boot.log}
PROC=${XB_PROC_ROOT:-/proc}
PLAYER_PREFS=${XB_PLAYER_PREFS:-/data/data/com.xiaobai.player/shared_prefs/player_settings.xml}
MIX=${XB_TINYMIX:-/system/bin/tinymix}
run() {
    # BSP pm/settings have no shebang: timeout execve needs an explicit shell.
    # Restrict interpretation to known script entry points, not native tools.
    case "$1" in
        "$SYS/pm"|"$SYS/settings") "$BB" timeout 2 "$SYS/sh" "$@" >/dev/null 2>&1 ;;
        *) "$BB" timeout 2 "$@" >/dev/null 2>&1 ;;
    esac
}
boot_error() { setup_failed=1; "$BB" printf '%s\n' "$*"; }
setup_run() {
    label=$1; shift
    run "$@"
    rc=$?
    [ "$rc" = 0 ] || { boot_error "$label rc=$rc"; return 1; }
}
mixer_set() {
    run "$MIX" "$1" "$2"
    rc=$?
    [ "$rc" = 0 ] || { boot_error "mixer_write_failed control=$1 rc=$rc"; return 1; }
}
mixer_readback() {
    output=$("$BB" timeout 2 "$MIX" "$1" 2>/dev/null)
    rc=$?
    [ "$rc" = 0 ] || { boot_error "mixer_read_failed control=$1 rc=$rc"; return 1; }
    # Numeric requests return named controls, optionally with a range suffix.
    case "$output" in
        "$2: "*) value=${output#"$2: "} ;;
        "$1: "*) value=${output#"$1: "} ;;
        *) boot_error "mixer_readback_invalid control=$1"; return 1 ;;
    esac
    case "$value" in
        *" "*)
            suffix=${value#* }
            case "$suffix" in
                "(range 0->"*")")
                    range=${suffix#"(range 0->"}; range=${range%")"}
                    case "$range" in ''|*[!0-9]*) boot_error "mixer_readback_invalid control=$1"; return 1 ;; esac
                    value=${value%% *} ;;
                *) boot_error "mixer_readback_invalid control=$1"; return 1 ;;
            esac ;;
    esac
    case "$1:$value" in 13:On|19:On) value=1 ;; 13:Off|19:Off) value=0 ;; esac
    case "$value" in
        0|[1-9]|[1-9][0-9]) ;;
        *) boot_error "mixer_readback_invalid control=$1"; return 1 ;;
    esac
    [ "$value" = "$3" ] || {
        boot_error "mixer_readback_mismatch control=$1 expected=$3 actual=$value"
        return 1
    }
}
# Ignore HUP before fork; setsid separates every long-lived service from the
# finite postboot timeout's process group. Close all inherited session I/O.
detach() {
    ( trap '' HUP
      exec "$BB" setsid "$@"
    ) </dev/null >>"$LOG" 2>&1 &
}
http_running() {
    expected=$("$BB" printf 'httpd\n-p\n%s\n-h\n%s' "$1" "$2")
    for file in "$PROC"/[0-9]*/cmdline; do
        [ -r "$file" ] || continue
        args=$("$BB" tr '\000' '\n' <"$file" 2>/dev/null)
        case "$args" in
            "busybox
$expected"|"$BB
$expected"|"/system/xbin/busybox
$expected") return 0 ;;
        esac
    done
    return 1
}
start_http() {
    http_running "$1" "$2" && return 0
    detach "$BB" httpd -p "$1" -h "$2"
    # Bound readiness observation, never wrap a resident daemon in timeout.
    for web_attempt in 1 2 3; do
        "$BB" sleep 1
        http_running "$1" "$2" && return 0
    done
    boot_error "http_start_failed bind=$1 root=$2"
    return 1
}
nightmute_running() {
    npid=$("$BB" cat "$nm/run.lock/pid" 2>/dev/null)
    case "$npid" in ''|*[!0-9]*) return 1 ;; esac
    [ -r "$PROC/$npid/cmdline" ] || return 1
    nargs=$("$BB" tr '\000' '\n' <"$PROC/$npid/cmdline" 2>/dev/null)
    case "$nargs" in
        "$SYS/sh
$nm/nightmute.sh
loop"|"$BB
sh
$nm/nightmute.sh
loop") return 0 ;;
    esac
    return 1
}
start_watchdog() {
    # watchdog owns its persistent flock inode and boot/start-time metadata.
    # Never unlink run.lock here, or trust a recycled numeric PID ourselves.
    "$BB" timeout -s KILL 2 "$SYS/sh" "$wb/watchdog.sh" status >/dev/null 2>&1 && return 0
    ( trap '' HUP
      exec "$BB" setsid "$SYS/sh" "$wb/watchdog.sh" loop
    ) </dev/null >>"$wb/boot.out" 2>&1 &
    for watchdog_attempt in 1 2 3; do
        "$BB" sleep 1
        "$BB" timeout -s KILL 2 "$SYS/sh" "$wb/watchdog.sh" status >/dev/null 2>&1 && return 0
    done
    boot_error watchdog_start_failed
    return 1
}
repair_prefs() {
    if [ -f "$PREFS" ]; then
        "$BB" timeout 2 "$BB" sed -i \
            -e 's/\(name="system_uncomplete"[[:space:]]*value="\)true"/\1false"/g' \
            -e 's/\(name="boot_uncomplete"[[:space:]]*value="\)true"/\1false"/g' \
            "$PREFS" 2>/dev/null
        rc=$?
        [ "$rc" = 0 ] || boot_error "prefs_failed rc=$rc"
    fi
}
if [ "${1:-}" = --postboot ]; then
    setup_failed=0
    "$BB" printf '%s\n' boot_setup_start
    # 硬件服务（com.xiaobai.hardware）在 boot_completed 之前就起来了，比下面那段
    # mixer_profile 更早。控制节点必须在这之前放开权限，否则服务首次探测拿到
    # "Failed to open mixer"，音量会掉到下限并一直重试失败。
    [ -e /dev/snd/controlC0 ] && "$BB" chmod 0666 /dev/snd/controlC0
    # MCU 上电后自己会做一次归零，把头部推到最左；固件层没法关掉这一步。唯一的办法是
    # 在 Android 起来之前就抢先发"使能 + 回中"。但只发一次不够：MCU 归零需要几秒，
    # 早于它准备好的帧会被丢掉，于是头部一路贴左，直到硬件服务（约 uptime 39s）来救。
    # 所以这里在后台反复重发，直到硬件服务进程出现就自动退出，把左偏窗口压到最短。
    motor_center() {
        [ -e /dev/ttyS3 ] || return 0
        "$BB" stty -F /dev/ttyS3 115200 raw -echo 2>/dev/null
        # 使能：55 AA 00 03 01 01 03 0D
        "$BB" printf '\125\252\000\003\001\001\003\015' >/dev/ttyS3 2>/dev/null
        "$BB" usleep 50000 2>/dev/null || "$BB" sleep 1
        # 回中(预设1)：55 AA 00 03 02 01 00 0D
        "$BB" printf '\125\252\000\003\002\001\000\015' >/dev/ttyS3 2>/dev/null
        "$BB" printf '%s\n' "motor_center_boot uptime=$("$BB" cut -d' ' -f1 /proc/uptime 2>/dev/null)"
        return 0
    }
    # 串口写不是 Binder，但循环不能阻塞 init 的后续步骤，所以放到后台。
    motor_center_loop() {
        n=0
        while [ "$n" -lt 30 ]; do
            # 硬件服务一旦接管就停手，避免两个进程抢 /dev/ttyS3。
            if "$BB" ps 2>/dev/null | "$BB" grep -q 'com\.xiaobai\.hardware'; then
                "$BB" printf '%s\n' "motor_center_handoff uptime=$("$BB" cut -d' ' -f1 /proc/uptime 2>/dev/null)"
                return 0
            fi
            motor_center >/dev/null 2>&1
            n=$((n + 1))
            "$BB" sleep 1
        done
        return 0
    }
    motor_center
    motor_center_loop &
    # The watchdog must not depend on the boot_completed wait below: on this slow
    # BSP that wait can expire, and everything after it (including the watchdog
    # itself) was being skipped. Start it first; the call later is idempotent.
    wb=${XB_WATCHDOG_DIR:-/data/local/xiaobai-watchdog}
    [ -f "$wb/watchdog.sh" ] && start_watchdog
    repair_prefs
    # MCU 头部转向串口是 115200 8N1，termios 默认 9600：不显式设置时写进去的帧
    # MCU 听不懂，表现为开机后头部一直贴最左、发回中帧也无效。原厂 GIF 应用不再
    # 开机握手，所以这里必须自己设一次（硬件模块写帧前也会再设一遍兜底）。
    if [ -e /dev/ttyS3 ]; then
        setup_run "uart_baud_failed" "$BB" stty -F /dev/ttyS3 115200 raw -echo
    fi
    remaining=${XB_BOOT_MAX:-180}
    case "$remaining" in ''|*[!0-9]*) remaining=180 ;; esac
    [ "$remaining" -le 180 ] 2>/dev/null || remaining=180
    ready=0
    while [ "$remaining" -gt 0 ]; do
        if [ "$("$BB" timeout 1 "$SYS/getprop" sys.boot_completed 2>/dev/null)" = 1 ]; then
            ready=1
            break
        fi
        remaining=$((remaining - 1))
        "$BB" sleep 1
    done
    # A slow boot_completed must delay, not cancel, the whole profile: the mixer
    # permission/chmod and player service start still matter when the prop is late.
    [ "$ready" = 1 ] || echo boot_timeout_continuing
    # [opt3] 只为"尚未禁用"的整包目标发 pm disable。
    # pm list packages -d 一次性取回全部已禁用包（adb/串口环境下输出带
    # 全角冒号前缀字段，解析前需 tr -d 去除）。
    # 组件级目标（com.gowild.gif/...）保持每次都执行 —— 解析 dumpsys 组件态易误判，
    # 一旦误判会漏禁，得不偿失。
    disabled_pkgs=" $("$BB" timeout 5 "$SYS/sh" "$SYS/pm" list packages -d 2>/dev/null \
                       | "$BB" tr -d '\r' | "$BB" sed -n 's/^package://p' | "$BB" tr '\n' ' ') "
    for target in \
        com.gowild.voiceserver.man \
        com.zhcgwc.otaupdate \
        com.gowild.factorytest \
        com.gowild.gif/com.gowild.readface.ListenNetStateReceiver \
        com.gowild.gif/com.gowild.test.TestReceiver; do
        case "$target" in
            */*) ;;                                                  # 组件级不跳过
            *) case "$disabled_pkgs" in *" $target "*) continue ;; esac ;;
        esac
        setup_run "disable_failed target=$target" "$SYS/pm" disable "$target"
    done
    # The voice volume command stores its chosen step in the hardware module's own
    # files; prefer it so a spoken setting survives a reboot.
    step=$("$BB" timeout 2 "$BB" sed -n 's/^\([0-9][0-9]*\)$/\1/p' /data/data/com.xiaobai.hardware/files/volume_step 2>/dev/null)
    case "$step" in
        0|1) step=2 ;;
        2|3|4|5|6|7|8|9|10|11|12|13|14|15) ;;
        *)
            # This BSP does not persist the standard volume_music key. Prefer the
            # service's private daytime value; invalid/missing XML falls back safely.
            step=$("$BB" timeout 2 "$BB" sed -n \
                's/.*<int name="volume_step" value="\([0-9][0-9]*\)"[[:space:]]*\/>.*/\1/p' \
                "$PLAYER_PREFS" 2>/dev/null)
            case "$step" in
                0|1) step=2 ;;
                3|4|5|6|7|8|9|10|11|12|13|14|15) ;;
                *)
                    step=$("$BB" timeout 2 "$SYS/sh" "$SYS/settings" get system volume_music 2>/dev/null)
                    case "$step" in 0|1) step=2 ;; 2|3|4|5|6|7|8|9|10|11|12|13|14|15) ;; *) step=10 ;; esac ;;
            esac ;;
    esac
    # Clamp the boot hardware profile before the app opens any audio channel.
    # Asia/Shanghai has no DST; the legacy toolbox supports POSIX TZ=CST-8.
    hour=$(TZ=CST-8 "$BB" timeout 2 "$SYS/date" +%H 2>/dev/null)
    case "$hour" in 22|23|00|01|02|03|04|05|06|07) step=3 ;; esac
    # 夜间硬件静音交给 nightmute 守护（23:00-07:00，闹钟例外）；不覆盖白天档位。
    night_now=0; case "$hour" in 23|00|01|02|03|04|05|06) night_now=1 ;; esac
    lineout=$((step * 31 / 15))
    master=$((step * 63 / 15))
    # The voice volume command moves the codec line-out gain from the app process;
    # let it open the mixer node (nothing else on this device is widened).
    [ -e /dev/snd/controlC0 ] && "$BB" chmod 0666 /dev/snd/controlC0
    # Amp enable reinitializes output registers: switches must precede volumes.
    mixer_set 13 1
    mixer_readback 13 'Audio Spk Switch' 1
    mixer_set 19 1
    mixer_readback 19 'Audio speaker out' 1
    mixer_set 9 "$lineout"
    mixer_set 0 "$master"
    mixer_readback 9 'Lineout volume control' "$lineout"
    mixer_readback 0 'Master Playback Volume' "$master"
    # Provisional anti-clipping profile, NOT a far-field sensitivity guarantee.
    # Audio HAL route changes may reset these gains later; boot verifies only now.
    mixer_set 7 4
    mixer_set 12 5
    mixer_set 1 5
    mixer_readback 7 'MIC1 boost AMP gain control' 4
    mixer_readback 12 'ADC input gain ctrl' 5
    mixer_readback 1 'MIC1_G boost stage output mixer control' 5
    # Capture-control writes can also reset master; make master the last write.
    mixer_set 0 "$master"
    mixer_readback 0 'Master Playback Volume' "$master"
    # stdout is already redirected by the launcher: do not reopen $LOG here.
    "$BB" printf '%s\n' "mixer_profile step=$step"
    # nightmute 守护：只写 /sys/class/pa_mute 与 ctl 13/0/9，不碰马达/串口。
    nm=${XB_NIGHTMUTE_DIR:-/data/local/xiaobai-nightmute}
    if [ -f "$nm/nightmute.sh" ]; then
        if ! nightmute_running; then
            "$BB" rm -rf "$nm/run.lock" 2>/dev/null
            ( trap '' HUP
              exec "$BB" setsid "$SYS/sh" "$nm/nightmute.sh" loop
            ) </dev/null >>"$nm/boot.out" 2>&1 &
        fi
    fi
    "$BB" printf '%s\n' "nightmute_launched night=$night_now"
    start_http 8080 /data/local/www
    if ! http_running 127.0.0.1:8766 /data/local/xiaobai-hardware; then
        # No listener means no live CGI owner: safely clear cold-boot stale lock.
        "$BB" rmdir /data/local/tmp/xiaobai-mixer.lock 2>/dev/null
        start_http 127.0.0.1:8766 /data/local/xiaobai-hardware
    fi
    # No unconditional servo action: preserve the user's physical calibration.
    setup_run player_failed "$SYS/am" startservice -n com.xiaobai.player/.LocalAudioService
    # 音乐频谱动效常驻服务（com.xiaobai.musicshow，自签名，装于 /data/app）。
    # 仅轮询 isMusicActive() 并展示全屏频谱；不碰串口/马达/turn 广播/face_gif。
    setup_run musicshow_failed "$SYS/am" startservice -n com.xiaobai.musicshow/.MusicShowService
    # 局域网串流接收端（AirPlay/DLNA，com.waxrain.airplaydmr）。用户明确要求保留：
    # 之前它被本脚本禁用，导致手机投送/串流看不到设备。它只监听网络端口，
    # 不碰串口/麦克风；实测与语音识别并行无冲突。
    # 只起接收服务，不起设置界面：WaxPlayerSetting 留在返回栈里会在表情页退场时
    # 被系统重新前台化，用户会看到串流设置页突然盖住表情（实测 0x40000000 也
    # 不能可靠销毁它）。直接 startservice 后 5000 端口照常监听，且没有 UI。
    setup_run airplay_failed "$SYS/am" startservice -n com.waxrain.airplaydmr/com.waxrain.airplaydmr.WaxPlayService
    # 4264: (re)start the local service watchdog. It restarts only the installed
    # new-generation services and the two loopback httpd listeners; it never
    # touches the serial port, vendor face/turn broadcasts, adbd or pm state,
    # and self-suspends while $WB/PAUSE exists.
    wb=${XB_WATCHDOG_DIR:-/data/local/xiaobai-watchdog}
    if [ -f "$wb/watchdog.sh" ]; then
        start_watchdog
    else
        boot_error watchdog_missing
    fi
    # The mixer CGI is stateless and reads ALSA live. No HTTP resync needed.
    for attempt in 1 2; do
        for status in -1 144 102; do
            setup_run "face_failed status=$status" "$SYS/am" broadcast -a com.gowild.action.face_gif --ei status "$status"
        done
        [ "$attempt" = 2 ] || "$BB" sleep "${XB_LATE_DELAY:-4}"
    done
    if [ "$setup_failed" = 0 ]; then
        echo boot_setup_done
    else
        echo boot_setup_failed
    fi
    exit "$setup_failed"
fi
# Do not make Binder calls here: init's class-main startup must never wait on AMS.
# 但串口写不是 Binder。MCU 上电自检会把头部推到最左，这是固件阶段，Android 无法阻止；
# 唯一能做的是在 init 第一现场就发"使能+回中"，把左偏停留时间压到最短。
# 只做一次极短的写（stty + 8 字节），不做任何 sleep 阻塞 init。
if [ "${1:-}" = "" ] && [ -e /dev/ttyS3 ]; then
    "$BB" stty -F /dev/ttyS3 115200 raw -echo 2>/dev/null
    "$BB" printf '\125\252\000\003\001\001\003\015' >/dev/ttyS3 2>/dev/null
    "$BB" printf '\125\252\000\003\002\001\000\015' >/dev/ttyS3 2>/dev/null
fi
"$SYS/setprop" service.adb.tcp.port 5555
"$SYS/stop" adbd
"$SYS/start" adbd
# Detach from init's process group; total setup budget is 120 seconds.
( trap '' HUP
  exec "$BB" setsid "$BB" timeout 300 "$SYS/sh" "$0" --postboot
) </dev/null >"$LOG" 2>&1 &
exit 0
