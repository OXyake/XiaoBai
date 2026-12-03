package com.xiaobai.probe;

import com.iflytek.cae.jni.CAEJni;
import com.iflytek.alsa.jni.AlsaJni;
import java.io.File;
import java.io.FileInputStream;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicLong;

public final class WakeMinimal {
    // GetStaticFieldID/SetStaticIntField operate on the callback object's class.
    public static volatile int caeHandle;
    public static volatile int pcmHandle;
    private final AtomicLong wakes = new AtomicLong();
    private final AtomicLong audioCallbacks = new AtomicLong();
    private final AtomicLong invalidCallbacks = new AtomicLong();
    private final FormatStats format = new FormatStats();
    private String formatReport;
    private long reads;
    private long bytes;
    private long discardedReads,discardedBytes,writeAttempts,writeSuccesses,writeFailures,writeBytes;
    private long firstWriteMs=-1,lastWriteMs=-1,maxWriteGapMs;
    // Index 0: discarded reads; index 1: bytes presented to CAE. No PCM interpretation.
    private final long[] rawBlocks=new long[2],rawBytes=new long[2],rawNonzero=new long[2],rawByteSquares=new long[2];
    private static final String CUE="/data/local/tmp/cae-ready/zaine.mp3";
    private static final String LIB = "/data/app-lib/com.gowild.voiceserver.man-1/";
    private static final String CAE_SHA = "c105d80c178ee4cc1e59219f36dd7d1d3b2f9b8a6ae8c9834a47e6311db51c1e";
    private static final String ALSA_SHA = "5bc1cc207e9cd4d5efcce4ba42115fecd2aa71eb9fbbf37c70b9a7e076310bd8";
    private static final String MODEL_SHA = "44f902c4cfb99492814bc4800a194d59cb96458154a6d894b9f3e46f1cc8fc68";

    private void observeRaw(byte[] data,int length,int phase) {
        rawBlocks[phase]++;rawBytes[phase]+=length;
        for(int i=0;i<length;i++) {
            int v=data[i]&255;
            if(v!=0)rawNonzero[phase]++;
            rawByteSquares[phase]+=(long)v*v;
        }
    }
    // JNI GetMethodID descriptors: (IIFII)V and ([BIII)V.
    public void ivwCb(int angle, int channel, float power, int score, int beam) {
        wakes.incrementAndGet();
    }
    public void audioCb(byte[] data, int length, int param1, int param2) {
        audioCallbacks.incrementAndGet();
        if (data == null || length < 0 || length > data.length) invalidCallbacks.incrementAndGet();
        format.audio(data,length,System.nanoTime());
        // Borrowed native callback data: never retain or mutate; param2 is a pointer.
    }

    public static final class Args {
        public final String mode, model;
        public final int seconds;
        Args(String m, int s, String p) { mode=m; seconds=s; model=p; }
    }
    public static Args parse(String[] a) {
        if (a.length != 3) throw new IllegalArgumentException("usage: validate|init|capture seconds[1..20] /absolute/gongzi.jet");
        if (!a[0].equals("validate") && !a[0].equals("init") && !a[0].equals("capture")) throw new IllegalArgumentException("mode");
        if (!a[1].matches("[0-9]{1,2}")) throw new IllegalArgumentException("seconds");
        int seconds=Integer.parseInt(a[1]);
        if (seconds<1 || seconds>20) throw new IllegalArgumentException("seconds");
        if (!a[2].startsWith("/") || !a[2].endsWith("/gongzi.jet") || a[2].contains("..") || a[2].contains("\n") || a[2].contains("\r")) throw new IllegalArgumentException("model path");
        return new Args(a[0],seconds,a[2]);
    }
    private static void checkFile(String path, String expected) throws Exception {
        File f=new File(path);
        if (!f.isFile() || !f.canRead()) throw new IllegalStateException("missing input");
        MessageDigest digest=MessageDigest.getInstance("SHA-256");
        FileInputStream in=new FileInputStream(f);
        try {
            byte[] buffer=new byte[16384];
            int n;
            while ((n=in.read(buffer))!=-1) digest.update(buffer,0,n);
        } finally { in.close(); }
        StringBuilder hex=new StringBuilder();
        for (byte b:digest.digest()) { int v=b&255; if(v<16) hex.append('0'); hex.append(Integer.toHexString(v)); }
        if (!hex.toString().equals(expected)) throw new IllegalStateException("input hash mismatch");
    }
    private static void zeroReturn(String operation, int ret) {
        System.out.println(operation+" ret="+ret);
        if (ret!=0) throw new IllegalStateException(operation+" failed; no retries");
    }
    private static void timeLeft(long deadline) {
        if (System.nanoTime()>=deadline) throw new IllegalStateException("budget exhausted");
    }
    private void run(Args args, long deadline) throws Exception {
        checkFile(LIB+"libcae.so",CAE_SHA);
        checkFile(LIB+"libalsa-jni.so",ALSA_SHA);
        checkFile(args.model,MODEL_SHA);
        if(args.mode.equals("capture")) checkFile(CUE,"9bd8a6b558a32d9f2f23483abc25b876e7d92cad8e2b64e2e90253f57cb82275");
        System.out.println("inputs_verified=1");
        if (args.mode.equals("validate")) return;
        if (!System.getProperty("os.arch", "").startsWith("arm")) throw new IllegalStateException("requires original 32-bit ARM device");
        timeLeft(deadline);
        System.load(LIB+"libcae.so");
        CAEJni.DebugLog(false);
        boolean caeReady=false, pcmReady=false;
        ReadyGate ready=new ReadyGate(args.seconds);
        ReadyPrompt prompt=new ReadyPrompt(ready);
        byte[] data=null;
        try {
            timeLeft(deadline);
            String resource="fo|"+args.model+"|0|"+new File(args.model).length();
            int ret=CAEJni.CAENew(resource,"ivwCb","audioCb",null,this);
            zeroReturn("CAENew",ret); // Includes authorization errors: abort immediately.
            if (caeHandle==0) throw new IllegalStateException("zero CAE handle");
            caeReady=true;
            System.out.println("cae_handle_nonzero=1");
            if (args.mode.equals("init")) return;
            timeLeft(deadline);
            System.load(LIB+"libalsa-jni.so");
            AlsaJni.showJniLog(false);
            ret=AlsaJni.pcm_open(3,96000,this);
            zeroReturn("pcm_open",ret);
            if (pcmHandle==0) throw new IllegalStateException("zero PCM handle");
            pcmReady=true;
            int size=AlsaJni.pcm_buffer_size(pcmHandle);
            System.out.println("pcm_buffer_bytes="+size);
            if (size<=0 || size>1048576 || size%2!=0) throw new IllegalStateException("invalid PCM buffer size");
            int block=size/2; // Exact factory AlsaRecorder buffer/queue recipe.
            data=new byte[block];
            timeLeft(deadline);
            zeroReturn("pcm_start_record",AlsaJni.pcm_start_record(block,block*4));
            ready.started(ReadyGate.now());
            boolean feeding=false;
            System.out.println("capture_started=1");
            while(!ready.expired(ReadyGate.now())) {
                timeLeft(deadline-2000000000L);
                int n=AlsaJni.pcm_read(data,block);
                if(n!=block) throw new IllegalStateException("pcm_read invalid count="+n);
                reads++; bytes+=n;
                timeLeft(deadline);
                if(!feeding) timeLeft(deadline-(Math.max(12,args.seconds)+2L)*1000000000L);
                boolean admit=ready.read(ReadyGate.now());
                prompt.play(CUE);
                prompt.check();
                if(!admit){discardedReads++;discardedBytes+=n;observeRaw(data,n,0);Arrays.fill(data,(byte)0);continue;}
                if(!feeding){feeding=true;format.start(System.nanoTime());}
                observeRaw(data,n,1);
                long writeMs=ReadyGate.now();
                if(firstWriteMs<0)firstWriteMs=writeMs;
                if(lastWriteMs>=0)maxWriteGapMs=Math.max(maxWriteGapMs,writeMs-lastWriteMs);
                lastWriteMs=writeMs;writeAttempts++;
                int writeRet=CAEJni.CAEAudioWrite(caeHandle,data,n);
                if(writeRet==0){writeSuccesses++;writeBytes+=n;}else{writeFailures++;}
                Arrays.fill(data,(byte)0);
                if(writeRet!=0) { zeroReturn("CAEAudioWrite",writeRet); }
                if(invalidCallbacks.get()!=0) throw new IllegalStateException("invalid callback length");
            }
        } finally {
            if(data!=null) {
                formatReport=format.finish(System.nanoTime());
                Arrays.fill(data,(byte)0);
            }
            try { prompt.close(); } finally {
            // Same calling thread owns reads and close; watchdog never races native cleanup.
            // On native init failure its handle output may be undefined: never destroy it.
            try {
                if(pcmReady) { int h=pcmHandle; pcmHandle=0; zeroReturn("pcm_close",AlsaJni.pcm_close(h)); }
            } finally {
                if(caeReady) { int h=caeHandle; caeHandle=0; zeroReturn("CAEDestroy",CAEJni.CAEDestroy(h)); }
            }
            }
        }
    }
    public static void main(String[] argv) {
        final Args args;
        try { args=parse(argv); }
        catch(IllegalArgumentException e) { System.err.println(e.getMessage()); System.exit(2); return; }
        final long deadline=System.nanoTime()+(Math.max(12,args.seconds)+22L)*1000000000L;
        Thread watchdog=new Thread(new Runnable() { public void run() {
            for (;;) {
                long remaining=deadline-System.nanoTime();
                if(remaining<=0) { Runtime.getRuntime().halt(124); return; }
                try { Thread.sleep(Math.max(1L,Math.min(100L,remaining/1000000L))); }
                catch(InterruptedException ignored) { }
            }
        } },"deadline");
        watchdog.setDaemon(true);
        watchdog.start();
        WakeMinimal target=new WakeMinimal();
        int status=0;
        try { target.run(args,deadline); }
        catch(Throwable e) { status=1; System.err.println("abort="+e.getClass().getSimpleName()+" detail="+e.getMessage()); }
        if(target.formatReport!=null) System.out.print(target.formatReport);
        System.out.println("feed write_attempts="+target.writeAttempts+" write_successes="+target.writeSuccesses+" write_failures="+target.writeFailures+" write_bytes="+target.writeBytes+" discarded_reads="+target.discardedReads+" discarded_bytes="+target.discardedBytes+" first_write_ms="+target.firstWriteMs+" last_write_ms="+target.lastWriteMs+" max_write_gap_ms="+target.maxWriteGapMs);
        for(int i=0;i<2;i++)System.out.println("raw_activity phase="+(i==0?"discarded":"cae_input")+" blocks="+target.rawBlocks[i]+" bytes="+target.rawBytes[i]+" nonzero_bytes="+target.rawNonzero[i]+" unsigned_byte_square_sum="+target.rawByteSquares[i]);
        System.out.println("summary reads="+target.reads+" bytes="+target.bytes+" wakes="+target.wakes.get()+" audio_callbacks="+target.audioCallbacks.get()+" invalid_callbacks="+target.invalidCallbacks.get()+" status="+status);
        Runtime.getRuntime().halt(status);
    }
}
