"""Execute the actual source loop with synthetic JNI doubles; no device/native loading."""
import pathlib, subprocess
ROOT=pathlib.Path(__file__).resolve().parents[1]
def verify(out):
    src=(ROOT/'src/com/xiaobai/probe/WakeMinimal.java').read_text()
    loop=src[src.index('            while(!ready.expired('):src.index('\n        } finally {',src.index('            while(!ready.expired('))]
    # Replace only clock calls; retain the exact read/admission/write/wipe statements.
    loop=loop.replace('ReadyGate.now()', 'clock').replace('System.nanoTime()', 'clock*1000000L')
    fields='''long reads,bytes,discardedReads,discardedBytes,writeAttempts,writeSuccesses,writeFailures,writeBytes,firstWriteMs=-1,lastWriteMs=-1,maxWriteGapMs; final long[] rawBlocks=new long[2],rawBytes=new long[2],rawNonzero=new long[2],rawByteSquares=new long[2];'''
    diagnostic=''
    if 'private void observeRaw(' in src:
        diagnostic=src[src.index('    private void observeRaw('):src.index('    // JNI GetMethodID')]
    template='''import java.util.*;
import java.util.concurrent.atomic.AtomicLong;
import com.xiaobai.probe.ReadyGate;
public class FeedLoopTest {
static long clock; static int sequence,writes; static byte[] previous;
FIELDS
int caeHandle=1; AtomicLong invalidCallbacks=new AtomicLong();
static final String CUE="synthetic";
static class Args {int seconds=18;}
static class Format {void start(long n){}}
static class Prompt {void play(String s){} void check(){}}
static void timeLeft(long n){if(clock*1000000L>=n)throw new AssertionError("budget");}
static void zeroReturn(String s,int n){throw new AssertionError(s);}
static class AlsaJni {
 static int pcm_read(byte[] b,int n){
  if(previous!=null)for(byte v:previous)if(v!=0)throw new AssertionError("not wiped after last iteration");
  clock+=64;sequence++; for(int i=0;i<n;i++)b[i]=(byte)(sequence+i);previous=b;return n;
 }
}
static class CAEJni {
 static int CAEAudioWrite(int h,byte[] b,int n){
  if(clock<1344 || clock>=19344)throw new AssertionError("outside admission");
  for(int i=0;i<n;i++)if(b[i]!=(byte)(sequence+i))throw new AssertionError("zeroed or stale before write");
  writes++;return 0;
 }
}
DIAGNOSTIC
void run(){
 Args args=new Args();long deadline=40000000000L;int block=32;byte[] data=new byte[block];
 ReadyGate ready=new ReadyGate(18);ready.started(0);ready.read(0);ready.completed(64);
 // request read was performed separately; count it as the real loop would.
 reads=1;bytes=32; boolean feeding=false;Format format=new Format();Prompt prompt=new Prompt();
 LOOP
 if(writes!=282 || reads!=304 || clock!=19392)throw new AssertionError("counts "+writes+" "+reads+" "+clock);
 for(byte v:data)if(v!=0)throw new AssertionError("last discard not wiped");
 System.out.println("PASS exact loop: 282 consecutive fresh writes across 18s; cooldown/four drains/end read discarded; reads=304 includes 22 discarded");
}
public static void main(String[] a){new FeedLoopTest().run();}
}
'''
    text=template.replace('FIELDS',fields).replace('DIAGNOSTIC',diagnostic).replace('LOOP',loop)
    if diagnostic:
        text=text.replace('reads=1;bytes=32;', 'reads=1;bytes=32;discardedReads=1;discardedBytes=32;')
        text=text.replace(' for(byte v:data)if(v!=0)', '''
 if(writeAttempts!=282 || writeSuccesses!=282 || writeFailures!=0 || writeBytes!=9024 || discardedReads!=22 || discardedBytes!=704 || firstWriteMs!=1344 || lastWriteMs!=19328 || maxWriteGapMs!=64)throw new AssertionError("feed diagnostic");
 if(rawBlocks[0]!=21 || rawBlocks[1]!=282 || rawBytes[1]!=9024)throw new AssertionError("raw counts");
 long nz=0,sq=0;for(int frame=21;frame<=302;frame++)for(int i=0;i<32;i++){int v=(frame+i)&255;if(v!=0)nz++;sq+=(long)v*v;}
 if(rawNonzero[1]!=nz || rawByteSquares[1]!=sq)throw new AssertionError("raw activity arithmetic");
 System.out.println("PASS counters: attempts=282 success=282 bytes=9024 discarded=22 max_gap_ms=64; raw activity matches independent fixture");
 for(byte v:data)if(v!=0)''')
    out.mkdir(parents=True,exist_ok=True)
    java=out/'FeedLoopTest.java'; java.write_text(text)
    gate=ROOT.parent/'cae-ready-common/src/com/xiaobai/probe/ReadyGate.java'
    def run(code):
        java.write_text(code)
        subprocess.run(['javac','-d',str(out),str(gate),str(java)],check=True,capture_output=True)
        return subprocess.run(['java','-cp',str(out),'FeedLoopTest'],capture_output=True,text=True)
    result=run(text)
    if result.returncode: raise AssertionError(result.stdout+result.stderr)
    print(result.stdout.strip())
    for name,mutant in [('zero-before-write',text.replace('int writeRet=CAEJni.', 'Arrays.fill(data,(byte)0);int writeRet=CAEJni.')),('stale-read',text.replace('b[i]=(byte)(sequence+i)','b[i]=(byte)(1+i)'))]:
        failed=run(mutant)
        assert failed.returncode and 'zeroed or stale before write' in failed.stderr,(name,failed.stdout,failed.stderr)
        print('PASS mutation rejected: '+name)
    java.write_text(text)
if __name__=='__main__': verify(ROOT/'build/feed-loop')
