package android.media;
public class MediaPlayer {
 public static volatile int starts,releases; public static volatile boolean failPrepare; public static MediaPlayer last;
 private final Thread owner=Thread.currentThread(); private OnCompletionListener complete;
 private void owner(){if(owner!=Thread.currentThread())throw new AssertionError("wrong playback thread");}
 public MediaPlayer(){last=this;} public interface OnCompletionListener{void onCompletion(MediaPlayer p);} public interface OnErrorListener{boolean onError(MediaPlayer p,int a,int b);}
 public void setAudioStreamType(int s){owner();} public void setDataSource(String p){owner();} public void setOnCompletionListener(OnCompletionListener l){owner();complete=l;} public void setOnErrorListener(OnErrorListener l){owner();} public void prepare(){owner();if(failPrepare)throw new IllegalStateException("prepare failure");} public int getDuration(){owner();return 800;} public void start(){owner();starts++;} public void release(){owner();releases++;} public void complete(){complete.onCompletion(this);}
}
