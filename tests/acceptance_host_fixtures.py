"""Host Android boundaries for the real acceptance runner, MicCapture and PcmVad."""
STUBS = {
'android/util/Log.java': 'package android.util; public class Log {public static int i(String tag,String message){return 0;}}',
'android/os/Bundle.java': '''package android.os;
public class Bundle extends java.util.HashMap<String,Object> {
 public void putString(String k,String v){put(k,v);} public String getString(String k){return (String)get(k);}
 public void putInt(String k,int v){put(k,Integer.valueOf(v));}
}''',
'android/os/IBinder.java': 'package android.os; public interface IBinder {}',
'android/os/SystemClock.java': '''package android.os; public class SystemClock {
 public static volatile long time=1000; public static Runnable onSleep;
 public static long elapsedRealtime(){return time;}
 public static void sleep(long n){time+=n;if(onSleep!=null){Runnable r=onSleep;onSleep=null;r.run();}Thread.yield();}
}''',
'android/content/ComponentName.java': 'package android.content; public class ComponentName {}',
'android/content/Intent.java': 'package android.content; public class Intent {public Intent(Context c,Class<?> k){}}',
'android/content/ServiceConnection.java': '''package android.content; public interface ServiceConnection {
 void onServiceConnected(ComponentName n,android.os.IBinder b); void onServiceDisconnected(ComponentName n);
}''',
'android/content/SharedPreferences.java': '''package android.content;
import java.util.*;
public class SharedPreferences {
 public final Map<String,Object> data=new HashMap<String,Object>(); public int commits,failCommit; public boolean dropRestore;
 public Map<String,?> getAll(){return new HashMap<String,Object>(data);} public boolean contains(String k){return data.containsKey(k);}
 public String getString(String k,String d){return data.containsKey(k)?(String)data.get(k):d;}
 public boolean getBoolean(String k,boolean d){return data.containsKey(k)?(Boolean)data.get(k):d;}
 public Editor edit(){return new Editor();}
 public class Editor {
  final Map<String,Object> writes=new HashMap<String,Object>(); final Set<String> removes=new HashSet<String>();
  public Editor putString(String k,String v){if(v==null)return remove(k);writes.put(k,v);return this;}
  public Editor putBoolean(String k,boolean v){writes.put(k,v);return this;}
  public Editor putInt(String k,int v){writes.put(k,v);return this;}
  public Editor putLong(String k,long v){writes.put(k,v);return this;}
  public Editor putFloat(String k,float v){writes.put(k,v);return this;}
  public Editor putStringSet(String k,Set<String> v){writes.put(k,new HashSet<String>(v));return this;}
  public Editor remove(String k){removes.add(k);return this;}
  public boolean commit(){commits++;if(!(dropRestore&&commits>1)){for(String k:removes)data.remove(k);data.putAll(writes);}return commits!=failCommit;}
 }
}''',
'android/content/Context.java': '''package android.content; public class Context {
 public static final int MODE_PRIVATE=0,BIND_AUTO_CREATE=1;
 public final com.xiaobai.core.CoreService service=new com.xiaobai.core.CoreService();
 public final SharedPreferences prefs=new SharedPreferences();
 public boolean unbound,bindFalse,bindThrow,startThrow,unbindThrow,badBinder; public int starts,binds,unbinds;
 public ServiceConnection connection;
 public SharedPreferences getSharedPreferences(String s,int mode){return prefs;}
 public ComponentName startService(Intent i){starts++;if(startThrow)throw new IllegalStateException("start-fault");return new ComponentName();}
 public boolean bindService(Intent i,ServiceConnection c,int flags){binds++;connection=c;
  if(bindThrow)throw new IllegalStateException("bind-fault");if(bindFalse)return false;
  c.onServiceConnected(new ComponentName(),badBinder?new android.os.IBinder(){}:new com.xiaobai.core.CoreService.LocalBinder(service));return true;}
 public void unbindService(ServiceConnection c){unbinds++;if(unbindThrow)throw new IllegalStateException("unbind-fault");unbound=true;}
}''',
'android/app/Instrumentation.java': '''package android.app; public class Instrumentation {
 public static android.content.Context context; public static android.os.Bundle result; public static int resultCode,escaped,finishes;
 public static boolean statusThrow;
 public android.content.Context getTargetContext(){return context;}
 public void runOnMainSync(final Runnable r){Thread t=new Thread(new Runnable(){public void run(){try{r.run();}catch(Throwable e){escaped++;}}},"fixture-main");
  t.start();try{t.join(5000);}catch(InterruptedException e){throw new RuntimeException(e);}if(t.isAlive())throw new AssertionError("main blocked");}
 public void onCreate(android.os.Bundle b){} public void onStart(){} public void start(){}
 public void sendStatus(int c,android.os.Bundle b){if(statusThrow)throw new IllegalStateException("status-fault");}
 public void finish(int c,android.os.Bundle b){resultCode=c;result=b;finishes++;}
}''',
'android/media/AudioFormat.java': 'package android.media; public class AudioFormat {public static final int CHANNEL_IN_MONO=1,CHANNEL_IN_STEREO=16,ENCODING_PCM_16BIT=2;}',
'android/media/MediaRecorder.java': 'package android.media; public class MediaRecorder {public static class AudioSource {public static final int MIC=1,VOICE_COMMUNICATION=7;}}',
'android/media/AudioRecord.java': '''package android.media;
import java.util.concurrent.*;import java.util.concurrent.atomic.*;
public class AudioRecord {
 public static final int STATE_INITIALIZED=1; public static final AtomicInteger created=new AtomicInteger(),live=new AtomicInteger();
 public static final CountDownLatch entered=new CountDownLatch(1),release=new CountDownLatch(1); public static boolean stuck;
 volatile boolean stopped;
 public AudioRecord(int a,int b,int c,int d,int e){created.incrementAndGet();live.incrementAndGet();}
 public static int getMinBufferSize(int a,int b,int c){return 1024;} public int getState(){return 1;} public void startRecording(){}
 public int read(short[] f,int o,int n){entered.countDown();while(stuck||!stopped){try{if(release.await(5,TimeUnit.MILLISECONDS))break;}catch(InterruptedException ignored){}}return -1;}
 public void stop(){stopped=true;} public void release(){live.decrementAndGet();}
}''',
'com/xiaobai/core/CoreService.java': '''package com.xiaobai.core;
import android.os.SystemClock;import android.media.AudioRecord;
public class CoreService implements MicCapture.EpochListener {
 public interface Observer {void status(String t);} public Observer observer;
 private MicCapture mic=new MicCapture(this);
 public boolean enabled,playing,notReady,blocked,failStop,failRestore,ignoreRestore,failClear,failText,failObserve,failSegment;
 public boolean micAtInjection,gateAtInjection; public int stops,texts,segments,restores,clears; public long epoch,endedAt,segmentEpoch;
 public short[] received; public Runnable onText,onSegment;
 public static class LocalBinder implements android.os.IBinder {
 private final CoreService s; public LocalBinder(CoreService s){this.s=s;} public CoreService service(){return s;}}
 void observe(Observer o){observer=o;if(failObserve)throw new IllegalStateException("observe-fault");}
 void clearObserver(Observer o){clears++;if(failClear)throw new IllegalStateException("clear-fault");if(observer==o)observer=null;}
 boolean ready(){return !notReady;} boolean listening(){return enabled;}
 void setListening(boolean v){restores++;if(failRestore)throw new IllegalStateException("restore-fault");if(ignoreRestore)return;
  enabled=v;if(v)mic.start();else{mic.stop();epoch++;}}
 void text(String s){texts++;playing=true;if(onText!=null)onText.run();if(failText)throw new AssertionError("text-fault");if(observer!=null)observer.status("played:"+s);}
 void physicalStop(){stops++;if(failStop)throw new IllegalStateException("stop-fault");playing=false;epoch++;}
 public long captureEpoch(){return epoch;}
 public boolean suppressMic(){return blocked||!enabled||!ready();} public boolean mediaPlaying(){return false;}
 public void duck(boolean v){} public void duck(boolean v,long epoch){} public void micStatus(boolean ready){}
 public void segment(short[] pcm){segment(pcm,epoch,SystemClock.elapsedRealtime());}
 public void segment(short[] pcm,long e,long at){
  segments++;received=pcm;endedAt=at;segmentEpoch=e;micAtInjection=AudioRecord.live.get()>0;gateAtInjection=enabled&&!suppressMic();
  if(failSegment)throw new IllegalStateException("segment-fault");if(onSegment!=null)onSegment.run();
  if(observer!=null)observer.status("file-action");java.util.Arrays.fill(pcm,(short)0);
 }
 public void shutdown(){mic.stop();AudioRecord.release.countDown();}
}''',
}
