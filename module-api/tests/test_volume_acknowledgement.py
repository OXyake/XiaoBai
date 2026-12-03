"""Host-only real audio owner tests; MediaPlayer/Android are explicit doubles."""
from pathlib import Path
import subprocess
import tempfile
import unittest
from test_stream_aidl import STUBS, ROOT, HARNESS as STREAM_HARNESS

HARNESS = r'''import com.xiaobai.player.*;import com.xiaobai.module.*;import android.media.*;import android.os.*;import java.io.*;import java.util.*;
public class VolumeAckHarness {
 static void check(boolean b,String m){if(!b)throw new AssertionError(m);}
 static void near(float a,float b){check(Math.abs(a-b)<.001f,"gain "+a+" != "+b);}
 static void ack(LocalPlaybackEngine e)throws Exception {
  try {LocalPlaybackEngine.class.getMethod("acknowledge",FileDescriptor.class,long.class).invoke(e,new FileDescriptor(),100L);}
  catch(NoSuchMethodException x){throw new AssertionError("missing independent acknowledgement channel",x);}
 }
 public static void main(String[] args)throws Exception {
  String mode=args[0];List<Integer> events=new ArrayList<Integer>();
  File marker=new File(System.getProperty("fixture.root"),"mute");
  LocalPlaybackEngine e=new LocalPlaybackEngine((g,s,r)->events.add(s),marker);
  if(mode.equals("visualizer")) {
   ack(e);MediaPlayer prompt=MediaPlayer.latest;prompt.prepared.onPrepared(prompt);
   check(prompt.playing&&prompt.stream==AudioManager.STREAM_NOTIFICATION,"volume feedback must not activate MusicShow's STREAM_MUSIC detector");
   prompt.completed.onCompletion(prompt);
   e.playUrl("https://example.test/song",7);MediaPlayer music=MediaPlayer.latest;music.prepared.onPrepared(music);
   check(music.playing&&music.stream==AudioManager.STREAM_MUSIC,"real music must remain visible to MusicShow");
   ack(e);MediaPlayer overlay=MediaPlayer.latest;overlay.prepared.onPrepared(overlay);
   check(overlay.stream==AudioManager.STREAM_NOTIFICATION&&music.playing&&music.stream==AudioManager.STREAM_MUSIC,"feedback cannot reclassify ongoing music");
   e.close();check(MediaPlayer.live==0,"visualizer scenario releases players");System.out.println("PASS "+mode);return;
  }
  e.playUrl("https://example.test/song",7);MediaPlayer media=MediaPlayer.latest;media.prepared.onPrepared(media);e.level(8);e.duck(true,7);
  if(mode.equals("paused"))e.pause(7);
  if(mode.equals("mute"))marker.createNewFile();
  int count=events.size();ack(e);MediaPlayer prompt=MediaPlayer.latest;
  check(prompt!=media&&!media.released,"separate prompt preserves media");prompt.prepared.onPrepared(prompt);
  check(prompt.playing,"prompt started");near(prompt.gain,mode.equals("mute")?0:.82f);near(media.gain,.41f);
  check(e.generation()==7&&events.size()==count,"prompt does not change generation/events");
  if(mode.equals("replacement")) {ack(e);MediaPlayer next=MediaPlayer.latest;check(prompt.released,"old prompt released");prompt.completed.onCompletion(prompt);prompt.error.onError(prompt,1,0);next.prepared.onPrepared(next);check(next.playing,"stale callback inert");}
  else if(mode.equals("timeout")){Handler.expire();check(prompt.released&&!media.released,"bounded prompt only");}
  else if(mode.equals("stop")){e.stop(8);prompt.prepared.onPrepared(prompt);check(prompt.released&&!prompt.playing&&media.released,"stop cancels both");}
  else if(mode.equals("error")){prompt.error.onError(prompt,1,0);check(prompt.released&&!media.released,"error isolated");}
  else {prompt.completed.onCompletion(prompt);check(prompt.released&&!media.released,"completion isolated");check(media.playing!=mode.equals("paused"),"pause preserved");near(media.gain,.41f);}
  e.close();check(MediaPlayer.live==0&&MediaPlayer.maxLive==2,"bounded resources");System.out.println("PASS "+mode);
 }
}'''

SERVICE_HARNESS = STREAM_HARNESS.replace('public class StreamHarness', 'public class VolumeServiceHarness').replace('LocalProtocol.CAP_STREAM)!=0', 'LocalProtocol.CAP_VOLUME)!=0').replace('if(test.equals("validation")){', '''if(test.equals("volume")){
   send(stream(1));started();MediaPlayer media=MediaPlayer.latest;
   Bundle volume=req(LocalProtocol.VOLUME,1);volume.putInt("delta",2);volume.putLong("bytes",100);
   if(test.equals("gain-failure"))MediaPlayer.failGain=true;
   check(remote.command(volume,new ParcelFileDescriptor()),"volume accepts cached local prompt descriptor");Handler.drain();
   if(test.equals("gain-failure")){check(last().getInt("state")==LocalProtocol.FAILED,"gain failure must not confirm success");check(MediaPlayer.latest==media,"no success prompt on failed gain");service.onDestroy();return;}
   check(last().getInt("state")==LocalProtocol.COMPLETED&&last().getString("reason").equals("digital_gain_applied"),"honest gain result");
   MediaPlayer prompt=MediaPlayer.latest;check(prompt!=media&&!media.released,"media retained by service");started();
   check(prompt.playing&&media.playing,"overlay starts beside media");int n=client.events.size();prompt.completed.onCompletion(prompt);check(client.events.size()==n,"prompt cannot complete media request");
   Bundle invalid=req(LocalProtocol.VOLUME,1);invalid.putInt("delta",1);invalid.putLong("bytes",99);check(!remote.command(invalid,new ParcelFileDescriptor()),"descriptor size validated");
  } else if(test.equals("validation")){''').replace('MediaPlayer.maxLive==1', 'MediaPlayer.maxLive==2')

SERVICE_HARNESS = SERVICE_HARNESS.replace('if(test.equals("volume")){', 'if(test.equals("volume")||test.equals("gain-failure")){')
STUBS = dict(STUBS)
STUBS['android/media/MediaPlayer.java'] = STUBS['android/media/MediaPlayer.java'].replace('public float gain=1;', 'public int stream=-1;public float gain=1;').replace('setAudioStreamType(int s){}', 'setAudioStreamType(int s){stream=s;}')
STUBS['android/media/MediaPlayer.java'] = STUBS['android/media/MediaPlayer.java'].replace('public static boolean failStart;', 'public static boolean failStart,failGain;').replace('gain=l;', 'if(failGain)throw new IllegalStateException();gain=l;')

class VolumeAcknowledgementTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.temp = tempfile.TemporaryDirectory(prefix='volume-ack-')
        cls.addClassCleanup(cls.temp.cleanup)
        cls.work = Path(cls.temp.name)
        sources = []
        for name, body in {**STUBS, 'VolumeAckHarness.java': HARNESS, 'VolumeServiceHarness.java': SERVICE_HARNESS}.items():
            p = cls.work/name
            p.parent.mkdir(parents=True, exist_ok=True)
            p.write_text(body)
            sources.append(str(p))
        sources += [str(ROOT/p) for p in ('player/module-src/com/xiaobai/player/LocalPlaybackEngine.java',
            'player/module-src/com/xiaobai/player/LocalAudioService.java',
            'module-api/android-src/com/xiaobai/module/LocalModuleService.java',
            'module-api/src/com/xiaobai/module/CommandGate.java',
            'module-api/src/com/xiaobai/module/LocalProtocol.java')]
        r = subprocess.run(['javac','-d',str(cls.work),*sources],capture_output=True,text=True)
        if r.returncode: raise AssertionError(r.stderr)
    def test_gain_failure(self): self.service_case('gain-failure')
    def test_service(self): self.service_case('volume')
    def service_case(self, case):
        with tempfile.TemporaryDirectory(dir=self.work) as fixture:
            r = subprocess.run(['java','-Dfixture.root='+fixture,'-cp',str(self.work),'VolumeServiceHarness',case],capture_output=True,text=True,timeout=10)
            self.assertEqual(r.returncode,0,r.stdout+r.stderr)
    def run_case(self, case):
        with tempfile.TemporaryDirectory(dir=self.work) as fixture:
            r = subprocess.run(['java','-Dfixture.root='+fixture,'-cp',str(self.work),'VolumeAckHarness',case],capture_output=True,text=True,timeout=10)
            self.assertEqual(r.returncode,0,r.stdout+r.stderr)

for case in ('visualizer','normal','paused','replacement','timeout','stop','error','mute'):
    setattr(VolumeAcknowledgementTests,'test_'+case,lambda self,c=case:self.run_case(c))
