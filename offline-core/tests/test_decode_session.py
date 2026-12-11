"""Exercise production DecodeTask/BoundedAsrCall with host-only provider doubles."""
import hoststubs  # android doubles for the host javac harnesses
import os
from pathlib import Path
import subprocess
import tempfile
import unittest
from test_stream_epoch import method

ROOT = Path(__file__).resolve().parents[1]


class DecodeSessionTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.work = tempfile.TemporaryDirectory(prefix='decode-session-',
            dir=os.environ.get('TMPDIR', '/root/.hermes/cache/scratch'))
        cls.path = Path(cls.work.name)
        source = (ROOT/'src/com/xiaobai/core/CoreService.java').read_text()
        extracted = '\n'.join(method(source, signature) for signature in (
            'private synchronized boolean cloudAllowed(',
            'private long activeCloudSession(',
            'static final class BoundedAsrCall {',
            'private static final class DecodeTask implements Runnable {',
        ))
        harness = r'''
package com.xiaobai.core;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
class SystemClock {
    static long offset=1000L;
    static long elapsedRealtime(){return offset+System.nanoTime()/1000000L;}
}
class Log {static void i(String t,String m){} static void e(String t,String m){}}
class PcmVad {static final int MAX_SAMPLES=96000;}
class VoiceClient {
    int uploads,finishes;
    boolean ready(){return true;}
    String transcribe(short[] s,int n){uploads++;return "现在几点";}
    String finishStream(){finishes++;return "stream";}
}
class NativeAsr {String decode(short[] s,int n){return "";}}
class AsrDiagnostics {
    static final int SKIPPED=0,CALLED=1,ERROR=2;
    static long duration(long a,long b){return b-a;}
    void worker(int a,long b,long c,long d,long e,int f){}
}
class Handler {boolean post(Runnable r){return true;}}
class Controller {long revision(){return 0L;}}
public class CoreService {
    static final String TAG="test";
    static final long MAX_WAIT_MS=12000L,MAX_RESULT_MS=20000L,STREAM_WAIT_MS=2000L,CLOUD_WAIT_MS=4000L;
    CoreState state=new CoreState(); VoiceClient voiceClient=new VoiceClient();
    AtomicBoolean remoteAsrBusy=new AtomicBoolean();
    ExecutorService cloudPool=Executors.newSingleThreadExecutor(),decodePool=Executors.newSingleThreadExecutor();
    NativeAsr asr; Handler main=new Handler();Controller controller=new Controller();
    AsrDiagnostics asrDiagnostics=new AsrDiagnostics();
    long captureEpoch=1L,outputToken=0L,streamEpoch=1L,streamSession=0L,decodeStale;
    volatile long streamFedAt,streamDead,streamRetryAt;
    volatile boolean streamBusy;
    int streamPendingLen;
    boolean destroyed,muted,streamOpen;
    String result;
    static final double DECODE_MS_PER_AUDIO_MS=1.6;
    static boolean decodeFitsBudget(long endedAt,long now,int samples){
        if(samples<=0)return false;
        long remaining=MAX_RESULT_MS-(now-endedAt);
        if(remaining<=0L)return false;
        return remaining>=(long)((samples/16L)*DECODE_MS_PER_AUDIO_MS);
    }
    boolean suppressMic(){return muted;}
    boolean streamEnabled(){return true;}
    boolean ensureAsr(){return false;}
    void postDecoded(Decoded value){result=value.text;}
    static boolean fresh(long at,long now,long budget){return at<=now&&now-at<budget;}
    static long diagnosticCpuTime(){return 0L;}
    static class DecodeAttention implements Runnable {
        DecodeAttention(CoreService o,DecodeTask t){} public void run(){}
    }
    static class Decoded {
        String text;Decoded(CoreService o,DecodeTask t,String value,long ms){text=value;}
    }
    METHODS
    static void check(boolean v,String message){if(!v)throw new AssertionError(message);}
    void wake(){long n=SystemClock.elapsedRealtime();state.acceptWake(n);state.begin(n,true);}
    public static void main(String[] args){
        CoreService o=new CoreService();String name=args[0];
        boolean authorized=!name.equals("later_wake")&&!name.equals("later_stream");
        if(authorized){
            long n=SystemClock.elapsedRealtime();
            o.state.acceptWake(name.equals("expired")?n-14000L:n);o.state.begin(n,true);
        }
        DecodeTask task=new DecodeTask(o,new short[16000],0L,o.captureEpoch,SystemClock.elapsedRealtime(),0L);
        if(name.equals("later_wake")||name.equals("later_stream")||name.equals("replaced"))o.wake();
        if(name.equals("expired"))SystemClock.offset+=5000L;
        if(name.equals("stale_epoch"))o.captureEpoch++;
        if(name.equals("suppressed"))o.muted=true;
        if(name.equals("later_stream")){
            o.streamSession=o.activeCloudSession();o.streamOpen=true;
        }
        try{
            task.run();
            boolean expected=name.equals("valid");
            check(o.voiceClient.uploads==(expected?1:0),"uploads="+o.voiceClient.uploads+" expected="+(expected?1:0));
            check(o.voiceClient.finishes==0,"older task consumed newer stream");
            if(expected)check("现在几点".equals(o.result),"valid result lost");
            else check(o.result==null||o.result.isEmpty(),"unauthorized result delivered: "+o.result);
            if(name.equals("later_stream"))check(o.streamOpen,"older task closed newer stream");
            System.out.println("PASS "+name);
        }finally{o.cloudPool.shutdownNow();o.decodePool.shutdownNow();}
    }
}
'''.replace('    METHODS', extracted)
        (cls.path/'CoreService.java').write_text(harness)
        (cls.path/'CoreState.java').write_bytes((ROOT/'src/com/xiaobai/core/CoreState.java').read_bytes())
        subprocess.run(['javac','-sourcepath', hoststubs.SOURCEPATH, '-encoding','UTF-8','-d',str(cls.path),
                        str(cls.path/'CoreService.java'),str(cls.path/'CoreState.java')],
                       capture_output=True,text=True,check=True)

    @classmethod
    def tearDownClass(cls):
        cls.work.cleanup()

    def scenario(self, name):
        result=subprocess.run(['java','-cp',str(self.path),'com.xiaobai.core.CoreService',name],
                              capture_output=True,text=True,timeout=10)
        self.assertEqual(result.returncode,0,result.stdout+result.stderr)

    def test_later_wake_cannot_authorize_old_audio(self): self.scenario('later_wake')
    def test_valid_original_session_can_transcribe(self): self.scenario('valid')
    def test_replaced_session_cannot_transcribe(self): self.scenario('replaced')
    def test_expired_session_cannot_transcribe(self): self.scenario('expired')
    def test_stale_epoch_cannot_transcribe(self): self.scenario('stale_epoch')
    def test_suppressed_audio_cannot_transcribe(self): self.scenario('suppressed')
    def test_older_task_cannot_consume_newer_stream(self): self.scenario('later_stream')


if __name__=='__main__': unittest.main()
