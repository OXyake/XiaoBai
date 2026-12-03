package com.xiaobai.probe;
import java.util.Arrays;
import java.util.concurrent.locks.ReentrantLock;
/** Single accepted wake, fixed 3 seconds, bounded RAM queue. No callback waits. */
public final class MemoryWindow {
 public static final long WINDOW_NS=3000000000L;
 private final byte[] bytes=new byte[96000];
 final ReentrantLock lock=new ReentrantLock();
 private volatile boolean accepted, ended, failure;
 private volatile int used;
 private volatile long deadline;
 public boolean wake(long now){
  if(!lock.tryLock()){failure=true;return false;}
  try{if(accepted||ended)return false;deadline=now+WINDOW_NS;accepted=true;return true;}finally{lock.unlock();}
 }
 public void audio(byte[] input,int length,long now){
  if(!accepted||ended)return;
  if(!lock.tryLock()){failure=true;ended=true;return;}
  try{
   if(ended)return;
   if(now>=deadline){ended=true;return;}
   // Exact observed block contract is a gate, not proof of its PCM format.
   if(input==null||length!=512||length>input.length){failure=true;ended=true;return;}
   int count=Math.min(length,bytes.length-used);
   System.arraycopy(input,0,bytes,used,count);used+=count;
   if(used==bytes.length)ended=true;
  }finally{lock.unlock();}
 }
 public void tick(long now){if(accepted&&now>=deadline)ended=true;}
 public boolean done(){return ended;}
 public boolean accepted(){return accepted;}
 public boolean failed(){return failure;}
 public int size(){return used;}
 // Owner-thread barrier: wait only for a bounded callback copy, never in a callback.
 // Closing an unfinished window must not turn partial audio into a valid utterance.
 public void close(){lock.lock();try{if(accepted&&!ended)failure=true;ended=true;}finally{lock.unlock();}}
 public short[] take(){
  lock.lock();try{
   if(!ended||failure||used==0)throw new IllegalStateException("incomplete_or_invalid_window");
   short[] pcm=new short[used/2];
   for(int i=0;i<pcm.length;i++)pcm[i]=(short)((bytes[2*i]&255)|(bytes[2*i+1]<<8));
   return pcm;
  }finally{Arrays.fill(bytes,(byte)0);used=0;lock.unlock();}
 }
 public void erase(){lock.lock();try{ended=true;Arrays.fill(bytes,(byte)0);used=0;}finally{lock.unlock();}}
 boolean erased(){for(byte b:bytes)if(b!=0)return false;return used==0;}
}
