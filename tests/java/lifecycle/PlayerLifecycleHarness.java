import com.xiaobai.player.*;
import com.xiaobai.module.LocalProtocol;
import android.os.*;
import android.media.MediaPlayer;
import java.lang.reflect.*;
import java.util.*;

/** Real PlayerService + OfflineTts; only the vendor synth is injected. */
public final class PlayerLifecycleHarness {
    static PlayerService service;
    static final String PROMPT = "file:///data/local/tmp/prompts/test.mp3";
    static void check(boolean ok,String why){if(!ok)throw new AssertionError(why);}
    static Field field(Class<?> c,String n)throws Exception{Field f=c.getDeclaredField(n);f.setAccessible(true);return f;}
    static Object get(String n)throws Exception{return field(PlayerService.class,n).get(service);}
    static void setTts(String n,Object v)throws Exception{field(OfflineTts.class,n).set(null,v);}
    public interface Listener {void onCompleted(Object error);}
    public static final class Error {public int getErrorCode(){return 24006;}}
    public static final class Synth {
        int code; final List<Listener> listeners=new ArrayList<Listener>();
        public int start(String text,Listener l){listeners.add(l);return code;}
        public void stop(){} public void pause(){} public void resume(){}
    }
    static Synth installSynth()throws Exception {
        Synth s=new Synth(); setTts("synthesizer",s);setTts("isReady",true);
        setTts("synthListenerClass",Listener.class);setTts("appContext",service);
        setTts("startSpeakingMethod",Synth.class.getMethod("start",String.class,Listener.class));
        setTts("stopSpeakingMethod",Synth.class.getMethod("stop"));
        setTts("pauseSpeakingMethod",Synth.class.getMethod("pause"));
        setTts("resumeSpeakingMethod",Synth.class.getMethod("resume"));return s;
    }
    static void adapter(String mode)throws Exception {
        List<Integer> events=new ArrayList<Integer>();
        LocalPlaybackEngine engine=new LocalPlaybackEngine((g,s,r)->events.add(s));
        engine.play(new java.io.FileDescriptor(),100,true,1);MediaPlayer p=MediaPlayer.latest;
        Runnable deadline=(Runnable)field(LocalPlaybackEngine.class,"deadline").get(engine);
        p.prepared.onPrepared(p);engine.pause(1);
        if(mode.equals("adapter-duplicate-prepared")) {
            p.prepared.onPrepared(p); check(!p.playing&&p.starts==1,"duplicate prepared preserves paused media");
        } else {deadline.run();check(!p.released&&!events.contains(LocalProtocol.FAILED),"removed timeout stays harmless after prepared");}
        engine.close();
    }
    public static void main(String[] args)throws Exception {
        String mode=args[0];
        if(mode.startsWith("adapter-")){adapter(mode);System.out.println("PASS "+mode);return;}
        service=new PlayerService(); service.onCreate();
        try {
            if(mode.startsWith("player-tts-")) {
                Synth synth=installSynth();
                if(mode.equals("player-tts-sync-error"))synth.code=24006;
                service.speakForGeneration("测试本地语音",PlayerService.interactionGeneration());
                if(mode.equals("player-tts-error"))synth.listeners.get(0).onCompleted(new Error());
                else if(mode.equals("player-tts-timeout"))((Runnable)field(OfflineTts.class,"timeoutTask").get(null)).run();
                else if(mode.equals("player-tts-stop"))service.stopPlayback("touch_stop");
                else if(mode.equals("player-tts-replaced")) {
                    service.speakForGeneration("新的回复",PlayerService.interactionGeneration());
                    synth.listeners.get(0).onCompleted(new Error());
                }
                Handler.drain();
                if(mode.equals("player-tts-stop")) {
                    check(MediaPlayer.created==0&&!PlayerService.isTTS,"cancellation stays silent and releases gate");
                } else if(mode.equals("player-tts-replaced")) {
                    check(MediaPlayer.created==0&&PlayerService.isTTS,"late error preserves replacement native speech");
                } else {
                    check(MediaPlayer.created==1&&MediaPlayer.lastSource.endsWith("voice_unavailable.mp3"),"one local failure prompt for sync/async/timeout");
                    MediaPlayer p=MediaPlayer.latest;p.error.onError(p,1,0);Handler.drain();
                    check(MediaPlayer.created==1&&!PlayerService.isTTS,"failure prompt error never loops");
                }
            } else if(mode.equals("player-destroyed-play")) {
                service.onDestroy();service.playUrl(PROMPT,"late");
                check(MediaPlayer.created==0&&!PlayerService.isTTS,"destroyed service rejects direct playback");
            } else if(mode.equals("player-legacy-face")) {
                service.applyBrainResponse("{\"ok\":true,\"face\":135,\"audio\":\""+PROMPT+"\"}",PlayerService.interactionGeneration());
                Handler.drain();check(((Integer)get("completionFace"))==135,"legacy emotion persists after media dispatch");
            } else {
                service.playUrl(PROMPT,"test"); MediaPlayer p=MediaPlayer.latest;
                Runnable deadline=null;
                if(mode.equals("player-stale-timeout")) {
                    try { deadline=(Runnable)get("prepareDeadline"); }
                    catch(NoSuchFieldException ignored) { }
                    check(deadline!=null,"prepare deadline installed for current player");
                }
                if(mode.equals("player-start-error")) {
                    MediaPlayer.failStart=true;service.onPrepared(p);
                    check(p.released&&!service.isMediaBusy()&&!PlayerService.isTTS,"start exception releases player and gates");
                } else if(mode.equals("player-prepare-timeout")) {
                    Handler.advance(10001);check(p.released&&!service.isMediaBusy(),"prepare deadline cleans stalled player");
                    service.onPrepared(p);check(!p.playing,"late prepare stays stopped");
                } else if(mode.equals("player-stale-timeout")) {
                    service.playUrl(PROMPT,"new");MediaPlayer current=MediaPlayer.latest;
                    service.onPrepared(current);deadline.run();check(current.playing&&!current.released,"old timeout leaves current player intact");
                } else if(mode.equals("player-reset-error")) {
                    MediaPlayer.failReset=true;service.stopPlayback("stop");check(p.released,"release still called after reset exception");
                } else if(mode.equals("player-duplicate-prepared")) {
                    service.onPrepared(p);service.applyLocalAction("pause",PlayerService.interactionGeneration());service.onPrepared(p);
                    check(!p.playing&&p.starts==1,"duplicate prepared does not resume paused player");
                } else if(mode.equals("player-pause-error")) {
                    service.onPrepared(p);MediaPlayer.failPause=true;service.applyLocalAction("pause",PlayerService.interactionGeneration());
                    check(p.released&&!PlayerService.isTTS,"pause exception releases speech gate");
                } else throw new AssertionError("unknown mode "+mode);
            }
        } finally {
            if(!mode.equals("player-destroyed-play"))service.onDestroy();
            java.util.concurrent.ExecutorService executor=(java.util.concurrent.ExecutorService)get("hardwareExecutor");
            check(executor.awaitTermination(2,java.util.concurrent.TimeUnit.SECONDS),"hardware worker terminated");
        }
        System.out.println("PASS "+mode);
    }
}
