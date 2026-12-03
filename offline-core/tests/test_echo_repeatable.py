"""Repeating a weather question right after the answer must not be mistaken for our echo."""
import os
from pathlib import Path
import subprocess
import tempfile
import unittest

from test_stream_epoch import method

ROOT = Path(__file__).resolve().parents[1]
SOURCE = ROOT / 'src/com/xiaobai/core/CoreController.java'


class EchoRepeatableTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        scratch = os.environ.get('TMPDIR', '/root/.hermes/cache/scratch')
        cls.work = tempfile.TemporaryDirectory(prefix='echo-repeat-', dir=scratch)
        cls.path = Path(cls.work.name)
        body = method(SOURCE.read_text(), 'private boolean isSelfEcho(')
        harness = '''
package com.xiaobai.core;
class Log { static void i(String t,String m){} }
class State { long ended; long speechEndedAt(){return ended;} }
class Decision { final String kind; Decision(String k){kind=k;} }
public class EchoProbe {
    State state = new State();
    String spokenKind;
    static final long ECHO_TAIL_MS = 1600L, ECHO_HARD_MS = 900L;
BODY
    static void check(boolean ok, String msg) { if (!ok) throw new AssertionError(msg); }
    public static void main(String[] a) {
        EchoProbe p = new EchoProbe();
        p.spokenKind = "weather_query"; p.state.ended = 1000L;
        Clock.now = 2226L;
        check(!p.isSelfEcho(new Decision("weather_query"), Clock.now), "weather 1.2 s later is a new question");
        Clock.now = 2500L;
        check(!p.isSelfEcho(new Decision("weather_query"), Clock.now), "weather 1.5 s later is a new question");
        Clock.now = 1400L;
        check(p.isSelfEcho(new Decision("weather_query"), Clock.now), "our own tail inside 900 ms is still dropped");
        Clock.now = 6000L;
        check(!p.isSelfEcho(new Decision("weather_query"), Clock.now), "long after the answer it is a new question");
        p.spokenKind = "volume_up"; p.state.ended = 1000L; Clock.now = 2226L;
        check(p.isSelfEcho(new Decision("volume_up"), Clock.now), "a repeated volume step is still an echo");
        p.spokenKind = "weather_query"; p.state.ended = 1000L; Clock.now = 1400L;
        check(!p.isSelfEcho(new Decision("stop"), Clock.now), "stop must always pass");
        System.out.println("PASS echo-repeatable");
    }
}
'''.replace('BODY', body)
        (cls.path / 'EchoProbe.java').write_text(harness)
        (cls.path / 'Clock.java').write_text('package com.xiaobai.core;\npublic class Clock { public static long now; }\n')
        clock = cls.path / 'android' / 'os' / 'SystemClock.java'
        clock.parent.mkdir(parents=True, exist_ok=True)
        clock.write_text('package android.os;\npublic class SystemClock { public static long elapsedRealtime(){ return com.xiaobai.core.Clock.now; } }\n')
        r = subprocess.run(['javac', '-encoding', 'UTF-8', '-d', str(cls.path),
                            str(cls.path / 'EchoProbe.java'), str(cls.path / 'Clock.java'), str(clock)],
                           capture_output=True, text=True)
        if r.returncode != 0:
            raise AssertionError(r.stdout + r.stderr)

    @classmethod
    def tearDownClass(cls):
        cls.work.cleanup()

    def test_repeated_weather_question(self):
        r = subprocess.run(['java', '-cp', str(self.path), 'com.xiaobai.core.EchoProbe'],
                           capture_output=True, text=True, timeout=20)
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)


if __name__ == '__main__':
    unittest.main()
