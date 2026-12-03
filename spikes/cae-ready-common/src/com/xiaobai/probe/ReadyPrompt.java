package com.xiaobai.probe;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.os.Handler;
import android.os.HandlerThread;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
/** Integration's HandlerThread ownership pattern; async prepare keeps ALSA draining. */
public final class ReadyPrompt implements MediaPlayer.OnCompletionListener,MediaPlayer.OnErrorListener {
 private final ReadyGate gate;
 private final HandlerThread thread=new HandlerThread("ready-cue");
 private Handler handler;
 private MediaPlayer player;
 private boolean playing;
 public ReadyPrompt(ReadyGate gate){this.gate=gate;}
 public void play(final String path){
  if(!gate.requested()||gate.isClosed()||handler!=null)return;
  thread.start();handler=new Handler(thread.getLooper());
  if(!handler.post(new Runnable(){public void run(){
   if(gate.isClosed())return;
   try{
    ReadyGate.mark("cue_prepare",ReadyGate.now());
    player=new MediaPlayer();player.setAudioStreamType(AudioManager.STREAM_MUSIC);
    player.setDataSource(path);player.setOnCompletionListener(ReadyPrompt.this);player.setOnErrorListener(ReadyPrompt.this);
    player.prepare();
    if(gate.isClosed())return;
    if(player.getDuration()<=0||player.getDuration()>4000)throw new IllegalStateException("cue duration");
    playing=true;player.start();ReadyGate.mark("cue_started",ReadyGate.now());
   }catch(Throwable e){gate.fail();}
  }}))gate.fail();
 }
 public void onCompletion(MediaPlayer p){if(playing&&!gate.isClosed()){playing=false;gate.completed(ReadyGate.now());}}
 public boolean onError(MediaPlayer p,int what,int extra){playing=false;gate.fail();return true;}
 public void check(){if(gate.failed())throw new IllegalStateException("ready cue failed or timed out");}
 public void close()throws Exception{
  gate.close();if(handler==null)return;
  final CountDownLatch released=new CountDownLatch(1);
  handler.removeCallbacksAndMessages(null);
  if(!handler.post(new Runnable(){public void run(){try{if(player!=null){player.release();player=null;}}finally{playing=false;released.countDown();thread.quit();}}}))throw new IllegalStateException("cue release rejected");
  if(!released.await(1,TimeUnit.SECONDS))throw new IllegalStateException("cue release timeout");
  thread.join(300);if(thread.isAlive())throw new IllegalStateException("cue thread alive");handler=null;
  ReadyGate.mark("cue_released",ReadyGate.now());
 }
}
