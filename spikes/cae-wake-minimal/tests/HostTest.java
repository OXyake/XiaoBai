import com.xiaobai.probe.WakeMinimal;
import java.lang.reflect.Modifier;
public final class HostTest {
    static int assertions;
    static void check(boolean b) { assertions++; if(!b) throw new AssertionError(); }
    static void bad(String... a) { try { WakeMinimal.parse(a); throw new AssertionError(); } catch(IllegalArgumentException expected) { assertions++; } }
    public static void main(String[] ignored) throws Exception {
        for(String m:new String[]{"validate","init","capture"}) for(int s=1;s<=20;s++) check(WakeMinimal.parse(new String[]{m,""+s,"/approved/gongzi.jet"}).seconds==s);
        for(String s:new String[]{"0","21","-1","100","2147483647","1.0","+1"," 1","1 ","","NaN"}) bad("capture",s,"/approved/gongzi.jet");
        bad(); bad("capture"); bad("capture","1","/approved/gongzi.jet","extra"); bad("other","1","/approved/gongzi.jet");
        for(String p:new String[]{"gongzi.jet","/x/xiaobai.jet","/../gongzi.jet","/x\n/gongzi.jet"}) bad("capture","1",p);
        for(String f:new String[]{"caeHandle","pcmHandle"}) { check(WakeMinimal.class.getField(f).getType()==int.class); check(Modifier.isStatic(WakeMinimal.class.getField(f).getModifiers())); }
        check(WakeMinimal.class.getMethod("ivwCb",int.class,int.class,float.class,int.class,int.class).getReturnType()==void.class);
        check(WakeMinimal.class.getMethod("audioCb",byte[].class,int.class,int.class,int.class).getReturnType()==void.class);
        System.out.println("HOST assertions="+assertions+" PASS");
    }
}
