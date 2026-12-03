"""A cloud answer that lands just past the old 4 s budget must still be used."""
import hoststubs  # android doubles for the host javac harnesses
import os
from pathlib import Path
import subprocess
import tempfile
import unittest

from test_stream_epoch import method

ROOT = Path(__file__).resolve().parents[1]
SOURCE = ROOT / 'src/com/xiaobai/core/CoreService.java'
STATE = ROOT / 'src/com/xiaobai/core/CoreState.java'

# Observed non-empty cloud answers in the recorded baseline: 4261 ms and 4475 ms.
OBSERVED_LATE_MS = 4475


def cloud_wait_ms(source):
    start = source.index('CLOUD_WAIT_MS = ') + len('CLOUD_WAIT_MS = ')
    return int(source[start:source.index('L', start)])


class CloudWaitBudgetTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.work = tempfile.TemporaryDirectory(prefix='cloud-wait-',
            dir=os.environ.get('TMPDIR', '/root/.hermes/cache/scratch'))
        cls.path = Path(cls.work.name)
        source = SOURCE.read_text()
        extracted = '\n'.join(method(source, signature) for signature in (
            'private synchronized boolean cloudAllowed(',
            'private long activeCloudSession(',
            'static final class BoundedAsrCall {',
        ))
        harness = r'''
package com.xiaobai.core;
import java.util.concurrent.atomic.AtomicBoolean;
class SystemClock { static long elapsedRealtime(){ return 1000L; } }
class Log { static void i(String tag,String message){} }
class VoiceClient {
    long delayMs; String text;
    VoiceClient(long delayMs,String text){ this.delayMs=delayMs; this.text=text; }
    boolean ready(){ return true; }
    String transcribe(short[] frame,int count){
        try { Thread.sleep(delayMs); } catch(InterruptedException e){ return ""; }
        return text;
    }
    String finishStream(){ return ""; }
}
public class CoreService {
    static final String TAG="test";
    CoreState state=new CoreState();
    VoiceClient voiceClient;
    long captureEpoch=1L,streamEpoch=1L,streamSession=0L;
    boolean streamOpen,muted,destroyed;
    AtomicBoolean remoteAsrBusy=new AtomicBoolean();
    static final long MAX_RESULT_MS=20000L;
    boolean suppressMic(){return muted;}
    boolean streamEnabled(){return true;}
    static boolean fresh(long at,long now,long budget){return at<=now&&now-at<budget;}
    METHODS
    static void check(boolean ok,String message){ if(!ok) throw new AssertionError(message); }
    public static void main(String[] args){
        CoreService h=new CoreService();
        long now=SystemClock.elapsedRealtime();
        h.state.acceptWake(now); h.state.begin(now,true);
        long delay=Long.parseLong(args[0]);
        long wait=Long.parseLong(args[1]);
        h.voiceClient=new VoiceClient(delay,"现在几点");
        short[] pcm=new short[8000];
        String result=BoundedAsrCall.call(h,h.voiceClient,pcm,pcm.length,wait,
                1L,h.activeCloudSession(),now);
        check(result.equals("现在几点"),"late cloud answer dropped: '"+result+"'");
        System.out.println("PASS delay="+delay+" wait="+wait);
    }
}
'''.replace('    METHODS', extracted)
        (cls.path / 'CoreService.java').write_text(harness)
        (cls.path / 'CoreState.java').write_bytes(STATE.read_bytes())
        subprocess.run(['javac','-sourcepath', hoststubs.SOURCEPATH, '-encoding','UTF-8','-d',str(cls.path),
                        str(cls.path/'CoreService.java'),str(cls.path/'CoreState.java')],
                       capture_output=True,text=True,check=True)

    @classmethod
    def tearDownClass(cls):
        cls.work.cleanup()

    def _run(self, delay, wait):
        return subprocess.run(['java','-cp',str(self.path),'com.xiaobai.core.CoreService',
                               str(delay), str(wait)],
                              capture_output=True,text=True,timeout=40)

    def test_answer_observed_at_4475ms_is_not_dropped(self):
        wait = cloud_wait_ms(SOURCE.read_text())
        result = self._run(OBSERVED_LATE_MS, wait)
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)

    def test_budget_stays_inside_the_utterance_deadline(self):
        wait = cloud_wait_ms(SOURCE.read_text())
        self.assertGreaterEqual(wait, OBSERVED_LATE_MS + 1000)
        self.assertLess(wait, 12000)

    def test_mechanism_returns_the_late_answer_within_budget(self):
        """Control: the same call with a wide budget always returns the answer."""
        result = self._run(400, 5000)
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)


if __name__ == '__main__':
    unittest.main()
