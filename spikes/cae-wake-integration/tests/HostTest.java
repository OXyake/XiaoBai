import com.xiaobai.probe.WakeGate;
import com.xiaobai.probe.WakeIntegration;
public final class HostTest {
    private static int checks;
    static void check(boolean x) { checks++; if(!x) throw new AssertionError("check="+checks); }
    public static void main(String[] args) throws Exception {
        WakeGate g=new WakeGate(1800,700);
        check(g.feed(0)); check(g.wake(0).equals("accepted"));
        check(g.wake(1).equals("prompt")); check(!g.feed(5000));
        g.completed(5000); check(!g.feed(5699)); check(g.wake(5699).equals("cooldown"));
        for(int i=0;i<4;i++) { check(g.wake(5700).equals("cooldown")); check(!g.feed(5700)); }
        check(g.feed(5700)); check(g.wake(5700).equals("accepted"));
        g.completed(5701); for(int i=0;i<4;i++) check(!g.feed(6401));
        check(g.wake(6401).equals("debounce")); check(g.wake(7499).equals("debounce"));
        check(g.wake(7500).equals("accepted"));
        g.close(); g.close(); g.completed(9000);
        check(g.isClosed()); check(!g.feed(100000)); check(g.wake(100000).equals("closed"));
        // Concurrent JNI callbacks: only one can claim playback.
        final WakeGate concurrent=new WakeGate(1800,700);
        final java.util.concurrent.atomic.AtomicInteger wins=new java.util.concurrent.atomic.AtomicInteger();
        Thread[] ts=new Thread[30];
        for(int i=0;i<ts.length;i++) { ts[i]=new Thread(new Runnable() { public void run() { if(concurrent.wake(0).equals("accepted")) wins.incrementAndGet(); }}); ts[i].start(); }
        for(Thread t:ts) t.join(); check(wins.get()==1);
        for(String mode:new String[]{"validate","init","capture"}) for(int n=1;n<=23;n++)
            check(WakeIntegration.parse(new String[]{mode,""+n,"/stage/gongzi.jet","/stage/zaine.mp3"}).seconds==n);
        for(String n:new String[]{"0","24","25","-1","999","x"}) {
            try { WakeIntegration.parse(new String[]{"capture",n,"/stage/gongzi.jet","/stage/zaine.mp3"}); throw new AssertionError(); }
            catch(IllegalArgumentException expected) { checks++; }
        }
        check(WakeIntegration.class.getMethod("ivwCb",int.class,int.class,float.class,int.class,int.class).getReturnType()==void.class);
        check(java.lang.reflect.Modifier.isStatic(WakeIntegration.class.getField("caeHandle").getModifiers()));
        check(java.lang.reflect.Modifier.isStatic(WakeIntegration.class.getField("pcmHandle").getModifiers()));
        System.out.println("PASS gate/echo/debounce/concurrency/closed-state/args/ABI checks="+checks);
    }
}
