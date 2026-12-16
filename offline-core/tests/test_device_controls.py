"""Regressions from actual robot text-to-action acceptance, not acoustic tests."""
import hoststubs  # android doubles for the host javac harnesses
from pathlib import Path
import subprocess,tempfile,unittest
SRC=Path(__file__).resolve().parents[1]/'src/com/xiaobai/core'
HARNESS=r'''
package com.xiaobai.core;
public class DeviceControlRegression {
 static void check(boolean b,String message){if(!b)throw new AssertionError(message);}
 static String repeat(char ch,int n){StringBuilder b=new StringBuilder();for(int i=0;i<n;i++)b.append(ch);return b.toString();}
 static class Port implements CoreController.Port {
  String file=""; long token; int paused,resumed,volume;
  public void cancelOutput(){} public void play(String f,boolean media,long t){file=f;token=t;}
  public void synthesize(String t,long k){} public void pause(){paused++;} public void resume(){resumed++;}
  public void volume(int d,long r){volume+=d;} public void volumeSet(int t,long r){volume=t;} public void cancelOutput(boolean k){} public void show(int f,String t){} public void motion(int f,String c,String t){}
 }
 public static void main(String[] args){
  LocalRouter r=new LocalRouter();r.setMusicTitles(new String[]{"小星星","两只老虎"},new String[]{"music/twinkle.mp3","music/two_tigers.mp3"});
  CoreState s=new CoreState(); Port p=new Port(); CoreController c=new CoreController(r,s,p);
  if("volume_forms".equals(args[0])){
   for(String phrase:new String[]{"降低音量","请降低音量","麻烦你降低音量吧"}){
    Decision d=r.route(phrase,false,true,0,50);
    check("volume_down".equals(d.kind)&&!d.wake,"media volume: "+phrase);
    // Volume is reversible and the most frequent adjustment, so LocalRouter answers it
    // from idle exactly like time/battery/weather (no wake required).
    check("volume_down".equals(r.route(phrase,false,false,0,50).kind),"idle volume: "+phrase);
    check("volume_down".equals(r.route(phrase,true,false,0,50).kind),"active volume: "+phrase);
    for(String call:new String[]{"公子小哥，"+phrase,phrase+"，公子小哥呀"}){
     d=r.route(call,false,false,0,50);
     check("volume_down".equals(d.kind)&&d.wake,"addressed volume: "+call);
    }
   }
   check("volume_down".equals(r.route("降低音量"+repeat(' ',252),false,true,0,50).kind),"256-char limit accepted");
   check("ignore".equals(r.route("降低音量"+repeat(' ',253),true,true,0,50).kind),"257-char limit rejected");
   c.accept("公子小哥播放小星星",c.revision(),1000,0,50);c.prepared(p.token,true,1100);
   c.accept("暂停",c.revision(),1200,0,50);String file=p.file;long token=p.token;
   c.accept("降低音量",c.revision(),1300,0,50);
   check(p.volume==-1&&s.media()&&s.paused()&&p.token==token&&p.file.equals(file),"paused volume preserves owned media");
  }else if("time_wake_gate".equals(args[0])){
   // 2026-12-16 §七 #3: idle time asks (TV/background speech) stay silent.
   for(String phrase:new String[]{"几点","现在几点","现在时间","今天星期几","今天几号"}){
    check("ignore".equals(r.route(phrase,false,false,0,50).kind),"idle time silent: "+phrase);
    check("ignore".equals(r.route(phrase,false,true,0,50).kind),"media time silent: "+phrase);
   }
   for(String call:new String[]{"小白小白，现在几点","公子小哥，现在时间","现在几点，小白小白"}){
    Decision d=r.route(call,false,false,0,50);
    check("time".equals(d.kind)&&d.wake,"addressed time: "+call);
   }
   // KWS keyword path: CoreService.onKeyword stamps the wake window before
   // text("几点"), so the router sees an open session.
   check("time".equals(r.route("几点",true,false,0,50).kind),"kws window time");
   check("time".equals(r.route("几点",true,true,0,50).kind),"kws window time over media");
  }else if("volume_boundaries".equals(args[0])){
    for(String phrase:new String[]{"不要降低音量","别降低音量","降低音量不要","降低音量吗","降低音量了吗",
     "他说降低音量","电视里说降低音量","降低音量是什么意思","\"降低音量\"","“降低音量”","'降低音量'","「降低音量」"}){
    for(String input:new String[]{phrase,"公子小哥，"+phrase,phrase+"，公子小哥"}){
     Decision d=r.route(input,false,true,0,50);
     check(!"volume_down".equals(d.kind)&&!"volume_up".equals(d.kind),"non-command volume: "+input);
    }
   }
  }else if("fullwidth_quotes".equals(args[0])){
   for(String quotes:new String[]{"＂＂","＇＇","“”","‘’","「」","『』","\"\"","''"}) {
    for(String phrase:new String[]{"降低音量","大声一点","小声一点"}) {
     String quoted=quotes.charAt(0)+phrase+quotes.charAt(1);
     for(boolean[] state:new boolean[][]{{false,false},{true,false},{false,true}}) {
      String input="公子小哥，"+quoted;Decision d=r.route(input,state[0],state[1],0,50);
      check("ignore".equals(d.kind)&&!d.wake,"quoted control stays silent: "+input);
     }
     c.accept("公子小哥，"+quoted,c.revision(),1000,0,50);
     check(p.volume==0,"quoted control must not change volume: "+quoted);
     // After quote stripping the payload is a bare volume phrase, so the volume grammar
     // wins over the music-title path; only the naked control must stay silent.
     check("volume".startsWith(r.route("公子小哥播放"+quoted,false,false,0,50).kind.substring(0,6)),"quoted title stays a control: "+quoted);
     check("stop".equals(r.route("不要播放"+quoted,false,true,0,50).kind),"quoted title stop retained: "+quoted);
    }
   }
  }else if("quoted_title".equals(args[0])){
   for(String input:new String[]{"公子小哥播放“降低音量”","公子小哥播放\"降低音量\"","播放“降低音量”，公子小哥"}) {
    Decision d=r.route(input,false,false,0,50);
    check("volume_down".equals(d.kind)&&d.wake,"quoted volume phrase is a control: "+input);
    check(!d.text.isEmpty(),"quoted volume phrase keeps a payload: "+input);
   }
  }else if("quoted_stop".equals(args[0])){
   for(String title:new String[]{"小声一点","大声一点","降低音量"}) {
    Decision d=r.route("公子小哥播放“"+title+"”",false,false,0,50);
    check("volume_up".equals(d.kind)||"volume_down".equals(d.kind),"quoted volume title is a control: "+title);
    for(String input:new String[]{"不要播放“"+title+"”","公子小哥不要播放“"+title+"”","不要播放“"+title+"”，公子小哥"})
     check("stop".equals(r.route(input,false,true,0,50).kind),"quoted stop retained: "+input);
   }
   c.accept("公子小哥播放小星星",c.revision(),1000,0,50);c.prepared(p.token,true,1100);
   c.accept("不要播放“小声一点”",c.revision(),1200,0,50);
   check(!s.media()&&!s.paused(),"quoted negative playback actually stops owner");
  }else if("background".equals(args[0])){
   for(String text:new String[]{"故事的主角叫公子小哥","公子小哥在故事里很勇敢","故事里的公子小哥很勇敢"})
    check("ignore".equals(r.route(text,false,false,0,50).kind),"narration wakes: "+text);
  }else{
   c.accept("公子小哥播放小星星",c.revision(),1000,0,50);c.prepared(p.token,true,1100);
   c.accept("暂停",c.revision(),1200,0,50);check(s.paused()&&p.paused==1,"pause");
   c.accept("继续播放",c.revision(),1300,0,50);check(!s.paused()&&p.resumed==1,"on-device resume swallowed");
   c.accept("下一首",c.revision(),1400,0,50);check("music/two_tigers.mp3".equals(p.file),"on-device next swallowed");
   c.prepared(p.token,true,1500);c.accept("上一首",c.revision(),1600,0,50);check("music/twinkle.mp3".equals(p.file),"previous");
   c.prepared(p.token,true,1700);c.accept("大声一点",c.revision(),1800,0,50);check(p.volume==1,"volume");
   c.accept("音量增加",c.revision(),1850,0,50);check(p.volume==2,"natural volume increase");
   c.accept("增加音量",c.revision(),1875,0,50);check(p.volume==3,"inverted natural volume increase");
   c.accept("音量减少",c.revision(),1885,0,50);check(p.volume==2,"natural volume decrease");
   c.accept("降低音量",c.revision(),1895,0,50);check(p.volume==1,"inverted natural volume decrease");
   c.accept("停止",c.revision(),1900,0,50);check(!s.media(),"stop");
  }
 }
}
'''
class DeviceControlTests(unittest.TestCase):
 @classmethod
 def setUpClass(cls):
  cls.temp=tempfile.TemporaryDirectory();cls.addClassCleanup(cls.temp.cleanup);cls.out=Path(cls.temp.name)
  f=cls.out/'DeviceControlRegression.java';f.write_text(HARNESS)
  r=subprocess.run(['javac','-sourcepath', hoststubs.SOURCEPATH, '--release','8','-encoding','UTF-8','-d',str(cls.out),*[str(SRC/(n+'.java')) for n in ('Decision','LocalRouter','CoreState','CoreController','Emotion')],str(f)],capture_output=True,text=True,timeout=30)
  if r.returncode:raise AssertionError(r.stdout+r.stderr)
 def run_case(self,mode):
  p=subprocess.run(['java','-ea','-cp',str(self.out),'com.xiaobai.core.DeviceControlRegression',mode],capture_output=True,text=True,timeout=10)
  self.assertEqual(p.returncode,0,p.stdout+p.stderr)
 def test_resume_next_previous_in_media_session(self):self.run_case('controls')
 def test_narration_is_not_a_call(self):self.run_case('background')
 def test_time_wake_gate(self):self.run_case('time_wake_gate')
 def test_lower_volume_forms_and_paused_media(self):self.run_case('volume_forms')
 def test_volume_negation_quotes_and_questions(self):self.run_case('volume_boundaries')
 def test_quoted_volume_phrase_can_be_a_music_title(self):self.run_case('quoted_title')
 def test_quoted_title_negative_playback_stops_media(self):self.run_case('quoted_stop')
 def test_fullwidth_quoted_controls_have_no_side_effects(self):self.run_case('fullwidth_quotes')
if __name__=='__main__':unittest.main(verbosity=2)
