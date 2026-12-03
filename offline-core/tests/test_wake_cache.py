"""Local wake routing and durable prompt files; host tests, no device audio."""
import unittest
import test_core_runtime as runtime_fixture


class WakeCacheTests(unittest.TestCase):
    harness = runtime_fixture.RuntimeTests.harness
    def test_colloquial_wake_uses_one_persistent_local_prompt(self):
        self.harness("wake-cache-colloquial", ["AssetStore.java", "Decision.java",
                "CoreState.java", "CoreController.java", "LocalRouter.java", "Emotion.java"], r'''
import java.io.*;
import java.nio.file.*;
import java.util.*;
public class Harness {
  static void check(boolean v,String m){if(!v)throw new AssertionError(m);}
  static class Ports implements CoreController.Port {
    final AssetStore assets; int plays,tts,cancels; File played; long token;
    Ports(AssetStore assets){this.assets=assets;}
    public void cancelOutput(){cancels++;}
    public void cancelOutput(boolean keep){cancels++;}
    public void play(String relative,boolean media,long t){
      check(!media,"wake is speech, not music");
      try{played=assets.resolve(relative);}catch(IOException e){throw new AssertionError(e);}
      check(played.isFile(),"wake resolves an existing persistent file"); plays++;token=t;
    }
    public void synthesize(String text,long t){tts++;}
    public void pause(){}public void resume(){}public void volume(int d,long r){}public void volumeSet(int t,long r){}
    public void show(int face,String text){} public void motion(int face,String cue,String s){}
  }
  public static void main(String[] args)throws Exception{
    File root=Files.createTempDirectory("wake-persistent-").toFile();
    byte[] bytes={73,68,51,1,2,3,4};
    File source=new File(root,"seed.mp3");Files.write(source.toPath(),bytes);
    AssetStore store=new AssetStore(new File(root,"files/content"));
    store.install("prompts/zaine.mp3",new ByteArrayInputStream(bytes),bytes.length,AssetStore.digest(source));
    // Reconstruct the store, as a restarted service does. No cache-dir dependence.
    store=new AssetStore(new File(root,"files/content"));
    Ports p=new Ports(store);CoreState state=new CoreState();
    CoreController c=new CoreController(new LocalRouter(),state,p);
    String[] calls={"公子小哥呀","喂，公子小哥！","嗯，公子小哥啊",
      "公子小哥，公子小哥啊","公子小歌呢","公子小哥哥"};
    int expected=0;long now=1000;
    for(String call:calls){
      c.stop(now++);int baseline=p.plays;
      c.accept(call,c.revision(),now++,0,50);
      check(p.plays==baseline+1,"one local wake output for: "+call);
      check(p.played.getName().equals("zaine.mp3"),"fixed cached wake, not generated speech: "+call);
      check(p.tts==0,"no TTS or external request for a pure call: "+call);
      check(c.prepared(p.token,false,now++),"wake prepared callback is owned");
      c.finished(p.token,true,now++);
      check(state.active(now),"follow-up window remains active after short wake reply");expected++;
    }
    c.stop(now++);int n=p.plays;
    for(String ambient:new String[]{"故事里的公子小哥很勇敢","。","嗯","电视正在说话"})
      c.accept(ambient,c.revision(),now++,0,50);
    check(p.plays==n&&p.tts==0,"ambient input stays silent");
    LocalRouter r=new LocalRouter();
    Decision command=r.route("喂，公子小哥，讲个小红帽的故事吧",false,false,0,50);
    check(command.kind.equals("story")&&command.localFile.equals("stories/story_xiaohongmao.mp3"),"wake command payload preserved");
    Decision unknown=r.route("喂，公子小哥，我想听白雪公主的故事",false,false,0,50);
    check(unknown.text.contains("白雪公主"),"normalization preserves title characters");
    System.out.println("PASS local-wake cached_calls="+expected+" no_tts="+p.tts);
  }
}''')


    def test_reopened_wake_cache_repairs_permissions_and_bad_bytes(self):
        self.harness("wake-cache-repair", ["AssetStore.java"], r'''
import java.io.*;
import java.nio.file.*;
import java.nio.file.attribute.*;
import java.util.*;
public class Harness {
  static void check(boolean v,String m){if(!v)throw new AssertionError(m);}
  public static void main(String[] args)throws Exception{
    File root=Files.createTempDirectory("wake-repair-").toFile();
    byte[] bytes={73,68,51,4,5,6,7};File seed=new File(root,"seed.mp3");
    Files.write(seed.toPath(),bytes);String sha=AssetStore.digest(seed);
    File dir=new File(root,"files/content");AssetStore store=new AssetStore(dir);
    File file=store.install("prompts/zaine.mp3",new ByteArrayInputStream(bytes),bytes.length,sha);
    long modified=file.lastModified();
    Files.setPosixFilePermissions(file.toPath(),PosixFilePermissions.fromString("rw-rw-rw-"));
    store=new AssetStore(dir);
    File reused=store.install("prompts/zaine.mp3",new ByteArrayInputStream(bytes),bytes.length,sha);
    check(PosixFilePermissions.toString(Files.getPosixFilePermissions(reused.toPath())).equals("rw-------"),
      "existing valid wake cache must regain owner-only permissions");
    check(reused.lastModified()==modified,"valid wake cache is reused without rewriting");
    Files.write(file.toPath(),new byte[]{9,8,7,6,5,4,3});
    store.install("prompts/zaine.mp3",new ByteArrayInputStream(bytes),bytes.length,sha);
    check(Arrays.equals(Files.readAllBytes(file.toPath()),bytes),"corrupt wake file repaired from bundled bytes");
    try{store.install("prompts/zaine.mp3",new ByteArrayInputStream(new byte[]{1}),bytes.length,"0000000000000000000000000000000000000000000000000000000000000000");
      throw new AssertionError("invalid replacement accepted");}catch(IOException expected){}
    check(AssetStore.digest(file).equals(sha),"failed repair preserves last valid wake cache");
    File[] parts=file.getParentFile().listFiles();check(parts!=null&&parts.length==1,"no partial-cache debris");
    System.out.println("PASS durable-wake permissions=600 corruption-repaired=true");
  }
}''')


if __name__ == "__main__":
    unittest.main(verbosity=2)
