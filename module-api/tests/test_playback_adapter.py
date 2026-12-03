"""Test the extracted legacy player with Android doubles, never a device."""
from pathlib import Path
import importlib.util
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[2]
ENGINE = ROOT / 'player/module-src/com/xiaobai/player/LocalPlaybackEngine.java'
SPEC = importlib.util.spec_from_file_location('legacy_player_tests', ROOT / 'tests/test_player_regressions.py')
BASE = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(BASE)


class PlaybackAdapterTests(unittest.TestCase):
    def test_real_playback_events_controls_errors_and_stale_callbacks(self):
        self.assertTrue(ENGINE.is_file(), 'legacy playback extraction missing')
        stubs = {k: v for k, v in BASE.STUBS.items()
                 if k in ('android/os/Looper.java', 'android/os/Handler.java',
                          'android/media/AudioManager.java')}
        stubs['android/os/SystemClock.java'] = 'package android.os; public class SystemClock {public static long now=1000;public static long elapsedRealtime(){return now;}}'
        stubs['android/media/MediaPlayer.java'] = '''package android.media;
import android.os.Looper;
public class MediaPlayer {
 public interface OnPreparedListener{void onPrepared(MediaPlayer p);}public interface OnCompletionListener{void onCompletion(MediaPlayer p);}public interface OnErrorListener{boolean onError(MediaPlayer p,int w,int e);}
 public static MediaPlayer latest;public static boolean failStart;public static int pos=0,duration=1000;public boolean playing;public boolean released;public float gain=1;public int seeked=-1;
 public interface OnSeekCompleteListener{void onSeekComplete(MediaPlayer p);}public void setOnSeekCompleteListener(OnSeekCompleteListener l){}
 public OnPreparedListener prepared;public OnCompletionListener completed;public OnErrorListener error;
 public MediaPlayer(){Looper.check();latest=this;}
 public void setAudioStreamType(int s){Looper.check();}
 public void setDataSource(String url){Looper.check();}
 public int getCurrentPosition(){return pos;}public int getDuration(){return duration;}public void seekTo(int ms){Looper.check();seeked=ms;}public boolean isPlaying(){return playing;}
 public void setDataSource(java.io.FileDescriptor f,long o,long n){Looper.check();if(n<1)throw new IllegalArgumentException();}
 public void setOnPreparedListener(OnPreparedListener l){prepared=l;}public void setOnCompletionListener(OnCompletionListener l){completed=l;}public void setOnErrorListener(OnErrorListener l){error=l;}
 public void prepareAsync(){Looper.check();}public void start(){Looper.check();if(failStart)throw new IllegalStateException();playing=true;}
 public void pause(){Looper.check();playing=false;}public void stop(){Looper.check();playing=false;}
 public void reset(){Looper.check();}public void release(){Looper.check();released=true;playing=false;}
 public void setVolume(float l,float r){Looper.check();gain=l;}
}'''
        stubs['AdapterHarness.java'] = '''import com.xiaobai.player.*;import com.xiaobai.module.*;
import android.os.Looper;import android.media.MediaPlayer;import java.util.*;
public class AdapterHarness {
 static void check(boolean ok,String why){if(!ok)throw new AssertionError(why);}
 public static void main(String[] args)throws Exception{
  List<String> events=new ArrayList<String>();
  LocalPlaybackEngine p=new LocalPlaybackEngine((g,s,r)->events.add(g+":"+s));
  Looper.runSync(()->p.play(new java.io.FileDescriptor(),1000,false,1));
  MediaPlayer old=MediaPlayer.latest;check(events.isEmpty(),"prepare is not started");
  Looper.runSync(()->old.prepared.onPrepared(old));
  check(old.playing&&events.contains("1:"+LocalProtocol.STARTED),"start after real player.start");
  Looper.runSync(()->p.duck(true,1));check(old.gain==.01f,"legacy barge-in duck");
  Looper.runSync(()->p.pause(1));check(!old.playing&&events.contains("1:"+LocalProtocol.PAUSED),"explicit pause");
  Looper.runSync(()->p.resume(1));check(old.playing&&events.contains("1:"+LocalProtocol.RESUMED),"explicit resume");
  Looper.runSync(()->p.stop(2));int count=events.size();
  Looper.runSync(()->old.completed.onCompletion(old));
  check(events.size()==count&&old.released,"late completion after stop ignored");
  Looper.runSync(()->p.play(new java.io.FileDescriptor(),1000,true,2));MediaPlayer replacement=MediaPlayer.latest;
  Looper.runSync(()->replacement.prepared.onPrepared(replacement));
  check(replacement.playing,"stop then play may share one scene generation");
  Looper.runSync(()->p.play(new java.io.FileDescriptor(),1000,true,3));MediaPlayer speech=MediaPlayer.latest;
  Looper.runSync(()->speech.prepared.onPrepared(speech));
  Looper.runSync(()->p.duck(true,3));check(speech.gain==.05f,"do not duck fixed speech");
  Looper.runSync(()->speech.completed.onCompletion(speech));check(events.contains("3:"+LocalProtocol.COMPLETED),"real complete event");
  Looper.runSync(()->p.play(new java.io.FileDescriptor(),1000,false,4));MediaPlayer bad=MediaPlayer.latest;
  MediaPlayer.failStart=true;Looper.runSync(()->bad.prepared.onPrepared(bad));
  check(events.contains("4:"+LocalProtocol.FAILED)&&bad.released,"start failure propagated once");
  count=events.size();Looper.runSync(()->bad.error.onError(bad,1,2));check(events.size()==count,"old error cannot duplicate failure");
  MediaPlayer.failStart=false;
  Looper.runSync(()->p.playUrl("http://127.0.0.1:54479/stream",5));MediaPlayer net=MediaPlayer.latest;
  Looper.runSync(()->net.prepared.onPrepared(net));check(net.playing,"network start");
  MediaPlayer.pos=500;
  Looper.runSync(()->p.pause(5));
  android.os.SystemClock.now+=5000;
  Looper.runSync(()->p.resume(5));
  check(net.seeked==-1&&net.playing,"short network pause resumes without re-anchoring");
  Looper.runSync(()->p.playUrl("http://127.0.0.1:54479/stream",6));MediaPlayer net2=MediaPlayer.latest;
  Looper.runSync(()->net2.prepared.onPrepared(net2));
  MediaPlayer.pos=800;
  Looper.runSync(()->p.pause(6));
  android.os.SystemClock.now+=12000;
  Looper.runSync(()->p.resume(6));
  check(net2.seeked==800&&net2.playing,"long network pause re-anchors to pause position");
  Looper.runSync(()->p.play(new java.io.FileDescriptor(),1000,false,7));MediaPlayer loc=MediaPlayer.latest;
  MediaPlayer.pos=900;Looper.runSync(()->loc.prepared.onPrepared(loc));android.os.SystemClock.now+=4000;
  Looper.runSync(()->p.pause(7));Looper.runSync(()->p.resume(7));
  check(loc.seeked==-1,"local resume does not seek");
  Looper.runSync(()->p.playUrl("http://library.test/rest/stream.view?id=x&format=mp3",8));MediaPlayer unknown=MediaPlayer.latest;
  MediaPlayer.duration=0;MediaPlayer.pos=400;Looper.runSync(()->unknown.prepared.onPrepared(unknown));
  Looper.runSync(()->p.pause(8));android.os.SystemClock.now+=15000;
  Looper.runSync(()->p.resume(8));
  check(unknown.seeked==-1&&unknown.playing,"unknown-duration transcoded stream must resume without seek");
  Looper.runSync(()->p.close());System.out.println("PASS reused playback adapter");
 }
}'''
        with tempfile.TemporaryDirectory(prefix='xiaobai-adapter-') as folder:
            sources = []
            for relative, body in stubs.items():
                file = Path(folder) / relative
                file.parent.mkdir(parents=True, exist_ok=True)
                file.write_text(body, encoding='utf-8')
                sources.append(str(file))
            sources += [str(ENGINE), str(ROOT / 'module-api/src/com/xiaobai/module/LocalProtocol.java')]
            result = subprocess.run(['javac', '-encoding', 'UTF-8', '-d', folder, *sources],
                                    capture_output=True, text=True, timeout=30)
            self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
            result = subprocess.run(['java', '-cp', folder, 'AdapterHarness'],
                                    capture_output=True, text=True, timeout=10)
            self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
            self.assertIn('PASS reused playback adapter', result.stdout)


if __name__ == '__main__':
    unittest.main(verbosity=2)
