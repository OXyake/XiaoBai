"""Host-only executable tests; never access ADB or real ALSA hardware."""
import ast
import json
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import time
import unittest

ROOT = Path(__file__).resolve().parents[1]
BOOT = ROOT / "device/install-recovery.sh"
CGI = ROOT / "device/hardware/cgi-bin/mixer"
BUSYBOX = shutil.which("busybox")


class DeviceTests(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory(dir=os.environ.get("TMPDIR", "/root/.hermes/cache/scratch"))
        self.addCleanup(self.tmp.cleanup)
        self.d = Path(self.tmp.name)
        self.bin = self.d / "bin"
        self.bin.mkdir()
        self.trace = self.d / "trace"
        self.prefs = self.d / "gifSP.xml"
        self.xml = '<map><boolean name="system_uncomplete" value="true" />\n<boolean name="boot_uncomplete" value="true" />\n<boolean name="other" value="true" /><string name="note">keep true unchanged</string></map>\n'
        self.prefs.write_text(self.xml)
        self.env = dict(os.environ, XB_SYSTEM_BIN=str(self.bin), XB_BUSYBOX=str(self.bin / "busybox"), XB_PREFS=str(self.prefs), XB_BOOT_LOG=str(self.d / "boot.log"), XB_PROC_ROOT=str(self.d / "proc"), XB_BOOT_MAX="3", XB_LATE_DELAY="0", TRACE=str(self.trace), BB_REAL=BUSYBOX or "", STATE=str(self.d / "state.json"), BOOT_READY="0")
        self.wrapper("sh", '#!/bin/sh\nexec /bin/sh "$@"\n')
        self.wrapper("busybox", '#!/bin/sh\ncase "$1" in\nhttpd) echo "$*" >> "$TRACE"; shift; port=; root=; while [ $# -gt 0 ]; do case "$1" in -p) port=$2; shift 2;; -h) root=$2; shift 2;; *) shift;; esac; done; mkdir -p "$XB_PROC_ROOT/$$"; "$BB_REAL" printf \"busybox\\000httpd\\000-p\\000%s\\000-h\\000%s\\000\" "$port" "$root" > "$XB_PROC_ROOT/$$/cmdline"; exit 0;;\nwget) echo "$*" >> "$TRACE"; exit 9;;\nrmdir) if [ "$2" = /data/local/tmp/xiaobai-mixer.lock ]; then echo "$*" >> "$TRACE"; exit 0; fi;;\nstty) exit 0;;\nps) echo "10055 0 com.xiaobai.hardware"; exit 0;;\nsleep) exec "$BB_REAL" sleep 0.03;;\nesac\nexec "$BB_REAL" "$@"\n')
        for cmd in ("setprop", "stop", "start", "pm", "am"):
            self.wrapper(cmd, '#!/bin/sh\necho "' + cmd + ' $*" >> "$TRACE"\nexit 0\n')
        self.wrapper("getprop", '#!/bin/sh\necho "getprop $*" >> "$TRACE"\necho "$BOOT_READY"\n')
        # The optional fault models codec side effects, not just command text.
        self.wrapper("tinymix", '''#!/usr/bin/python3
import json, os, sys
p = os.environ["STATE"]
s = json.load(open(p)) if os.path.exists(p) else {
    "Master Playback Volume": 49, "Lineout volume control": 24,
    "MIC1 boost AMP gain control": 7, "ADC input gain ctrl": 6,
    "MIC1_G boost stage output mixer control": 6, "13": 1, "19": 1,
}
a = sys.argv[1:]
with open(os.environ["TRACE"], "a") as f:
    f.write("tinymix " + repr(a) + "\\n")
if os.environ.get("MIX_FAIL") == "1":
    sys.exit(1)
aliases = {
    "0": "Master Playback Volume", "9": "Lineout volume control",
    "7": "MIC1 boost AMP gain control", "12": "ADC input gain ctrl",
    "1": "MIC1_G boost stage output mixer control",
}
control = aliases.get(a[0], a[0])
if len(a) == 2:
    s[control] = int(a[1])
    if os.environ.get("MIX_RESET_ON_ANY") == "1" and control != "Master Playback Volume":
        s["Master Playback Volume"] = 0
    if os.environ.get("MIX_RESET_ON_AMP") == "1" and a[0] in ("13", "19") and a[1] == "1":
        s["Master Playback Volume"] = 0
        s["Lineout volume control"] = 31
    with open(p, "w") as f:
        json.dump(s, f)
else:
    v = s.get(control, 0)
    if os.environ.get("MIX_BAD") == "1":
        print(control + ": corrupt")
    elif os.environ.get("MIX_MISMATCH") == "1":
        print(control + ": " + str(v + 1))
    else:
        label = control
        suffix = ""
        if os.environ.get("MIX_DEVICE_FORMAT") == "1":
            if a[0] in ("13", "19"):
                label = {"13": "Audio Spk Switch", "19": "Audio speaker out"}[a[0]]
                v = "On" if v == 1 else "Off"
            else:
                limit = {"0": 63, "9": 31}.get(a[0], 7)
                suffix = " (range 0->" + str(limit) + ")"
        print(label + ": " + str(v) + suffix)
''')
        self.env["XB_TINYMIX"] = str(self.bin / "tinymix")
        self.env["XB_PLAYER_PREFS"] = str(self.d / "player_settings.xml")
        self.watchdog = self.d / "watchdog"
        self.watchdog.mkdir()
        (self.watchdog / "watchdog.sh").write_text('#!/bin/sh\nexit 0\n')
        self.nightmute = self.d / "nightmute"
        self.nightmute.mkdir()
        self.env["XB_WATCHDOG_DIR"] = str(self.watchdog)
        self.env["XB_NIGHTMUTE_DIR"] = str(self.nightmute)
        self.wrapper('date', '#!/bin/sh\necho 12\n')

    def wrapper(self, name, content):
        path = self.bin / name
        path.write_text(content)
        path.chmod(0o755)

    def run_boot(self, worker=False, **env):
        self.assertTrue(BOOT.is_file(), "new boot script must exist")
        return subprocess.run(["/bin/sh", str(BOOT)] + (["--postboot"] if worker else []), env=dict(self.env, **env), capture_output=True, text=True, timeout=3)

    def lines(self):
        return self.trace.read_text().splitlines() if self.trace.exists() else []

    def test_old_sed_is_syntax_valid_but_breaks_at_runtime(self):
        old = Path('/root/work/xiaobai-audits/20261107-151557/install-recovery.before.sh')
        if not old.exists():
            self.skipTest("original audit backup unavailable")
        self.assertEqual(subprocess.run(["/bin/sh", "-n", str(old)], capture_output=True).returncode, 0)
        broken = '\n'.join(old.read_text().splitlines()[20:22]).replace('/system/xbin/busybox', BUSYBOX).replace('/data/data/com.gowild.gif/shared_prefs/gifSP.xml', str(self.prefs)).replace('2>/dev/null', '')
        result = subprocess.run(["/bin/sh", "-c", broken], capture_output=True, text=True)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn('sed:', result.stderr)
        self.assertEqual(self.prefs.read_text(), self.xml)

    def test_pref_repair_preserves_all_other_xml(self):
        result = self.run_boot()
        self.assertEqual(result.returncode, 0)
        time.sleep(0.3)
        self.assertEqual(self.prefs.read_text(), self.xml.replace('name="system_uncomplete" value="true"', 'name="system_uncomplete" value="false"').replace('name="boot_uncomplete" value="true"', 'name="boot_uncomplete" value="false"'))
        self.assertEqual(self.lines()[:3], ['setprop service.adb.tcp.port 5555', 'stop adbd', 'start adbd'])

    def test_boot_exits_immediately_then_finite_timeout_without_binder(self):
        start = time.monotonic()
        result = self.run_boot()
        self.assertLess(time.monotonic() - start, 0.6)
        self.assertEqual(result.returncode, 0)
        log = self.d / 'boot.log'
        deadline = time.monotonic() + 2
        while time.monotonic() < deadline:
            text = log.read_text() if log.exists() else ''
            if 'boot_setup_done' in text or 'boot_setup_failed' in text:
                break
            time.sleep(0.02)
        self.assertIn('boot_timeout_continuing', log.read_text())
        self.assertIn('boot_setup_done', log.read_text())
        self.assertTrue(any(s.startswith(('pm ', 'am ')) for s in self.lines()),
                        'postboot continues setup after boot_completed times out')
        n = len(self.lines())
        time.sleep(0.15)
        self.assertEqual(len(self.lines()), n)

    def mixer_calls(self):
        return [ast.literal_eval(s[len('tinymix '):]) for s in self.lines() if s.startswith('tinymix ')]

    def test_legacy_script_commands_use_shell_under_strict_timeout(self):
        # Android's pm/settings are executable text without a shebang. Model
        # execve-only BusyBox timeout; the host's shell fallback hides this bug.
        self.wrapper('busybox', '''#!/bin/sh
if [ "$1" = timeout ]; then
    case "$3" in
        "$XB_SYSTEM_BIN/pm"|"$XB_SYSTEM_BIN/settings") exit 126 ;;
    esac
fi
case "$1" in
    httpd) echo "$*" >> "$TRACE"; shift; port=; root=; while [ $# -gt 0 ]; do case "$1" in -p) port=$2; shift 2;; -h) root=$2; shift 2;; *) shift;; esac; done; mkdir -p "$XB_PROC_ROOT/$$"; "$BB_REAL" printf \"busybox\\000httpd\\000-p\\000%s\\000-h\\000%s\\000\" "$port" "$root" > "$XB_PROC_ROOT/$$/cmdline"; exit 0 ;;
    wget) echo "$*" >> "$TRACE"; exit 9 ;;
    rmdir) if [ "$2" = /data/local/tmp/xiaobai-mixer.lock ]; then exit 0; fi ;;
    stty) exit 0 ;;
    ps) echo "10055 0 com.xiaobai.hardware"; exit 0 ;;
    sleep) exec "$BB_REAL" sleep 0.03 ;;
esac
exec "$BB_REAL" "$@"
''')
        self.wrapper('pm', 'echo "pm $*" >> "$TRACE"\nexit 0\n')
        self.wrapper('settings', 'echo "settings $*" >> "$TRACE"\necho 12\n')
        result = self.run_boot(worker=True, BOOT_READY='1')
        self.assertIn('boot_setup_done', result.stdout)
        self.assertNotIn('rc=126', result.stdout)
        self.assertEqual(len([s for s in self.lines() if s.startswith('pm disable ')]), 5)
        self.assertIn('settings get system volume_music', self.lines())
        state = json.loads((self.d / 'state.json').read_text())
        self.assertEqual(state['Master Playback Volume'], 50)

    def test_boot_log_has_one_writer_and_no_redundant_bridge_request(self):
        self.wrapper('settings', '#!/bin/sh\necho 12\n')
        log = self.d / 'boot.log'
        with log.open('w') as output:
            result = subprocess.run(['/bin/sh', str(BOOT), '--postboot'],
                                    env=dict(self.env, BOOT_READY='1'),
                                    stdout=output, stderr=subprocess.PIPE, text=True, timeout=3)
        self.assertEqual(result.returncode, 0)
        self.assertEqual(result.stderr, '')
        lines = log.read_text().splitlines()
        self.assertEqual(lines[0], 'boot_setup_start')
        self.assertTrue(any(x.startswith('motor_center_boot uptime=') for x in lines))
        self.assertEqual(lines[-3:], ['mixer_profile step=12', 'nightmute_launched night=0', 'boot_setup_done'])
        self.assertFalse(any(s.startswith('wget ') for s in self.lines()))

    def test_master_is_restored_after_capture_control_writes(self):
        self.wrapper('settings', '#!/bin/sh\necho 12\n')
        result = self.run_boot(worker=True, BOOT_READY='1', MIX_RESET_ON_ANY='1')
        self.assertIn('boot_setup_done', result.stdout)
        state = json.loads((self.d / 'state.json').read_text())
        self.assertEqual(state['Master Playback Volume'], 50)
        writes = [args for args in self.mixer_calls() if len(args) == 2]
        self.assertEqual(writes[-1], ['0', '50'])

    def test_postboot_uses_app_persisted_volume_when_bsp_setting_is_missing(self):
        player_prefs = self.d / 'player_settings.xml'
        player_prefs.write_text('<map><int name="volume_step" value="10" /></map>\n')
        self.wrapper('settings', '#!/bin/sh\necho null\n')
        result = self.run_boot(worker=True, BOOT_READY='1', XB_PLAYER_PREFS=str(player_prefs))
        self.assertEqual(result.returncode, 0)
        state = json.loads((self.d / 'state.json').read_text())
        self.assertEqual((state['Lineout volume control'], state['Master Playback Volume']), (20, 42),
                         'missing BSP volume_music must not replace persisted step 10 with step 9')

    def test_night_postboot_never_restores_loud_daytime_step(self):
        self.wrapper('settings', '#!/bin/sh\necho 12\n')
        self.wrapper('date', '#!/bin/sh\necho 23\n')
        result = self.run_boot(worker=True, BOOT_READY='1')
        self.assertEqual(result.returncode, 0)
        state = json.loads((self.d / 'state.json').read_text())
        self.assertEqual((state['Lineout volume control'], state['Master Playback Volume']), (6, 12),
                         'night boot profile must already be step 3 before the player wakes')

    def test_postboot_survives_amp_register_reset(self):
        self.wrapper('settings', '#!/bin/sh\necho 12\n')
        result = self.run_boot(worker=True, BOOT_READY='1', MIX_RESET_ON_AMP='1')
        self.assertEqual(result.returncode, 0)
        state = json.loads((self.d / 'state.json').read_text())
        self.assertEqual(
            (state['Lineout volume control'], state['Master Playback Volume']),
            (24, 50), 'enabling amp must not wipe restored output registers',
        )
        writes = [args for args in self.mixer_calls() if len(args) == 2]
        self.assertEqual(writes[:4], [['13', '1'], ['19', '1'], ['9', '24'], ['0', '50']])

    def test_postboot_reads_back_each_numeric_mixer_control(self):
        self.wrapper('settings', '#!/bin/sh\necho 12\n')
        result = self.run_boot(worker=True, BOOT_READY='1', MIX_RESET_ON_AMP='1', MIX_DEVICE_FORMAT='1')
        self.assertEqual(result.returncode, 0)
        self.assertEqual(result.stderr, '')
        self.assertIn('boot_setup_done', result.stdout.splitlines())
        calls = self.mixer_calls()
        targets = {'13': '1', '19': '1', '9': '24', '0': '50', '7': '4', '12': '5', '1': '5'}
        self.assertTrue(all(args[0].isdigit() for args in calls), 'all mixer access must use numeric indices')
        for control, value in targets.items():
            with self.subTest(control=control):
                self.assertIn([control, value], calls)
                self.assertIn([control], calls, 'successful writes alone do not prove the mixer profile')
                self.assertLess(calls.index([control, value]), calls.index([control]))

    def test_postboot_mixer_failures_are_reported_without_blocking_boot(self):
        for flag, message in [
            ('MIX_FAIL', 'mixer_write_failed control=13 rc=1'),
            ('MIX_BAD', 'mixer_readback_invalid control=13'),
            ('MIX_MISMATCH', 'mixer_readback_mismatch control=13'),
        ]:
            with self.subTest(flag=flag):
                result = self.run_boot(worker=True, BOOT_READY='1', **{flag: '1'})
                self.assertEqual(result.returncode, 1, 'setup failure reports status 1 without killing init')
                self.assertIn(message, result.stdout)
                self.assertNotIn('boot_setup_done', result.stdout)
                self.assertIn('boot_setup_failed', result.stdout.splitlines())
                self.assertIn('am startservice -n com.xiaobai.player/.LocalAudioService', self.lines())
                self.assertTrue(any('face_gif' in s for s in self.lines()))
                self.assertFalse(any(s.startswith(('stop ', 'start ', 'setprop ')) for s in self.lines()))

    def test_boot_reports_errors_without_printf_builtin(self):
        result = subprocess.run(
            ['/bin/sh', '-c', 'printf() { return 127; }; file=$1; set -- --postboot; . "$file"',
             'legacy-shell', str(BOOT)],
            env=dict(self.env, BOOT_READY='1', MIX_FAIL='1'),
            capture_output=True, text=True, timeout=3)
        self.assertEqual(result.returncode, 1)
        self.assertIn('mixer_write_failed control=13 rc=1', result.stdout)
        self.assertIn('boot_setup_failed', result.stdout.splitlines())

    def test_postboot_setup_command_failure_is_not_reported_done(self):
        for command in ('pm', 'am'):
            with self.subTest(command=command):
                self.wrapper(command, '#!/bin/sh\necho "' + command + ' $*" >> "$TRACE"\nexit 7\n')
                self.trace.unlink(missing_ok=True)
                result = self.run_boot(worker=True, BOOT_READY='1')
                self.assertEqual(result.returncode, 1)
                self.assertNotIn('boot_setup_done', result.stdout)
                self.assertIn('boot_setup_failed', result.stdout.splitlines())
                self.assertIn('rc=7', result.stdout)
                self.assertTrue(any('face_gif' in s for s in self.lines()))
                self.wrapper(command, '#!/bin/sh\necho "' + command + ' $*" >> "$TRACE"\nexit 0\n')

    def test_postboot_exact_disable_face_order_service_and_no_calibration(self):
        self.wrapper('settings', '#!/bin/sh\necho 12\n')
        result = self.run_boot(worker=True, BOOT_READY='1')
        self.assertEqual(result.returncode, 0)
        lines = self.lines()
        disabled = [s.removeprefix('pm disable ') for s in lines if s.startswith('pm disable ')]
        self.assertEqual(disabled, ['com.gowild.voiceserver.man', 'com.zhcgwc.otaupdate', 'com.gowild.factorytest', 'com.gowild.gif/com.gowild.readface.ListenNetStateReceiver', 'com.gowild.gif/com.gowild.test.TestReceiver'])
        faces = [int(s.rsplit(' ', 1)[1]) for s in lines if 'face_gif' in s]
        self.assertEqual(faces, [-1, 144, 102, -1, 144, 102])
        self.assertFalse(any('com.gowild.action.turn' in s for s in lines),
                         'boot must preserve the user-set physical head angle')
        self.assertIn('am startservice -n com.xiaobai.player/.LocalAudioService', lines)
        self.assertFalse(any('turn_save' in s or 'calibrat' in s or 'turn_add' in s or 'turn_subtract' in s for s in lines))
        self.assertTrue(any('httpd -p 127.0.0.1:8766 -h /data/local/xiaobai-hardware' in s for s in lines))
        self.assertTrue(any('httpd -p 8080 -h /data/local/www' in s for s in lines))
        state = json.loads((self.d / 'state.json').read_text())
        self.assertEqual((state['Lineout volume control'], state['Master Playback Volume']), (24, 50))
        self.assertEqual(state['MIC1 boost AMP gain control'], 4)
        self.assertEqual(state['ADC input gain ctrl'], 5)
        self.assertEqual(state['MIC1_G boost stage output mixer control'], 5)

    def test_cold_boot_cleans_stale_mixer_lock_before_daemon(self):
        self.run_boot(worker=True, BOOT_READY='1')
        self.assertIn('rmdir /data/local/tmp/xiaobai-mixer.lock', '\n'.join(self.lines()))

    def test_existing_http_daemons_are_not_duplicated(self):
        for pid, args in [('101', ['/system/xbin/busybox', 'httpd', '-p', '8080', '-h', '/data/local/www']), ('102', ['/system/xbin/busybox', 'httpd', '-p', '127.0.0.1:8766', '-h', '/data/local/xiaobai-hardware'])]:
            p = self.d / 'proc' / pid
            p.mkdir(parents=True)
            (p / 'cmdline').write_bytes(b'\0'.join(a.encode() for a in args) + b'\0')
        self.run_boot(worker=True, BOOT_READY='1')
        self.assertFalse(any(s.startswith('httpd ') for s in self.lines()))

    def request(self, query='', **env):
        self.assertTrue(CGI.is_file(), 'limited local CGI must exist')
        result = subprocess.run(['/bin/sh', str(CGI)], env={**self.env, 'REQUEST_METHOD': 'GET', 'REMOTE_ADDR': '127.0.0.1', 'QUERY_STRING': query, 'XB_MIXER_LOCK': str(self.d / 'mixer.lock'), **env}, capture_output=True, text=True, timeout=15)
        self.assertEqual(result.returncode, 0)
        self.assertEqual(result.stderr, '')
        headers, body = result.stdout.replace('\r\n', '\n').split('\n\n', 1)
        self.assertIn('Content-Type: application/json', headers)
        return headers, json.loads(body)

    def test_cgi_sets_every_allowed_step_and_readback(self):
        for step in range(3, 16):
            with self.subTest(step=step):
                headers, body = self.request('step=' + str(step))
                self.assertNotIn('Status:', headers)
                self.assertEqual(body, {'ok': True, 'step': step, 'lineout': step * 31 // 15, 'master': step * 63 // 15})
                state = json.loads((self.d / 'state.json').read_text())
                self.assertEqual((state['13'], state['19']), (1, 1))
                self.assertFalse((self.d / 'mixer.lock').exists())

    def test_cgi_missing_step_is_read_only_exact_query(self):
        _, body = self.request()
        self.assertEqual(body, {'ok': True, 'lineout': 24, 'master': 49})
        self.assertEqual(len(self.lines()), 2)
        self.assertFalse((self.d / 'state.json').exists())

    def test_cgi_rejects_invalid_remote_method_and_injection_without_tinymix(self):
        for query in ['step=', 'step=2', 'step=16', 'step=-1', 'step=03', 'step=3.0', 'step=999999999999999999999', 'step=3&cmd=id', 'step=3&step=4', 'cmd=id', 'step=3;touch%20oops', 'step=$(touch oops)', 'step=%33', 'step=3\n', 'STEP=3']:
            with self.subTest(query=query):
                headers, body = self.request(query)
                self.assertIn('400', headers)
                self.assertFalse(body['ok'])
        for remote in ['192.168.124.2', '', '127.0.0.1evil']:
            headers, body = self.request('step=3', REMOTE_ADDR=remote)
            self.assertIn('403', headers)
            self.assertFalse(body['ok'])
        for method in ['POST', 'HEAD', '', 'PUT']:
            headers, body = self.request('step=3', REQUEST_METHOD=method)
            self.assertIn('405', headers)
            self.assertFalse(body['ok'])
        self.assertEqual(self.lines(), [])

    def test_pref_repair_preserves_owner_mode(self):
        if os.geteuid() != 0:
            self.skipTest('owner preservation needs host root')
        os.chown(self.prefs, 10020, 10020)
        self.prefs.chmod(0o660)
        self.run_boot()
        time.sleep(0.3)
        stat = self.prefs.stat()
        self.assertEqual((stat.st_uid, stat.st_gid, stat.st_mode & 0o777), (10020, 10020, 0o660))

    def test_real_busybox_httpd_serves_only_limited_json_cgi(self):
        import socket
        import urllib.request
        with socket.socket() as sock:
            sock.bind(('127.0.0.1', 0))
            port = sock.getsockname()[1]
        web = self.d / 'web' / 'cgi-bin'
        web.mkdir(parents=True)
        entry = web / 'mixer'
        entry.write_text('#!/bin/sh\nexec /bin/sh ' + str(CGI) + '\n')
        entry.chmod(0o755)
        env = {**self.env, 'XB_MIXER_LOCK': str(self.d / 'mixer.lock')}
        server = subprocess.Popen([BUSYBOX, 'httpd', '-f', '-p', '127.0.0.1:' + str(port), '-h', str(web.parent)], env=env, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        try:
            for _ in range(30):
                try:
                    with socket.create_connection(('127.0.0.1', port), timeout=0.1):
                        break
                except OSError:
                    time.sleep(0.02)
            with urllib.request.urlopen('http://127.0.0.1:' + str(port) + '/cgi-bin/mixer?step=8', timeout=5) as response:
                self.assertEqual(response.status, 200)
                self.assertEqual(json.load(response), {'ok': True, 'step': 8, 'lineout': 16, 'master': 33})
            try:
                urllib.request.urlopen('http://127.0.0.1:' + str(port) + '/cgi-bin/mixer?step=16', timeout=5)
                self.fail('invalid request must be HTTP 400')
            except urllib.error.HTTPError as exc:
                self.assertEqual(exc.code, 400)
                self.assertFalse(json.load(exc)['ok'])
        finally:
            server.terminate()
            server.wait(timeout=3)

    def test_cgi_understands_named_boolean_switch_readbacks(self):
        self.wrapper('tinymix', '#!/bin/sh\nif [ "$#" = 2 ]; then exit 0; fi\ncase "$1" in\n13) echo "Audio Spk Switch: On";;\n19) echo "Audio speaker out: On";;\n"Master Playback Volume") echo "Master Playback Volume: 33";;\n"Lineout volume control") echo "Lineout volume control: 16";;\nesac\n')
        _, body = self.request('step=8')
        self.assertEqual(body, {'ok': True, 'step': 8, 'lineout': 16, 'master': 33})

    def test_cgi_existing_lock_returns_busy_without_hardware_access(self):
        (self.d / 'mixer.lock').mkdir()
        headers, body = self.request('step=8')
        self.assertIn('503', headers)
        self.assertEqual(body, {'ok': False, 'error': 'busy'})
        self.assertTrue((self.d / 'mixer.lock').exists())
        self.assertEqual(self.lines(), [])

    def test_cgi_stalled_tinymix_times_out_and_cleans_lock(self):
        self.wrapper('tinymix', '#!/bin/sh\nexec /usr/bin/sleep 20\n')
        start = time.monotonic()
        _, body = self.request('step=8')
        self.assertLess(time.monotonic() - start, 3)
        self.assertFalse(body['ok'])
        self.assertFalse((self.d / 'mixer.lock').exists())

    def test_cgi_command_failure_bad_readback_and_mismatch_are_not_success(self):
        for flag in ['MIX_FAIL', 'MIX_BAD', 'MIX_MISMATCH']:
            with self.subTest(flag=flag):
                headers, body = self.request('step=8', **{flag: '1'})
                self.assertIn('503', headers)
                self.assertEqual(body, {'ok': False, 'error': 'mixer_unavailable'})
                self.assertFalse((self.d / 'mixer.lock').exists())


if __name__ == "__main__":
    unittest.main(verbosity=2)
