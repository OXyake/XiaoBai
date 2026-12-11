"""Execute unmodified production Java with deterministic Android/JNI/IPC doubles.

No copied production methods, source rewriting, device, network, or real audio.
The Java harnesses assert state/effects, with a manually advanced main queue.
"""
import hashlib
import importlib.util
import os
from pathlib import Path
import subprocess
import tempfile
import unittest
from test_player_lifecycle import STUBS as PLAYER_STUBS

ROOT = Path(__file__).resolve().parents[1]
# Override solely for mutation checks against a preserved source snapshot.
SOURCE_ROOT = Path(os.environ.get('XIAOBAI_LIFECYCLE_SOURCE_ROOT', ROOT))
JAVA = ROOT / 'tests/java/lifecycle'
# Reuse the pinned Android JSON implementation, not the legacy flat JSON double.
JSON_JAR = ROOT / 'weather-module/tests/lib/android-json-0.0.20131108.vaadin1.jar'
JSON_SHA256 = 'dfb7bae2f404cfe0b72b4d23944698cb716b7665171812a0a4d0f5926c0fac79'


def load_stubs(relative):
    spec = importlib.util.spec_from_file_location('boundary_fixtures', ROOT / relative)
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module.STUBS


STUBS = {k: v for k, v in PLAYER_STUBS.items() if not k.endswith('Harness.java')}
STUBS.pop('com/xiaobai/player/OfflineTts.java', None)
STUBS.pop('org/json/JSONObject.java', None)
STUBS['android/content/SharedPreferences.java'] = STUBS['android/content/SharedPreferences.java'].replace(
    'public Editor edit()', 'public boolean contains(String key){return data.containsKey(key);}public Editor edit()')
STUBS['android/os/Bundle.java'] = load_stubs('module-api/tests/test_binder_boundary.py')['android/os/Bundle.java']
STUBS.update({
    'android/os/Looper.java': '''package android.os;
public class Looper {static final Thread OWNER=Thread.currentThread();static final Looper MAIN=new Looper();public static Looper getMainLooper(){return MAIN;}public static Looper myLooper(){return Thread.currentThread()==OWNER?MAIN:null;}public static void check(){if(myLooper()!=MAIN)throw new AssertionError("main owner");}}''',
    'android/os/Handler.java': '''package android.os;
import java.util.*;
public class Handler {
 static class Item {Handler h;Runnable r;long at;Item(Handler h,Runnable r,long at){this.h=h;this.r=r;this.at=at;}}
 static final List<Item> ITEMS=new ArrayList<Item>();public Handler(){}public Handler(Looper l){}
 public boolean post(Runnable r){return postDelayed(r,0);}
 public boolean postDelayed(Runnable r,long delay){synchronized(ITEMS){ITEMS.add(new Item(this,r,SystemClock.time+delay));}return true;}
 public void removeCallbacks(Runnable r){synchronized(ITEMS){ITEMS.removeIf(i->i.h==this&&i.r==r);}}
 public void removeCallbacksAndMessages(Object t){synchronized(ITEMS){ITEMS.removeIf(i->i.h==this);}}
 public static void drain(){Looper.check();for(int n=0;n<1000;n++){Item next=null;synchronized(ITEMS){for(Item i:ITEMS)if(i.at<=SystemClock.time){next=i;break;}if(next!=null)ITEMS.remove(next);}if(next==null)return;next.r.run();}throw new AssertionError("unbounded queue");}
 public static void advance(long ms){SystemClock.time+=ms;drain();}
}''',
    'android/os/SystemClock.java': '''package android.os;public class SystemClock {public static volatile long time=1000,cpu=0;public static volatile boolean cpuError;public static long currentThreadTimeMillis(){if(cpuError)throw new IllegalStateException("clock fixture");return cpu;}public static long elapsedRealtime(){return time;}public static long uptimeMillis(){return time;}public static void sleep(long ms){try{Thread.sleep(ms);}catch(InterruptedException ignored){}}}''',
    'android/os/Binder.java': 'package android.os;public class Binder implements IBinder {}',
    'android/os/BatteryManager.java': 'package android.os;public class BatteryManager {public static final String EXTRA_LEVEL="level",EXTRA_SCALE="scale";}',
    'android/os/PowerManager.java': '''package android.os;public class PowerManager {public static final int PARTIAL_WAKE_LOCK=1;public WakeLock newWakeLock(int x,String s){return new WakeLock();}public static class WakeLock {boolean held;public void acquire(){held=true;}public void release(){held=false;}public boolean isHeld(){return held;}}}''',
    'android/app/PendingIntent.java': '''package android.app;public class PendingIntent {public static final int FLAG_UPDATE_CURRENT=1;public static PendingIntent getActivity(android.content.Context c,int n,android.content.Intent i,int f){return new PendingIntent();}}''',
    'android/app/Notification.java': '''package android.app;public class Notification {public static class Builder {public Builder(android.content.Context c){}public Builder setSmallIcon(int i){return this;}public Builder setContentTitle(String s){return this;}public Builder setContentText(String s){return this;}public Builder setContentIntent(PendingIntent p){return this;}public Builder setOngoing(boolean b){return this;}public Notification build(){return new Notification();}}}''',
    'android/R.java': 'package android;public class R {public static class drawable {public static final int ic_btn_speak_now=1;}}',
    'android/os/ParcelFileDescriptor.java': '''package android.os;public class ParcelFileDescriptor {public static final int MODE_READ_ONLY=1;private final java.io.FileInputStream input;private ParcelFileDescriptor(java.io.File f)throws java.io.IOException{input=new java.io.FileInputStream(f);}public static ParcelFileDescriptor open(java.io.File f,int mode)throws java.io.IOException{return new ParcelFileDescriptor(f);}public java.io.FileDescriptor getFileDescriptor()throws java.io.IOException{return input.getFD();}public void close()throws java.io.IOException{input.close();}}''',
    'dalvik/system/DexClassLoader.java': 'package dalvik.system;public class DexClassLoader extends ClassLoader {public DexClassLoader(String a,String b,String c,ClassLoader d){super(d);}}',
    'android/media/MediaPlayer.java': '''package android.media;
import android.os.Looper;
public class MediaPlayer {
 public interface OnPreparedListener {void onPrepared(MediaPlayer p);}public interface OnCompletionListener {void onCompletion(MediaPlayer p);}public interface OnErrorListener {boolean onError(MediaPlayer p,int w,int e);}
 public static MediaPlayer latest;public static int created;public static String lastSource="";public static boolean failStart,failReset,failPause;
 public interface OnSeekCompleteListener{void onSeekComplete(MediaPlayer p);}public void setOnSeekCompleteListener(OnSeekCompleteListener l){}
 public boolean playing,released;public int starts;public float gain=1;public OnPreparedListener prepared;public OnCompletionListener completed;public OnErrorListener error;
 public MediaPlayer(){Looper.check();latest=this;created++;}public void setAudioStreamType(int s){Looper.check();}public void setDataSource(String s){lastSource=s;}public void setDataSource(java.io.FileDescriptor f,long o,long n){}
 public void setOnPreparedListener(OnPreparedListener l){prepared=l;}public void setOnCompletionListener(OnCompletionListener l){completed=l;}public void setOnErrorListener(OnErrorListener l){error=l;}
 public void prepareAsync(){}public void start(){Looper.check();if(failStart||released)throw new IllegalStateException();playing=true;starts++;}public void pause(){Looper.check();if(failPause)throw new IllegalStateException();playing=false;}public void seekTo(int ms){}public void stop(){playing=false;}public boolean isPlaying(){return playing;}
 public void reset(){if(failReset)throw new IllegalStateException();}public void release(){Looper.check();released=true;playing=false;}public void setVolume(float a,float b){gain=a;}public int getCurrentPosition(){return playing ? 500 : 0;}public int getDuration(){return 1500;}public int getAudioSessionId(){return 1;}
}''',
    'android/media/AudioFormat.java': 'package android.media;public class AudioFormat {public static final int CHANNEL_IN_MONO=1,ENCODING_PCM_16BIT=2;}',
    'android/media/MediaRecorder.java': 'package android.media;public class MediaRecorder {public static class AudioSource {public static final int MIC=1;}}',
    'android/media/AudioRecord.java': '''package android.media;
import java.util.concurrent.*;import java.util.concurrent.atomic.*;
public class AudioRecord {
 public static final int STATE_INITIALIZED=1;public static final AtomicInteger live=new AtomicInteger(),maxLive=new AtomicInteger(),created=new AtomicInteger();public static final CountDownLatch entered=new CountDownLatch(1),releaseRead=new CountDownLatch(1);final int id;
 public AudioRecord(int a,int b,int c,int d,int e){id=created.incrementAndGet();int n=live.incrementAndGet();maxLive.accumulateAndGet(n,Math::max);}public static int getMinBufferSize(int a,int b,int c){return 1024;}public int getState(){return 1;}public void startRecording(){}
 public int read(short[] f,int o,int n){if(id==1){entered.countDown();boolean done=false;while(!done)try{releaseRead.await();done=true;}catch(InterruptedException ignored){}}else try{Thread.sleep(2);}catch(InterruptedException ignored){}java.util.Arrays.fill(f,(short)0);return n;}
 public void stop(){}public void release(){live.decrementAndGet();}
}''',
    'com/xiaobai/core/VoiceClient.java': '''package com.xiaobai.core;
/** Optional transport fixture. Real voice-module protocol tests are separate. */
public final class VoiceClient {public VoiceClient(android.content.Context c){}public boolean ready(){return false;}public String transcribe(short[] s,int n){return "";}public boolean beginStream(){return false;}public String feedStream(short[] s,int n){return "";}public String finishStream(){return "";}public void close(){}}''',
    'android/net/Uri.java': '''package android.net;public final class Uri {private final java.net.URI value;private Uri(String s){value=java.net.URI.create(s);}public static Uri parse(String s){return new Uri(s);}public String getScheme(){return value.getScheme();}public String getQueryParameter(String key){String q=value.getRawQuery();if(q==null)return null;try{for(String p:q.split("&")){String[] a=p.split("=",2);if(a.length==2&&key.equals(java.net.URLDecoder.decode(a[0],"UTF-8")))return java.net.URLDecoder.decode(a[1],"UTF-8");}}catch(Exception ignored){}return null;}}''',
    'com/xiaobai/core/CoreActivity.java': 'package com.xiaobai.core;public class CoreActivity {}',
    'com/xiaobai/core/BundleContent.java': '''package com.xiaobai.core;public class BundleContent {public static AssetStore load(android.content.Context c,LocalRouter r)throws Exception{return new AssetStore(new java.io.File(c.getFilesDir(),"content"));}}''',
    'com/xiaobai/core/NativeAsr.java': '''package com.xiaobai.core;public class NativeAsr {public NativeAsr(String s){}public String decode(short[] s,int n){return null;}public void close(){}}''',
    'com/xiaobai/core/WeatherClient.java': '''package com.xiaobai.core;
import android.os.*;import org.json.*;import com.xiaobai.module.*;
/** Transport boundary only; no provider/network is started by lifecycle tests. */
public final class WeatherClient {
 public interface Listener {void connected();void unavailable(String reason);void result(long generation,JSONObject result);void failed(long generation,String reason);}
 public static WeatherClient latest;public final Listener listener;public boolean connected,closed;public int cancels,queries;public long generation;public JSONObject lastRequest;
 public WeatherClient(android.content.Context c,Handler h,Listener l){listener=l;latest=this;}
 public boolean connect(){return !closed;}public boolean ready(){return connected&&!closed;}
 public boolean query(JSONObject request,long token){if(!ready()){listener.failed(token,"not_connected");return false;}lastRequest=request;generation=token;queries++;return true;}
 public void cancel(){cancels++;}public void close(){if(closed)return;cancel();closed=true;connected=false;}
 public static JSONObject request(String city,Double latitude,Double longitude,String timezone,String text,long now,boolean refresh)throws JSONException {
  // Opaque request fixture: provider/date semantics live in weather tests.
  return new JSONObject().put("city",city).put("text",text).put("timezone",timezone).put("force_refresh",refresh);
 }
}''',
    'com/xiaobai/core/MusicClient.java': '''package com.xiaobai.core;
import android.os.*;import org.json.*;import com.xiaobai.module.*;
public final class MusicClient {
 public interface Listener {void connected();void unavailable(String reason);void result(long generation,JSONObject result);void failed(long generation,String reason);}
 public static MusicClient latest;public final Listener listener;public boolean connected=true,closed;public int cancels,queries;public long generation;public String lastKeyword;
 public MusicClient(android.content.Context c,Handler h,Listener l){listener=l;latest=this;}
 public boolean connect(){return !closed;}public boolean ready(){return connected&&!closed;}
 public boolean query(String keyword,long token){if(!ready()){listener.failed(token,"not_connected");return false;}lastKeyword=keyword;generation=token;queries++;return true;}
 public void cancel(){cancels++;}public void close(){if(closed)return;cancel();closed=true;connected=false;}
}''',
    'android/os/RemoteException.java': 'package android.os;public class RemoteException extends Exception {}',
    'com/xiaobai/module/IMusicModule.java': '''package com.xiaobai.module;public interface IMusicModule {
int protocolVersion() throws android.os.RemoteException;boolean query(String id,String keyword,int limit,IMusicEvents events) throws android.os.RemoteException;void cancel(String id) throws android.os.RemoteException;
abstract class Stub extends android.os.Binder implements IMusicModule {public static IMusicModule asInterface(android.os.IBinder b){return (IMusicModule)b;}}}''',
    'com/xiaobai/module/IMusicEvents.java': '''package com.xiaobai.module;public interface IMusicEvents {
void onResult(String id,String json) throws android.os.RemoteException;
abstract class Stub extends android.os.Binder implements IMusicEvents {}}''',
    'com/xiaobai/module/ModuleClient.java': '''package com.xiaobai.module;
import android.os.*;import java.util.*;
public class ModuleClient {
 public interface Listener {void connected(int c);void unavailable(String s);void event(Bundle b);}public final Listener listener;public boolean connected=true,closed;public final List<Bundle> sent=new ArrayList<Bundle>();public final List<String> order=new ArrayList<String>();
 public ModuleClient(android.content.Context c,Handler h,Listener l){listener=l;}public boolean connect(String s){return true;}public boolean ready(){return connected&&!closed;}public int capabilities(){return LocalProtocol.CAP_PLAY|LocalProtocol.CAP_SPEAK|LocalProtocol.CAP_VOLUME|LocalProtocol.CAP_STREAM|256;}
 public boolean send(Bundle b,ParcelFileDescriptor fd){if(!ready())return false;sent.add(new Bundle(b));order.add("send:"+b.getInt("op"));return true;}public void close(){order.add("close");closed=true;}
}''',
})
# --- framework/lifecycle fixtures added 2026-12-02 -------------------------------
# CoreService grew Activity/PowerPolicy/VoiceConfig/MemoryStore/KwsDetector/LlmBridge
# after this harness was written, so the class under test no longer compiled. Policy
# classes are compiled for real (they are pure); hardware/network boundaries stay as
# doubles, matching how MusicClient/WeatherClient are already handled.
STUBS.update({
    'android/app/Activity.java': 'package android.app;public class Activity {public void finish(){}}',
    'com/xiaobai/core/KwsDetector.java': r'''package com.xiaobai.core;
import java.io.File;
/** Boundary double: real KWS needs sherpa-onnx natives and never runs on this host. */
public final class KwsDetector {
 public interface Listener { void onKeyword(String keyword); }
 public static int feeds;public static String probeResult="";
 public KwsDetector(android.content.Context c, Listener l){}
 public synchronized void start(){} public synchronized void stop(){}
 public boolean ready(){return false;}
 public synchronized String probe(String path){return probeResult;}
 public void feed(short[] buffer,int count){feeds++;}
 static short[] readWav16(File file){return new short[0];}
}''',
    'com/xiaobai/core/LlmBridge.java': r'''package com.xiaobai.core;
/** Boundary double: chat transport is verified by its own module tests. */
public final class LlmBridge {
 public interface Callback { void onChat(long token, Reply reply, int latencyMs); }
 public static final class Reply {
  public final String text,tool,args;
  public Reply(String text,String tool,String args){this.text=text;this.tool=tool;this.args=args;}
  public boolean hasTool(){return tool!=null;}
 }
 public static int asks;public static String lastQuestion;
 public LlmBridge(VoiceConfig config, android.os.Handler main, Callback callback){}
 public boolean enabled(){return false;}
 public void ask(String question,long token){asks++;lastQuestion=question;}
}''',
})
STUBS['android/content/Intent.java'] = STUBS['android/content/Intent.java'].replace(
    'public Intent(String a){action=a;}',
    'public Intent(){}public Intent setClassName(String p,String c){return this;}public Intent(String a){action=a;}')
STUBS['android/media/MediaPlayer.java'] = STUBS['android/media/MediaPlayer.java'].replace(
    'public void prepareAsync(){}', 'public void prepare(){}public void prepareAsync(){}')
STUBS['android/media/MediaRecorder.java'] = STUBS['android/media/MediaRecorder.java'].replace(
    'public static final int MIC=1;', 'public static final int MIC=1,VOICE_COMMUNICATION=7;')
STUBS['android/media/AudioFormat.java'] = STUBS['android/media/AudioFormat.java'].replace(
    'CHANNEL_IN_MONO=1', 'CHANNEL_IN_MONO=1,CHANNEL_IN_STEREO=16')
STUBS.update({
    'android/media/ToneGenerator.java': 'package android.media;public class ToneGenerator {public static final int TONE_PROP_BEEP2=25;public ToneGenerator(int stream,int volume){}public boolean startTone(int tone,int duration)throws RuntimeException{return true;}public void release(){}}',
    'android/os/BatteryManagerConstants.java': '',
})
STUBS['android/os/BatteryManager.java'] = STUBS['android/os/BatteryManager.java'].replace(
    'public class BatteryManager {', 'public class BatteryManager {public static final String EXTRA_STATUS="status",EXTRA_PLUGGED="plugged";public static final int BATTERY_STATUS_CHARGING=2,BATTERY_STATUS_FULL=5;')
STUBS['android/media/AudioManager.java'] = STUBS['android/media/AudioManager.java'].replace(
    'public int getStreamMaxVolume(int s){return 15;}',
    'public int getStreamMaxVolume(int s){return 15;}public void setStreamMute(int stream,boolean mute){}public boolean isStreamMute(int stream){return false;}')
STUBS.pop('android/os/BatteryManagerConstants.java')
# --- end fixtures ---------------------------------------------------------------

STUBS['android/content/Intent.java'] = STUBS['android/content/Intent.java'].replace('public class Intent {', 'public class Intent {public static final String ACTION_BATTERY_CHANGED="battery";public Intent setPackage(String p){return this;}')
STUBS['android/content/Context.java'] = STUBS['android/content/Context.java'].replace(
    'public class Context {', '''public class Context {
 public static final String POWER_SERVICE="power";
 public java.io.File getFilesDir(){return new java.io.File(System.getProperty("java.io.tmpdir"));}
 public java.io.File getDir(String s,int m){return getFilesDir();}
 public ClassLoader getClassLoader(){return getClass().getClassLoader();}''').replace(
    'return new AudioManager();', 'return POWER_SERVICE.equals(k)?new android.os.PowerManager():new AudioManager();')
STUBS['android/app/Service.java'] = STUBS['android/app/Service.java'].replace(
    'public static final int START_STICKY', 'public void startForeground(int n,Notification x){}public void stopForeground(boolean b){}public static final int START_STICKY')

# Add framework fixtures for the new production steward dependency (no policy doubles).
_spec = importlib.util.spec_from_file_location('steward_framework', ROOT / 'offline-core/tests/steward_android_stubs.py')
_steward_framework = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(_steward_framework)
STUBS = _steward_framework.extend(STUBS)

PRODUCTION = [
    'offline-core/src/com/xiaobai/core/' + n + '.java' for n in
    ('CoreService', 'SpeechGate', 'NoiseFloor', 'AsrDiagnostics', 'CoreState', 'CoreController', 'LocalRouter', 'Decision', 'AssetStore', 'MicCapture', 'MicFrameStats', 'PcmVad',
     'LocalSteward', 'StewardTime', 'StewardCommand', 'StewardState', 'StewardStore', 'AndroidSteward', 'StewardReceiver', 'CoreBootReceiver',
     'PowerPolicy', 'VoiceConfig', 'MemoryStore', 'MemoryFacts', 'Emotion', 'NowPlaying')
] + [
    'module-api/src/com/xiaobai/module/BiliMusicContract.java',
    'player/src/com/xiaobai/player/PlayerService.java',
    'player/src/com/xiaobai/player/OfflineTts.java',
    'player/module-src/com/xiaobai/player/LocalPlaybackEngine.java',
    'module-api/src/com/xiaobai/module/LocalProtocol.java',
    'module-api/src/com/xiaobai/module/InputGate.java',
    'module-api/src/com/xiaobai/module/InteractionTimeline.java',
    'module-api/src/com/xiaobai/module/WeatherContract.java',
    'module-api/src/com/xiaobai/module/WeatherDates.java',
    'module-api/src/com/xiaobai/module/BiliMusicContract.java',
]


class ProductionLifecycleTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        if hashlib.sha256(JSON_JAR.read_bytes()).hexdigest() != JSON_SHA256:
            raise AssertionError('Lifecycle JSON dependency digest mismatch')
        cls.temp = tempfile.TemporaryDirectory(prefix='production-lifecycle-')
        cls.addClassCleanup(cls.temp.cleanup)
        cls.work = Path(cls.temp.name)
        cls.classpath = str(cls.work) + os.pathsep + str(JSON_JAR)
        sources = []
        for relative, body in STUBS.items():
            path = cls.work / relative
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text(body, encoding='utf-8')
            sources.append(str(path))
        sources += [str(SOURCE_ROOT / p if (SOURCE_ROOT / p).is_file() else ROOT / p) for p in PRODUCTION]
        sources += [str(p) for p in JAVA.glob('*.java')]
        result = subprocess.run(['javac', '-encoding', 'UTF-8', '-cp', str(JSON_JAR), '-d', str(cls.work), *sources],
                                capture_output=True, text=True, timeout=45)
        if result.returncode:
            cls.temp.cleanup()
            raise RuntimeError(result.stdout + result.stderr)

    @classmethod
    def tearDownClass(cls):
        cls.temp.cleanup()

    def run_case(self, main, case):
        result = subprocess.run(['java', '-Djava.io.tmpdir=' + str(self.work), '-cp', self.classpath, main, case],
                                capture_output=True, text=True, timeout=10)
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
        self.assertIn('PASS ' + case, result.stdout)


def add_case(main, case):
    def test(self):
        self.run_case(main, case)
    test.__name__ = 'test_' + case.replace('-', '_')
    setattr(ProductionLifecycleTests, test.__name__, test)


for case in ('core-pause', 'core-duplicate-start', 'core-destroy', 'core-disconnect',
             'core-stale-duck', 'core-decode-rejection', 'core-null-decode',
             'core-terminal', 'core-named-next', 'core-failure-once', 'mic-restart',
             'core-stale-connected', 'core-stale-event', 'core-stale-loss',
             'core-reconnect-backoff', 'core-reconnect-success', 'core-reconnect-destroy',
             'core-connected-capabilities'):
    add_case('com.xiaobai.core.CoreLifecycleHarness', case)
for case in ('input-press', 'input-stop', 'input-wake', 'input-privacy', 'input-validation', 'input-debounce',
             'input-epoch', 'input-retry', 'input-destroy', 'input-weather', 'input-capability'):
    add_case('com.xiaobai.core.PhysicalInputHarness', case)
for case in ('player-start-error', 'player-prepare-timeout', 'player-stale-timeout',
             'player-reset-error', 'player-destroyed-play', 'player-duplicate-prepared',
             'player-pause-error', 'player-tts-error', 'player-tts-timeout',
             'player-tts-sync-error', 'player-tts-stop', 'player-tts-replaced',
             'player-legacy-face', 'adapter-duplicate-prepared', 'adapter-stale-timeout'):
    add_case('PlayerLifecycleHarness', case)

if __name__ == '__main__':
    unittest.main(verbosity=2)
