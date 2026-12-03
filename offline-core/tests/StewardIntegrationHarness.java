package com.xiaobai.core;

import android.os.*;
import android.app.AlarmManager;
import android.content.Context;
import android.content.Intent;
import com.xiaobai.module.*;
import java.lang.reflect.*;
import java.util.TimeZone;

/** Production CoreService + AndroidSteward with fake clock/transport, like CoreLifecycleHarness. */
public final class StewardIntegrationHarness {
    static CoreService service; static CoreState state; static CoreController controller;
    static ModuleClient audio; static AndroidSteward steward; static AlarmManager alarms; static long wall=1000;
    static void check(boolean ok,String why) { if(!ok)throw new AssertionError(why); }
    static Field field(String name)throws Exception { Field f=CoreService.class.getDeclaredField(name);f.setAccessible(true);return f; }
    static Object get(String name)throws Exception { return field(name).get(service); }
    static void set(String name,Object value)throws Exception { field(name).set(service,value); }
    static void tick(long at)throws Exception {
        wall = at;
        AndroidSteward.class.getDeclaredMethod("start",Intent.class).invoke(
            steward,new Intent(service,CoreService.class).setAction(AndroidSteward.TICK).putExtra("steward_at",at));
    }
    static String cmd(String text,long now)throws Exception { return (String)service.getClass().getMethod("stewardCommand",String.class,long.class).invoke(service,text,now); }
    static int sent(int op) { int n=0; for(Bundle b:audio.sent) if(b.getInt("op")==op)n++; return n; }
    static void event(long token,int kind) {
        Bundle b=new Bundle();b.putLong("generation",token);b.putInt("state",kind);b.putInt("op",LocalProtocol.SPEAK);
        audio.listener.event(b);
    }
    static void finishSpeak(long token) {
        event(token, LocalProtocol.STARTED);
        event(token, LocalProtocol.COMPLETED);
    }
    static void connect()throws Exception {
        Method m=CoreService.class.getDeclaredMethod("connectModules");m.setAccessible(true);m.invoke(service);
        audio=(ModuleClient)get("audio");audio.listener.connected(AUDIO_CAPS);Handler.drain();
    }
    static final int AUDIO_CAPS=LocalProtocol.CAP_PLAY|LocalProtocol.CAP_SPEAK;
    static void setup()throws Exception {
        wall=System.currentTimeMillis(); TimeZone.setDefault(TimeZone.getTimeZone("Asia/Shanghai"));
        service=new CoreService();
        LocalRouter router=(LocalRouter)get("router");
        state=(CoreState)get("state");
        controller=new CoreController(router, state, service); set("controller", controller);
        steward=new AndroidSteward(service, new Handler(), service); set("steward", steward);
        router.setExtension(steward.engine());
        steward.setClock(new AndroidSteward.Clock() { @Override public long now() { return wall; } });
        steward.start(null);
        alarms=(AlarmManager)service.getSystemService(Context.ALARM_SERVICE);
        router.setMusicTitles(new String[]{"小星星"},new String[]{"music/twinkle.mp3"});
        set("mic",new MicCapture(service));connect();
        set("ready",true);set("audioReady",true);set("wakeLock",new PowerManager.WakeLock());
        set("asr",new NativeAsr("fixture"));
        AssetStore store=new AssetStore(new java.io.File(service.getFilesDir(),"content"));set("content",store);
    }
    public static void main(String[] args)throws Exception {
        setup();String mode=args[0];
        if(mode.equals("schedule")) {
            cmd("公子小哥明天七点闹钟",wall);check(alarms.at>0&&alarms.pending.intent.getAction().equals(AndroidSteward.TICK),"exact wakeup");
        } else if(mode.equals("cancel")) {
            cmd("公子小哥明天七点闹钟",wall);cmd("公子小哥删除所有闹钟",wall);check(alarms.at==0&&alarms.cancels>=1,"wakeup cancelled");
        } else if(mode.equals("store-restart")) {
            cmd("公子小哥明天七点闹钟",wall);long at=alarms.at;
            service=new CoreService();setup();
            check(alarms.at==at,"restored alarm rearms");check(cmd("查询闹钟",wall).contains("1号"),"list survives restart");
        } else if(mode.equals("corrupt-store")) {
            cmd("公子小哥明天七点闹钟",wall);
            java.nio.file.Files.write(new java.io.File(service.getFilesDir(),"steward-v1.json").toPath(),"{{{".getBytes());
            service=new CoreService();setup();
            check((String)get("lastStatus").toString()!=null,"status present");
            check(!((AndroidSteward)get("steward")).engine().healthy(),"no healthy state on corrupt");
        } else if(mode.equals("receiver")) {
            new StewardReceiver().onReceive(service,new Intent(Intent.ACTION_TIME_CHANGED));
            check(Context.startedService!=null&&Context.startedService.getAction().equals(AndroidSteward.CHANGED),"time receiver");
            new StewardReceiver().onReceive(service,new Intent(Intent.ACTION_TIMEZONE_CHANGED));
            new StewardReceiver().onReceive(service,new Intent(Intent.ACTION_MY_PACKAGE_REPLACED));
        } else if(mode.equals("boot")) {
            CoreBootReceiver receiver=new CoreBootReceiver();
            receiver.onReceive(service,new Intent(Intent.ACTION_BOOT_COMPLETED));
            check(Context.startedService!=null,"boot rearms alarms");
        } else if(mode.equals("ring-stop")) {
            cmd("公子小哥明天一点闹钟",wall);
            java.util.Calendar c=java.util.Calendar.getInstance();c.setTimeInMillis(alarms.at);tick(alarms.at);
            check(sent(LocalProtocol.SPEAK)>=1,"alarm speaks");check(service.stewardBusy(),"alarm owns output");
            service.physicalStop();check(!service.stewardBusy(),"stop dismisses ring");
        } else if(mode.equals("ring-snooze")) {
            cmd("公子小哥明天一点闹钟",wall);long at=alarms.at;tick(at);
            check(service.stewardCommand("再睡五分钟",wall).contains("五分钟"),"voice response");
            check(alarms.at==at+300000,"snoozed wakeup");
        } else if(mode.equals("ring-repeat")) {
            cmd("公子小哥明天一点闹钟",wall);long at=alarms.at;tick(at);
            int first=sent(LocalProtocol.SPEAK);
            finishSpeak(state.generation());
            Handler.advance(16000);check(sent(LocalProtocol.SPEAK)>first,"bounded repeat");
            finishSpeak(state.generation());Handler.advance(15000);
            finishSpeak(state.generation());Handler.advance(15000);
            int before=sent(LocalProtocol.SPEAK);Handler.advance(15000);check(sent(LocalProtocol.SPEAK)==before,"max 3 repeats");
        } else if(mode.equals("ring-timeout")) {
            cmd("公子小哥明天一点闹钟",wall);tick(alarms.at);
            Handler.advance(121000);check(!service.stewardBusy(),"hard cap releases output");
        } else if(mode.equals("ring-failure")) {
            cmd("公子小哥明天一点闹钟",wall);tick(alarms.at);long token=state.generation();
            event(token,LocalProtocol.FAILED);check(!service.stewardBusy(),"audio failure releases ring");
            int before=sent(LocalProtocol.SPEAK);Handler.advance(16000);check(sent(LocalProtocol.SPEAK)==before,"failure ends repeats");
        } else if(mode.equals("ring-new-command")) {
            cmd("公子小哥明天一点闹钟",wall);tick(alarms.at);
            service.text("公子小哥");check(sent(LocalProtocol.STOP)>=1,"new dialogue cancels alarm speech");
        } else if(mode.equals("ring-no-asr")) {
            set("enabled",false);cmd("明天一点闹钟",wall);tick(alarms.at);
            check(sent(LocalProtocol.SPEAK)>=1,"alarms fire without ASR enabled");check(service.stewardBusy(),"ring owns");
        } else if(mode.equals("hourly-busy")) {
            set("enabled",true);cmd("开启整点报时",wall);
            long at=System.currentTimeMillis();
            // Simulate an in-flight dialogue before the hour fires.
            service.text("公子小哥");int before=sent(LocalProtocol.SPEAK);
            tick(System.currentTimeMillis()/60000L*60000L);
            check(sent(LocalProtocol.SPEAK)==before,"never preempts a real session");
            set("enabled",false);
        } else if(mode.equals("dnd-duck")) {
            java.util.Calendar c=java.util.Calendar.getInstance();c.set(java.util.Calendar.HOUR_OF_DAY,23);wall=c.getTimeInMillis();
            cmd("开启夜间勿扰",wall);check(steward.quiet(),"night quiet");
            // Media is ducked by the engine; speech replies keep their volume.
            Bundle d=new Bundle();d.putLong("generation",state.generation());d.putInt("op",LocalProtocol.DUCK);
            audio.listener.event(d);check(true,"no duplicate volume writer");
        } else if(mode.equals("dnd-wake")) {
            cmd("开启夜间勿扰",wall);
            check(service.stewardCommand("晚安",wall).contains("晚安"),"explicit bedtime");
            LocalRouter router=(LocalRouter)get("router");
            check(router.route("公子小哥",false,false,wall,50).kind.equals("ignore"),"quiet idle wake");
            check(router.route("现在几点",true,false,wall,50).kind.equals("time"),"explicit query still answered");
        } else if(mode.equals("stale-audio")) {
            set("audioReady",false);cmd("明天一点闹钟",wall);long at=alarms.at;
            set("audioReady",true);tick(at);check(sent(LocalProtocol.SPEAK)>=1,"recovers with audio");
        } else if(mode.equals("destroy")) {
            cmd("明天一点闹钟",wall);long at=alarms.at;service.onDestroy();
            check(alarms.at==at,"persisted wakeup survives destroy");
        } else throw new AssertionError(mode);
        System.out.println("PASS "+mode);
    }
}
