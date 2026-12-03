"""Production core QA to SPEAK request, cancellation and silent failure; host only."""
import hashlib
import importlib.util
import os
from pathlib import Path
import subprocess
import tempfile
import unittest
import test_production_lifecycle as lifecycle

ROOT = Path(__file__).resolve().parents[1]
SOURCE = Path(os.environ.get('XIAOBAI_QA_SOURCE_ROOT', str(ROOT)))
HARNESS = r'''package com.xiaobai.core;
import android.os.*;import com.xiaobai.module.*;import java.io.*;import java.nio.file.*;
public class QaServiceHarness {
 static int count(int op){int n=0;for(Bundle b:CoreLifecycleHarness.audio.sent)if(b.getInt("op")==op)n++;return n;}
 static Bundle speak(){Bundle found=null;for(Bundle b:CoreLifecycleHarness.audio.sent)if(b.getInt("op")==LocalProtocol.SPEAK)found=b;return found;}
 static void check(boolean b,String why){if(!b)throw new AssertionError(why);}
 public static void main(String[] args)throws Exception {
  CoreLifecycleHarness.setup();CoreService service=CoreLifecycleHarness.service;
  try {
   LocalRouter router=(LocalRouter)CoreLifecycleHarness.get("router");
   router.setKnowledge(QaKnowledge.load(new FileInputStream(args[0])));
   int total=0;
   for(String line:Files.readAllLines(Paths.get(args[0]),java.nio.charset.StandardCharsets.UTF_8)){
    String[] f=line.split("\t");
    for(int i=2;i<f.length;i++){
     CoreLifecycleHarness.audio.sent.clear();service.text("公子小哥，"+f[i]);Bundle b=speak();
     check(count(LocalProtocol.SPEAK)==1&&count(LocalProtocol.PLAY)==0,"single speak, no prompt");
     check(b!=null&&f[1].equals(b.getString("text"))&&b.getBoolean("speech"),"exact answer and speech flag");
     check(service.suppressMic(),"speech echo gate retained");
     long token=b.getLong("generation");service.physicalStop();
     CoreLifecycleHarness.event(token,LocalProtocol.STARTED);CoreLifecycleHarness.event(token,LocalProtocol.COMPLETED);CoreLifecycleHarness.event(token,LocalProtocol.FAILED);Handler.drain();
     check(count(LocalProtocol.SPEAK)==1&&count(LocalProtocol.PLAY)==0,"late events inert");
     check(service.suppressMic(),"stop retains echo cooldown");Handler.advance(250);
     check(!service.suppressMic(),"cooldown releases echo gate");
     check(CoreLifecycleHarness.get("weather")==null,"no weather/network provider");total++;
    }
   }
   CoreLifecycleHarness.audio.sent.clear();service.text("公子小哥，天空为什么是蓝色的");Bundle b=speak();check(b!=null,"fresh answer");
   CoreLifecycleHarness.event(b.getLong("generation"),LocalProtocol.FAILED);Handler.drain();
   check(count(LocalProtocol.SPEAK)==1&&count(LocalProtocol.PLAY)==0,"failure remains silent");
   check(service.listening(),"listening unchanged");
   System.out.println("PASS qa-service aliases="+total+" network_providers=0");check(total==679,"all aliases");
  } finally {service.onDestroy();Handler.drain();}
 }
}'''

class QaServiceTests(unittest.TestCase):
    def test_every_alias_sends_one_answer_and_stop_fences_callbacks(self):
        self.assertEqual(hashlib.sha256(lifecycle.JSON_JAR.read_bytes()).hexdigest(), lifecycle.JSON_SHA256)
        with tempfile.TemporaryDirectory(prefix='qa-service-') as d:
            work = Path(d)
            sources = []
            for name, body in dict(lifecycle.STUBS, **{'com/xiaobai/core/QaServiceHarness.java':HARNESS}).items():
                p = work/name
                p.parent.mkdir(parents=True,exist_ok=True)
                p.write_text(body)
                sources.append(str(p))
            for name in lifecycle.PRODUCTION + ['offline-core/src/com/xiaobai/core/LocalQa.java','offline-core/src/com/xiaobai/core/QaKnowledge.java']:
                p = SOURCE/name
                sources.append(str(p if p.is_file() else ROOT/name))
            sources.append(str(ROOT/'tests/java/lifecycle/CoreLifecycleHarness.java'))
            p = subprocess.run(['javac','-encoding','UTF-8','-cp',str(lifecycle.JSON_JAR),'-d',d,*sources],capture_output=True,text=True,timeout=40)
            self.assertEqual(p.returncode,0,p.stdout+p.stderr)
            spec=importlib.util.spec_from_file_location('qa_service_assets',ROOT/'offline-core/package_assets.py')
            module=importlib.util.module_from_spec(spec);spec.loader.exec_module(module)
            raw,_=module.encode_qa(ROOT/'device/data/xiaobai-qa.json')
            corpus=work/'qa.tsv';corpus.write_bytes(raw)
            p=subprocess.run(['java','-Djava.io.tmpdir='+d,'-cp',d+os.pathsep+str(lifecycle.JSON_JAR),'com.xiaobai.core.QaServiceHarness',str(corpus)],capture_output=True,text=True,timeout=30)
            self.assertEqual(p.returncode,0,p.stdout+p.stderr)
            self.assertIn('PASS qa-service aliases=679 network_providers=0',p.stdout)
            print('\n'.join(line for line in p.stdout.splitlines() if line.startswith('PASS ')))
if __name__=='__main__':unittest.main(verbosity=2)
