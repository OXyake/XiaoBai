"""A wake word while music plays must duck the media immediately, not only end the turn."""
import os
from pathlib import Path
import subprocess
import tempfile
import unittest

from test_stream_epoch import method

ROOT = Path(__file__).resolve().parents[1]
SOURCE = ROOT / 'src/com/xiaobai/core/CoreService.java'
STATE = ROOT / 'src/com/xiaobai/core/CoreState.java'


class WakeDuringMediaTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.work = tempfile.TemporaryDirectory(prefix='wake-media-',
            dir=os.environ.get('TMPDIR', '/root/.hermes/cache/scratch'))
        cls.path = Path(cls.work.name)
        source = SOURCE.read_text()
        methods = method(source, '    void wakeFromKeyword() {')
        for extra in ('    private void duckMediaNow(',):
            try:
                methods += '\n' + method(source, extra)
            except ValueError:
                pass  # the fix is what adds it; its absence is the RED state
        harness = r'''
package com.xiaobai.core;
import android.os.Bundle;
class SystemClock { static long elapsedRealtime(){ return 60000L; } }
class Log { static void i(String t,String m){} }
class LocalProtocol { static final int DUCK=7; }
class Handler { boolean postDelayed(Runnable r,long ms){ return true; } void post(Runnable r){} }
class StreamWarm implements Runnable {
    StreamWarm(CoreService owner){}
    public void run(){}
}
class Mic { boolean speaking; }
class Audio {
    int duckCalls; boolean lastDuck; long lastToken; int sends;
    void send(Bundle value, Object callback){
        sends++;
        if (value.containsKey("token")) lastToken=value.getLong("token");
        if (value.containsKey("duck")) { duckCalls++; lastDuck=value.getBoolean("duck"); }
    }
}
public class CoreService {
    static final String TAG="test";
    CoreState state=new CoreState();
    Mic mic=new Mic();
    Audio audio=new Audio();
    boolean destroyed, outputPending, outputMedia;
    int selectedFace;
    long outputToken, duckHoldUntil, talkUntil, wakeAt;
    volatile long quietUntil; int emptyStreak;
    Handler main = new Handler();
    int cancels, prompts, preRolls, attentions;
    void cancelOutput(){ cancels++; }
    void clearAttention(){}
    void selectAttention(String mode,int face){ attentions++; }
    void submitPreRoll(long now){ preRolls++; }
    void playWakePrompt(long token){ prompts++; }
    Bundle request(int op,long token){
        Bundle b=new Bundle(); b.putInt("op",op); b.putLong("token",token); return b;
    }
    METHODS
    static void check(boolean ok,String message){ if(!ok) throw new AssertionError(message); }
    public static void main(String[] args){
        String mode=args[0];
        CoreService o=new CoreService();
        if(mode.equals("media")){ o.outputMedia=true; o.outputPending=true; o.outputToken=42L; }
        if(mode.equals("speech")){ o.outputPending=true; o.outputMedia=false; o.outputToken=42L; o.mic.speaking=true; }
        o.wakeFromKeyword();
        if(mode.equals("media")){
            check(o.audio.duckCalls==1,"wake during media must duck once, got "+o.audio.duckCalls);
            check(o.audio.lastDuck,"duck value must be true");
            check(o.audio.lastToken==42L,"duck must target the playing media token, got "+o.audio.lastToken);
            check(o.prompts==0,"no audio cue may start while media plays");
            check(o.duckHoldUntil >= 60000L + 8000L,
                  "wake duck must hold through the whole command window, got "+o.duckHoldUntil);
        }
        if(mode.equals("speech")){
            check(o.cancels==1,"wake while speaking must cancel the reply, got "+o.cancels);
        }
        if(mode.equals("idle")){
            check(o.prompts==1,"idle wake must play the cue, got "+o.prompts);
            check(o.audio.duckCalls==0,"idle wake must not duck");
        }
        System.out.println("PASS "+mode);
    }
}
'''.replace('    METHODS', methods)
        (cls.path / 'CoreService.java').write_text(harness)
        (cls.path / 'CoreState.java').write_bytes(STATE.read_bytes())
        bundle = cls.path / 'android' / 'os' / 'Bundle.java'
        bundle.parent.mkdir(parents=True, exist_ok=True)
        bundle.write_text('''package android.os;
import java.util.HashMap;
public class Bundle {
    private final HashMap<String,Object> map = new HashMap<>();
    public Bundle putInt(String k,int v){ map.put(k,v); return this; }
    public Bundle putLong(String k,long v){ map.put(k,v); return this; }
    public Bundle putBoolean(String k,boolean v){ map.put(k,v); return this; }
    public Bundle putString(String k,String v){ map.put(k,v); return this; }
    public int getInt(String k){ Object v=map.get(k); return v==null?0:(Integer)v; }
    public long getLong(String k){ Object v=map.get(k); return v==null?0L:(Long)v; }
    public boolean getBoolean(String k){ Object v=map.get(k); return v!=null && (Boolean)v; }
    public String getString(String k){ Object v=map.get(k); return v==null?null:(String)v; }
    public boolean containsKey(String k){ return map.containsKey(k); }
}
''')
        clock = cls.path/'android'/'os'/'SystemClock.java'
        clock.write_text('package android.os;\npublic class SystemClock { public static long elapsedRealtime(){ return 5000L; } }\n')
        subprocess.run(['javac','-encoding','UTF-8','-d',str(cls.path),
                        str(cls.path/'CoreService.java'),str(cls.path/'CoreState.java'),
                        str(bundle),str(clock)],
                       capture_output=True,text=True,check=True)

    @classmethod
    def tearDownClass(cls):
        cls.work.cleanup()

    def _run(self, mode):
        result = subprocess.run(['java','-cp',str(self.path),'com.xiaobai.core.CoreService',mode],
                                capture_output=True,text=True,timeout=20)
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)

    def test_wake_during_media_ducks_the_song(self):
        self._run('media')

    def test_wake_during_speech_cancels_the_reply(self):
        self._run('speech')

    def test_idle_wake_plays_the_cue_and_does_not_duck(self):
        self._run('idle')


if __name__ == '__main__':
    unittest.main()
