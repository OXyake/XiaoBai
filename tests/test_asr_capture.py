"""Host-only ASR starvation regression: real service, capture, VAD and routing.

Only Android/JNI/IPC boundaries are doubled. Latches hold native decode while
scripted AudioRecord frames continue through unmodified production MicCapture.
"""
import hashlib
import os
from pathlib import Path
import subprocess
import tempfile
import unittest

import test_production_lifecycle as lifecycle

STUBS = dict(lifecycle.STUBS)
STUBS.update({
    'com/xiaobai/core/NativeAsr.java': r'''package com.xiaobai.core;
import java.util.concurrent.*;import java.util.concurrent.atomic.*;
public final class NativeAsr {
 public static final BlockingQueue<Call> entered=new LinkedBlockingQueue<Call>();
 public static final AtomicInteger calls=new AtomicInteger(),active=new AtomicInteger(),maxActive=new AtomicInteger(),closed=new AtomicInteger();
 public static final class Call {
  public final short[] samples;public final short first;public final CountDownLatch release=new CountDownLatch(1);
  public String result;public Throwable error;
  Call(short[] s){samples=s;first=s[0];}
  public void finish(String text){result=text;release.countDown();}
 }
 public NativeAsr(String path){}
 public String decode(short[] s,int n){
  int live=active.incrementAndGet();maxActive.accumulateAndGet(live,Math::max);calls.incrementAndGet();
  Call c=new Call(s);entered.add(c);
  try {
   if(!c.release.await(4,TimeUnit.SECONDS))throw new AssertionError("decode latch timed out");
   if(c.error instanceof RuntimeException)throw (RuntimeException)c.error;
   if(c.error instanceof LinkageError)throw (LinkageError)c.error;
   return c.result;
  }catch(InterruptedException e){Thread.currentThread().interrupt();return null;}
  finally{active.decrementAndGet();}
 }
 public void close(){if(active.get()!=0)throw new AssertionError("close overlapped decode");closed.incrementAndGet();}
}''',
    'android/media/AudioRecord.java': r'''package android.media;
import java.util.concurrent.*;import java.util.concurrent.atomic.*;
public class AudioRecord {
 public static final int STATE_INITIALIZED=1;
 public static final AtomicInteger live=new AtomicInteger(),maxLive=new AtomicInteger(),created=new AtomicInteger(),reads=new AtomicInteger();
 public static final CountDownLatch entered=new CountDownLatch(1),releaseRead=new CountDownLatch(1);
 public static final BlockingQueue<short[]> frames=new LinkedBlockingQueue<short[]>();
 public static volatile int holdRead=-1;
 public static final CountDownLatch holdEntered=new CountDownLatch(1),holdRelease=new CountDownLatch(1);
 private volatile boolean stopped;
 public AudioRecord(int a,int b,int c,int d,int e){created.incrementAndGet();int n=live.incrementAndGet();maxLive.accumulateAndGet(n,Math::max);}
 public static int getMinBufferSize(int a,int b,int c){return 1024;}public int getState(){return 1;}public void startRecording(){}
 public int read(short[] f,int o,int n){
  entered.countDown();
  try{while(!stopped){short[] pcm=frames.poll(50,TimeUnit.MILLISECONDS);if(pcm!=null){System.arraycopy(pcm,0,f,o,pcm.length);int count=reads.incrementAndGet();if(count==holdRead){holdEntered.countDown();if(!holdRelease.await(2,TimeUnit.SECONDS))throw new AssertionError("held read deadline");}return pcm.length;}}}
  catch(InterruptedException e){Thread.currentThread().interrupt();}return -1;
 }
 public void stop(){stopped=true;}public void release(){live.decrementAndGet();}
}''',
})

CASES = (
    'capture-during-decode', 'latest-pending', 'slow-main', 'echo-gates',
    'stop-pending', 'disable-pending', 'disconnect-pending', 'destroy-pending',
    'stale-before-worker', 'decode-exception', 'decode-linkage', 'decode-null',
    'pending-rejection', 'bounded-pcm', 'destroy-posted', 'fresh-after-stop',
)


class AsrCaptureTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        if hashlib.sha256(lifecycle.JSON_JAR.read_bytes()).hexdigest() != lifecycle.JSON_SHA256:
            raise AssertionError('JSON dependency digest mismatch')
        cls.temp = tempfile.TemporaryDirectory(prefix='asr-capture-host-')
        cls.addClassCleanup(cls.temp.cleanup)
        cls.work = Path(cls.temp.name)
        cls.classpath = str(cls.work) + os.pathsep + str(lifecycle.JSON_JAR)
        sources = []
        for relative, body in STUBS.items():
            path = cls.work / relative
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text(body, encoding='utf-8')
            sources.append(str(path))
        sources += [str(lifecycle.SOURCE_ROOT / p if (lifecycle.SOURCE_ROOT / p).is_file()
                        else lifecycle.ROOT / p) for p in lifecycle.PRODUCTION]
        sources += [str(lifecycle.JAVA / 'CoreLifecycleHarness.java'),
                    str(lifecycle.ROOT / 'tests/java/asr-capture/AsrCaptureHarness.java')]
        result = subprocess.run(['javac', '-encoding', 'UTF-8', '-cp', str(lifecycle.JSON_JAR),
                                 '-d', str(cls.work), *sources],
                                capture_output=True, text=True, timeout=45)
        if result.returncode:
            raise AssertionError(result.stdout + result.stderr)

    def run_case(self, case):
        result = subprocess.run(['java', '-Djava.io.tmpdir=' + str(self.work), '-cp', self.classpath,
                                 'com.xiaobai.core.AsrCaptureHarness', case],
                                capture_output=True, text=True, timeout=12)
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
        self.assertIn('PASS ' + case, result.stdout)


def add_case(case):
    def test(self):
        self.run_case(case)
    setattr(AsrCaptureTests, 'test_' + case.replace('-', '_'), test)


for case in CASES:
    add_case(case)

if __name__ == '__main__':
    unittest.main(verbosity=2)
