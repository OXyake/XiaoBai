"""Host-only tests: real Java state/path logic, never ADB or native ASR."""
import pathlib
import shutil
import subprocess
import unittest

import hoststubs  # android doubles now referenced by CoreState/CoreController

ROOT = pathlib.Path(__file__).resolve().parents[1]
SRC = ROOT / "src/com/xiaobai/core"
SCRATCH = pathlib.Path("/root/.hermes/cache/scratch/xiaobai-offline-runtime-tests")
SDK = pathlib.Path("/opt/android-sdk/platforms/android-19/android.jar")


class RuntimeTests(unittest.TestCase):
    def harness(self, name, sources, code, stubs=None):
        for source in sources:
            self.assertTrue((SRC / source).is_file(), "missing implementation: " + source)
        folder = SCRATCH / name
        folder.mkdir(parents=True, exist_ok=True)
        files = [str(SRC / p) for p in sources]
        for relative, body in (stubs or {}).items():
            path = folder / relative
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text(body, encoding="utf-8")
            files.append(str(path))
        main = folder / "Harness.java"
        main.write_text("package com.xiaobai.core;\n" + code, encoding="utf-8")
        result = subprocess.run(["javac", "-sourcepath", hoststubs.SOURCEPATH,
 "-encoding", "UTF-8", "-d", str(folder)] + files + [str(main)],
                                capture_output=True, text=True, timeout=45)
        self.assertEqual(result.returncode, 0, result.stderr)
        result = subprocess.run(["java", "-cp", str(folder), "com.xiaobai.core.Harness"],
                                capture_output=True, text=True, timeout=15)
        self.assertEqual(result.returncode, 0, result.stderr + result.stdout)
        self.assertIn("PASS", result.stdout)

    def test_stale_completion_never_reopens_awake_or_media(self):
        self.harness("state", ["CoreState.java"], r'''
public class Harness {
  static void check(boolean v, String why) { if (!v) throw new AssertionError(why); }
  public static void main(String[] args) {
    CoreState s = new CoreState();
    long a = s.begin(1000, true);
    check(s.active(16000), "18-second wake window");
    check(!s.active(19001), "bounded window");
    long b = s.stop(20000);
    check(!s.prepared(a, false, 20001), "stale prepared");
    check(!s.complete(a, true, 20002), "stale completion");
    check(!s.awake(a, 20003), "stale wake");
    check(!s.active(20004) && !s.media(), "stop remains asleep");
    check(s.discardMic(20249) && !s.discardMic(20251), "250ms echo cooldown");
    long c = s.begin(21000, true);
    check(s.prepared(c, true, 21001), "real media prepared");
    check(s.media() && s.active(21002), "media preserves bounded wake window");
    check(!s.active(39001), "media wake window remains bounded");
    check(!s.discardMic(21002), "media does not mute mic");
    check(s.complete(c, false, 22000) && s.failed(), "error is failure");
    check(!s.active(22001), "completion cannot reawaken");
    long d = s.begin(23000, true);
    check(s.prepared(d, false, 23001) && s.discardMic(23002), "speech echo gate");
    check(s.complete(d, true, 23100), "speech completes");
    check(s.active(23101), "wake survives short reply without reopening");
    check(b > a && c > b && d > c, "monotonic generation");
    System.out.println("PASS state");
  }
}''')


    def test_assets_extraction_stays_private_atomic_and_hash_checked(self):
        self.harness("assets", ["AssetStore.java", "Decision.java"], r'''
import java.io.*;
import java.nio.file.*;
import java.security.*;
public class Harness {
  static void check(boolean v,String m){if(!v)throw new AssertionError(m);}
  static String sha(byte[] b)throws Exception{byte[] d=MessageDigest.getInstance("SHA-256").digest(b);StringBuilder s=new StringBuilder();for(byte v:d)s.append(String.format("%02x",v&255));return s.toString();}
  public static void main(String[] args)throws Exception{
    File root=Files.createTempDirectory("assets").toFile();byte[] b={1,2,3,4};
    AssetStore store=new AssetStore(root);
    File f=store.install("music/test.mp3",new ByteArrayInputStream(b),4,sha(b));
    check(f.isFile()&&f.length()==4&&store.resolve("music/test.mp3").equals(f),"actual private asset");
    try{store.resolve("../test.mp3");throw new AssertionError("traversal accepted");}catch(IllegalArgumentException expected){}
    try{store.install("music/bad.mp3",new ByteArrayInputStream(b),4,sha(new byte[]{9}));throw new AssertionError("bad hash");}catch(IOException expected){}
    check(!new File(root,"music/bad.mp3").exists(),"invalid bytes never activated");
    File outside=Files.createTempDirectory("outside").toFile();Files.createSymbolicLink(root.toPath().resolve("link"),outside.toPath());
    try{store.install("link/test.mp3",new ByteArrayInputStream(b),4,sha(b));throw new AssertionError("symlink accepted");}catch(IOException expected){}
    check(!new File(outside,"test.mp3").exists(),"symlink never writes outside");
    System.out.println("PASS assets");
  }
}''')

    def test_pcm_vad_discards_noise_and_bounds_segments(self):
        self.harness("vad", ["PcmVad.java"], r'''
import java.util.*;
public class Harness {
  static void check(boolean v,String m){if(!v)throw new AssertionError(m);}
  static short[] frame(int dc,int amp){short[] p=new short[512];for(int i=0;i<p.length;i++)p[i]=(short)(dc+((i&1)==0?amp:-amp));return p;}
  public static void main(String[] args){
    PcmVad vad=new PcmVad();
    for(int i=0;i<100;i++)check(vad.accept(frame(-2700,250),512,false)==null,"DC hum discarded");
    for(int i=0;i<24;i++)check(vad.accept(frame(-2700,5000),512,false)==null,"utterance not cut while speaking");
    short[] result=null;for(int i=0;i<25&&result==null;i++)result=vad.accept(frame(-2700,250),512,false);
    check(result!=null&&result.length>=8000&&result.length<=128000,"real bounded utterance");
    long mean=0;for(short s:result)mean+=s;check(Math.abs(mean/(double)result.length)<10,"DC removed");
    vad.reset();for(int i=0;i<5;i++)vad.accept(frame(0,250),512,true);
    for(int i=0;i<10;i++)check(vad.accept(frame(0,1800),512,true)==null,"media background below trigger");
    vad.reset();short[] bounded=null;for(int i=0;i<220&&bounded==null;i++)bounded=vad.accept(frame(0,7000),512,false);
    check(bounded!=null&&bounded.length<=128000,"persistent energy bounded");
    vad.reset();check(vad.accept(frame(0,250),512,false)==null,"reset prevents stale output");
    System.out.println("PASS vad");
  }
}''')

    def test_controller_owns_stop_async_failures_and_media_controls(self):
        self.harness("controller", ["CoreController.java", "CoreState.java", "Decision.java", "LocalRouter.java", "Emotion.java"], r'''
import java.util.*;
public class Harness {
  static void check(boolean v,String m){if(!v)throw new AssertionError(m);}
  static class Ports implements CoreController.Port {
    List<String> events=new ArrayList<String>();long token;String file;boolean media;
    public void cancelOutput(){events.add("cancel");}
    public void play(String f,boolean m,long t){file=f;media=m;token=t;events.add("play:"+f);}
    public void synthesize(String text,long t){token=t;events.add("tts:"+text);}
    public void pause(){events.add("pause");}public void resume(){events.add("resume");}
    public void volume(int delta,long revision){events.add("volume:"+delta);}
    public void volumeSet(int target,long revision){events.add("volumeSet:"+target);}
    public void cancelOutput(boolean keepMedia){events.add(keepMedia?"duck":"cancel");}
    public void show(int face,String status){events.add("face:"+face);} public void motion(int face,String cue,String s){events.add("motion:"+cue+"|"+s);}
  }
  public static void main(String[] args){
    LocalRouter r=new LocalRouter();r.setMusicTitles(new String[]{"小星星","两只老虎"},new String[]{"music/twinkle.mp3","music/two_tigers.mp3"});
    CoreState s=new CoreState();Ports p=new Ports();CoreController c=new CoreController(r,s,p);
    c.accept("公子小哥向左看",c.revision(),900,0,50);
    check(p.events.contains("motion:turn_left|好嘞，我向左转啦！"),"explicit left interaction dispatches bounded cue");
    check(p.events.contains("tts:好嘞，我向左转啦！"),"left interaction speaks acknowledgement");
    p.events.clear();c.accept("公子小哥停止",c.revision(),950,0,50);
    check(!p.events.toString().contains("motion:"),"stop never issues a new motor cue");
    c.accept("公子小哥",c.revision(),975,0,50);p.events.clear();
    long initial=c.revision();c.accept("公子小哥",initial,1000,0,50);long wake=p.token;
    check(p.file.equals("prompts/zaine.mp3"),"wake actual local output");
    c.accept("公子小哥停止",c.revision(),1500,0,50);int n=p.events.size();
    c.finished(wake,false,1501);check(p.events.size()==n&&!s.active(1502),"stale error stays silent after stop");
    c.accept("公子小哥你好",c.revision(),2000,0,50);long reply=p.token;
    n=p.events.size();c.failed(reply,2001);check(s.failed(),"async error preserves failure state");
    check(p.events.subList(n,p.events.size()).toString().equals("[cancel, face:120]"),"failure is visible but silent");
    n=p.events.size();c.failed(reply,2002);check(p.events.size()==n,"duplicate failure stays inert");
    for(int i=0;i<3;i++) {
      // 2026-12-16 §七 #3: bare "现在几点" no longer passes the idle utility gate,
      // and the wake reply above failed before opening a window — address the
      // robot so the time command still creates the request under test.
      c.accept("公子小哥，现在几点",c.revision(),2100+i*100,0,50);
      long bad=p.token;n=p.events.size();c.failed(bad,2101+i*100);
      check(p.events.subList(n,p.events.size()).toString().equals("[cancel, face:120]"),"new failures never replay a reminder");
      c.finished(bad,true,2102+i*100);check(s.failed(),"late success cannot revive a failed request");
    }
    check(!p.events.toString().contains("voice_unavailable.mp3"),"no spoken unavailable reminder");
    c.accept("公子小哥放首歌",c.revision(),3000,0,50);long song=p.token;
    check(p.file.equals("music/twinkle.mp3")&&p.media,"real registered file");
    check(c.prepared(song,true,3001)&&s.media(),"prepared callback belongs to current output");
    c.accept("暂停",c.revision(),3002,0,50);check(s.paused()&&p.events.contains("pause"),"pause retains owner");
    c.accept("公子小哥继续",c.revision(),3003,0,50);check(!s.paused()&&p.events.contains("resume"),"resume same media");
    c.accept("公子小哥下一首",c.revision(),3004,0,50);check(p.file.equals("music/two_tigers.mp3"),"next uses local playlist");
    long captured=c.revision();c.stop(3100);n=p.events.size();c.accept("公子小哥你好",captured,3101,0,50);
    check(n==p.events.size(),"old ASR after physical stop ignored");
    c.accept("公子小哥回正",c.revision(),3200,0,50);check(!p.events.toString().contains("turn:"),"no motor port");
    System.out.println("PASS controller");
  }
}''')

if __name__ == "__main__":
    unittest.main(verbosity=2)
