import com.xiaobai.core.*;
import com.xiaobai.module.*;
import com.xiaobai.weather.*;
import android.os.*;
import android.content.*;
import android.content.pm.*;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;
import org.json.*;

public final class BoundaryHarness {
    static void check(boolean ok,String why){if(!ok)throw new AssertionError(why);}
    static final class Listener implements WeatherClient.Listener {
        List<String> events=new ArrayList<String>();
        public void connected(){events.add("connected");}public void unavailable(String reason){events.add(reason);}
        public void result(long g,JSONObject r){events.add("result:"+g);}public void failed(long g,String r){events.add("failed:"+g+":"+r);}
    }
    static final class Remote extends IWeatherModule.Stub {
        List<String> ids=new ArrayList<String>();List<IWeatherEvents> callbacks=new ArrayList<IWeatherEvents>();int cancels;
        public int protocolVersion(){return 1;}public boolean query(String id,String raw,IWeatherEvents cb){ids.add(id);callbacks.add(cb);return true;}
        public void cancel(String id){cancels++;}
        void reply(int n,String raw)throws Exception{callbacks.get(n).onResult(ids.get(n),raw);Handler.drain();}
    }
    static ResolveInfo provider(String name){ResolveInfo r=new ResolveInfo();r.serviceInfo=new ServiceInfo();r.serviceInfo.name="Provider";r.serviceInfo.packageName=name;r.serviceInfo.permission=WeatherContract.PERMISSION;r.serviceInfo.metaData.putInt(WeatherContract.META_VERSION,1);return r;}
    static JSONObject request()throws Exception{return WeatherClient.request("上海",31.23,121.47,"Asia/Shanghai","明天天气",1794182400000L,false);}
    static String error(){return WeatherEngine.error("test_error");}
    static void client(String mode)throws Exception {
        Context context=new Context();Listener l=new Listener();WeatherClient c=new WeatherClient(context,new Handler(Looper.getMainLooper()),l);
        if(mode.equals("discovery")) {
            check(!c.connect()&&l.events.contains("provider_missing"),"missing provider");
            context.pm.matches.add(provider("bad"));check(!c.connect(),"wrong signature");
            context.pm.matches.add(provider("one"));context.pm.matches.add(provider("two"));check(!c.connect()&&l.events.contains("provider_ambiguous"),"ambiguity");
            context.pm.matches.remove(2);check(c.connect(),"valid provider");c.close();check(context.unbinds==1,"unbind pending");return;
        }
        context.pm.matches.add(provider("one"));check(c.connect(),"bind");Remote r=new Remote();context.connection.onServiceConnected(null,r);check(c.ready(),"ready");
        if(mode.equals("replace")) {
            c.query(request(),1);c.query(request(),2);check(r.cancels==1,"replace cancel");
            r.reply(0,error());check(!l.events.contains("result:1"),"stale generation");r.reply(1,error());check(l.events.contains("result:2"),"new result");
            c.query(request(),3);c.close();r.reply(2,error());check(!l.events.contains("result:3"),"closed callback");
        } else if(mode.equals("disconnect")) {
            c.query(request(),1);ServiceConnection old=context.connection;old.onServiceDisconnected(null);
            check(l.events.contains("failed:1:provider_died")&&!c.ready(),"disconnect completes pending");
            check(c.connect(),"reconnect");old.onServiceConnected(null,r);check(!c.ready(),"old connection ignored");
            context.connection.onServiceConnected(null,new Remote());check(c.ready(),"new connection");
        } else if(mode.equals("timeouts")) {
            c.query(request(),1);Handler.expire();check(l.events.contains("failed:1:timeout")&&r.cancels==1,"request deadline");
            c.close();c=new WeatherClient(context,new Handler(Looper.getMainLooper()),l);c.connect();Handler.expire();check(l.events.contains("bind_timeout"),"bind deadline");
        } else if(mode.equals("thread")) {
            final WeatherClient client=c;final boolean[] raised={false};Thread t=new Thread(new Runnable(){public void run(){try{client.cancel();}catch(IllegalStateException e){raised[0]=true;}}});t.start();t.join();check(raised[0],"single main owner");
        } else if(mode.equals("malformed")) {
            c.query(request(),1);r.reply(0,"{broken");check(l.events.contains("failed:1:invalid_result"),"JSON validation");
            c.query(request(),2);r.callbacks.get(1).onResult("wrong_id",error());Handler.drain();check(!l.events.contains("result:2"),"correlation id");
            r.reply(1,"{\"version\":2,\"ok\":false,\"error\":\"test\"}");check(l.events.contains("failed:2:invalid_result"),"version mismatch");
        }
        c.close();
    }
    static final class BlockingTransport implements WeatherEngine.Transport {
        CountDownLatch entered=new CountDownLatch(1), release=new CountDownLatch(1);
        public String get(String u)throws IOException {
            entered.countDown();try{release.await(5,TimeUnit.SECONDS);}catch(InterruptedException e){Thread.currentThread().interrupt();}
            throw new IOException("test_network_error");
        }
    }
    static final class Cache implements WeatherEngine.Cache {public String get(String k){return null;}public void put(String k,String v){}}
    static final class Event extends IWeatherEvents.Stub {volatile int calls;String result;public void onResult(String id,String raw){calls++;result=raw;}}
    static void service(String mode,String folder)throws Exception {
        Context.files=new File(folder);WeatherService service=new WeatherService();service.onCreate();BlockingTransport transport=new BlockingTransport();
        java.lang.reflect.Field engine=WeatherService.class.getDeclaredField("engine");engine.setAccessible(true);
        engine.set(service,new WeatherEngine(transport,new Cache(),new WeatherEngine.Clock(){public long now(){return 1794182400000L;}}));
        check(service.onBind(new Intent("wrong"))==null,"action boundary");IWeatherModule remote=(IWeatherModule)service.onBind(new Intent(WeatherContract.ACTION));
        Event event=new Event();String q=request().toString();
        try {
            if(mode.equals("service_security")) {
                Binder.uid=999;boolean raised=false;try{remote.query("a",q,event);}catch(SecurityException e){raised=true;}check(raised,"signature");Binder.uid=100;
                service.denied=true;raised=false;try{remote.protocolVersion();}catch(SecurityException e){raised=true;}check(raised,"permission");service.denied=false;
                check(!remote.query("bad/id",q,event)&&!remote.query("a","{}",event),"invalid payload");return;
            }
            check(remote.query("first",q,event),"accepted async");check(transport.entered.await(2,TimeUnit.SECONDS),"network worker entered");
            if(mode.equals("service_cancel")) {
                Binder.uid=101;remote.cancel("first");check(event.death!=null,"uid isolation");Binder.uid=100;
                remote.cancel("first");check(event.death==null,"cancel unlinks death");
            } else if(mode.equals("service_death")) {event.death.binderDied();check(event.death==null,"dead client cleanup");}
            else if(mode.equals("service_timeout")) {Handler.expire();check(event.calls==1&&event.result.contains("timeout"),"timeout one result");}
            else if(mode.equals("service_bound")) {
                check(!remote.query("first",q,new Event()),"duplicate request");
                for(int i=0;i<7;i++)check(remote.query("q"+i,q,new Event()),"bounded accept");
                check(!remote.query("overflow",q,new Event()),"queue cap");service.onDestroy();
            }
            transport.release.countDown();Thread.sleep(100);
            check(event.calls==(mode.equals("service_timeout")?1:0),"late completion ignored");
        } finally {transport.release.countDown();Binder.uid=100;service.onDestroy();}
    }
    static void dateRequest(String mode)throws Exception {
        String text; int offset=0, days=1; String date=null, error=null;
        if(mode.equals("date_next_week")){text="下周天气";offset=7;days=7;}
        else if(mode.equals("date_rolling_week")){text="未来一周天气";days=7;}
        else if(mode.equals("date_interval")){text="明天到后天天气";offset=1;days=2;}
        else if(mode.equals("date_absolute_interval")){text="2026-11-10至2026-11-12天气";offset=1;days=3;date="2026-11-10";}
        else if(mode.equals("date_range_error")){text="未来二十一天天气";error="date_out_of_range";}
        else if(mode.equals("date_unsupported")){text="下个月天气";error="unsupported_date";}
        else if(mode.equals("date_ambiguous")){text="明天和后天天气";error="ambiguous_date";}
        else throw new AssertionError("unknown date scenario "+mode);
        try {
            JSONObject q=WeatherClient.request("上海",31.23,121.47,"Asia/Shanghai",text,1794182400000L,false);
            check(error==null,"invalid date produced request: "+text);
            check(q.getInt("offset")==offset&&q.getInt("days")==days,"request date range: "+q);
            check(date==null?!q.has("date"):date.equals(q.getString("date")),"absolute/relative date contract");
            check(q.getString("city").equals("上海")&&q.getString("timezone").equals("Asia/Shanghai"),"location preserved");
        } catch(IllegalArgumentException e) {
            check(error!=null&&error.equals(e.getMessage()),"date error: "+e.getMessage());
        }
    }
    public static void main(String[] args)throws Exception {
        if(args[0].startsWith("date_"))dateRequest(args[0]);
        else if(args[0].startsWith("service_"))service(args[0],args[1]);else client(args[0]);
        System.out.println("PASS "+args[0]);
    }
}
