package com.xiaobai.probe;
import java.util.Arrays;
import java.util.concurrent.CountDownLatch;
public final class MemoryTest {
 static void ok(boolean b,String s){if(!b)throw new AssertionError(s);}
 public static void main(String[] args)throws Exception{
  MemoryWindow w=new MemoryWindow(); byte[] b=new byte[512]; Arrays.fill(b,(byte)7);
  w.audio(b,512,0); ok(w.size()==0,"prewake");
  ok(w.wake(10),"accepted"); ok(!w.wake(11),"one wake only");
  w.audio(b,512,11); Arrays.fill(b,(byte)0); ok(w.size()==512,"borrowed copy");
  w.tick(10+MemoryWindow.WINDOW_NS); ok(w.done(),"timeout without callbacks");
  short[] pcm=w.take(); ok(pcm.length==256 && pcm[0]==1799,"PCM16LE copy");
  ok(w.erased(),"queue erased after transfer"); Arrays.fill(pcm,(short)0);
  MemoryWindow full=new MemoryWindow(); full.wake(0);
  for(int i=0;i<188;i++)full.audio(new byte[512],512,1);
  ok(full.done() && !full.failed() && full.size()==96000,"capacity ends bounded window"); full.erase();ok(full.erased(),"capacity erase");
  MemoryWindow bad=new MemoryWindow();bad.wake(0);bad.audio(new byte[3],3,1);ok(bad.failed(),"odd rejects");bad.erase();
  final MemoryWindow busy=new MemoryWindow();busy.wake(0);
  final CountDownLatch locked=new CountDownLatch(1), release=new CountDownLatch(1);
  Thread owner=new Thread(new Runnable(){public void run(){busy.lock.lock();locked.countDown();try{release.await();}catch(Exception e){}finally{busy.lock.unlock();}}});
  owner.start();locked.await();Thread cb=new Thread(new Runnable(){public void run(){busy.audio(new byte[512],512,1);}});cb.start();cb.join(500);
  boolean returned=!cb.isAlive();release.countDown();owner.join();cb.join();ok(returned,"callback must not wait on lock");ok(busy.failed(),"contention invalidates utterance");busy.erase();
  MemoryWindow late=new MemoryWindow();late.wake(0);late.audio(new byte[512],512,MemoryWindow.WINDOW_NS);ok(late.size()==0&&late.done(),"deadline excludes late bytes");late.erase();
  // Explicit owner closure must reject delayed callbacks and cannot certify a partial window.
  MemoryWindow closed=new MemoryWindow();closed.wake(0);closed.audio(new byte[512],512,1);
  MemoryWindow.class.getMethod("close").invoke(closed);
  closed.audio(new byte[512],512,2);ok(closed.done()&&closed.failed()&&closed.size()==512,"partial close invalidates and rejects late bytes");
  ok(!closed.wake(3),"closed wake rejected");closed.erase();closed.audio(new byte[512],512,4);ok(closed.erased(),"late callback cannot refill erased queue");
  MemoryWindow complete=new MemoryWindow();complete.wake(0);complete.audio(new byte[512],512,1);complete.tick(MemoryWindow.WINDOW_NS);
  MemoryWindow.class.getMethod("close").invoke(complete);complete.audio(new byte[512],512,2);
  ok(!complete.failed()&&complete.take().length==256,"completed close preserves only admitted bytes");
  MemoryWindow never=new MemoryWindow();MemoryWindow.class.getMethod("close").invoke(never);ok(!never.wake(1)&&!never.accepted(),"close before wake stays closed");
  boolean rejected=false;try{WakeMinimal.parse(new String[]{"capture","20","/x/gongzi.jet","unknown","/models"});}catch(IllegalArgumentException e){rejected=true;}ok(rejected,"unknown format rejected");
  ok(WakeMinimal.class.getMethod("audioCb",byte[].class,int.class,int.class,int.class).getReturnType()==void.class,"audio JNI descriptor");
  ok(WakeMinimal.class.getMethod("ivwCb",int.class,int.class,float.class,int.class,int.class).getReturnType()==void.class,"wake JNI descriptor");
  System.out.println("PASS bounded queue, borrowed copy, erase, nonblocking contention, timeout, malformed, prewake and duplicate wake");
 }
}
