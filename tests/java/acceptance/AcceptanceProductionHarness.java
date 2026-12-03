package com.xiaobai.core;

import android.app.Instrumentation;
import android.content.*;
import android.os.*;
import android.media.AudioRecord;
import java.lang.reflect.*;
import java.nio.*;
import java.nio.file.*;
import java.util.Arrays;
import java.util.concurrent.*;

public final class AcceptanceProductionHarness {
    static void check(boolean ok,String message){if(!ok)throw new AssertionError(message);}
    static Object get(Object o,String name)throws Exception{Field f=o.getClass().getDeclaredField(name);f.setAccessible(true);return f.get(o);}
    static void set(Object o,String name,Object value)throws Exception{Field f=o.getClass().getDeclaredField(name);f.setAccessible(true);f.set(o,value);}
    static void mainTask(DeviceAcceptance runner,int op)throws Exception{
        Method m=DeviceAcceptance.class.getDeclaredMethod("runMain",int.class,String.class);m.setAccessible(true);
        try{m.invoke(runner,op,null);}catch(InvocationTargetException e){throw (Exception)e.getCause();}
    }
    static void tick() throws Exception {Thread.sleep(2);Handler.advance(10);}
    static boolean zero(short[] s){for(short v:s)if(v!=0)return false;return true;}
    static final class Target extends Context {
        final CoreService service;boolean unbound;
        Target(CoreService s){service=s;}
        @Override public boolean bindService(Intent i,ServiceConnection c,int flags){c.onServiceConnected(new ComponentName("core","CoreService"),service.onBind(i));return true;}
        @Override public void unbindService(ServiceConnection c){unbound=true;}
        @Override public SharedPreferences getSharedPreferences(String n,int m){return service.getSharedPreferences(n,m);}
    }
    public static void main(String[] args)throws Exception{
        String mode=args[0];CoreLifecycleHarness.setup();
        CoreService s=CoreLifecycleHarness.service;
        MicCapture mic=(MicCapture)get(s,"mic");
        ExecutorService worker=(ExecutorService)get(s,"worker");
        DeviceAcceptance runner=new DeviceAcceptance();
        Target target=new Target(s);Instrumentation.context=target;
        CountDownLatch release=new CountDownLatch(1);
        try{
            if(mode.startsWith("file-")){
                boolean enabled=mode.equals("file-enabled");set(s,"enabled",enabled);
                if(enabled){mic.start();check(AudioRecord.entered.await(2,TimeUnit.SECONDS),"ambient reader started");}
                ByteBuffer bytes=ByteBuffer.allocate(44+16384).order(ByteOrder.LITTLE_ENDIAN);
                bytes.put("RIFF".getBytes("US-ASCII")).putInt(bytes.capacity()-8).put("WAVEfmt ".getBytes("US-ASCII"));
                bytes.putInt(16).putShort((short)1).putShort((short)1).putInt(16000).putInt(32000).putShort((short)2).putShort((short)16);
                bytes.put("data".getBytes("US-ASCII")).putInt(16384);
                for(int i=0;i<8192;i++)bytes.putShort((short)(i%2==0?9000:-9000));
                Path wav=Paths.get(System.getProperty("java.io.tmpdir"),"production.wav");Files.write(wav,bytes.array());
                Bundle input=new Bundle();input.putString("pcm",wav.toString());input.putString("vad","true");
                input.putString("expect","FILE_VAD segments=1");input.putString("wait_ms","1000");
                runner.onCreate(input);runner.onStart();
                check(Instrumentation.code==0,"real service runner: "+Instrumentation.result.getString("failure"));
                check(NativeAsr.calls==1&&NativeAsr.recordersAtDecode==0,"one native boundary call, ambient capture absent");
                check(NativeAsr.samples!=null&&zero(NativeAsr.samples),"production worker wipes PCM");
                check(s.listening()==enabled&&get(s,"mic")==mic,"restore listening and capture identity");
                check(get(s,"observer")==null&&target.unbound,"observer/binding release");
                check((Long)get(s,"decodeAccepted")==1L,"production admission consumed file");
                if(enabled){long end=System.nanoTime()+TimeUnit.SECONDS.toNanos(2);while(AudioRecord.created.get()<2&&System.nanoTime()<end)Thread.yield();check(AudioRecord.created.get()==2,"original recorder restarted only after cleanup");}
                else check(AudioRecord.created.get()==0,"no recorder opened for disabled file test");
            }else{
                set(s,"enabled",false);
                runner.onServiceConnected(new ComponentName("core","CoreService"),s.onBind(null));
                mainTask(runner,3);mainTask(runner,5);Handler.advance(300);
                short[] samples=new short[4096];Arrays.fill(samples,(short)9000);
                if(mode.equals("gate-disabled")){
                    s.setListening(false);set(runner,"pcm",samples);
                    try{mainTask(runner,4);throw new AssertionError("disabled input accepted");}catch(IllegalStateException expected){}
                    check((Long)get(s,"decodeAccepted")==0L,"listening gate retained");
                }else if(mode.equals("gate-echo")){
                    s.physicalStop();set(runner,"pcm",samples);
                    try{mainTask(runner,4);throw new AssertionError("echo input accepted");}catch(IllegalStateException expected){}
                    check((Long)get(s,"decodeAccepted")==0L,"echo cooldown retained");
                }else if(mode.equals("gate-epoch")){
                    long stale=s.captureEpoch();s.physicalStop();Handler.advance(300);
                    s.segment(samples,stale,SystemClock.elapsedRealtime());
                    check(zero(samples)&&(Long)get(s,"decodeAccepted")==0L,"old epoch rejected/wiped");
                }else if(mode.equals("ownership-worker")){
                    final CountDownLatch entered=new CountDownLatch(1);
                    worker.execute(new Runnable(){public void run(){entered.countDown();try{release.await();}catch(InterruptedException e){Thread.currentThread().interrupt();}}});
                    check(entered.await(2,TimeUnit.SECONDS),"worker blocked");
                    set(runner,"pcm",samples);mainTask(runner,4);
                    check(get(runner,"pcm")==null&&!zero(samples),"handoff does not zero active worker input");
                    mainTask(runner,2);
                    check(!zero(samples),"cleanup does not race service-owned PCM");
                    release.countDown();worker.submit(new Runnable(){public void run(){}}).get(2,TimeUnit.SECONDS);Handler.drain();
                    check(zero(samples)&&NativeAsr.calls==0,"production stale worker rejects and wipes after cleanup epoch");
                }else throw new AssertionError(mode);
                mainTask(runner,2);
            }
            System.out.println("PASS "+mode);
        }finally{
            release.countDown();AudioRecord.release.countDown();s.onDestroy();worker.awaitTermination(2,TimeUnit.SECONDS);
        }
    }
}
