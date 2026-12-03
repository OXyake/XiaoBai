"""Host-side stubs for the device watchdog: no ADB, no real httpd/am."""
import os
import re
import shutil
import signal
import subprocess
import sys
import tempfile
import time
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
SCRIPT = ROOT / 'device/watchdog/watchdog.sh'
HOST_BB = '/usr/bin/busybox'


class WatchdogTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        if not os.path.exists(HOST_BB):
            raise unittest.SkipTest('host busybox not available')

    def setUp(self):
        self.tmp = Path(tempfile.mkdtemp(prefix='xb-watchdog-test-'))
        self.wb = self.tmp / 'wb'
        self.wb.mkdir()
        self.proc = self.tmp / 'proc'
        self.proc.mkdir()
        self.bin = self.tmp / 'bin'
        self.bin.mkdir()
        self.amlog = self.bin / 'am.log'
        self.actlog = self.tmp / 'actions.log'
        self.nowfile = self.tmp / 'now'
        self.nowfile.write_text('1000000')

        bb_wrapper = self.tmp / 'bb'
        bb_wrapper.write_text(f"""#!/bin/sh
case "$1" in
    wget)
        echo "$*" >> "{self.tmp / 'probes.log'}"
        case "$*" in *8080*) target=panel ;; *) target=mixer_bridge ;; esac
        [ ! -f "{self.tmp}/hang-$target" ] || exec sleep 30
        [ ! -f "{self.tmp}/fail-$target" ] || exit 1
        [ ! -f "{self.tmp}/invalid-$target" ] || {{ echo 'not a CGI response'; exit 0; }}
        printf '%s\\n' '{{"ok":true,"lineout":20,"master":42}}'
        exit 0 ;;
    kill)
        echo "$*" >> "{self.actlog}"
        if [ "$2" = -TERM ] && [ -f "{self.tmp}/stubborn" ]; then exit 0; fi
        if [ "$2" = -TERM ] && [ -f "{self.tmp}/pause-after-term" ]; then touch "{self.wb}/PAUSE"; fi
        rm -rf "{self.proc}/$3"
        exit 0 ;;
    httpd|setsid) echo "$*" >> "{self.actlog}" 2>/dev/null; exit 0 ;;
esac
exec {HOST_BB} "$@"
""")
        os.chmod(bb_wrapper, 0o755)
        (self.bin / 'am').write_text(f"""#!/bin/sh
echo "am $*" >> "{self.amlog}"
exit 0
""")
        (self.bin / 'date').write_text(f"""#!/bin/sh
cat "{self.nowfile}"
""")
        (self.bin / 'dumpsys').write_text('#!/bin/sh\nexit 0\n')
        (self.bin / 'service').write_text('#!/bin/sh\necho "Service media.audio_flinger: found"\n')
        (self.bin / 'sleep').write_text('#!/bin/sh\nsleep 0.05 2>/dev/null\nexit 0\n')
        for f in (self.bin / 'am', self.bin / 'date', self.bin / 'dumpsys', self.bin / 'service', self.bin / 'sleep'):
            os.chmod(f, 0o755)

    def tearDown(self):
        shutil.rmtree(self.tmp, ignore_errors=True)

    def add_proc(self, pid, cmdline):
        # Like real /proc, the cmdline buffer is NUL-padded.
        d = self.proc / str(pid)
        d.mkdir()
        data = cmdline.encode() if isinstance(cmdline, str) else cmdline
        (d / 'cmdline').write_bytes(data + b'\x00' * 8)

    def kill_proc(self, pid):
        import shutil as _sh
        _sh.rmtree(self.proc / str(pid), ignore_errors=True)

    def all_up(self):
        self.add_proc(100, 'com.xiaobai.core')
        for i, pkg in enumerate((
                'com.xiaobai.player', 'com.xiaobai.hardware', 'com.xiaobai.voice',
                'com.xiaobai.weather', 'com.xiaobai.input', 'com.xiaobai.bilimusic')):
            self.add_proc(200 + i, pkg)
        self.add_proc(300, b'busybox\x00httpd\x00-p\x008080\x00-h\x00/data/local/www\x00')
        self.add_proc(301, b'busybox\x00httpd\x00-p\x00127.0.0.1:8766\x00-h\x00/data/local/xiaobai-hardware\x00')
        self.add_proc(302, 'com.xiaobai.musicshow')

    def env(self):
        return dict(os.environ,
                    XB_WATCHDOG_DIR=str(self.wb),
                    XB_SYSTEM_BIN=str(self.bin),
                    XB_BUSYBOX=str(self.tmp / 'bb'),
                    XB_PROC_ROOT=str(self.proc))

    def run_check(self, pause=False):
        if pause: (self.wb / 'PAUSE').write_text('x')
        else: (self.wb / 'PAUSE').unlink(missing_ok=True)
        p = subprocess.run(['sh', str(SCRIPT), 'check'], env=self.env(),
                           capture_output=True, text=True, timeout=30)
        self.assertEqual(p.returncode, 0, p.stderr)
        return p.stdout

    def am_calls(self):
        if not self.amlog.exists(): return []
        return [l.split('am ', 1)[1] for l in self.amlog.read_text().splitlines()]

    def test_music_surface_is_kept(self):
        self.all_up()
        (self.bin / 'dumpsys').write_text(
            '#!/bin/sh\necho "mResumedActivity: ActivityRecord{123 u0 com.xiaobai.musicshow/.MusicShowActivity t1}"\n')
        out = self.run_check()
        self.assertIn('face: ok', out)
        self.assertEqual(self.am_calls(), [])

    def test_only_focused_music_surface_is_kept(self):
        self.all_up()
        (self.bin / 'dumpsys').write_text(
            '#!/bin/sh\necho "mFocusedActivity: ActivityRecord{123 u0 com.xiaobai.musicshow/.MusicShowActivity t1}"\n')
        self.assertIn('face: ok', self.run_check())
        self.assertEqual(self.am_calls(), [])

    def test_legacy_surface_recovery_is_explicit(self):
        self.all_up()
        (self.bin / 'dumpsys').write_text(
            '#!/bin/sh\necho "mResumedActivity: ActivityRecord{123 u0 com.gowild.gif/.GifActivity t1}"\n')
        self.assertIn('face: re-fronted', self.run_check())
        self.assertEqual(self.am_calls(), ['start -n com.xiaobai.hardware/.SceneActivity'])

    def test_garbage_focus_token_never_steals_surface(self):
        self.all_up()
        for token in ('t157} ', 't4} ', 't90}', 'garbage'):
            (self.bin / 'dumpsys').write_text(
                '#!/bin/sh\necho "mResumedActivity: ActivityRecord{123 u0 %s}"\n' % token)
            out = self.run_check()
            self.assertIn('face: unknown', out, token)
            self.assertEqual(self.am_calls(), [], token)

    def test_music_surface_kept_with_focused_line(self):
        self.all_up()
        (self.bin / 'dumpsys').write_text(
            '#!/bin/sh\n'
            'echo "mFocusedActivity: ActivityRecord{123 u0 com.xiaobai.musicshow/.MusicShowActivity t1}"\n')
        self.assertIn('face: ok', self.run_check())
        self.assertEqual(self.am_calls(), [])

    def test_all_up_no_actions(self):
        self.all_up()
        out = self.run_check()
        self.assertIn('core: up(100)', out)
        self.assertIn('panel: up', out)
        self.assertIn('mixer_bridge: up', out)
        self.assertNotIn('restart issued', out)
        self.assertEqual(self.am_calls(), [])

    def test_unhealthy_http_restarts_only_exact_listener(self):
        self.all_up()
        self.add_proc(400, b'sh\x00-c\x00busybox httpd -p 8080 -h /data/local/www ')
        self.add_proc(401, b'busybox\x00httpd\x00-p\x008080\x00-h\x00/data/local/other\x00')
        (self.tmp / 'fail-panel').touch()
        out = self.run_check()
        self.assertIn('panel: restarted', out)
        acts = self.actlog.read_text()
        self.assertIn('kill -TERM 300', acts)
        self.assertNotIn('killall', acts)
        self.assertNotIn('401', acts)
        self.assertNotIn('400', acts)
        self.assertNotIn('8766', acts)
        self.assertEqual(self.am_calls(), [])

    def test_web_cooldown_including_missing_process(self):
        self.all_up()
        (self.tmp / 'fail-panel').touch()
        self.run_check()
        before = self.actlog.read_text()
        self.nowfile.write_text('1000119')
        self.assertIn('panel: on cooldown', self.run_check())
        self.assertEqual(self.actlog.read_text(), before)
        self.nowfile.write_text('1000120')
        self.assertIn('panel: restarted', self.run_check())

    def test_stubborn_listener_escalates_only_same_pid(self):
        self.all_up()
        (self.tmp / 'fail-panel').touch()
        (self.tmp / 'stubborn').touch()
        self.assertIn('panel: restarted', self.run_check())
        acts = self.actlog.read_text()
        self.assertIn('kill -TERM 300', acts)
        self.assertIn('kill -KILL 300', acts)
        self.assertNotIn('301', acts)

    def test_cgi_success_status_with_invalid_body_is_unhealthy(self):
        self.all_up()
        (self.tmp / 'invalid-mixer_bridge').touch()
        self.assertIn('mixer_bridge: restarted', self.run_check())

    def test_hung_cgi_probe_is_bounded(self):
        self.all_up()
        (self.tmp / 'hang-mixer_bridge').touch()
        start = time.monotonic()
        out = self.run_check()
        self.assertLess(time.monotonic() - start, 7)
        self.assertIn('mixer_bridge: restarted', out)
        self.assertIn('kill -TERM 301', self.actlog.read_text())
        self.assertNotIn('kill -TERM 300', self.actlog.read_text())
        self.assertEqual(self.am_calls(), [])

    def pause_on_command(self, path, pattern):
        # Synchronous stub hook: no timing sleeps or production test hooks.
        text = path.read_text()
        hook = (f'case "$*" in {pattern}) touch "{self.wb}/PAUSE" ;; esac\n')
        path.write_text(text.replace('#!/bin/sh\n', '#!/bin/sh\n' + hook, 1))

    def assert_no_actions_after_pause(self):
        self.run_check()
        self.assertTrue((self.wb / 'PAUSE').exists(), 'injection must execute')
        self.assertEqual(self.am_calls(), [])
        self.assertFalse(self.actlog.exists())
        self.assertFalse((self.wb / 'state').exists())

    def test_live_pause_before_core_launch(self):
        self.all_up()
        self.kill_proc(100)
        self.pause_on_command(self.tmp / 'bb', '*core_last*')
        self.assert_no_actions_after_pause()

    def test_live_pause_before_module_launch(self):
        self.all_up()
        self.kill_proc(200)
        self.kill_proc(203)
        self.pause_on_command(self.tmp / 'bb', '*mod_player_last*')
        self.assert_no_actions_after_pause()

    def test_live_pause_before_audio_kill(self):
        self.all_up()
        self.kill_proc(100)
        self.add_proc(500, '/system/bin/mediaserver')
        (self.bin / 'service').write_text('#!/bin/sh\necho missing\n')
        self.pause_on_command(self.tmp / 'bb', '"basename ' + str(self.proc / '500') + '"')
        self.assert_no_actions_after_pause()

    def test_live_pause_before_face_launch(self):
        self.all_up()
        self.kill_proc(100)
        (self.bin / 'dumpsys').write_text(
            '#!/bin/sh\necho "mResumedActivity com.gowild.gif"\n')
        self.pause_on_command(self.bin / 'dumpsys', '*activities*')
        self.assert_no_actions_after_pause()

    def test_live_pause_before_http_term(self):
        self.all_up()
        (self.tmp / 'fail-panel').touch()
        self.pause_on_command(self.tmp / 'bb', '*panel_last*')
        self.assert_no_actions_after_pause()

    def test_live_pause_before_http_kill(self):
        self.all_up()
        self.kill_proc(100)
        (self.tmp / 'fail-panel').touch()
        (self.tmp / 'stubborn').touch()
        self.pause_on_command(self.tmp / 'bb', '"sleep 1"')
        self.run_check()
        self.assertTrue((self.wb / 'PAUSE').exists())
        self.assertEqual(self.actlog.read_text().splitlines(), ['kill -TERM 300'])
        self.assertEqual(self.am_calls(), [])

    def test_pause_injected_mid_pass_blocks_all_subsequent_actions(self):
        self.all_up()
        (self.tmp / 'fail-panel').touch()
        (self.tmp / 'fail-mixer_bridge').touch()
        (self.tmp / 'pause-after-term').touch()
        out = self.run_check()
        self.assertIn('panel: skipped(paused)', out)
        self.assertIn('mixer_bridge: skipped(paused)', out)
        acts = self.actlog.read_text()
        self.assertIn('kill -TERM 300', acts)
        self.assertNotIn('kill -KILL', acts)
        self.assertNotIn('httpd -p', acts)
        self.assertEqual(self.am_calls(), [])

    def test_paused_unhealthy_web_has_no_actions(self):
        self.all_up()
        (self.tmp / 'fail-panel').touch()
        (self.tmp / 'fail-mixer_bridge').touch()
        out = self.run_check(pause=True)
        self.assertIn('panel: skipped(paused)', out)
        self.assertIn('mixer_bridge: skipped(paused)', out)
        self.assertFalse(self.actlog.exists())
        self.assertFalse((self.wb / 'state').exists())
        self.assertEqual(self.am_calls(), [])

    def test_healthy_web_probes_read_only_endpoints_without_actions(self):
        self.all_up()
        self.run_check()
        probes = (self.tmp / 'probes.log').read_text().splitlines()
        self.assertEqual(len(probes), 2)
        self.assertTrue(probes[0].endswith('http://127.0.0.1:8080/'))
        self.assertTrue(probes[1].endswith('http://127.0.0.1:8766/cgi-bin/mixer'))
        self.assertFalse(self.actlog.exists())

    def test_core_down_restart_then_cooldown(self):
        self.add_proc(300, b'busybox\x00httpd\x00-p\x008080\x00-h\x00/data/local/www\x00')
        self.add_proc(301, b'busybox\x00httpd\x00-p\x00127.0.0.1:8766\x00-h\x00/data/local/xiaobai-hardware\x00')
        self.nowfile.write_text('2000000')
        out = self.run_check()
        self.assertIn('core: restart issued', out)
        self.assertEqual(self.am_calls(), ['startservice -n com.xiaobai.core/.CoreService'])
        self.nowfile.write_text('2000059')
        out = self.run_check()
        self.assertIn('core: on cooldown', out)
        self.assertEqual(len(self.am_calls()), 1)
        self.nowfile.write_text('2000061')
        out = self.run_check()
        self.assertIn('core: restart issued', out)
        self.assertEqual(len(self.am_calls()), 2)

    def test_module_down_only_missing_one(self):
        self.all_up()
        self.kill_proc(203)  # weather
        self.nowfile.write_text('2000000')
        out = self.run_check()
        self.assertIn('com.xiaobai.weather: restart issued', out)
        self.assertEqual(self.am_calls(),
                         ['startservice -n com.xiaobai.weather/.WeatherService'])
        # modules are not touched while the core itself is down
        self.kill_proc(100)
        self.nowfile.write_text('2000300')
        out = self.run_check()
        self.assertIn('core: restart issued', out)
        self.assertNotIn('com.xiaobai.weather: restart issued', out)

    def test_httpd_down_restarted_with_stale_lock_cleared(self):
        self.all_up()
        self.kill_proc(300)
        out = self.run_check()
        self.assertIn('panel: restarted', out)
        acts = self.actlog.read_text() if self.actlog.exists() else ''
        self.assertIn('httpd -p 8080', acts)

    def test_paused_suppresses_every_action(self):
        self.all_up()
        self.kill_proc(100)
        self.kill_proc(300)
        out = self.run_check(pause=True)
        self.assertIn('paused: yes', out)
        self.assertIn('core: skipped(paused)', out)
        self.assertIn('panel: skipped(paused)', out)
        self.assertEqual(self.am_calls(), [])

    def test_loop_reclaims_legacy_pid_for_live_unrelated_process(self):
        self.all_up()
        (self.wb / 'run.lock').mkdir()
        (self.wb / 'run.lock/pid').write_text(str(os.getpid()))
        env = dict(self.env(), _WB_DAEMON='1', XB_MAX_CHECKS='1')
        p = subprocess.run(['sh', str(SCRIPT), 'loop'], env=env,
                           capture_output=True, text=True, timeout=15)
        self.assertEqual(p.returncode, 0, p.stderr)
        self.assertIn('check done', (self.wb / 'check.out').read_text())
        os.kill(os.getpid(), 0)  # the unrelated process was never signalled

    def test_real_daemon_survives_hup_and_reclaims_unrelated_pid(self):
        self.all_up()
        # Real setsid and process identity; health probes stay stubbed.
        wrapper = self.tmp / 'bb'
        wrapper.write_text(wrapper.read_text().replace(
            'httpd|setsid)', 'httpd)'))
        lock = self.wb / 'run.lock'
        lock.mkdir()
        (lock / 'pid').write_text(str(os.getpid()))
        (lock / 'owner').write_text(f'{os.getpid()} 1 previous-boot\n')
        (lock / 'gate.previous-boot').mkdir()
        env = self.env()
        env['XB_POLL'] = '1'
        (self.bin / 'sleep').write_text('#!/bin/sh\nexec sleep 1\n')
        # Lock identity must use the real kernel proc tree, separately from
        # the fixture proc tree used for app/httpd health checks.
        p = subprocess.run(['sh', str(SCRIPT), 'loop'], env=env,
                           capture_output=True, text=True, timeout=5)
        self.assertEqual(p.returncode, 0, p.stderr)
        pid = None
        try:
            deadline = time.monotonic() + 5
            while time.monotonic() < deadline:
                value = (lock / 'pid').read_text().strip()
                if value.isdigit() and int(value) != os.getpid():
                    pid = int(value)
                    if (self.wb / 'check.out').exists():
                        break
                time.sleep(0.02)
            self.assertIsNotNone(pid, 'stale unrelated live PID must be reclaimed')
            self.assertTrue((lock / 'owner').exists(), 'boot/start identity required')
            owner = (lock / 'owner').read_text()
            self.assertIn(Path('/proc/sys/kernel/random/boot_id').read_text().strip(), owner)
            status = lambda: subprocess.run(
                ['sh', str(SCRIPT), 'status'], env=env, capture_output=True).returncode
            self.assertEqual(status(), 0)
            fields = owner.split()
            for bad_owner in (f'{fields[0]} 0 {fields[2]}\n',
                              f'{fields[0]} {fields[1]} previous-boot\n',
                              f'{os.getpid()} {fields[1]} {fields[2]}\n',
                              '12x 0 invalid\n'):
                (lock / 'owner').write_text(bad_owner)
                self.assertNotEqual(status(), 0, bad_owner)
            (lock / 'owner').write_text(owner)
            os.kill(pid, signal.SIGHUP)
            time.sleep(0.15)
            os.kill(pid, 0)
            self.assertEqual((lock / 'owner').read_text(), owner)
            again = subprocess.run(['sh', str(SCRIPT), 'loop'], env=env,
                                   capture_output=True, timeout=5)
            self.assertEqual(again.returncode, 0)
            time.sleep(0.15)
            self.assertEqual((lock / 'pid').read_text().strip(), str(pid))
            os.kill(pid, signal.SIGTERM)
            deadline = time.monotonic() + 3
            while (lock / 'owner').exists() and time.monotonic() < deadline:
                time.sleep(0.02)
            self.assertFalse((lock / 'owner').exists(), 'TERM must clean own identity')
        finally:
            if pid is not None:
                try:
                    os.kill(pid, signal.SIGKILL)
                except ProcessLookupError:
                    pass

    def test_daemon_mode_writes_lock_and_exits(self):
        # _WB_DAEMON=1 marks the self re-exec; XB_MAX_CHECKS bounds the loop
        env = self.env()
        env['_WB_DAEMON'] = '1'
        env['XB_MAX_CHECKS'] = '2'
        env['XB_POLL'] = '0'
        p = subprocess.run(['sh', str(SCRIPT), 'loop'], env=env,
                           capture_output=True, text=True, timeout=30)
        self.assertEqual(p.returncode, 0, p.stderr)
        self.assertFalse((self.wb / 'run.lock/pid').exists())
        self.assertFalse((self.wb / 'run.lock/owner').exists())
        self.assertTrue((self.wb / 'check.out').exists())
        # Bounded clean exit leaves the next daemon free to run.
        p2 = subprocess.run(['sh', str(SCRIPT), 'loop'], env=env,
                            capture_output=True, text=True, timeout=30)
        self.assertEqual(p2.returncode, 0)

    def test_never_touches_forbidden_targets(self):
        self.all_up()
        self.kill_proc(100); self.kill_proc(300)
        out = self.run_check()
        combined = out + (self.amlog.read_text() if self.amlog.exists() else '')
        for banned in ('turn_center', 'face_gif', '/dev/ttyS3', 'tinymix',
                       'adbd', 'pm disable', 'pm enable', 'start-activity'):
            self.assertNotIn(banned, combined)
        self.assertRegex(self.nowfile.read_text().strip(), r'^\d+$')


if __name__ == '__main__':
    unittest.main(verbosity=2)
