import com.xiaobai.probe.*;
import android.media.MediaPlayer;
public class ReadyPlaybackTest {
 static void check(boolean b){if(!b)throw new AssertionError();}
 static void waitStart()throws Exception{for(int i=0;i<100&&MediaPlayer.starts==0;i++)Thread.sleep(10);check(MediaPlayer.starts>0);}
 public static void main(String[] args)throws Exception{
  ReadyGate g=new ReadyGate(12);ReadyPrompt p=new ReadyPrompt(g);
  p.play("/local/zaine.mp3");check(MediaPlayer.starts==0);
  g.started(ReadyGate.now());g.read(ReadyGate.now());p.play("/local/zaine.mp3");waitStart();
  check(!g.read(ReadyGate.now()));p.onCompletion(MediaPlayer.last);
  p.close();check(MediaPlayer.releases==1);check(g.isClosed());p.onCompletion(MediaPlayer.last);check(!g.read(Long.MAX_VALUE));p.close();check(MediaPlayer.releases==1);
  MediaPlayer.failPrepare=true;ReadyGate bad=new ReadyGate(12);ReadyPrompt q=new ReadyPrompt(bad);bad.started(0);bad.read(1);q.play("/local/zaine.mp3");
  for(int i=0;i<100&&!bad.failed();i++)Thread.sleep(10);check(bad.failed());check(!bad.read(9000));q.close();check(MediaPlayer.releases==2);
  ReadyGate err=new ReadyGate(12);ReadyPrompt r=new ReadyPrompt(err);err.started(0);err.read(1);r.onError(null,1,2);check(err.failed());check(!err.read(9000));r.close();
  System.out.println("PASS ReadyPrompt owner-thread start/release, cleanup idempotence, prepare/error fail closed, late completion");
 }
}
