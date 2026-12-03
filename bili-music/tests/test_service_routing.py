"""Exercise actual BiliMusicService Binder/Intent paths with offline sources."""
from pathlib import Path
import os
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[2]
STUBS = {
    'android/os/IBinder.java': 'package android.os; public interface IBinder {}',
    'android/os/Binder.java': 'package android.os; public class Binder implements IBinder {}',
    'android/os/RemoteException.java': 'package android.os; public class RemoteException extends Exception {}',
    'android/os/Looper.java': 'package android.os; public class Looper { public static Looper getMainLooper(){return new Looper();} }',
    'android/os/Handler.java': 'package android.os; public class Handler { public Handler(Looper l){} public boolean post(Runnable r){r.run();return true;} }',
    'android/util/Log.java': 'package android.util; public class Log { public static int i(String t,String s){return 0;} public static int d(String t,String s){return 0;} public static int e(String t,String s){return 0;} }',
    'android/content/Intent.java': '''package android.content;
public class Intent {
    private final String action; private final java.util.Map<String,Object> extras=new java.util.HashMap<String,Object>();
    public Intent(String a){action=a;} public String getAction(){return action;}
    public Intent putExtra(String k,Object v){extras.put(k,v);return this;}
    public String getStringExtra(String k){return (String)extras.get(k);}
    public int getIntExtra(String k,int d){return extras.containsKey(k)?((Number)extras.get(k)).intValue():d;}
    public long getLongExtra(String k,long d){return extras.containsKey(k)?((Number)extras.get(k)).longValue():d;}
}''',
    'android/app/Service.java': '''package android.app;
public class Service {
    public static final int START_NOT_STICKY=2;
    public void onCreate(){} public void onDestroy(){}
    public int onStartCommand(android.content.Intent i,int f,int id){return 0;}
    public android.os.IBinder onBind(android.content.Intent i){return null;}
}''',
    'com/xiaobai/module/IMusicModule.java': '''package com.xiaobai.module;
public interface IMusicModule {
    int protocolVersion(); boolean query(String id,String keyword,int limit,IMusicEvents events); void cancel(String id);
    abstract class Stub extends android.os.Binder implements IMusicModule {}
}''',
    'com/xiaobai/module/IMusicEvents.java': '''package com.xiaobai.module;
public interface IMusicEvents { void onResult(String id,String json) throws android.os.RemoteException;
    abstract class Stub extends android.os.Binder implements IMusicEvents {}
}''',
}
HARNESS = r'''
import android.content.Intent;
import com.xiaobai.bilimusic.*;
import com.xiaobai.module.IMusicModule;
import com.xiaobai.module.IMusicEvents;
import com.xiaobai.core.*;
import java.lang.reflect.Field;
import java.util.*;
import java.util.concurrent.*;
import org.json.JSONObject;

public class ServiceRoutingHarness {
    static void check(boolean ok,String why){if(!ok)throw new AssertionError(why);}
    static void set(Object o,String n,Object v)throws Exception{Field f=o.getClass().getDeclaredField(n);f.setAccessible(true);f.set(o,v);}
    static final class Source implements IMusicSource {
        final String id; volatile int calls; volatile String keyword; volatile boolean empty;
        final CountDownLatch called=new CountDownLatch(1);
        Source(String id){this.id=id;}
        public String getSourceId(){return id;} public String getSourceName(){return id;}
        public boolean isAvailable(){return true;}
        public List<BiliTrack> search(String k,int limit){
            calls++;keyword=k;called.countDown();
            if(empty)return Collections.emptyList();
            String url=id.equals("local")?"file:///fixture/story.mp3":"https://example.test/"+id+".mp3";
            return Collections.singletonList(new BiliTrack("",0,0,0,k,"fixture",1,"",url,"","","","",0,id));
        }
        public BiliTrack resolve(BiliTrack t){return t;}
    }
    static final class Events extends IMusicEvents.Stub {
        final CountDownLatch done=new CountDownLatch(1); volatile String raw,id;
        public void onResult(String id,String raw){this.id=id;this.raw=raw;done.countDown();}
        JSONObject result()throws Exception{check(done.await(3,TimeUnit.SECONDS),"no Binder result");return new JSONObject(raw);}
    }
    public static void main(String[] args)throws Exception{
        Source local=new Source("local"),bili=new Source("bilibili"),navi=new Source("navidrome"),net=new Source("netease");
        BiliStreamProxy proxy=new BiliStreamProxy(0);proxy.start();
        BiliMusicService service=new BiliMusicService();
        try{
            set(service,"router",new MusicSourceRouter(new MusicConfig(),proxy,Arrays.<IMusicSource>asList(local,bili,navi,net)));
            set(service,"interaction",new BiliMusicInteraction());
            IMusicModule binder=(IMusicModule)service.onBind(new Intent(BiliMusicContract.ACTION));
            check(binder!=null&&binder.protocolVersion()==1,"Binder contract");
            if(args[0].equals("binder")){
                String[][] cases={{"讲个在线儿童故事","bilibili","儿童故事"},
                    {"用Navi搜晴天","navidrome","晴天"},{"B站放晴天","bilibili","晴天"},
                    {"网易云播放晴天","netease","晴天"},
                    {"用Navi讲小红帽故事","navidrome","小红帽 儿童故事"}};
                int i=0;
                for(String[] c:cases){
                    Decision d=new LocalRouter().route("公子小哥，"+c[0],false,false,0,50);
                    check(d.kind.endsWith("_query"),"core query "+c[0]);
                    Events e=new Events();String id="request-"+(i++);
                    check(binder.query(id,d.text,5,e),"request rejected");
                    JSONObject result=e.result();check(result.getBoolean("ok")&&id.equals(e.id),"callback identity/success");
                    JSONObject track=result.getJSONObject("track");
                    check(c[1].equals(track.getString("source")),"selected source lost");
                    check(c[2].equals(track.getString("title")),"keyword contaminated");
                    String url=track.getString("playable_url");
                    if(c[1].equals("bilibili"))check(url.startsWith("http://127.0.0.1:"+proxy.getPort()),"Bili must use proxy");
                    else check(url.equals(track.getString("stream_url")),"Navi/NetEase must use direct stream");
                }
                check(local.calls==0,"local intercepted online query");
                navi.empty=true;int other=bili.calls+net.calls;
                Events e=new Events();binder.query("empty","navidrome:missing",5,e);
                check(!e.result().getBoolean("ok"),"empty source false success");
                check(other==bili.calls+net.calls,"explicit source fell back");
            } else if(args[0].equals("intent")){
                Intent request=new Intent(BiliMusicContract.ACTION)
                    .putExtra(BiliMusicContract.KEY_OP,BiliMusicContract.OP_SEARCH_SOURCE)
                    .putExtra(BiliMusicContract.KEY_SOURCE,"Navi")
                    .putExtra(BiliMusicContract.KEY_KEYWORD,"晴天");
                service.onStartCommand(request,0,1);
                check(navi.called.await(3,TimeUnit.SECONDS),"OP_SEARCH_SOURCE not executed");
                check("晴天".equals(navi.keyword)&&local.calls==0&&bili.calls==0&&net.calls==0,"Intent wrong source");
            } else throw new AssertionError(args[0]);
        }finally{service.onDestroy();proxy.stop();}
        System.out.println("PASS "+args[0]);
    }
}
'''

class ServiceRoutingTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.tmp = tempfile.TemporaryDirectory(prefix='music-service-routing-')
        cls.addClassCleanup(cls.tmp.cleanup)
        work = Path(cls.tmp.name)
        sources = []
        for name, body in STUBS.items():
            f = work / name
            f.parent.mkdir(parents=True, exist_ok=True)
            f.write_text(body)
            sources.append(f)
        harness = work / 'ServiceRoutingHarness.java'
        harness.write_text(HARNESS)
        bili = ROOT / 'bili-music'
        sources += [p for p in (bili / 'src').rglob('*.java') if p.name not in ('IMusicModule.java', 'IMusicEvents.java')]
        sources += [ROOT / 'offline-core/src/com/xiaobai/core' / n for n in ('LocalRouter.java', 'Decision.java')]
        jars = sorted((bili / 'libs').glob('*.jar')) + [bili / 'tests/lib/android-json-0.0.20131108.vaadin1.jar']
        cls.cp = os.pathsep.join(map(str, [work] + jars))
        p = subprocess.run(['javac', '--release', '8', '-encoding', 'UTF-8', '-cp', cls.cp, '-d', str(work), *map(str, sources), str(harness)], capture_output=True, text=True, timeout=40)
        if p.returncode:
            raise AssertionError(p.stdout + p.stderr)

    def scenario(self, name):
        p = subprocess.run(['java', '-cp', self.cp, 'ServiceRoutingHarness', name], capture_output=True, text=True, timeout=10)
        self.assertEqual(0, p.returncode, p.stdout + p.stderr)
        self.assertIn('PASS ' + name, p.stdout)

    def test_binder_source_story_and_stream_routing(self):
        self.scenario('binder')

    def test_source_specified_intent_is_handled(self):
        self.scenario('intent')
