package com.xiaobai.probe;
/** Shared monotonic gate. read() is called only after a complete successful ALSA read. */
public final class ReadyGate {
 private final long windowMs;
 private boolean started, requested, completed, closed, failed;
 private long requestMs, completionMs, endMs;
 private int drain;
 public ReadyGate(int seconds){windowMs=Math.max(12,seconds)*1000L;}
 public static long now(){return System.nanoTime()/1000000L;}
 public static void mark(String phase,long now){System.out.println("phase="+phase+" monotonic_ms="+now);}
 public synchronized void started(long now){started=true;mark("pcm_started",now);}
 public synchronized boolean read(long now){
  if(closed||!started)return false;
  if(!requested){requested=true;requestMs=now;mark("first_read_cue_requested",now);return false;}
  if(!completed){if(now-requestMs>=7000)fail();return false;}
  if(now<completionMs+1000)return false;
  if(drain<4){if(drain==0)mark("cooldown_done_drain",now);drain++;return false;}
  if(endMs==0){endMs=now+windowMs;mark("speech_window_open",now);System.out.println("speech_window_ms="+windowMs+" speech_deadline_ms="+endMs);}
  return now<endMs;
 }
 public synchronized void completed(long now){if(closed||!requested||completed)return;if(now-requestMs>=7000){fail();return;}completed=true;completionMs=now;mark("cue_completed",now);}
 public synchronized boolean requested(){return requested;}
 public synchronized long endMs(){return endMs;}
 public synchronized boolean expired(long now){return endMs!=0&&now>=endMs;}
 public synchronized void fail(){failed=true;close();}
 public synchronized boolean failed(){return failed;}
 public synchronized boolean isClosed(){return closed;}
 public synchronized void close(){if(!closed)mark("ready_gate_closed",now());closed=true;}
}
