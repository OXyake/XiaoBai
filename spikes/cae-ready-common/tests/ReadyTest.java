import com.xiaobai.probe.ReadyGate;
public class ReadyTest {
 static void check(boolean b){if(!b)throw new AssertionError();}
 public static void main(String[] a){
  ReadyGate g=new ReadyGate(1);check(!g.read(0));check(!g.requested());
  g.started(10);check(!g.read(20));check(g.requested());
  check(!g.read(100));g.completed(200);
  check(!g.read(1199));
  for(int i=0;i<4;i++)check(!g.read(1200+i));
  check(g.read(1204));check(g.endMs()==13204);check(g.read(13203));check(!g.read(13204));
  g.close();g.completed(14000);check(!g.read(15000));
  ReadyGate bad=new ReadyGate(20);bad.started(0);bad.read(1);bad.fail();bad.completed(2);check(!bad.read(2000));check(bad.failed());
  ReadyGate timeout=new ReadyGate(12);timeout.started(0);timeout.read(1);check(!timeout.read(7001));check(timeout.failed());
  ReadyGate late=new ReadyGate(12);late.started(0);late.read(1);late.completed(7001);check(late.failed());check(!late.read(9000));
  System.out.println("PASS ready gate: actual-read prerequisite, cooldown, four-block drain, minimum 12s, failure/timeout/late callback");
 }
}
