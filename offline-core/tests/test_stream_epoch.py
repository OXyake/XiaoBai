"""Run unchanged production streaming methods with a deterministic host clock.

This is source-method behavior evidence, not a real Binder/microphone test.
"""
import hoststubs  # android doubles for the host javac harnesses
import os
from pathlib import Path
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]
SOURCE = ROOT / 'src/com/xiaobai/core/CoreService.java'
STATE = ROOT / 'src/com/xiaobai/core/CoreState.java'


def method(source, signature):
    start = source.index(signature)
    opening = source.index('{', start)
    depth = 1
    cursor = opening + 1
    while depth:
        char = source[cursor]
        if char == '{':
            depth += 1
        elif char == '}':
            depth -= 1
        cursor += 1
    return source[start:cursor].replace('@Override ', '')


class StreamEpochTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        scratch = os.environ.get('TMPDIR', '/root/.hermes/cache/scratch')
        cls.work = tempfile.TemporaryDirectory(prefix='stream-epoch-', dir=scratch)
        cls.path = Path(cls.work.name)
        source = SOURCE.read_text()
        methods = '\n'.join(method(source, signature) for signature in (
            'private synchronized boolean cloudAllowed(',
            'private synchronized void openStream(',
            '@Override public synchronized void chunk(',
        ))
        harness = r'''
package com.xiaobai.core;
import java.util.concurrent.atomic.AtomicBoolean;
class SystemClock { static long elapsedRealtime(){ return 1100L; } }
class Log { static void i(String tag,String message){} }
class VoiceClient {
    int begins,feeds;
    boolean ready(){ return true; }
    boolean beginStream(){ begins++; return true; }
    String feedStream(short[] frame,int count){
        feeds++;
        long sum=0; for(int i=0;i<count;i++)sum+=frame[i];
        if(sum!=0)throw new AssertionError("DC removal lost: "+sum);
        return "";
    }
    String finishStream(){ return ""; }
}
public class Harness {
    static final String TAG="test";
    CoreState state=new CoreState();
    VoiceClient voiceClient=new VoiceClient();
    long captureEpoch=1L,streamEpoch=0L,streamSession=0L,streamRetryAt=0L;
    volatile long streamFedAt,streamDead; volatile boolean streamBusy; int streamPendingLen;
    long streamStashAt; short[] streamStash;
    void reclaimStaleStream(VoiceClient client){}
    void stashPending(short[] frame,int count){ streamPendingLen+=count; streamStashAt=SystemClock.elapsedRealtime(); }
    void closeStreamAsync(){ streamOpen=false; }
    void flushPending(VoiceClient client,int max){ streamPendingLen=0; }
    long talkUntil,wakeAt=1000L;
    boolean streamOpen,muted,outputMedia;
    short[] streamBuf;
    AtomicBoolean remoteAsrBusy=new AtomicBoolean();
    boolean suppressMic(){return muted;}
    boolean streamEnabled(){return true;}
    boolean selfAudio(long now){ return now - wakeAt >= 8000L && (now < talkUntil || outputMedia); }
    METHODS
    static void check(boolean value,String message){
        if(!value)throw new AssertionError(message);
    }
    public static void main(String[] args){
        Harness h=new Harness();
        if(!args[0].equals("no_wake")){
            h.state.acceptWake(1000L);h.state.begin(1000L,true);
        }
        if(args[0].equals("suppressed"))h.muted=true;
        if(args[0].equals("busy"))h.remoteAsrBusy.set(true);
        if(args[0].equals("cooldown"))h.streamRetryAt=1600L;
        short[] frame=new short[512];
        for(int i=0;i<frame.length;i++)frame[i]=(short)(-2300+(i%2==0?100:-100));
        long epoch=args[0].equals("stale")?0L:1L;
        h.chunk(frame,frame.length,epoch);
        boolean admitted=args[0].equals("current");
        check(h.voiceClient.begins==(admitted?1:0),
              "stream begins="+h.voiceClient.begins+" expected="+(admitted?1:0));
        check(h.voiceClient.feeds==(admitted?1:0),
              "stream feeds="+h.voiceClient.feeds+" expected="+(admitted?1:0));
        if(admitted)check(h.streamEpoch==h.captureEpoch,"new stream epoch not bound");
        System.out.println("PASS "+args[0]);
    }
}
'''.replace('    METHODS', methods)
        (cls.path / 'Harness.java').write_text(harness)
        (cls.path / 'CoreState.java').write_bytes(STATE.read_bytes())
        subprocess.run(['javac', '-sourcepath', hoststubs.SOURCEPATH, '-encoding', 'UTF-8', '-d', str(cls.path),
                        str(cls.path / 'Harness.java'), str(cls.path / 'CoreState.java')],
                       check=True, capture_output=True, text=True)

    @classmethod
    def tearDownClass(cls):
        cls.work.cleanup()

    def scenario(self, name):
        result = subprocess.run(['java', '-cp', str(self.path),
                                 'com.xiaobai.core.Harness', name],
                                capture_output=True, text=True, timeout=10)
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)

    def test_current_capture_can_open_stream_after_onset_missed(self):
        self.scenario('current')

    def test_stale_chunk_cannot_open_new_stream(self):
        self.scenario('stale')

    def test_no_wake_cannot_open_stream(self):
        self.scenario('no_wake')

    def test_suppressed_audio_cannot_open_stream(self):
        self.scenario('suppressed')

    def test_busy_remote_cannot_open_stream(self):
        self.scenario('busy')

    def test_retry_cooldown_is_respected(self):
        self.scenario('cooldown')


if __name__ == '__main__':
    unittest.main()
