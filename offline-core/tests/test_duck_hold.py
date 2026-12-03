"""A queued DuckTask must not cancel the duck a wake just issued."""
import os
from pathlib import Path
import subprocess
import tempfile
import unittest

from test_stream_epoch import method

ROOT = Path(__file__).resolve().parents[1]
SOURCE = ROOT / 'src/com/xiaobai/core/CoreService.java'
STATE = ROOT / 'src/com/xiaobai/core/CoreState.java'


class DuckHoldTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.work = tempfile.TemporaryDirectory(prefix='duck-hold-',
            dir=os.environ.get('TMPDIR', '/root/.hermes/cache/scratch'))
        cls.path = Path(cls.work.name)
        source = SOURCE.read_text()
        methods = '\n'.join(method(source, s) for s in (
            '    private void duckMediaNow(',
            '    private static final class DuckTask implements Runnable {',
        ))
        harness = r'''
package com.xiaobai.core;
import android.os.Bundle;
class SystemClock {
    static long now=100000L;
    static long elapsedRealtime(){ return now; }
}
class Log { static void i(String t,String m){} }
class LocalProtocol { static final int DUCK=7; }
class Audio {
    int duckCalls; Boolean last; Bundle lastBundle;
    void send(Bundle value, Object callback){
        if (value.containsKey("duck")) { duckCalls++; last=value.getBoolean("duck"); lastBundle=value; }
    }
}
public class CoreService {
    static final String TAG="test";
    CoreState state=new CoreState();
    Audio audio=new Audio();
    long captureEpoch=1L, outputToken=42L, duckHoldUntil, duckIgnoreUntil;
    boolean destroyed, audioReady=true, outputMedia=true, vadLatch, vadDuck;
    long vadDuckToken;
    static class DecodeTask { }
    DecodeTask inFlightDecode, pendingDecode;
    DuckTask duckUpdate;
    static class Steward { boolean quiet(){ return false; } }
    Steward steward;
    static Bundle request(int op,long token){ Bundle b=new Bundle(); b.putInt("op",op); b.putLong("token",token); return b; }
    boolean decodeDuck(DecodeTask t){ return false; }
    METHODS
    static void check(boolean ok,String msg){ if(!ok) throw new AssertionError(msg); }
    public static void main(String[] a){
        CoreService o=new CoreService();
        long now=SystemClock.now;
        o.state.acceptWake(now); long tok=o.state.begin(now,true); o.state.prepared(tok,true,now);
        // Wake issues the duck.
        o.duckMediaNow(o.outputToken);
        check(o.audio.duckCalls==1,"wake must duck once, got "+o.audio.duckCalls);
        check(Boolean.TRUE.equals(o.audio.last),"wake duck must be true");
        // A DuckTask was already queued from VAD and runs right after.
        DuckTask task=new DuckTask(o,o.captureEpoch,o.outputToken);
        o.duckUpdate=task;
        task.run();
        check(o.audio.duckCalls==2,"queued task must still emit a duck state, got "+o.audio.duckCalls);
        check(Boolean.TRUE.equals(o.audio.last),
              "queued task must not cancel the wake duck (hold window)");
        // After the 8 s hold expires with no speech, normal ducking resumes.
        SystemClock.now += 8500L;
        DuckTask later=new DuckTask(o,o.captureEpoch,o.outputToken);
        o.duckUpdate=later; later.run();
        check(Boolean.FALSE.equals(o.audio.last),"after the hold the media must unduck");
        System.out.println("PASS duck-hold");
    }
}
'''.replace('    METHODS', methods)
        (cls.path / 'CoreService.java').write_text(harness)
        (cls.path / 'CoreState.java').write_bytes(STATE.read_bytes())
        b = cls.path / 'android' / 'os' / 'Bundle.java'
        b.parent.mkdir(parents=True, exist_ok=True)
        b.write_text('''package android.os;
import java.util.HashMap;
public class Bundle {
    private final HashMap<String,Object> map=new HashMap<>();
    public Bundle putInt(String k,int v){ map.put(k,v); return this; }
    public Bundle putLong(String k,long v){ map.put(k,v); return this; }
    public Bundle putBoolean(String k,boolean v){ map.put(k,v); return this; }
    public int getInt(String k){ Object v=map.get(k); return v==null?0:(Integer)v; }
    public long getLong(String k){ Object v=map.get(k); return v==null?0L:(Long)v; }
    public boolean getBoolean(String k){ Object v=map.get(k); return v!=null && (Boolean)v; }
    public boolean containsKey(String k){ return map.containsKey(k); }
}
''')
        clock = cls.path/'android'/'os'/'SystemClock.java'
        clock.write_text('package android.os;\npublic class SystemClock { public static long elapsedRealtime(){ return 100000L; } }\n')
        subprocess.run(['javac','-encoding','UTF-8','-d',str(cls.path),
                        str(cls.path/'CoreService.java'),str(cls.path/'CoreState.java'),str(b),str(clock)],
                       capture_output=True,text=True,check=True)

    @classmethod
    def tearDownClass(cls):
        cls.work.cleanup()

    def test_queued_duck_task_respects_the_wake_hold(self):
        r = subprocess.run(['java','-cp',str(self.path),'com.xiaobai.core.CoreService'],
                           capture_output=True,text=True,timeout=20)
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)


if __name__ == '__main__':
    unittest.main()
