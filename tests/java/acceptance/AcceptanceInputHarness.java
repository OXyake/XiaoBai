package com.xiaobai.core;

import android.app.Instrumentation;
import android.content.*;
import android.os.*;
import android.media.AudioRecord;
import java.lang.reflect.*;
import java.util.*;
import java.util.concurrent.TimeUnit;

/** Real runner/VAD/capture, fault-injected service/framework boundaries. */
public final class AcceptanceInputHarness {
    static void check(boolean value, String message) { if (!value) throw new AssertionError(message); }
    static Object get(Object object, String name) throws Exception {
        Field f=object.getClass().getDeclaredField(name); f.setAccessible(true); return f.get(object);
    }
    static boolean zero(short[] values) { for(short v:values) if(v!=0)return false; return true; }
    static void run(DeviceAcceptance runner, Bundle args) {
        runner.onCreate(args); runner.onStart();
        check(Instrumentation.finishes==1,"finish exactly once");
        check(Instrumentation.escaped==0,"exceptions transported off main");
        check(Instrumentation.resultCode==0 == "finished".equals(Instrumentation.result.getString("execution")),"finished iff success");
    }
    static void failed(String fragment) {
        check(Instrumentation.resultCode!=0,"expected failure: "+Instrumentation.result);
        check(Instrumentation.result.getString("failure").contains(fragment),"failure detail: "+Instrumentation.result);
    }
    static void wav(String path, String expected) throws Exception {
        Method m=DeviceAcceptance.class.getDeclaredMethod("loadPcm",String.class);m.setAccessible(true);
        try {
            short[] values=(short[])m.invoke(null,path);
            check(!expected.equals("invalid"),"invalid WAV accepted");
            check(values.length==Integer.parseInt(expected),"sample count");
            if(values.length==4)check(Arrays.equals(values,new short[]{0,32767,-32768,-1}),"little endian signed PCM");
        } catch(InvocationTargetException e) {
            check(expected.equals("invalid") && e.getCause() instanceof IllegalArgumentException,"unexpected WAV error: "+e.getCause());
        }
    }
    public static void main(String[] argv) throws Exception {
        String mode=argv[0];
        if(mode.equals("wav")){wav(argv[1],argv[2]);System.out.println("PASS wav");return;}
        final Context c=new Context();Instrumentation.context=c;
        final CoreService s=c.service;DeviceAcceptance runner=new DeviceAcceptance();
        Bundle args=new Bundle();args.putString("command","test");args.putString("expect","played:test");args.putString("wait_ms","1000");
        Map<String,Object> original=new HashMap<String,Object>();
        Object mic=get(s,"mic");
        try {
            if(mode.startsWith("arg-")) {
                String key=mode.substring(4);
                if(key.equals("expect-no-input")){args.remove("command");}
                else if(key.equals("typed"))args.putInt("pcm",7);
                else if(key.equals("vad"))args.putString("vad","true");
                else args.putString(key,key.equals("wait_ms")?"oops":key.equals("listen")?"TRUE":" ");
                run(runner,args);failed("");check(c.starts==0&&c.binds==0,"invalid input before side effects");
            } else if(mode.startsWith("weather-")) {
                args.putString("weather_city","上海");c.prefs.data.put("unrelated","preserve");
                if(!mode.equals("weather-absent")){
                    c.prefs.data.put("weather_city","北京");c.prefs.data.put("weather_timezone","Europe/Paris");
                    c.prefs.data.put("weather_latitude","48.8");c.prefs.data.put("weather_longitude","2.3");
                }
                if(mode.equals("weather-types")){
                    c.prefs.data.put("weather_city",Boolean.TRUE);c.prefs.data.put("weather_timezone",42L);
                    c.prefs.data.put("weather_latitude",1.5f);c.prefs.data.put("weather_longitude",new HashSet<String>(Arrays.asList("x")));
                }
                if(mode.equals("weather-integer"))c.prefs.data.put("weather_latitude",42);
                original.putAll(c.prefs.data);
                s.onText=new Runnable(){public void run(){
                    check("上海".equals(c.prefs.data.get("weather_city")),"override city visible");
                    check("Asia/Shanghai".equals(c.prefs.data.get("weather_timezone")),"override timezone visible");
                    check(!c.prefs.contains("weather_latitude")&&!c.prefs.contains("weather_longitude"),"old coordinates removed during override");
                    c.prefs.data.put("runtime-key","keep-new");
                }};
                if(mode.equals("weather-failure"))args.putString("expect","absent");
                if(mode.equals("weather-start-fail"))c.startThrow=true;
                if(mode.equals("weather-bind-false"))c.bindFalse=true;
                if(mode.equals("weather-bind-throw"))c.bindThrow=true;
                if(mode.equals("weather-override-fail"))c.prefs.failCommit=1;
                if(mode.equals("weather-restore-fail"))c.prefs.failCommit=2;
                if(mode.equals("weather-restore-mismatch"))c.prefs.dropRestore=true;
                run(runner,args);
                if(!mode.equals("weather-restore-mismatch")){
                    Map<String,Object> restored=new HashMap<String,Object>(c.prefs.data);restored.remove("runtime-key");
                    check(restored.equals(original),"exact preference restore including absent keys/types");
                }
                if(s.texts>0)check("keep-new".equals(c.prefs.data.get("runtime-key")),"unrelated concurrent key retained");
                if(mode.endsWith("fail")||mode.endsWith("false")||mode.endsWith("throw")||mode.endsWith("mismatch")||mode.endsWith("failure"))failed("");
                else check(Instrumentation.resultCode==0,"weather success");
                if(mode.startsWith("weather-restore-"))check(Instrumentation.result.containsKey("cleanup_failure"),"restore failure reported");
                check(s.observer==null,"weather observer released");
                if(s.texts>0)check(c.unbound,"weather unbound");
            } else if(mode.startsWith("cleanup-")||mode.equals("main-error")||mode.equals("disconnect")||mode.equals("observe-error")||mode.equals("bad-binder")||mode.equals("ready-timeout")) {
                if(mode.equals("cleanup-stop"))s.failStop=true;
                if(mode.equals("cleanup-listening"))s.failRestore=true;
                if(mode.equals("cleanup-mismatch")){s.ignoreRestore=true;args.putString("listen","true");}
                if(mode.equals("cleanup-observer"))s.failClear=true;
                if(mode.equals("cleanup-unbind"))c.unbindThrow=true;
                if(mode.equals("cleanup-multiple")){s.failStop=true;s.failRestore=true;s.failClear=true;c.unbindThrow=true;args.putString("expect","absent");}
                if(mode.equals("main-error"))s.failText=true;
                if(mode.equals("observe-error"))s.failObserve=true;
                if(mode.equals("bad-binder"))c.badBinder=true;
                if(mode.equals("ready-timeout"))s.notReady=true;
                if(mode.equals("disconnect"))s.onText=new Runnable(){public void run(){c.connection.onServiceDisconnected(new ComponentName());}};
                run(runner,args);failed("");
                check(c.unbinds==1,"unbind attempted after faults");
                if(!mode.equals("bad-binder"))check(s.clears==1&&s.restores>0&&s.stops==1,"all cleanup steps attempted");
                if(mode.equals("cleanup-multiple")){
                    failed("Missing event");String f=Instrumentation.result.getString("cleanup_failure");
                    for(String x:new String[]{"stop-fault","restore-fault","clear-fault","unbind-fault"})check(f.contains(x),"aggregate "+x);
                }
                if(mode.equals("main-error"))failed("main operation 1");
            } else if(mode.startsWith("file-")) {
                args.remove("command");args.putString("pcm",argv[1]);args.putString("expect","file-action");
                if(mode.equals("file-vad")){args.putString("vad","true");args.putString("expect2","FILE_VAD segments=1");}
                if(mode.equals("file-invalid"))args.putString("vad","true");
                if(mode.equals("file-silent")||mode.equals("file-split"))args.putString("vad","true");
                if(mode.equals("file-missing"))args.putString("pcm",argv[1]+".missing");
                if(mode.equals("file-action-fail"))args.putString("expect","absent");
                if(mode.equals("file-segment-fail"))s.failSegment=true;
                if(mode.equals("file-blocked"))s.blocked=true;
                if(mode.equals("file-enable-fail"))s.ignoreRestore=true;
                if(mode.equals("file-initial-enabled")||mode.equals("file-drain-timeout")) {
                    AudioRecord.stuck=mode.equals("file-drain-timeout");
                    s.setListening(true);check(AudioRecord.entered.await(2,TimeUnit.SECONDS),"initial capture entered");
                }
                run(runner,args);
                check(get(s,"mic")==mic,"original capture identity restored");
                check(get(runner,"pcm")==null,"runner PCM reference cleared");
                if(s.received!=null)check(zero(s.received),"received samples wiped");
                if(mode.equals("file-success")||mode.equals("file-vad")||mode.equals("file-initial-enabled")) {
                    check(Instrumentation.resultCode==0,"file success: "+Instrumentation.result);
                    check(s.segments==1&&s.texts==0,"pcm-only injects one segment, no default suite");
                    check(s.gateAtInjection&&!s.micAtInjection,"production gate open with no ambient capture");
                    check(s.segmentEpoch>0&&s.endedAt>0,"stamped after epoch boundary");
                } else failed("");
                if(mode.equals("file-vad"))check(((Integer)Instrumentation.result.get("assertions"))==3,"VAD evidence available for assertion");
                if(mode.equals("file-invalid")||mode.equals("file-missing"))check(c.starts==0,"bad file before service start");
                if(mode.equals("file-blocked")||mode.equals("file-enable-fail")||mode.equals("file-drain-timeout"))check(s.segments==0,"closed gate/drain deadline never injects");
            } else if(mode.startsWith("vad-")) {
                short[] input=new short[mode.equals("vad-split")?40000:8192];
                for(int i=0;i<input.length;i++)if(!mode.equals("vad-silent")&&(i<8192||i>=26000))input[i]=(short)(i%2==0?9000:-9000);
                if(mode.equals("vad-status-fail"))Instrumentation.statusThrow=true;
                Method m=DeviceAcceptance.class.getDeclaredMethod("throughVad",short[].class);m.setAccessible(true);
                try {short[] out=(short[])m.invoke(runner,(Object)input);check(mode.equals("vad-success")&&out.length>0,"expected VAD result");}
                catch(InvocationTargetException e){check(!mode.equals("vad-success"),"VAD success failed");}
                check(zero(input),"VAD input zeroed on every path");
            } else throw new AssertionError(mode);
            System.out.println("PASS "+mode);
        } finally {s.shutdown();}
    }
}
