"""Cold/warm resume via real router, CoreState and controller. No network/device."""
import pathlib as P,subprocess as S,tempfile,unittest
ROOT=P.Path(__file__).resolve().parents[1]
JAVA='''package com.xiaobai.core;
public class ResumeDispatch {
 static class Port implements CoreController.MusicPort {String query="";int queries,warm;long token; public void queryMusic(String q,long t){query=q;queries++;token=t;}public void resume(){warm++;}public void pause(){} public void play(String f,boolean m,long t){} public void volume(int n,long t){}public void volumeSet(int n,long t){}public void cancelOutput(){}public void cancelOutput(boolean k){} public void show(int f,String s){}public void motion(int f,String c,String s){}public void synthesize(String s,long t){} }
 static void check(boolean b,String s){if(!b)throw new AssertionError(s);} static void remember(CoreController c,String id)throws Exception{try{c.getClass().getDeclaredMethod("rememberNavi",String.class).invoke(c,id);}catch(NoSuchMethodException absent){}}
 static boolean restoring(CoreController c,long t)throws Exception{try{return (Boolean)c.getClass().getDeclaredMethod("restoringNavi",Long.TYPE).invoke(c,t);}catch(NoSuchMethodException no){return false;}}
 public static void main(String[] a)throws Exception{Port p=new Port();CoreState s=new CoreState();LocalRouter r=new LocalRouter();r.setNaviOnlyMusic(true);CoreController c=new CoreController(r,s,p);remember(c,"song-A");String cmd="公子小哥继续播放";
  c.accept("继续播放",c.revision(),1,0,50);check(p.queries==0,"standby must require wake");c.accept(cmd,c.revision(),5,0,50);check(p.queries==1&&"navidrome:@id/song-A".equals(p.query)&&restoring(c,p.token),"cold dispatch must resolve only saved ID, queries="+p.queries);long old=p.token;
  c.accept(cmd,c.revision(),7,0,50);check(p.queries==1,"must not restart pending lookup");c.naviTrack(old,"song-A");c.musicResult(old,true,"ok",104);check(c.prepared(old,true,8),"start");c.accept("暂停播放",c.revision(),10,0,50);c.accept(cmd,c.revision(),11,0,50);check(p.queries==1&&p.warm==1,"warm resume must not re-query");
  c.stop(18);check(!restoring(c,old),"stale restore");remember(c,"bad&id=x");c.accept(cmd,c.revision(),22,0,50);check(p.queries==1,"invalid id must not query");remember(c,"");c.accept(cmd,c.revision(),25,0,50);check(p.queries==1,"no mark must not query");c.accept("公子小哥播放晴天",c.revision(),30,0,50);check(!restoring(c,p.token),"named playback is not a restore");System.out.println("PASS cold/warm/stale/invalid/empty/standby");}}
'''
class ResumeTest(unittest.TestCase):
 def test_controller(self):
  with tempfile.TemporaryDirectory() as path:
   d=P.Path(path); (d/'ResumeDispatch.java').write_text(JAVA);(d/'Log.java').write_text('package android.util;public class Log{public static int i(String t,String s){return 0;}}');(d/'SystemClock.java').write_text('package android.os;public class SystemClock{public static long elapsedRealtime(){return 1000;}}'); src=ROOT/'src/com/xiaobai/core'; S.run(['javac','--release','8','-Xlint:-options','-encoding','UTF-8','-d',str(d),*map(str,d.glob('*.java')),*[str(src/(nm+'.java')) for nm in ('CoreController','CoreState','LocalRouter','Decision','Emotion')]],check=True);v=S.run(['java','-cp',str(d),'com.xiaobai.core.ResumeDispatch'],capture_output=True,text=True);self.assertEqual(v.returncode,0,v.stdout+v.stderr)
if __name__=='__main__':unittest.main()
