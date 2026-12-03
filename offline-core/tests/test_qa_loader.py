"""Bounded UTF-8/TSV adapter contract; production classes, host only."""
from pathlib import Path
import os
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[2]
SOURCE_ROOT = Path(os.environ.get('XIAOBAI_QA_SOURCE_ROOT', str(ROOT)))
HARNESS = r'''import com.xiaobai.core.*;import java.io.*;
public class QaLoaderHarness {
 static void check(boolean b,String s){if(!b)throw new AssertionError(s);}
 static class Tracked extends ByteArrayInputStream {boolean closed;Tracked(byte[] b){super(b);}public void close()throws IOException{closed=true;super.close();}}
 static String repeat(String s,int n){StringBuilder b=new StringBuilder();while(n-->0)b.append(s);return b.toString();}
 static final String GOOD="136\t这是一个示例答案。\t天空是什么颜色\t天空什么颜色\n";
 static QaKnowledge load(String s)throws Exception{return QaKnowledge.load(new ByteArrayInputStream(s.getBytes("UTF-8")));}
 static void bad(byte[] bytes)throws Exception{Tracked t=new Tracked(bytes);boolean failed=false;try{QaKnowledge.load(t);}catch(IOException e){failed=true;}check(failed&&t.closed,"reject+close");}
 public static void main(String[] a)throws Exception{
  String mode=a[0];
  if(mode.equals("valid")){
   Tracked t=new Tracked(GOOD.getBytes("UTF-8"));QaKnowledge k=QaKnowledge.load(t);
   check(t.closed&&k.size()==1&&k.aliasCount()==2,"load metadata");
   Decision d=k.lookup("天空什么颜色？",true);check(d.text.equals("这是一个示例答案。")&&d.kind.equals("reply")&&d.wake&&d.face==136&&d.localFile.isEmpty(),"entry decision");
   check(k.lookup("电视上说天空什么颜色",true)==null,"whole sentence only");
   check(k.lookup("“天空什么颜色”",true)==null,"quotes preserved");
   check(k.lookup(null,false)==null,"null query");
  }else if(mode.equals("framing")){
   for(String s:new String[]{"",GOOD.trim(),"\n",GOOD+"\n",GOOD.replace("\n","\r\n"),"\ufeff"+GOOD,GOOD.replace("颜色\t","颜色\u200b\t"),"136\t答案\t\n","136\t答案\t问题\t\n","136\t答案\t问题\t\t别名\n"})bad(s.getBytes("UTF-8"));
  }else if(mode.equals("utf8")){bad(new byte[]{(byte)0xff});bad(new byte[]{(byte)0xe4,(byte)0xb8});bad(new byte[]{(byte)0xc0,(byte)0xaf});}
  else if(mode.equals("fields")){
   for(String s:new String[]{GOOD.replace("136","999"),GOOD.replace("136","0136"),GOOD.replace("136","+136"),GOOD.replace("这是一个示例答案。",repeat("答",257)),"136\t答案\t"+repeat("问",129)+"\n","136\t答案\t问题\t"+repeat("别名\t",16)+"尾\n",GOOD+GOOD})bad(s.getBytes("UTF-8"));
   String max="136\t"+repeat("答",256)+"\t"+repeat("问",128)+"\n";check(load(max).size()==1,"max fields");
  }else if(mode.equals("row-limit")){
   StringBuilder b=new StringBuilder();for(int i=0;i<512;i++)b.append("136\t答案\t问题").append(i).append('\n');
   check(load(b.toString()).size()==512,"exact rows");bad((b.toString()+"136\t答案\t问题513\n").getBytes("UTF-8"));bad(repeat("\n",100000).getBytes("UTF-8"));
  }else if(mode.equals("byte-limit")){bad(new byte[QaKnowledge.MAX_BYTES+1]);bad(repeat("问",200000).getBytes("UTF-8"));}
  else if(mode.equals("io-failure")){
   final boolean[] closed={false};InputStream t=new InputStream(){public int read()throws IOException{throw new IOException("fixture");}public void close(){closed[0]=true;}};
   boolean failed=false;try{QaKnowledge.load(t);}catch(IOException e){failed=true;}check(failed&&closed[0],"read failure closes");
   InputStream zero=new InputStream(){public int read(){return 0;}public int read(byte[] b){return 0;}public void close(){closed[0]=true;}};
   closed[0]=false;failed=false;try{QaKnowledge.load(zero);}catch(IOException e){failed=true;}check(failed&&closed[0],"no busy loop");
   failed=false;try{QaKnowledge.load(null);}catch(IOException e){failed=true;}check(failed,"null input");
  }else throw new AssertionError(mode);
  System.out.println("PASS "+mode);
 }
}'''

class QaLoaderTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.temp = tempfile.TemporaryDirectory(prefix='qa-loader-')
        cls.addClassCleanup(cls.temp.cleanup)
        cls.work = Path(cls.temp.name)
        h = cls.work / 'QaLoaderHarness.java'
        h.write_text(HARNESS)
        src = SOURCE_ROOT / 'offline-core/src/com/xiaobai/core'
        p = subprocess.run(['javac', '--release', '8', '-encoding', 'UTF-8', '-d', str(cls.work), str(h), *[str(src / (x + '.java')) for x in ('LocalQa', 'QaKnowledge', 'LocalRouter', 'Decision')]], capture_output=True, text=True, timeout=30)
        if p.returncode:
            raise AssertionError(p.stdout+p.stderr)
    def run_case(self, case):
        p = subprocess.run(['java', '-Xmx64m', '-cp', str(self.work), 'QaLoaderHarness', case], capture_output=True, text=True, timeout=15)
        self.assertEqual(p.returncode, 0, p.stdout+p.stderr)
        self.assertIn('PASS '+case, p.stdout)

for case in ('valid','framing','utf8','fields','row-limit','byte-limit','io-failure'):
    def test(self, case=case): self.run_case(case)
    setattr(QaLoaderTests,'test_'+case.replace('-','_'),test)
if __name__=='__main__': unittest.main(verbosity=2)
