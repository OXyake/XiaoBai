"""Self-echo contract: the robot's own voice must not reach the wake detector."""
import hoststubs  # android doubles for the host javac harnesses
import os
from pathlib import Path
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]
STATE = ROOT / 'src/com/xiaobai/core/CoreState.java'


class EchoGuardTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.work = tempfile.TemporaryDirectory(prefix='echo-guard-',
            dir=os.environ.get('TMPDIR', '/root/.hermes/cache/scratch'))
        cls.path = Path(cls.work.name)
        harness = r'''
package com.xiaobai.core;
public class Harness {
    static void check(boolean ok,String message){ if(!ok) throw new AssertionError(message); }
    public static void main(String[] args){
        CoreState s=new CoreState();
        long t=10000L;
        s.acceptWake(t);
        long token=s.begin(t,true);
        check(s.prepared(token,false,t),"speech playback must start");
        // While the reply is audible the mic must be discarded outright.
        check(s.discardMic(t+500L),"speech must discard the mic");
        check(s.discardMic(t+3000L),"speech must discard the mic throughout");
        // Finishing leaves a short echo tail, then the mic reopens.
        check(s.complete(token,true,t+4000L),"complete must be accepted");
        check(s.discardMic(t+4000L),"echo tail must discard the mic at t+0");
        check(s.discardMic(t+4240L),"echo tail must still discard at t+240ms");
        check(!s.discardMic(t+4300L),"mic must reopen after the echo tail");

        // Media playback keeps the mic open so a wake word can interrupt the song.
        CoreState m=new CoreState();
        m.acceptWake(t);
        long media=m.begin(t,true);
        check(m.prepared(media,true,t),"media playback must start");
        check(!m.discardMic(t+800L),"media playback must not discard the mic");
        check(m.media(),"state must report media");
        m.complete(media,true,t+2000L);
        check(m.discardMic(t+2000L),"media end still leaves the echo tail");
        check(!m.discardMic(t+2400L),"mic reopens after the media echo tail");
        System.out.println("PASS echo-guard");
    }
}
'''
        (cls.path / 'Harness.java').write_text(harness)
        (cls.path / 'CoreState.java').write_bytes(STATE.read_bytes())
        subprocess.run(['javac','-sourcepath', hoststubs.SOURCEPATH, '-encoding','UTF-8','-d',str(cls.path),
                        str(cls.path/'Harness.java'),str(cls.path/'CoreState.java')],
                       capture_output=True,text=True,check=True)

    @classmethod
    def tearDownClass(cls):
        cls.work.cleanup()

    def test_own_voice_is_discarded_and_media_keeps_the_mic_open(self):
        result = subprocess.run(['java','-cp',str(self.path),'com.xiaobai.core.Harness'],
                                capture_output=True,text=True,timeout=20)
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)


if __name__ == '__main__':
    unittest.main()
