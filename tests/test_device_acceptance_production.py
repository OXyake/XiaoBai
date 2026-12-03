"""Acceptance integration with unmodified CoreService/MicCapture/epoch gates."""
import hashlib
import os
from pathlib import Path
import subprocess
import tempfile
import unittest
import test_production_lifecycle as lifecycle
from acceptance_host_fixtures import STUBS as ACCEPTANCE

ROOT = lifecycle.ROOT
STUBS = dict(lifecycle.STUBS)
STUBS['android/content/ComponentName.java'] = 'package android.content; public class ComponentName {public ComponentName(String p,String c){}}'
STUBS['android/content/ServiceConnection.java'] = ACCEPTANCE['android/content/ServiceConnection.java']
STUBS['android/app/Instrumentation.java'] = '''package android.app;
public class Instrumentation {
 public static android.content.Context context;public static android.os.Bundle result;public static int code;
 public android.content.Context getTargetContext(){return context;}public void runOnMainSync(Runnable r){r.run();}
 public void onCreate(android.os.Bundle b){}public void onStart(){}public void start(){}public void sendStatus(int c,android.os.Bundle b){}
 public void finish(int c,android.os.Bundle b){code=c;result=b;}
}'''
STUBS['android/content/Context.java'] = STUBS['android/content/Context.java'].replace(
    'public class Context {', '''public class Context {
 public static final int BIND_AUTO_CREATE=1;
 public boolean bindService(Intent i,ServiceConnection c,int flags){return false;}public void unbindService(ServiceConnection c){}
 private final SharedPreferences prefs=new SharedPreferences();''').replace(
    'return new SharedPreferences();', 'return prefs;')
STUBS['android/os/Bundle.java'] = STUBS['android/os/Bundle.java'].replace(
    'public int size()', 'public boolean containsKey(String k){return fields.containsKey(k);}public int size()')
STUBS['android/content/SharedPreferences.java'] = STUBS['android/content/SharedPreferences.java'].replace(
    'public boolean contains(', 'public java.util.Map<String,?> getAll(){return new java.util.HashMap<String,Object>(data);}public boolean contains(').replace(
    'public Editor remove(', 'public Editor putFloat(String k,float v){data.put(k,v);return this;}public Editor putStringSet(String k,java.util.Set<String> v){data.put(k,v);return this;}public Editor remove(')
STUBS['android/os/SystemClock.java'] = '''package android.os;
public class SystemClock {
 public static volatile long time=1000;public static long currentThreadTimeMillis(){return 0;}public static long elapsedRealtime(){return time;}public static long uptimeMillis(){return time;}
 public static void sleep(long ms){Handler.advance(ms);try{Thread.sleep(1);}catch(InterruptedException e){Thread.currentThread().interrupt();}}
}'''
STUBS['android/media/AudioRecord.java'] = ACCEPTANCE['android/media/AudioRecord.java'].replace(
    'public static boolean stuck;', 'public static boolean stuck; public static final CountDownLatch releaseRead=release; public static final AtomicInteger maxLive=new AtomicInteger();')
STUBS['com/xiaobai/core/NativeAsr.java'] = '''package com.xiaobai.core;
public class NativeAsr {
 public static int calls,recordersAtDecode;public static short[] samples;
 public NativeAsr(String p){}public String decode(short[] s,int n){calls++;samples=s;recordersAtDecode=android.media.AudioRecord.live.get();return "";}public void close(){}
}'''

CASES = ('file-disabled','file-enabled','gate-disabled','gate-epoch','gate-echo','ownership-worker')

class DeviceAcceptanceProductionTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        if hashlib.sha256(lifecycle.JSON_JAR.read_bytes()).hexdigest() != lifecycle.JSON_SHA256:
            raise AssertionError('JSON dependency digest mismatch')
        cls.temp = tempfile.TemporaryDirectory(prefix='acceptance-production-')
        cls.addClassCleanup(cls.temp.cleanup)
        cls.folder = Path(cls.temp.name)
        cls.cp = str(cls.folder)+os.pathsep+str(lifecycle.JSON_JAR)
        sources = [ROOT/p for p in lifecycle.PRODUCTION]
        sources += [ROOT/'device/tests/src/com/xiaobai/core/DeviceAcceptance.java', ROOT/'tests/java/lifecycle/CoreLifecycleHarness.java', ROOT/'tests/java/acceptance/AcceptanceProductionHarness.java']
        for name, body in STUBS.items():
            p = cls.folder/name
            p.parent.mkdir(parents=True,exist_ok=True)
            p.write_text(body)
            sources.append(p)
        p = subprocess.run(['javac','-encoding','UTF-8','-cp',str(lifecycle.JSON_JAR),'-d',str(cls.folder),*map(str,sources)],capture_output=True,text=True,timeout=45)
        if p.returncode: raise AssertionError(p.stdout+p.stderr)

    def run_case(self, case):
        p = subprocess.run(['java','-Djava.io.tmpdir='+str(self.folder),'-cp',self.cp,'com.xiaobai.core.AcceptanceProductionHarness',case],capture_output=True,text=True,timeout=12)
        self.assertEqual(p.returncode,0,p.stdout+p.stderr)
        self.assertIn('PASS '+case,p.stdout)

for case in CASES:
    def test(self, case=case): self.run_case(case)
    setattr(DeviceAcceptanceProductionTests,'test_'+case.replace('-','_'),test)

if __name__ == '__main__': unittest.main(verbosity=2)
