"""Host-only wake admission and fallback lifecycle regressions."""
import unittest
import test_core_runtime as fixture

SOURCES = ["Decision.java", "LocalRouter.java", "CoreState.java", "CoreController.java", "Emotion.java"]


class WakeSessionTests(unittest.TestCase):
    harness = fixture.RuntimeTests.harness

    def test_wake_names_are_explicit_not_substrings(self):
        self.harness("wake-explicit-names", SOURCES, r'''
public class Harness {
  static void check(boolean v,String m){if(!v)throw new AssertionError(m);}
  public static void main(String[] args){
    LocalRouter r=new LocalRouter();
    for(String s:new String[]{"公子","小哥","小歌","小各","小鸽","晓哥","晓歌",
        "送餐小哥","快递小哥","小哥很棒","公子你好"}) {
      Decision d=r.route(s,false,false,0,50);
      check(d.kind.equals("ignore")&&!d.wake,"ambient name admitted: "+s);
    }
    for(String s:new String[]{"公子小哥","公子小歌","公子小哥哥","公子小哥儿",
        "公子小白","小白小白","小白","报纸小哥","报子小哥","恭子小哥",
        "公仔小哥","公主小哥","公司小哥","公子晓哥","公子小可","公子小个",
        "房子小哥","公子小鸽","小哥小哥","喂，公子小哥！","公子小哥，公子小哥啊"}) {
      Decision d=r.route(s,false,false,0,50);
      check(d.kind.equals("wake")&&d.wake,"supported call lost: "+s);
    }
    // A trailing alias is a suffix call even behind a demonstrative: 这个小白 is 小白.
    Decision alias=r.route("这个小白",false,false,0,50);
    check(alias.wake&&!alias.kind.equals("ignore"),"suffix alias call lost: "+alias.kind);
    // Name run straight into a greeting must be admitted with its payload. The
    // reply stays a local canned line (0ms edge intent), so only "not ignored"
    // is asserted here instead of forcing an LLM round-trip.
    for(String s:new String[]{"公子小哥你好","你好，公子小哥哥","公子小歌你好"}) {
      Decision d=r.route(s,false,false,0,50);
      check(d.wake&&!d.kind.equals("ignore"),"wake payload lost: "+s);
    }
    System.out.println("PASS explicit wake names");
  }
}''')

    def test_quoted_and_narrated_names_never_wake(self):
        self.harness("wake-quoted-narrated", SOURCES, r'''
public class Harness {
  static void check(boolean v,String m){if(!v)throw new AssertionError(m);}
  public static void main(String[] args){
    LocalRouter r=new LocalRouter();
    for(boolean active:new boolean[]{false,true})
      for(String s:new String[]{"“公子小哥”", "\"公子小哥\"", "‘公子小哥你好’",
          "故事里的主角叫公子小哥", "他说公子小哥", "请说公子小哥",
          "公子小哥说你好", "公子小哥是故事的主角", "公子小哥昨天在电视里",
          "有事请喊公子小哥", "可以试试“公子小哥”", "名字叫公子小哥"}) {
        Decision d=r.route(s,active,false,0,50);
        check(d.kind.equals("ignore")&&!d.wake,"quoted/narrated wake: "+s+" active="+active);
      }
    System.out.println("PASS quoted/narrated wake rejection");
  }
}''')

    def test_unknown_fallback_once_per_session_without_deadline_extension(self):
        self.harness("wake-fallback-session", SOURCES, r'''
public class Harness {
  static void check(boolean v,String m){if(!v)throw new AssertionError(m);}
  static class Ports implements CoreController.Port {
    int tts,plays,volume; String speech=""; long token;
    public void cancelOutput(){} public void cancelOutput(boolean keep){} public void show(int f,String s){}
    public void motion(int f,String c,String s){}
    public void play(String s,boolean m,long t){plays++;token=t;}
    public void synthesize(String s,long t){tts++;speech=s;token=t;}
    public void volume(int d,long r){volume+=d;} public void volumeSet(int t,long r){volume=t;}
    public void pause(){} public void resume(){}
  }
  public static void main(String[] args){
    CoreState s=new CoreState();Ports p=new Ports();
    CoreController c=new CoreController(new LocalRouter(),s,p);
    c.accept("公子小哥",c.revision(),1000,0,50);
    c.prepared(p.token,false,1001);c.finished(p.token,true,1100);
    c.accept("量子引力怎么统一",c.revision(),18000,0,50);
    check(p.tts==1,"first unknown offers help");
    check(s.active(18999)&&!s.active(19000),"fallback extended original wake deadline");
    String fallback=p.speech;long token=p.token;
    c.prepared(token,false,18001);c.finished(token,true,18100);
    long revision=c.revision();
    // 2026-12-02: a live window now permits CHAT_TURNS_MAX=2 spoken turns
    // (CoreController.java:48 "一次唤醒最多两句闲聊"), so the *second* unknown in the
    // same window is answered; the budget, not "one unknown per session", is the
    // invariant. The third unknown below must still stay silent.
    c.accept("另一个未知问题",revision,18200,0,50);
    check(p.tts==2,"second unknown in a live window is answered");
    int afterSecond=p.tts;long revision2=c.revision();
    c.accept(fallback,revision2,18300,0,50);
    check(p.tts==afterSecond&&c.revision()==revision2,"echoed fallback produced output");
    c.accept("现在几点",c.revision(),18400,0,50);
    int afterCommand=p.tts;
    c.accept("第三个未知问题",c.revision(),18500,0,50);
    check(p.tts==afterCommand,"recognized command replenished fallback budget");
    c.stop(20000);
    c.accept(fallback,c.revision(),20300,0,50);
    check(!s.active(20300)&&p.tts==afterCommand,"fallback self-woke standby");
    c.accept("公子小哥",c.revision(),21000,0,50);
    c.accept("量子引力怎么统一",c.revision(),22000,0,50);
    check(p.tts==afterCommand+1,"new wake session has fresh budget");
    c.accept("公子小哥",c.revision(),41000,0,50);
    c.accept("量子引力怎么统一",c.revision(),42000,0,50);
    check(p.tts==afterCommand+2,"expired session has fresh budget");
    c.accept("公子小哥音量大一点",c.revision(),43000,0,50);
    check(p.volume==1,"volume routing preserved");
    c.tap(44000);c.tap(44100);
    int beforeTapUnknown=p.tts;
    c.accept("量子引力怎么统一",c.revision(),45000,0,50);
    check(p.tts==beforeTapUnknown+1,"physical wake has fresh fallback budget");
    System.out.println("PASS fallback session lifecycle");
  }
}''')


    def test_dictation_lease_unlocks_cloud_without_faking_a_wake(self):
        self.harness("wake-dictation-lease", SOURCES, r'''
public class Harness {
  static void check(boolean v,String m){if(!v)throw new AssertionError(m);}
  public static void main(String[] args){
    CoreState s=new CoreState();
    check(s.cloudSession(100)==0&&!s.dictating(100),"cloud leaked before any speech");
    s.dictate(100);
    long first=s.cloudSession(100);
    check(first!=0,"dictation did not grant a cloud session");
    check(s.dictating(100)&&!s.active(100),"dictation faked an awake window");
    check(s.cloudSession(100+CoreState.DICTATION_MS-1)==first,"lease ended early");
    check(s.cloudSession(100+CoreState.DICTATION_MS)==0,"lease outlived its bound");
    check(!s.dictating(100+CoreState.DICTATION_MS),"dictating flag outlived its bound");
    s.dictate(13000);
    long second=s.cloudSession(13000);
    check(second!=0&&second!=first,"next utterance reused the old session");
    s.dictate(13001);
    check(s.cloudSession(13001)==second,"one lease per utterance, not per segment");
    s.stop(14000);
    check(s.cloudSession(14000)==0&&!s.dictating(14000),"stop left a cloud lease open");
    s.dictate(15000);
    check(s.cloudSession(15000)!=0,"speech after stop cannot be recognized");
    System.out.println("PASS dictation lease");
  }
}''')



    def test_clipped_volume_word_still_controls_speaker(self):
        self.harness("wake-clipped-volume", SOURCES, r'''
public class Harness {
  static void check(boolean v,String m){if(!v)throw new AssertionError(m);}
  public static void main(String[] args){
    LocalRouter r=new LocalRouter();
    // The device recognizer clipped the leading syllable: 声音大一点 -> 生大一点.
    for(String s:new String[]{"生大一点","大一点","再大一点吧","声音大一点"}) {
      Decision d=r.route(s,true,false,0,50);
      check(d.kind.equals("volume_up"),"clipped up lost: "+s+" -> "+d.kind);
    }
    for(String s:new String[]{"生小一点","小一点","再小点儿","声音小一点"}) {
      Decision d=r.route(s,true,false,0,50);
      check(d.kind.equals("volume_down"),"clipped down lost: "+s+" -> "+d.kind);
    }
    // Narration must not be read as a speaker change.
    for(String s:new String[]{"孩子长大一点","等他长大一点再说"}) {
      Decision d=r.route(s,true,false,0,50);
      check(!d.kind.equals("volume_up"),"narration became volume: "+s);
    }
    // The device prepends junk syllables; the command tail still wins.
    Decision junk=r.route("姐姐没有声音大一点",false,false,0,50);
    check(junk.kind.equals("volume_up"),"leading junk lost the command: "+junk.kind);
    // A recognisable volume phrase answers from idle like time and battery do;
    // the heavily clipped form still needs an open session to be safe.
    Decision idle=r.route("声音大一点",false,false,0,50);
    check(idle.kind.equals("volume_up"),"idle volume refused: "+idle.kind);
    // Volume answers from idle like time and battery, and the recogniser clipping that
    // eats the leading syllable is repaired the same way in both states.
    Decision clippedIdle=r.route("生大一点",false,false,0,50);
    check(clippedIdle.kind.equals("volume_up"),"idle clipped phrase acted: "+clippedIdle.kind);
    System.out.println("PASS clipped volume");
  }
}''')

if __name__ == "__main__":
    unittest.main(verbosity=2)

    def test_clipped_volume_word_still_controls_speaker(self):
        self.harness("wake-clipped-volume", SOURCES, r'''
public class Harness {
  static void check(boolean v,String m){if(!v)throw new AssertionError(m);}
  public static void main(String[] args){
    LocalRouter r=new LocalRouter();
    // The device recognizer clipped the leading syllable: 声音大一点 -> 生大一点.
    for(String s:new String[]{"生大一点","大一点","再大一点吧","声音大一点"}) {
      Decision d=r.route(s,true,false,0,50);
      check(d.kind.equals("volume_up"),"clipped up lost: "+s+" -> "+d.kind);
    }
    for(String s:new String[]{"生小一点","小一点","再小点儿","声音小一点"}) {
      Decision d=r.route(s,true,false,0,50);
      check(d.kind.equals("volume_down"),"clipped down lost: "+s+" -> "+d.kind);
    }
    // Narration must not be read as a speaker change.
    for(String s:new String[]{"孩子长大一点","等他长大一点再说"}) {
      Decision d=r.route(s,true,false,0,50);
      check(!d.kind.equals("volume_up"),"narration became volume: "+s);
    }
    // Without an open session an unrelated short phrase stays ignored.
    Decision idle=r.route("生大一点",false,false,0,50);
    check(idle.kind.equals("ignore"),"idle clipped phrase acted: "+idle.kind);
    System.out.println("PASS clipped volume");
  }
}''')
