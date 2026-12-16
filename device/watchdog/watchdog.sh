#!/system/bin/sh
# Xiaobai local service watchdog v1 (task 4264).
# Monitors ONLY the installed new-generation services and restarts them when dead:
#   com.xiaobai.core (foreground service)
#   com.xiaobai.{player,hardware,voice,weather,input,bilimusic}
#   busybox httpd on 8080 (panel) and 127.0.0.1:8766 (mixer bridge)
# Deliberately never does: serial/motor writes, face_gif/turn broadcasts, adbd,
# tinymix changes, reboots, or starting the CoreActivity UI.
# One deliberate exception (loop-20261216 §七 #4 headpress-revive): the
# voiceserver RSS tripwire below may `pm disable com.gowild.voiceserver.man`
# when it leaks past VS_RSS_LIMIT_KB — the head press dies, the box survives.
# Usage: watchdog.sh loop      (daemon; single-instance via run.lock)
#        watchdog.sh check    (one pass, prints status lines, exits)
#        watchdog.sh pause    (touch PAUSE: stop restarts until removed)
#        watchdog.sh resume   (remove PAUSE)
# Additionally, once every LOG_EVERY seconds it dumps the current logcat plus a
# small memory/process/IO snapshot into a bounded rolling file
# (/data/local/tmp/xiaobai-log/xiaobai-log.txt) and clears the buffer, so the
# hours before the next freeze survive a reboot.
WB=${XB_WATCHDOG_DIR:-/data/local/xiaobai-watchdog}
SYS=${XB_SYSTEM_BIN:-/system/bin}
BB=${XB_BUSYBOX:-/system/xbin/busybox}
PROC=${XB_PROC_ROOT:-/proc}
LOGF="$WB/watchdog.log"
STATEF="$WB/state"
LOCK="$WB/run.lock"
PAUSE="$WB/PAUSE"
POLL=${XB_POLL:-20}
CORE_COOLDOWN=${XB_CORE_COOLDOWN:-60}
MOD_COOLDOWN=${XB_MOD_COOLDOWN:-120}
AUDIO_COOLDOWN=${XB_AUDIO_COOLDOWN:-180}
# Core crash-loop breaker: N starts inside WINDOW seconds trips a BACKOFF.
CORE_STORM_WINDOW=${XB_CORE_STORM_WINDOW:-600}
CORE_STORM_MAX=${XB_CORE_STORM_MAX:-3}
# voiceserver RSS tripwire (§七 #4): 256MB default. Samples go to a bounded
# rolling log (24h at 20s poll) so the trend survives the observation window.
VS_RSS_LIMIT_KB=${XB_VS_RSS_LIMIT_KB:-262144}
VS_RSS_LOG="$WB/voiceserver-rss.log"

MODULES='com.xiaobai.player/.LocalAudioService
com.xiaobai.hardware/.LocalHardwareService
com.xiaobai.voice/.VoiceService
com.xiaobai.weather/.WeatherService
com.xiaobai.input/.LocalInputService
com.xiaobai.bilimusic/.BiliMusicService
com.xiaobai.musicshow/.MusicShowService'

log() {
    # Timestamp every event: a bare "core restarted" line cannot attribute a
    # reappearing process to the watchdog, because AMS may rebind it itself.
    stamp=$("$SYS/date" '+%Y-%m-%dT%H:%M:%S%z' 2>/dev/null)
    case "$stamp" in ''|*[!0-9T:+-]*) stamp=unknown ;; esac
    "$BB" printf '%s %s\n' "$stamp" "$*" >>"$LOGF" 2>/dev/null
    # keep the log ring small
    "$BB" tail -n 200 "$LOGF" >"$LOGF.tmp" 2>/dev/null && "$BB" mv "$LOGF.tmp" "$LOGF" 2>/dev/null
}

# Evidence capture. The device only keeps logcat in RAM, so the next reboot
# deletes the hours before whatever froze it — exactly the case that matters.
# Every LOG_EVERY seconds dump the current buffer plus a small system snapshot
# to a bounded rolling file, then clear the buffer.  Bounded so it can never
# turn into the IO stall it is meant to explain.
LOGDIR=${XB_LOG_DIR:-/data/local/tmp/xiaobai-log}
LOG_EVERY=${XB_LOG_EVERY:-360}
LOGFILE="$LOGDIR/xiaobai-log.txt"
LOGKEEP=$((1024 * 256))

logdump() {
    "$BB" mkdir -p "$LOGDIR" 2>/dev/null || return 0
    now=$("$SYS/date" +%s 2>/dev/null)
    last=$("$BB" cat "$WB/logdump.last" 2>/dev/null)
    case "$now" in ''|*[!0-9]*) now=0 ;; esac
    case "$last" in ''|*[!0-9]*) last=0 ;; esac
    [ "$now" -ge 1 ] && [ $((now - last)) -lt "$LOG_EVERY" ] && return 0
    [ "$now" -ge 1 ] && "$BB" printf '%s\n' "$now" >"$WB/logdump.last" 2>/dev/null
    st=$("$SYS/date" '+%Y-%m-%dT%H:%M:%S%z' 2>/dev/null)
    case "$st" in ''|*[!0-9T:+-]*) st=unknown ;; esac
    "$SYS/logcat" -d -v time >>"$LOGFILE" 2>/dev/null
    "$BB" printf '\n=== snapshot %s ===\n' "$st" >>"$LOGFILE" 2>/dev/null
    "$BB" cat /proc/meminfo 2>/dev/null | "$BB" grep -E "^(MemTotal|MemAvailable|Buffers|Cached|SwapTotal|SwapFree)" >>"$LOGFILE" 2>/dev/null
    "$BB" cat /proc/loadavg 2>/dev/null >>"$LOGFILE" 2>/dev/null
    "$BB" uptime >>"$LOGFILE" 2>/dev/null
    "$BB" ps -A -o PID,PPID,PR,NI,COMM 2>/dev/null >>"$LOGFILE" 2>/dev/null
    "$BB" cat /sys/class/block/*/stat 2>/dev/null >>"$LOGFILE" 2>/dev/null
    "$BB" tail -n 60 "$WB/watchdog.log" >>"$LOGFILE" 2>/dev/null
    "$BB" tail -c "$LOGKEEP" "$LOGFILE" >"$LOGFILE.tmp" 2>/dev/null && \
        "$BB" mv "$LOGFILE.tmp" "$LOGFILE" 2>/dev/null
    # Fresh buffer for the next cycle; the dump above is already on disk.
    "$SYS/logcat" -c 2>/dev/null
}

# exact cmdline of app procs is the package name
pkg_pid() {
    for d in "$PROC"/[0-9]*; do
        [ -r "$d/cmdline" ] || continue
        c=$("$BB" tr '\000' ' ' <"$d/cmdline" 2>/dev/null)
        # /proc cmdlines are NUL-padded; strip all trailing spaces
        while [ "${c% }" != "$c" ]; do c=${c% }; done
        [ "$c" = "$1" ] && { "$BB" basename "$d"; return 0; }
    done
    return 1
}

proc_cmdline() {
    [ -r "$1/cmdline" ] || return 1
    "$BB" tr '\000' ' ' <"$1/cmdline" 2>/dev/null
}

httpd_matches() { # procdir port hostdir; exact argv, never shell substrings
    [ -r "$1/cmdline" ] || return 1
    c=$("$BB" tr '\000' '\n' <"$1/cmdline" 2>/dev/null) || return 1
    expected=$("$BB" printf 'httpd\n-p\n%s\n-h\n%s' "$2" "$3")
    case "$c" in
        "busybox
$expected"|"$BB
$expected"|"/system/xbin/busybox
$expected") return 0 ;;
    esac
    return 1
}

httpd_pids() {
    for d in "$PROC"/[0-9]*; do
        [ -r "$d/cmdline" ] || continue
        httpd_matches "$d" "$1" "$2" && "$BB" basename "$d"
    done
}

http_health() { # name URL; whole request has a hard wall-clock deadline
    if [ "$1" = mixer_bridge ]; then
        web_body=$("$BB" timeout -s KILL 4 "$BB" wget -q -O - "$2" 2>/dev/null) || return 1
        # Contract of the query-free mixer CGI, including bounded control values.
        echo "$web_body" | "$BB" grep -Eq '^\{"ok":true,"lineout":([0-9]|[12][0-9]|3[01]),"master":([0-9]|[1-5][0-9]|6[0-3])\}$'
    else
        "$BB" timeout -s KILL 4 "$BB" wget -q -O /dev/null "$2" >/dev/null 2>&1
    fi
}

# Re-read immediately before every state-changing operation. A touch can still
# race the action; strong isolation requires an exclusive probe supervisor.
paused_now() { [ -f "$PAUSE" ]; }

check_httpd() { # name bind root read-only URL
    web_name=$1; web_bind=$2; web_root=$3; web_url=$4
    web_pids=$(httpd_pids "$web_bind" "$web_root")
    if [ -n "$web_pids" ] && http_health "$web_name" "$web_url"; then
        echo "$web_name: up"
        return
    fi
    echo "$web_name: DOWN"
    if [ "$paused" = 1 ] || [ -f "$PAUSE" ]; then
        echo "$web_name: skipped(paused)"
        return
    fi
    web_last=$(state_get "${web_name}_last")
    if [ "$now" = 0 ] || { [ "$web_last" != 0 ] && [ $((now - web_last)) -lt "${XB_WEB_COOLDOWN:-120}" ]; }; then
        echo "$web_name: on cooldown"
        return
    fi
    paused_now && { echo "$web_name: skipped(paused)"; return; }
    state_set "${web_name}_last" "$now"
    for web_pid in $web_pids; do
        httpd_matches "$PROC/$web_pid" "$web_bind" "$web_root" || continue
        paused_now && { echo "$web_name: skipped(paused)"; return; }
        "$BB" kill -TERM "$web_pid" 2>/dev/null
        if httpd_matches "$PROC/$web_pid" "$web_bind" "$web_root"; then
            "$BB" sleep 1
            # Pause may have been requested during the grace period.
            if httpd_matches "$PROC/$web_pid" "$web_bind" "$web_root"; then
                paused_now && { echo "$web_name: skipped(paused)"; return; }
                "$BB" kill -KILL "$web_pid" 2>/dev/null
            fi
        fi
    done
    # Never launch a duplicate while the previous listener is still exiting.
    if [ -n "$(httpd_pids "$web_bind" "$web_root")" ]; then
        echo "$web_name: waiting for exit"
        return
    fi
    paused_now && { echo "$web_name: skipped(paused)"; return; }
    "$BB" setsid "$BB" httpd -p "$web_bind" -h "$web_root" >/dev/null 2>&1 &
    log "$web_name restarted"
    echo "$web_name: restarted"
}

# pid of the system mediaserver (cmdline path ends in "mediaserver")
mediaserver_pid() {
    for d in "$PROC"/[0-9]*; do
        c=$(proc_cmdline "$d") || continue
        # /proc cmdlines are NUL-padded; proc_cmdline turns the trailing NUL
        # into a space, so strip trailing spaces before matching
        while [ "${c% }" != "$c" ]; do c=${c% }; done
        case "$c" in mediaserver|*/mediaserver) "$BB" basename "$d"; return 0 ;; esac
    done
    return 1
}

state_get() { # key
    v=$("$BB" sed -n "s/^$1=//p" "$STATEF" 2>/dev/null | "$BB" tail -1)
    case "$v" in ''|*[!0-9]*) echo 0 ;; *) echo "$v" ;; esac
}
state_set() { # key value
    paused_now && return 1
    "$BB" printf '%s=%s\n' "$1" "$2" >>"$STATEF"
    "$BB" tail -n 40 "$STATEF" >"$STATEF.tmp" 2>/dev/null && "$BB" mv "$STATEF.tmp" "$STATEF" 2>/dev/null
}

# --- core death evidence, cause attribution, crash-loop breaker -------------
# A bare "core restarted" line cannot answer "why": install churn, an am
# force-stop, an LMK kill and a real crash all look identical from the pid
# probe. Capture the tail of the buffer plus a reason before every start, and
# stop hammering a core that cannot stay up.

core_death_reason() { # -> install|forced|lmk|died
    # No pm on PATH (test harness, stripped build): we cannot prove an install
    # is running, so treat it as a plain death rather than silently skipping.
    [ -x "$SYS/pm" ] || { echo died; return; }
    if ! "$SYS/pm" path com.xiaobai.core >/dev/null 2>&1; then
        echo install
        return
    fi
    cdr=$("$SYS/logcat" -d -v brief 2>/dev/null | "$BB" grep -E "com\.xiaobai\.core" | "$BB" tail -n 40)
    case "$cdr" in
        *"Force stopping com.xiaobai.core"*|*"force stop"*) echo forced ;;
        *lowmemorykiller*|*"Kill 'com.xiaobai.core'"*|*"lmkd"*) echo lmk ;;
        *) echo died ;;
    esac
}

capture_core_death() { # reason
    ccd=$WB/deaths
    "$BB" mkdir -p "$ccd" 2>/dev/null || return 0
    cct=$("$SYS/date" '+%Y%m%d-%H%M%S' 2>/dev/null)
    case "$cct" in ''|*[!0-9-]*) cct=unknown ;; esac
    {
        "$BB" printf 'reason=%s now=%s\n' "$1" "$("$SYS/date" '+%Y-%m-%dT%H:%M:%S%z')"
        "$BB" printf -- '-- XiaobaiCore / crash tail --\n'
        "$SYS/logcat" -d -v time 2>/dev/null | "$BB" grep -E "XiaobaiCore|AndroidRuntime|xiaobai\.core" | "$BB" tail -n 60
        "$BB" printf -- '-- crash buffer --\n'
        "$SYS/logcat" -b crash -d -v time 2>/dev/null | "$BB" tail -n 30
        "$BB" printf -- '-- meminfo --\n'
        "$BB" grep -E "^(MemTotal|MemFree|MemAvailable)" /proc/meminfo 2>/dev/null
    } >"$ccd/core-$cct.log" 2>/dev/null
    ccn=$("$BB" ls -1 "$ccd" 2>/dev/null | "$BB" wc -l | "$BB" tr -d ' ')
    case "$ccn" in ''|*[!0-9]*) ccn=0 ;; esac
    if [ "$ccn" -gt 10 ]; then
        "$BB" ls -1t "$ccd" 2>/dev/null | "$BB" tail -n +11 | while read -r cco; do
            "$BB" rm -f "$ccd/$cco"
        done
    fi
}

core_attempts() { # prune and count starts inside CORE_STORM_WINDOW
    caf=$WB/core.attempts
    cac=$((now - CORE_STORM_WINDOW))
    [ -f "$caf" ] || : > "$caf"
    : > "$caf.tmp"
    while read -r cat_; do
        case "$cat_" in ''|*[!0-9]*) continue ;; esac
        [ "$cat_" -ge "$cac" ] && echo "$cat_" >> "$caf.tmp"
    done < "$caf"
    "$BB" mv "$caf.tmp" "$caf" 2>/dev/null
    can=$("$BB" wc -l < "$caf" 2>/dev/null | "$BB" tr -d ' ')
    case "$can" in ''|*[!0-9]*) can=0 ;; esac
    echo "$can"
}

check_voiceserver() { # §七 #4: RSS tripwire for the re-enabled vendor event source
    vsp=$("$BB" pidof com.gowild.voiceserver.man 2>/dev/null | "$BB" awk '{print $1}')
    if [ -z "$vsp" ]; then
        echo "voiceserver: not running"
        return
    fi
    rss=$("$BB" awk '/^VmRSS/{print $2}' "$PROC/$vsp/status" 2>/dev/null)
    case "$rss" in ''|*[!0-9]*) rss=0 ;; esac
    stamp=$("$SYS/date" '+%Y-%m-%dT%H:%M:%S%z' 2>/dev/null)
    case "$stamp" in ''|*[!0-9T:+-]*) stamp=unknown ;; esac
    "$BB" printf '%s pid=%s rss_kb=%s\n' "$stamp" "$vsp" "$rss" >>"$VS_RSS_LOG" 2>/dev/null
    "$BB" tail -n 4320 "$VS_RSS_LOG" >"$VS_RSS_LOG.tmp" 2>/dev/null && "$BB" mv "$VS_RSS_LOG.tmp" "$VS_RSS_LOG" 2>/dev/null
    echo "voiceserver: pid=$vsp rss_kb=$rss"
    if [ "$rss" -gt "$VS_RSS_LIMIT_KB" ]; then
        if [ "$paused" = 0 ]; then
            "$SYS/pm" disable com.gowild.voiceserver.man >/dev/null 2>&1
            log "voiceserver RSS ${rss}kB > ${VS_RSS_LIMIT_KB}kB: pm disable issued (leak guard, §七 #4)"
            echo "voiceserver: RSS TRIPWIRE — pm disable issued"
        else
            echo "voiceserver: RSS TRIPWIRE skipped(paused)"
        fi
    fi
}

check() {
    now=$("$SYS/date" +%s 2>/dev/null); case "$now" in ''|*[!0-9]*) now=0 ;; esac
    paused=0
    [ -f "$PAUSE" ] && paused=1

    # --- web servers: independent HTTP / read-only CGI health ---
    check_httpd panel 8080 /data/local/www http://127.0.0.1:8080/
    check_httpd mixer_bridge 127.0.0.1:8766 /data/local/xiaobai-hardware http://127.0.0.1:8766/cgi-bin/mixer

    # --- audio stack (mediaserver: AudioFlinger/AudioPolicy/MediaPlayer) ---
    # A mediaserver that boots half-initialised keeps running but never
    # publishes media.audio_flinger; every client then spins forever in
    # AudioSystem ("AudioFlinger not published, waiting...") and the robot
    # stays on the boot face with no sound. Restarting mediaserver (init
    # respawns it, class main) republishes the audio services in seconds.
    if "$SYS/service" check media.audio_flinger 2>/dev/null | "$BB" grep -q ': found'; then
        echo "audio: up"
    else
        echo "audio: DOWN"
        last=$(state_get audio_last)
        if [ "$now" != 0 ] && [ $((now - last)) -ge "$AUDIO_COOLDOWN" ]; then
            if [ "$paused" = 0 ]; then
                mp=$(mediaserver_pid)
                if [ -n "$mp" ]; then
                    paused_now && { echo "audio: skipped(paused)"; return; }
                    "$BB" kill -9 "$mp" 2>/dev/null
                    state_set audio_last "$now"
                    log "mediaserver restarted (audio stack down, pid=$mp)"
                    echo "audio: mediaserver restart issued ($mp)"
                else
                    log "audio stack down, no mediaserver proc"
                    echo "audio: no mediaserver proc"
                fi
            else
                echo "audio: skipped(paused)"
            fi
        else
            echo "audio: on cooldown"
        fi
    fi

    # --- voiceserver RSS tripwire (§七 #4 headpress-revive) ---
    check_voiceserver

    # --- face surface: the legacy gowild.gif app must not stay on top ---
    # musicshow returns by launching com.gowild.gif/.GifActivity (status 102),
    # which paints the Gowild boot logo over the new SceneActivity; nothing
    # re-asserts afterwards. Re-front the expression surface when that happens.
    if [ "$paused" = 0 ] && [ -n "$(pkg_pid com.xiaobai.hardware)" ]; then
        # KitKat dumpsys may print only mFocusedActivity; an empty/unparseable
        # probe must not be treated as "legacy app on top" (the old code then
        # re-fronted SceneActivity every poll, stealing focus for no reason).
        focus=$("$BB" timeout 5 "$SYS/dumpsys" activity activities 2>/dev/null \
                | "$BB" grep -m1 -E 'mResumedActivity|mFocusedActivity')
        comp=$("$BB" printf '%s\n' "$focus" \
                | "$BB" tr -d '\r' \
                | "$BB" sed -n 's|.* \([A-Za-z0-9_.][A-Za-z0-9_.]*/[A-Za-z0-9_.$][A-Za-z0-9_.$]*\).*|\1|p')
        # A truncated dumpsys line can yield a task id (e.g. "t157}") or even
        # an empty token. Those are NOT surfaces: re-fronting on them steals
        # the music display page. Treat anything that is not a component name
        # as unknown and leave the screen alone.
        case "$comp" in
            [A-Za-z0-9_.]*/[A-Za-z0-9_.$]* ) ;;
            *) comp= ;;
        esac
        case "$comp" in
            # Only the legacy gowild.gif surface is the offender this rule exists for:
            # returning from musicshow it paints the boot logo over SceneActivity.
            # Do NOT re-front for arbitrary third-party screens (AirPlay settings,
            # panel, acceptance UI): doing that yanked the music spectrum page and
            # the AirPlay page off screen every 20 s poll.
            com.gowild.gif/*|com.gowild.gif)
                paused_now && { echo "face: skipped(paused)"; return; }
                "$SYS/am" start -n com.xiaobai.hardware/.SceneActivity >/dev/null 2>&1
                log "face surface re-fronted (top=$comp)"
                echo "face: re-fronted" ;;
            '') echo "face: unknown" ;;
            *) echo "face: ok($comp)" ;;
        esac
    fi

    # --- core ---
    core_pid=$(pkg_pid com.xiaobai.core)
    if [ -n "$core_pid" ]; then
        echo "core: up($core_pid)"
        # liveness probe only; a slow Binder never triggers a restart from here
        "$BB" timeout 4 "$SYS/dumpsys" activity service com.xiaobai.core/.CoreService >/dev/null 2>&1 \
            || log "core_probe_slow pid=$core_pid (no action)"
        # Surviving the whole storm window proves the loop is over: clear the
        # history so a later, unrelated crash starts counting from 1 again.
        # Kept in its own file, not `state`, so a healthy pass writes nothing
        # a pause would have to undo.
        seen_pid=0
        seen_at=0
        if [ -f "$WB/core.seen" ]; then
            read -r seen_pid seen_at < "$WB/core.seen" 2>/dev/null
        fi
        case "$seen_pid" in ''|*[!0-9]*) seen_pid=0 ;; esac
        case "$seen_at" in ''|*[!0-9]*) seen_at=0 ;; esac
        if [ "$seen_pid" != "$core_pid" ]; then
            if [ "$paused" = 0 ] && ! paused_now; then
                echo "$core_pid $now" > "$WB/core.seen"
            fi
        elif [ "$now" != 0 ] && [ "$seen_at" != 0 ] \
             && [ $((now - seen_at)) -ge "$CORE_STORM_WINDOW" ] && [ -s "$WB/core.attempts" ]; then
            : > "$WB/core.attempts"
            echo "$core_pid $now" > "$WB/core.seen"
            log "core stable $((now - seen_at))s, crash-loop counter cleared"
        fi
    else
        echo "core: DOWN"
        last=$(state_get core_last)
        if [ "$now" != 0 ] && [ $((now - last)) -ge "$CORE_COOLDOWN" ]; then
            if [ "$paused" = 0 ]; then
                # Re-read the pause flag right before acting: a pause injected
                # mid-pass must stop the launch, not just the next poll.
                paused_now && { echo "core: skipped(paused)"; return; }
                reason=$(core_death_reason)
                if [ "$reason" = install ]; then
                    # pm install -r removes the package for a few seconds.
                    # Starting it inside that window only manufactures fake
                    # "core restarted" lines and hides real crashes.
                    echo "core: package missing (install in progress), skip"
                    ilast=$(state_get core_install_log)
                    if [ "$now" = 0 ] || [ $((now - ilast)) -ge 300 ]; then
                        state_set core_install_log "$now"
                        log "core missing: package not installed (install in progress?), restart skipped"
                    fi
                else
                    attempts=$(core_attempts)
                    if [ "$attempts" -ge "$CORE_STORM_MAX" ]; then
                        # Hard rate limit: at most MAX starts per window. The
                        # window slides, so a persistent loop retries about
                        # every WINDOW/MAX seconds instead of once a minute.
                        if [ "$(state_get core_tripped)" != 1 ]; then
                            state_set core_tripped 1
                            capture_core_death "crash_loop:$reason"
                            log "core crash-loop: $attempts starts in ${CORE_STORM_WINDOW}s, holding until the window slides (reason=$reason)"
                        fi
                        echo "core: crash-loop hold ($attempts in ${CORE_STORM_WINDOW}s)"
                    else
                        state_set core_tripped 0
                        capture_core_death "$reason"
                        echo "$now" >> "$WB/core.attempts"
                        am_out=$("$SYS/am" startservice -n com.xiaobai.core/.CoreService 2>&1)
                        state_set core_last "$now"
                        echo "core: restart issued"
                        # Confirm the start instead of trusting am's exit code:
                        # am returns 0 even when the service never comes up.
                        new_pid=
                        i=0
                        while [ "$i" -lt 3 ]; do
                            "$BB" sleep 1
                            new_pid=$(pkg_pid com.xiaobai.core)
                            [ -n "$new_pid" ] && break
                            i=$((i + 1))
                        done
                        if [ -n "$new_pid" ]; then
                            log "core restarted pid=$new_pid reason=$reason attempts=$((attempts + 1))"
                        else
                            log "core restart issued, pid unconfirmed after 3s reason=$reason attempts=$((attempts + 1)) am=${am_out}"
                        fi
                    fi
                fi
            else
                echo "core: skipped(paused)"
            fi
        else
            echo "core: on cooldown"
        fi
    fi

    # --- modules (only when the core is alive; dead core means AMS will
    # rebind them after the core restart above) ---
    [ -n "$core_pid" ] && [ "$paused" = 0 ] && {
        echo "$MODULES" | while IFS= read -r target; do
            [ -n "$target" ] || continue
            pkg=${target%%/*}; svc=${target##*/}; svc=${svc#.}
            if ! p=$(pkg_pid "$pkg"); then
                last=$(state_get "mod_${pkg#com.xiaobai.}_last")
                ok=1
                [ "$now" != 0 ] && [ $((now - last)) -lt "$MOD_COOLDOWN" ] && ok=0
                if [ "$ok" = 1 ]; then
                    paused_now && { echo "$pkg: skipped(paused)"; return; }
                    "$SYS/am" startservice -n "$pkg/.$svc" >/dev/null 2>&1
                    [ "$now" != 0 ] && state_set "mod_${pkg#com.xiaobai.}_last" "$now"
                    log "$pkg restarted"
                    echo "$pkg: restart issued"
                else
                    echo "$pkg: on cooldown"
                fi
            else
                echo "$pkg: up($p)"
            fi
        done
    }
    [ "$paused" = 1 ] && echo "paused: yes"
    logdump
    echo "check done"
}

# Use the real kernel proc tree for lock ownership, independently of health
# fixtures. PID alone is never identity: it can be reused after exit or reboot.
watchdog_cmdline() {
    case "$1" in ''|*[!0-9]*) return 1 ;; esac
    wd_cmd=$("$BB" tr '\000' '\n' <"/proc/$1/cmdline" 2>/dev/null) || return 1
    wd_args=$("$BB" printf '%s\nloop' "$SELF")
    case "$wd_cmd" in
        "sh
$wd_args"|"/bin/sh
$wd_args"|"/system/bin/sh
$wd_args"|"$BB
sh
$wd_args"|"/usr/bin/busybox
sh
$wd_args"|"busybox
sh
$wd_args") return 0 ;;
    esac
    return 1
}

process_start() {
    case "$1" in ''|*[!0-9]*) return 1 ;; esac
    # comm can contain spaces and ')'; remove through the LAST closing paren.
    wd_stat=$("$BB" cat "/proc/$1/stat" 2>/dev/null) || return 1
    wd_stat=${wd_stat##*) }
    set -- $wd_stat
    [ "$#" -ge 20 ] || return 1
    shift 19
    case "$1" in ''|*[!0-9]*) return 1 ;; esac
    echo "$1"
}

watchdog_alive() {
    [ -r "$LOCK/owner" ] || return 1
    read -r wd_pid wd_start wd_boot <"$LOCK/owner" || return 1
    [ "$wd_boot" = "$BOOT_ID" ] && [ -n "$BOOT_ID" ] || return 1
    watchdog_cmdline "$wd_pid" || return 1
    [ "$(process_start "$wd_pid")" = "$wd_start" ]
}

release_lock() {
    # Serialize cleanup with launchers; never delete another holder's files.
    "$BB" mkdir "$GATE" 2>/dev/null || return
    if [ "$("$BB" cat "$LOCK/owner" 2>/dev/null)" = "$MY_OWNER" ]; then
        "$BB" rm -f "$LOCK/owner" "$LOCK/pid"
    fi
    "$BB" rmdir "$GATE" 2>/dev/null
}

case "$0" in /*) SELF=$0 ;; *) SELF="$PWD/$0" ;; esac
BOOT_ID=$("$BB" cat /proc/sys/kernel/random/boot_id 2>/dev/null)

case "${1:-loop}" in
    status) watchdog_alive; exit $? ;;
    check) check ;;
    pause) touch "$PAUSE"; log "paused"; echo paused ;;
    resume) rm -f "$PAUSE"; log "resumed"; echo resumed ;;
    loop)
        # Self-daemonize: a bare launcher re-execs itself under busybox setsid
        # and exits at once; only the orphaned setsid child (reparented to
        # init) runs the loop, so no adbd session teardown can kill it.
        "$BB" mkdir -p "$WB" || exit 1
        if [ -z "${_WB_DAEMON:-}" ]; then
            # Ignore HUP BEFORE fork; ignored signals survive exec, unlike
            # trapped signals. setsid alone does not close the launch race.
            trap '' HUP
            export _WB_DAEMON=1
            "$BB" setsid "$BB" sh "$SELF" loop </dev/null >>"$WB/boot.out" 2>&1 &
            exit 0
        fi
        trap '' HUP
        # Serialize ownership changes with mkdir (available on legacy BusyBox).
        # A boot-scoped gate cannot be stranded by a previous boot. A crash
        # inside this brief critical section fails closed until reboot.
        "$BB" mkdir -p "$LOCK" || exit 1
        [ -n "$BOOT_ID" ] || exit 1
        GATE="$LOCK/gate.$BOOT_ID"
        "$BB" mkdir "$GATE" 2>/dev/null || exit 0
        trap '"$BB" rmdir "$GATE" 2>/dev/null' 0
        # Migration: respect a genuinely live old daemon lacking provenance.
        lp=$("$BB" cat "$LOCK/pid" 2>/dev/null)
        if watchdog_alive; then exit 0; fi
        if [ ! -f "$LOCK/owner" ] && watchdog_cmdline "$lp"; then exit 0; fi
        my_start=$(process_start "$$")
        [ -n "$my_start" ] && [ -n "$BOOT_ID" ] || exit 1
        MY_OWNER="$$ $my_start $BOOT_ID"
        "$BB" printf '%s\n' "$MY_OWNER" >"$LOCK/owner.tmp" || exit 1
        "$BB" mv "$LOCK/owner.tmp" "$LOCK/owner" || exit 1
        "$BB" printf '%s\n' "$$" >"$LOCK/pid"
        "$BB" rmdir "$GATE" || exit 1
        trap 'release_lock' 0
        trap 'exit 0' TERM INT
        log "watchdog v1 started"
        rounds=${XB_MAX_CHECKS:-}
        while :; do
            check >>"$WB/check.out" 2>&1
            "$BB" tail -n 40 "$WB/check.out" >"$WB/check.out.tmp" 2>/dev/null && "$BB" mv "$WB/check.out.tmp" "$WB/check.out" 2>/dev/null
            case "$rounds" in ''|*[!0-9]) : ;; *) rounds=$((rounds - 1)); [ "$rounds" -le 0 ] && break ;; esac
            "$SYS/sleep" "$POLL"
        done ;;
esac
exit 0
