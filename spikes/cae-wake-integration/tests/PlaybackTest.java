import com.xiaobai.probe.*;
import android.media.MediaPlayer;
public class PlaybackTest {
    static void check(boolean ok) { if(!ok) throw new AssertionError(); }
    public static void main(String[] args) throws Exception {
        WakeGate g=new WakeGate(1800,700); LocalPrompt p=new LocalPrompt(g);
        p.prepare("/local/zaine.mp3"); check(g.wake(0).equals("accepted")); p.play(0);
        Thread.sleep(80); check(MediaPlayer.starts==1);
        p.close(); check(MediaPlayer.releases==1); check(g.isClosed());
        p.play(1); Thread.sleep(30); check(MediaPlayer.starts==1);
        // Pending callback after teardown cannot reopen admission.
        MediaPlayer.last.complete(); check(g.wake(99999).equals("closed"));
        p.close(); check(MediaPlayer.releases==1);
        MediaPlayer.failPrepare=true;
        LocalPrompt bad=new LocalPrompt(new WakeGate(1800,700));
        try { bad.prepare("/local/zaine.mp3"); throw new AssertionError(); }
        catch(IllegalStateException expected) {} finally { try { bad.close(); } catch(IllegalStateException expected) {} }
        check(MediaPlayer.releases==2);
        System.out.println("PASS real LocalPrompt with host Android doubles: release, late callback, queued play, prepare failure");
    }
}
