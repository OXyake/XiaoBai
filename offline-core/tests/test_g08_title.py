"""Host G08 lifecycle tests: real CoreService/controller; no APK, device, or network.

Only the NowPlaying directory literal is redirected into each test's private cwd.
Binder/audio callbacks and Android framework objects use the host lifecycle fixtures.
"""
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[2]
SDK = Path(os.environ.get('ANDROID_HOME', '/opt/android-sdk'))
ANDROID = SDK / 'platforms/android-19/android.jar'
JSON_JAR = ROOT / 'weather-module/tests/lib/android-json-0.0.20131108.vaadin1.jar'


def run(argv, **kwargs):
    proc = subprocess.run(list(map(str, argv)), capture_output=True, text=True,
                          timeout=60, **kwargs)
    if proc.returncode:
        raise AssertionError(proc.stdout + proc.stderr)
    return proc.stdout


class G08TitleTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.temp = tempfile.TemporaryDirectory(prefix='g08-title-')
        cls.addClassCleanup(cls.temp.cleanup)
        work = Path(cls.temp.name)
        prod, doubles, generated = (work / n for n in ('prod', 'doubles', 'generated'))
        for p in (prod, doubles, generated):
            p.mkdir()
        # Optional read-only frozen input-snapshot for differential runs.
        source_root = Path(os.environ.get('XIAOBAI_G08_SOURCE_ROOT', ROOT))
        ipc = source_root / 'module-api'
        aidl = ipc / 'aidl'
        compiler = SDK / 'build-tools/34.0.0/aidl'
        run([compiler, '--lang=java', '--min_sdk_version=19', '-I' + str(aidl),
             '-p' + str(ANDROID.with_name('framework.aidl')), '-o' + str(generated),
             *sorted(aidl.rglob('*.aidl'))])
        core = source_root / 'offline-core/src'
        sources = [p for d in (core, ipc / 'src', ipc / 'android-src', generated)
                   for p in d.rglob('*.java')]
        title = core / 'com/xiaobai/core/NowPlaying.java'
        raw = title.read_text(encoding='utf-8')
        device_dir = '"/data/local/tmp/xiaobai-now"'
        if raw.count(device_dir) != 1:
            raise AssertionError('Cannot isolate production title path')
        relocated = work / title.name
        relocated.write_text(raw.replace(device_dir, '"xiaobai-now"'), encoding='utf-8')
        sources[sources.index(title)] = relocated
        run(['javac', '-source', '8', '-target', '8', '-Xlint:-options', '-bootclasspath',
             ANDROID, '-encoding', 'UTF-8', '-d', prod, *sources])

        sys.path.insert(0, str(ROOT / 'tests'))
        try:
            from test_production_lifecycle import STUBS
            from test_steward_regressions import STUBS as PREFS
        finally:
            sys.path.pop(0)
        stubs = dict(STUBS)
        # Production was compiled against Android's actual SharedPreferences interface.
        for name in ('android/content/Context.java', 'android/content/SharedPreferences.java'):
            stubs[name] = PREFS[name]
        stubs['android/media/ToneGenerator.java'] = '''package android.media;
public final class ToneGenerator { public ToneGenerator(int stream,int volume){}
 public boolean startTone(int tone,int ms){return true;} public void release(){} }'''
        files = []
        for name, body in stubs.items():
            if not (name.startswith('android/') or name in (
                    'com/xiaobai/core/MusicClient.java', 'com/xiaobai/core/VoiceClient.java',
                    'com/xiaobai/core/WeatherClient.java', 'com/xiaobai/module/ModuleClient.java')):
                continue
            p = work / 'stubs' / name
            p.parent.mkdir(parents=True, exist_ok=True)
            p.write_text(body, encoding='utf-8')
            files.append(p)
        # The SDK jar is a compile-time bootclasspath, never a JVM implementation.
        cls.cp = os.pathsep.join(map(str, (doubles, prod, JSON_JAR)))
        run(['javac', '-encoding', 'UTF-8', '-cp', cls.cp, '-d', doubles, *files])
        run(['javac', '-encoding', 'UTF-8', '-cp', cls.cp, '-d', doubles,
             ROOT / 'offline-core/tests/G08TitleHarness.java'])

    def scenario(self, name):
        with tempfile.TemporaryDirectory(dir=self.temp.name) as cwd:
            run(['java', '-Djava.io.tmpdir=' + cwd, '-Dsteward.fixture.dir=' + cwd, '-cp', self.cp,
                 'com.xiaobai.core.G08TitleHarness', name], cwd=cwd)

    def test_stop_removes_persisted_title_without_an_in_memory_owner(self):
        self.scenario('orphan_stop')

    def test_decoration_does_not_steal_settings(self):
        self.scenario('settings_has_screen')

    def test_current_lookup_miss_clears_title_before_error_speech(self):
        self.scenario('lookup_miss')

    def test_replacing_a_playing_song_clears_title_during_lookup(self):
        self.scenario('superseded_by_miss')

    def test_natural_continuation_clears_title_while_no_output_token_is_held(self):
        self.scenario('continuation')

    def test_pause_and_warm_resume_keep_the_title_until_stop(self):
        self.scenario('pause_resume_stop')

    def test_late_audio_and_provider_callbacks_leave_replacement_intact(self):
        self.scenario('late_callbacks')

    def test_player_failure_after_resolution_clears_unplayed_title(self):
        self.scenario('playback_failure')

    def test_lookup_failure_does_not_clear_its_synchronous_fallback_story(self):
        self.scenario('story_fallback')


if __name__ == '__main__':
    unittest.main()
