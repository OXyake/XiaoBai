"""Execute CoreService's real DecodeTask on host with fake provider boundaries."""
from pathlib import Path
import subprocess
import tempfile
import unittest

SOURCE = Path(__file__).resolve().parents[1] / 'src/com/xiaobai/core/CoreService.java'


def nested(source, marker):
    start = source.index(marker)
    brace = source.index('{', start)
    depth = 1
    end = brace + 1
    while depth:
        depth += (source[end] == '{') - (source[end] == '}')
        end += 1
    return source[start:end]


class ProviderPipelineTests(unittest.TestCase):
    def run_java(self, scenario):
        source = SOURCE.read_text()
        task = nested(source, 'private static final class DecodeTask')
        helper = nested(source, 'private static long diagnosticCpuTime')
        remote = nested(source, 'static final class BoundedAsrCall') if 'static final class BoundedAsrCall' in source else ''
        java = r'''
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
class SystemClock {
 static long now=100;
 static long elapsedRealtime(){return now;}
 static long currentThreadTimeMillis(){return now;}
}
class Log { static String lines=""; static void i(String t,String s){lines+=s+"\n";} static void e(String t,String s){} }
class AsrDiagnostics {
 static final int SKIPPED=0,CALLED=1,ERROR=2;
 static long duration(long a,long b){return a<0||b<0?-1:b-a;}
 void worker(int n,long q,long d,long c,long t,int o){}
}
public class CoreService {
 static final String TAG="test"; static final long MAX_WAIT_MS=12000,MAX_RESULT_MS=20000;
 static final long STREAM_WAIT_MS=30, CLOUD_WAIT_MS=30;
 boolean streamOpen; long streamEpoch=1,captureEpoch=1,outputToken=0,decodeStale;
 volatile long streamFedAt,streamDead; volatile boolean streamBusy; int streamPendingLen;
 long streamSession=1L,cloudToken=1L; boolean destroyed;
 final java.util.concurrent.ExecutorService cloudPool=daemonPool(),decodePool=daemonPool();
 boolean loadFails; int loads; NativeAsr asr=new NativeAsr(); VoiceClient voiceClient=new VoiceClient();
 final AtomicBoolean remoteAsrBusy=new AtomicBoolean();
 static java.util.concurrent.ExecutorService daemonPool(){
  return java.util.concurrent.Executors.newSingleThreadExecutor(new java.util.concurrent.ThreadFactory(){
   public Thread newThread(Runnable r){Thread t=new Thread(r);t.setDaemon(true);return t;}});
 }
 boolean streamEnabled(){return true;}
 long activeCloudSession(){return !suppressMic()&&!destroyed?cloudToken:0L;}
 boolean cloudAllowed(long e,long s){return s!=0L&&e==captureEpoch&&!suppressMic()&&s==cloudToken;}
 static boolean decodeFitsBudget(long endedAt,long now,int n){
  if(n<=0)return false;long rem=MAX_RESULT_MS-(now-endedAt);if(rem<=0L)return false;
  return rem>=(long)((n/16L)*1.6);
 }
 AsrDiagnostics asrDiagnostics=new AsrDiagnostics(); Controller controller=new Controller(); Main main=new Main();
 Decoded result;
 boolean suppressMic(){return false;}
 boolean ensureAsr(){loads++;if(loadFails)return false;asr=new NativeAsr();return true;}
 static boolean fresh(long a,long b,long max){return b-a<=max;}
 void postDecoded(Decoded d){result=d;}
 static class Controller {long revision(){return 1;}}
 static class Main {void post(Object o){}}
 static class DecodeAttention {DecodeAttention(CoreService o,DecodeTask t){}}
 static class Decoded {String text;Decoded(CoreService o,DecodeTask t,String s,long ms){text=s;}}
 static class NativeAsr {int calls;String text="local";long ms=3078;String decode(short[] p,int n){calls++;SystemClock.now+=ms;return text;}}
 static class VoiceClient {
  int streamCalls,batchCalls;String stream="stream",batch="cloud";boolean ready=true;
  boolean ready(){return ready;}
  String finishStream(){streamCalls++;if(hang){try{release.await();}catch(InterruptedException e){throw new RuntimeException(e);}}SystemClock.now+=70;return stream;}
  boolean hang; volatile short[] held; final CountDownLatch release=new CountDownLatch(1);
  String transcribe(short[] p,int n){batchCalls++;held=p;if(hang){try{release.await();}catch(InterruptedException e){throw new RuntimeException(e);}}SystemClock.now+=120;return batch;}
 }
 static void check(boolean b,String why){if(!b)throw new AssertionError(why);}
 void runDecode(){if(streamOpen && streamFedAt==0L)streamFedAt=SystemClock.elapsedRealtime();new DecodeTask(this,new short[16000],1,1,100,0).run();}
''' + task + helper + remote + '\n public static void main(String[] args)throws Exception {\n' + scenario + '\nSystem.out.println("PASS");}\n}'
        with tempfile.TemporaryDirectory(prefix='asr-pipeline-') as folder:
            file = Path(folder) / 'CoreService.java'
            file.write_text(java)
            compiled = subprocess.run(['javac', '-d', folder, str(file)], capture_output=True, text=True)
            self.assertEqual(compiled.returncode, 0, compiled.stderr)
            result = subprocess.run(['java', '-cp', folder, 'CoreService'], capture_output=True, text=True, timeout=15)
            self.assertEqual(result.returncode, 0, result.stderr)

    def test_valid_stream_survives_without_local_decode(self):
        self.run_java('''CoreService s=new CoreService();s.streamOpen=true;s.runDecode();
check("stream".equals(s.result.text),"valid stream was overwritten");
check(s.asr.calls==0 && s.voiceClient.batchCalls==0,"valid stream needs no other decode");''')

    def test_stream_does_not_require_loading_local_model(self):
        self.run_java('''CoreService s=new CoreService();s.streamOpen=true;s.asr=null;s.loadFails=true;s.runDecode();
check("stream".equals(s.result.text),"model failure discarded stream");
check(s.loads==0,"valid stream loaded unused model");''')

    def test_stage_timing_separates_stream_local_cloud(self):
        # 生产已改为云/本地并行、取先返回者（CoreService.java 云 future + decodePool
        # 并行，first-non-empty 即跳出）：云 120ms 先返回时本地 3078ms 的解码不会阻塞
        # 结果，故 local_ms 记的是已耗时而非完整 3078。三段计时各自独立这一点仍成立，
        # 因此分两次运行分别验证「云胜出」与「仅本地可用」。
        self.run_java('''CoreService s=new CoreService();s.streamOpen=true;s.voiceClient.stream="";s.asr.text="";s.runDecode();
check(Log.lines.contains("stream_ms=70"),"missing independent stream timer");
check(Log.lines.contains("cloud_ms=120"),"missing independent cloud timer");
check(Log.lines.contains("provider=cloud"),"missing selected provider");
check(!Log.lines.contains("text="),"stage telemetry contains transcript");
check(!Log.lines.contains("local_ms=3078"),"slow local decode gated the fast cloud answer");
CoreService local=new CoreService();local.voiceClient.ready=false;local.runDecode();
check(Log.lines.contains("local_ms=3078"),"local timer includes another provider");
check(Log.lines.contains("provider=local"),"local-only run missing provider");''')

    def test_remote_timeout_returns_and_does_not_queue_more_uploads(self):
        self.run_java('''CoreService s=new CoreService();s.asr.text="";s.voiceClient.hang=true;
short[] pcm=new short[16000];pcm[0]=42;
// Release eventually so the unfixed synchronous implementation fails promptly.
Thread release=new Thread(()->{try{Thread.sleep(600);}catch(Exception e){}s.voiceClient.release.countDown();});release.start();
long start=System.nanoTime();new DecodeTask(s,pcm,1,1,100,0).run();
check((System.nanoTime()-start)/1000000<500,"remote fallback blocked decode worker");
check(s.result.text.isEmpty(),"late result accepted");
check(pcm[0]==0,"original PCM not wiped");
check(s.voiceClient.held[0]==42,"in-flight provider PCM wiped early");
s.runDecode();check(s.voiceClient.batchCalls==1,"timed out provider allowed overlapping upload");
release.join();for(int i=0;i<100&&s.remoteAsrBusy.get();i++)Thread.sleep(5);
check(!s.remoteAsrBusy.get() && s.voiceClient.held[0]==0,"late provider buffer not wiped");
check(s.result.text.isEmpty(),"late completion replaced delivered result");''')

    def test_offline_fallback_reload_and_expired_cloud_budget(self):
        self.run_java('''CoreService s=new CoreService();s.voiceClient.ready=false;s.runDecode();
check("local".equals(s.result.text)&&s.asr.calls==1,"offline decoding lost");
CoreService reload=new CoreService();reload.asr=null;reload.voiceClient.ready=false;reload.runDecode();
check(reload.loads==1 && "local".equals(reload.result.text),"offline model reload lost");
// 过期请求：生产现在云/本地并行发起，云上传发生在本地解码之前，故不能再靠
// "本地先跑 21s" 建模过期；改为把 endedAt 推到 19s 前（超过 MAX_WAIT_MS=12000，
// CoreService.java:61），任务判定过期后既不解码也不上传。
CoreService expired=new CoreService();expired.asr.text="";expired.asr.ms=21000;
new DecodeTask(expired,new short[16000],1,1,SystemClock.elapsedRealtime()-19000,0).run();
check(expired.voiceClient.batchCalls==0,"expired request uploaded to cloud");
check(expired.asr.calls==0,"expired request decoded locally");''')

    def test_stale_stream_is_discarded_and_empty_stream_uses_local(self):
        # 云不可用，否则一次性的云端上传会先于本地返回，掩盖流式结果是否被采纳。
        self.run_java('''CoreService s=new CoreService();s.streamOpen=true;s.streamEpoch=0;s.voiceClient.ready=false;s.runDecode();
check("local".equals(s.result.text),"stale stream accepted");
// 空白流式结果 → 离线兜底。云也关掉以保持本用例原意（"empty stream uses local"）：
// 生产已改为云/本地并行、先返回者胜，云可用时 120ms 的 "cloud" 会先于本地返回，
// 那样测的就不再是兜底路径。流仍会被消费一次，故断言 streamCalls。
CoreService empty=new CoreService();empty.streamOpen=true;empty.voiceClient.stream="  ";empty.voiceClient.ready=false;empty.runDecode();
check(empty.voiceClient.streamCalls==1,"blank stream was not consumed");
check("local".equals(empty.result.text)&&empty.voiceClient.batchCalls==0,"empty stream offline fallback lost");''')

    def test_busy_remote_prevents_starting_new_stream(self):
        source=SOURCE.read_text()
        begin=nested(source, 'private synchronized void openStream')
        self.assertIn('remoteAsrBusy.get()', begin)

    def test_stream_timeout_keeps_offline_result_and_ignores_late_text(self):
        self.run_java('''CoreService s=new CoreService();s.streamOpen=true;s.voiceClient.hang=true;
s.runDecode();check("local".equals(s.result.text),"stream timeout lost offline fallback");
check(s.asr.calls==1 && s.voiceClient.batchCalls==0,"unexpected duplicate provider call");
s.voiceClient.release.countDown();for(int i=0;i<100&&s.remoteAsrBusy.get();i++)Thread.sleep(5);
check("local".equals(s.result.text),"late stream overwrote fallback");''')


if __name__ == '__main__':
    unittest.main()
