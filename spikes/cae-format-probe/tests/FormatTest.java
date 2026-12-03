import java.lang.reflect.*;
public final class FormatTest {
    public static void main(String[] args) throws Exception {
        Class<?> c=Class.forName("com.xiaobai.probe.FormatStats");
        Object s=c.getDeclaredConstructor().newInstance();
        c.getMethod("start",long.class).invoke(s,100L);
        // Candidate LE samples: -32768, 32767, 0; trailing byte ignored.
        byte[] b={0,(byte)128,(byte)255,127,0,0,42};
        c.getMethod("audio",byte[].class,int.class,long.class).invoke(s,b,7,100L);
        String out=(String)c.getMethod("finish",long.class).invoke(s,1000000100L);
        if(!out.contains("bytes=7 ") || !out.contains("samples=3 ") || !out.contains("clipped=2 ") || !out.contains("odd_bytes=1 ") || !out.contains("length=7 count=1") || !out.contains("dc=-0.3333333333333333 ")) throw new AssertionError(out);
        if(b[6]!=42 || b[1]!=(byte)128) throw new AssertionError("borrowed array mutated");
        Class<?> main=Class.forName("com.xiaobai.probe.WakeMinimal");
        main.getDeclaredField("format");
        com.xiaobai.probe.FormatStats unopened=new com.xiaobai.probe.FormatStats();
        if(!unopened.finish(99999999999L).contains("active_ns=0 ")) throw new AssertionError("failed start counted active");
        com.xiaobai.probe.FormatStats windows=new com.xiaobai.probe.FormatStats();
        windows.audio(b,7,0); windows.start(100);
        windows.audio(null,1,100); windows.audio(b,-1,100); windows.audio(b,8,100);
        windows.audio(b,2,100); windows.audio(b,4,1000000100L);
        windows.audio(b,2,20000000100L);
        String w=windows.finish(1500000100L);
        if(!w.contains("invalid=3 ") || !w.contains("outside=2 ") || !w.contains("window=0 duration_ns=1000000000 calls=1 bytes=2 bytes_per_second=2.0") || !w.contains("window=1 duration_ns=500000000 calls=1 bytes=4 bytes_per_second=8.0")) throw new AssertionError(w);
        com.xiaobai.probe.FormatStats cap=new com.xiaobai.probe.FormatStats(); cap.start(0);
        byte[] big=new byte[1048576];
        for(int i=0;i<9;i++) cap.audio(big,big.length,1);
        for(int i=0;i<40;i++) cap.audio(big,i,1);
        String limited=cap.finish(1000000000L);
        if(!limited.contains("samples=4000000 ") || !limited.contains("histogram_overflow=9")) throw new AssertionError(limited);
        final com.xiaobai.probe.FormatStats parallel=new com.xiaobai.probe.FormatStats(); parallel.start(0);
        Thread[] threads=new Thread[4];
        for(int i=0;i<4;i++) { threads[i]=new Thread(new Runnable(){public void run(){byte[] x={1,0}; for(int j=0;j<1000;j++) parallel.audio(x,2,1);}}); threads[i].start(); }
        for(Thread t:threads) t.join();
        String concurrent=parallel.finish(1000000000L);
        if(!concurrent.contains("calls=4000 bytes=8000 ") || !concurrent.contains("dc=1.0 rms=1.0 ac_rms=0.0")) throw new AssertionError(concurrent);
        System.out.println("FORMAT numeric fixture, wiring, windows, invalid lengths, caps, concurrency PASS");
    }
}
