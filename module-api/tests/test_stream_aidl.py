"""Production service+engine+Binder gate; deterministic player/clock doubles."""
from pathlib import Path
import importlib.util
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[2]
spec = importlib.util.spec_from_file_location('boundary', Path(__file__).with_name('test_binder_boundary.py'))
base = importlib.util.module_from_spec(spec)
spec.loader.exec_module(base)
STUBS = dict(base.STUBS)
STUBS.pop('BoundaryHarness.java')
STUBS['android/os/Bundle.java'] = STUBS['android/os/Bundle.java'].replace('public int size()', 'public void remove(String k){fields.remove(k);}public int size()')
STUBS['android/os/Looper.java'] = 'package android.os;public class Looper{static Looper main=new Looper();public static Looper myLooper(){return main;}public static Looper getMainLooper(){return main;}}'
STUBS['android/os/Handler.java'] = '''package android.os;import java.util.*;public class Handler {
 public static List<Runnable> now=new ArrayList<Runnable>(),later=new ArrayList<Runnable>();public Handler(Looper l){}
 public boolean post(Runnable r){now.add(r);return true;}public boolean postDelayed(Runnable r,long ms){later.add(r);return true;}
 public void removeCallbacks(Runnable r){now.remove(r);later.remove(r);}public void removeCallbacksAndMessages(Object o){now.clear();later.clear();}
 public static void drain(){while(!now.isEmpty())now.remove(0).run();}
 public static void expire(){List<Runnable> a=new ArrayList<Runnable>(later);later.clear();for(Runnable r:a)r.run();}
}'''
STUBS['android/app/Service.java'] = '''package android.app;public class Service extends android.content.Context {
 public static final int START_NOT_STICKY=2;public void onCreate(){}public void onDestroy(){}
 public android.os.IBinder onBind(android.content.Intent i){return null;}public int onStartCommand(android.content.Intent i,int f,int id){return 2;}
 public java.io.File getFilesDir(){return new java.io.File(System.getProperty("fixture.root"));}
 protected void dump(java.io.FileDescriptor f,java.io.PrintWriter w,String[] args){}
}'''
STUBS['android/os/ParcelFileDescriptor.java'] = '''package android.os;public class ParcelFileDescriptor {
 public static final int MODE_READ_ONLY=1;public long getStatSize(){return 100;}
 public java.io.FileDescriptor getFileDescriptor(){return new java.io.FileDescriptor();}
 public static ParcelFileDescriptor open(java.io.File f,int mode)throws java.io.IOException{return new ParcelFileDescriptor();}
 public ParcelFileDescriptor dup()throws java.io.IOException{return new ParcelFileDescriptor();}public void close()throws java.io.IOException{}
}'''
STUBS['android/util/Log.java'] = 'package android.util;public class Log{public static int i(String t,String s){return 0;}}'
STUBS['android/media/AudioManager.java'] = 'package android.media;public class AudioManager{public static final int STREAM_MUSIC=3,STREAM_NOTIFICATION=5;}'
STUBS['android/media/MediaPlayer.java'] = '''package android.media;public class MediaPlayer {
 public interface OnPreparedListener{void onPrepared(MediaPlayer p);}public interface OnCompletionListener{void onCompletion(MediaPlayer p);}public interface OnErrorListener{boolean onError(MediaPlayer p,int w,int e);}
 public static MediaPlayer latest;public static int live,maxLive;public static boolean failStart;
 public interface OnSeekCompleteListener{void onSeekComplete(MediaPlayer p);}public OnSeekCompleteListener sought;public void setOnSeekCompleteListener(OnSeekCompleteListener l){sought=l;}
 public boolean playing,released;public float gain=1;public int position=50;
 public OnPreparedListener prepared;public OnCompletionListener completed;public OnErrorListener error;
 public MediaPlayer(){latest=this;live++;maxLive=Math.max(live,maxLive);}
 public void setAudioStreamType(int s){}public void setDataSource(String s){}public void setDataSource(java.io.FileDescriptor f,long o,long n){}
 public void setOnPreparedListener(OnPreparedListener l){prepared=l;}public void setOnCompletionListener(OnCompletionListener l){completed=l;}public void setOnErrorListener(OnErrorListener l){error=l;}
 public void prepareAsync(){}public void start(){if(failStart)throw new IllegalStateException();playing=true;}public void pause(){playing=false;}public void seekTo(int ms){}
 public void reset(){playing=false;}public void release(){if(!released)live--;released=true;playing=false;}
 public void setVolume(float l,float r){gain=l;}public int getCurrentPosition(){return position;}public int getDuration(){return 90000;}public boolean isPlaying(){return playing;}
}'''
STUBS['com/xiaobai/player/LocalSpeech.java'] = '''package com.xiaobai.player;public class LocalSpeech {
 public interface Callback{void ready(java.io.File f,long g);void failed(long g);}
 public LocalSpeech(android.content.Context c,android.os.Handler h){}public void cancel(){}public void render(String t,long g,Callback c){}
}'''
HARNESS = '''import com.xiaobai.player.*;import com.xiaobai.module.*;import android.os.*;import android.media.*;import java.util.*;import java.io.*;
public class StreamHarness {
 static LocalAudioService service;static ILocalModule remote;static Client client;static long seq;static String session="s1";
 static void check(boolean b,String m){if(!b)throw new AssertionError(m);}
 static class Client implements ILocalEvents {Binder binder=new Binder();List<Bundle> events=new ArrayList<Bundle>();public IBinder asBinder(){return binder;}public void onEvent(Bundle b){check(b.get("url")==null&&b.get("text")==null,"private event");events.add(b);}}
 static Bundle req(int op,long g){Bundle b=new Bundle();b.putInt("version",1);b.putString("session",session);b.putString("request_id","r"+(++seq));b.putLong("sequence",seq);b.putLong("generation",g);b.putLong("deadline_ms",6000L);b.putInt("op",op);return b;}
 static Bundle stream(long g){Bundle b=req(16,g);b.putString("url","https://example.test/audio?token=SECRET");b.putBoolean("speech",false);return b;}
 static void send(Bundle b){check(remote.command(b,null),"queued");Handler.drain();}
 static void started(){MediaPlayer p=MediaPlayer.latest;p.prepared.onPrepared(p);}
 static Bundle last(){return client.events.get(client.events.size()-1);}
 static void event(int state,long gen){check(last().getInt("state")==state&&last().getLong("generation")==gen,"event "+state+" gen "+gen);}
 public static void main(String[] args)throws Exception{
  service=new LocalAudioService();service.onCreate();Handler.drain();remote=(ILocalModule)service.onBind(new android.content.Intent(LocalProtocol.AUDIO_SERVICE));client=new Client();check(remote.open(session,client),"open");check((remote.capabilities()&LocalProtocol.CAP_STREAM)!=0,"CAP_STREAM=128");
  String test=args[0];
  if(test.equals("validation")){
   for(String url:new String[]{"file:///tmp/a","content://a","http://user:pass@host/a","https://host/a#frag","https://host/\\nhi","https://", "ftp://host/a"}){Bundle b=stream(1);b.putString("url",url);check(!remote.command(b,null),"bad URL");}
   Bundle big=stream(1);big.putString("url","https://host/"+String.join("",Collections.nCopies(4096,"x")));check(!remote.command(big,null),"long URL");
   Bundle wrong=stream(1);wrong.putBoolean("speech",true);check(!remote.command(wrong,null),"stream speech");
   Bundle fd=stream(1);check(!remote.command(fd,new ParcelFileDescriptor()),"stream descriptor");
   Bundle ok=stream(1);ok.putString("url","https://host/"+String.join("",Collections.nCopies(700,"x")));send(ok);started();event(2,1);
  } else if(test.equals("controls")) {
   send(stream(1));event(1,1);check(!MediaPlayer.latest.playing,"not optimistic start");started();event(2,1);check(last().getInt("op")==16,"stream event op");
   Bundle pause=req(12,1);send(pause);event(3,1);check(last().getString("request_id").equals(pause.getString("request_id")),"pause request correlation");check(!MediaPlayer.latest.playing,"paused");
   Bundle resume=req(13,1);send(resume);event(4,1);check(last().getString("request_id").equals(resume.getString("request_id")),"resume request correlation");check(MediaPlayer.latest.playing,"resumed");
   send(req(14,2));event(6,2);check(MediaPlayer.live==0,"stop release");
  } else if(test.equals("generations")) {
   send(stream(1));started();MediaPlayer old=MediaPlayer.latest;send(stream(2));started();check(old.released,"single owner replacement");int n=client.events.size();old.completed.onCompletion(old);old.error.onError(old,1,2);old.prepared.onPrepared(old);check(client.events.size()==n,"stale callbacks");
   check(!remote.command(req(14,1),null),"old control rejected");send(stream(2));event(8,2);check(MediaPlayer.latest.playing,"duplicate output inert");
   send(req(14,3));send(stream(3));started();event(2,3);send(req(14,4));Bundle fd=req(10,4);fd.putLong("bytes",100);check(remote.command(fd,new ParcelFileDescriptor()),"local after stream");Handler.drain();started();event(2,4);
  } else if(test.equals("prepare-controls")) {
   send(stream(1));send(req(12,1));started();event(3,1);check(!MediaPlayer.latest.playing,"pause retained through prepare");send(req(14,2));send(stream(2));send(req(12,2));send(req(13,2));started();event(4,2);check(MediaPlayer.latest.playing,"last desired control wins");
  } else if(test.equals("terminal")) {
   send(stream(1));started();MediaPlayer p=MediaPlayer.latest;p.completed.onCompletion(p);event(5,1);int n=client.events.size();p.completed.onCompletion(p);check(client.events.size()==n,"one completion");
   send(stream(2));MediaPlayer.failStart=true;started();event(7,2);check(MediaPlayer.live==0,"failure release");MediaPlayer.failStart=false;
   send(stream(3));Handler.expire();event(7,3);check(last().getString("reason").equals("prepare_timeout"),"real timeout");
  } else if(test.equals("session")) {
   send(stream(99));started();client.binder.death.binderDied();check(!remote.open("s2",new Client()),"wait reset");Handler.drain();check(MediaPlayer.live==0,"death cleanup");session="s2";client=new Client();check(remote.open(session,client),"reopen");send(stream(1));started();event(2,1);
  } else if(test.equals("mute-private")) {
   File marker=new File(service.getFilesDir(),"acceptance-mute");marker.createNewFile();send(stream(1));started();check(MediaPlayer.latest.gain==0,"start gain zero");marker.delete();send(req(12,1));send(req(13,1));Bundle duck=req(15,1);duck.putBoolean("duck",false);send(duck);check(MediaPlayer.latest.gain==0,"mute sticky across controls");
   String raw=new String(java.nio.file.Files.readAllBytes(new File(service.getFilesDir(),"playback-state.json").toPath()),"UTF-8");check(raw.contains("\\\"position_ms\\\":50")&&!raw.contains("SECRET")&&!raw.contains("example.test"),"private progress");
   int n=client.events.size();service.onStartCommand(new android.content.Intent("com.xiaobai.player.PLAY"),0,1);check(client.events.size()==n&&MediaPlayer.latest.playing,"legacy intent inert");
  } else throw new AssertionError(test);
  service.onDestroy();check(MediaPlayer.live==0&&MediaPlayer.maxLive==1,"one player maximum");System.out.println("PASS "+test);
 }
}'''


class StreamAidlTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.temp = tempfile.TemporaryDirectory(prefix='stream-aidl-')
        cls.addClassCleanup(cls.temp.cleanup)
        cls.work = Path(cls.temp.name)
        sources = []
        for name, body in {**STUBS, 'StreamHarness.java': HARNESS}.items():
            file = cls.work / name
            file.parent.mkdir(parents=True, exist_ok=True)
            file.write_text(body)
            sources.append(str(file))
        sources += [str(ROOT / p) for p in (
            'player/module-src/com/xiaobai/player/LocalAudioService.java',
            'player/module-src/com/xiaobai/player/LocalPlaybackEngine.java',
            'module-api/android-src/com/xiaobai/module/LocalModuleService.java',
            'module-api/src/com/xiaobai/module/LocalProtocol.java',
            'module-api/src/com/xiaobai/module/CommandGate.java')]
        result = subprocess.run(['javac', '-encoding', 'UTF-8', '-d', str(cls.work), *sources], capture_output=True, text=True, timeout=30)
        if result.returncode:
            raise AssertionError(result.stdout + result.stderr)

    def run_case(self, case):
        with tempfile.TemporaryDirectory(dir=self.work) as fixture:
            p = subprocess.run(['java', '-Dfixture.root=' + fixture, '-cp', str(self.work), 'StreamHarness', case], capture_output=True, text=True, timeout=10)
            self.assertEqual(p.returncode, 0, p.stdout + p.stderr)


for case in ('validation', 'controls', 'generations', 'prepare-controls', 'terminal', 'session', 'mute-private'):
    setattr(StreamAidlTests, 'test_' + case.replace('-', '_'), lambda self, c=case: self.run_case(c))

if __name__ == '__main__':
    unittest.main(verbosity=2)
