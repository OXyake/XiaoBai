package com.xiaobai.weather;

import android.content.Context;
import android.content.Intent;
import com.xiaobai.module.IWeatherEvents;
import com.xiaobai.module.IWeatherModule;
import com.xiaobai.module.WeatherContract;
import java.io.*;
import java.net.*;
import java.nio.file.*;
import java.security.cert.Certificate;
import java.util.*;
import java.util.concurrent.*;
import java.util.zip.GZIPOutputStream;
import javax.net.ssl.*;
import org.json.*;

/** Host-only fixtures; every URL open is replaced before executing transport tests. */
public final class QWeatherHarness {
    static final String HOST = "fixture.re.qweatherapi.com", KEY = "fixture-key-not-a-real-secret";
    static Path fixtures;
    static void check(boolean ok, String why) { if (!ok) throw new AssertionError(why); }
    static String file(String name) throws Exception { return new String(Files.readAllBytes(fixtures.resolve(name + ".json")), "UTF-8"); }
    static final class Clock implements WeatherEngine.Clock {
        long value = 1794292200000L; // 2026-11-10 14:30 Asia/Shanghai
        public long now() { return value; }
    }
    static final class Cache implements WeatherEngine.Cache {
        final Map<String, String> data = new HashMap<String, String>(); boolean fail; int writes;
        public String get(String k) throws IOException { if (fail) throw new IOException("fixture"); return data.get(k); }
        public void put(String k, String v) throws IOException { writes++; if (fail) throw new IOException("fixture"); data.put(k,v); }
    }
    static final class Transport implements WeatherEngine.Transport {
        String daily, hourly, geo; int calls; boolean fail, interrupt; String last; int status;
        Transport() throws Exception { daily=file("daily"); hourly=file("hourly"); geo=file("geo"); }
        public String get(String url) throws IOException {
            calls++; last=url;
            if (interrupt) Thread.currentThread().interrupt();
            if (status != 0) throw new QWeatherHttp.Failure(QWeatherHttp.statusCode(status));
            if (fail) throw new IOException("fixture private detail " + KEY);
            return url.contains("/geo/") ? geo : url.contains("/hourly/") ? hourly : daily;
        }
    }
    static JSONObject request(boolean hourly) throws Exception {
        JSONObject q = new JSONObject().put("version", 1).put("city", "上海").put("latitude",31.23171)
                .put("longitude",121.47264).put("timezone","Asia/Shanghai");
        return hourly ? q.put("kind","hourly").put("hours",2) : q.put("days",7);
    }
    static QWeatherEngine engine(Transport t, Cache c, Clock clock) {
        return new QWeatherEngine(new QWeatherConfig(HOST,KEY),t,c,clock);
    }
    static JSONObject query(QWeatherEngine e, JSONObject q) throws Exception { return new JSONObject(e.query(q.toString())); }
    static void ok(JSONObject r) throws Exception { check(r.getBoolean("ok"),r.toString()); check("QWeather".equals(r.getString("provider")),"provider"); }
    static void error(JSONObject r) throws Exception { check(!r.getBoolean("ok"),r.toString()); check(!r.toString().contains(KEY),"credential echoed"); }
    static void engineCase(String mode) throws Exception {
        Transport t = new Transport(); Cache c = new Cache(); Clock clock = new Clock();
        check(QWeatherEngine.instant("2026-11-10T14:30+08:00")==clock.value,"fixture time");
        QWeatherEngine e = engine(t,c,clock); boolean hourly = mode.startsWith("hour") || mode.equals("alias");
        JSONObject q = request(hourly), r;
        if (mode.equals("daily") || mode.equals("geo")) {
            if (mode.equals("geo")) { q.remove("latitude");q.remove("longitude");q.remove("timezone"); }
            r=query(e,q);ok(r); JSONArray days=r.getJSONArray("days");check(days.length()==7&&!r.has("hours"),"seven actual days");
            check(days.getJSONObject(0).getString("date").equals("2026-11-10"),"date");
            check(days.getJSONObject(0).getDouble("min_c")==6.69,"minimum");
            check(days.getJSONObject(0).isNull("precipitation_probability"),"no invented daily probability");
            check(days.getJSONObject(0).getDouble("day_precipitation_probability")==0,"day probability");
            check("cache".equals(query(e,q).getString("source")),"fresh cache");check(t.calls==(mode.equals("geo")?2:1),"cache avoids network");
            check(t.last.contains("/daily/31.23171/121.47264?days=7"),"lat/lon path");
        } else if (mode.equals("hourly") || mode.equals("hour_exact") || mode.equals("alias")) {
            if(mode.equals("hour_exact"))clock.value=QWeatherEngine.instant("2026-11-10T14:00+08:00");
            if(mode.equals("alias")){q.remove("kind");q.put("forecast_type","hourly");}
            r=query(e,q);ok(r);check(!r.has("days")&&"hourly".equals(r.getString("kind")),"hourly union");
            JSONArray hours=r.getJSONArray("hours");check(hours.length()==2,"two future hours");
            check(hours.getJSONObject(0).getLong("at_ms")==QWeatherEngine.instant("2026-11-10T15:00+08:00"),"exclude current hour");
            check(hours.getJSONObject(1).getLong("at_ms")-hours.getJSONObject(0).getLong("at_ms")==3600000,"continuous millis");
            check(hours.getJSONObject(0).getDouble("temp_c")==13.67,"actual fixture temperature");
        } else if (mode.equals("hour_rollover")) {
            ok(query(e,q));clock.value=QWeatherEngine.instant("2026-11-10T15:01+08:00");t.fail=true;
            r=query(e,q);ok(r);check(r.getBoolean("stale"),"marked stale");
            check(r.getJSONArray("hours").getJSONObject(0).getLong("at_ms")==QWeatherEngine.instant("2026-11-10T16:00+08:00"),"cache reselect future");
            clock.value=QWeatherEngine.instant("2026-11-10T16:01+08:00");error(query(e,q));
        } else if (mode.equals("hour_probability")) {
            JSONObject raw=new JSONObject(t.hourly); raw.getJSONArray("hours").getJSONObject(1).getJSONObject("precipitation").put("probability",.37);
            raw.getJSONArray("hours").getJSONObject(2).getJSONObject("precipitation").put("probability",JSONObject.NULL);
            t.hourly=raw.toString();r=query(e,q);ok(r);JSONArray hours=r.getJSONArray("hours");
            check(hours.getJSONObject(0).getDouble("precipitation_probability")==37,"ratio conversion");
            check(hours.getJSONObject(1).isNull("precipitation_probability"),"unknown stays null");
        } else if (mode.equals("hour_bad")) {
            for (String invalid : new String[]{"2026-11-10T15:30+08:00","2026-11-10T14:00+08:00","2026-11-10T17:00+08:00","2026-02-30T15:00+08:00","2026-11-10T15:00"}) {
                JSONObject raw=new JSONObject(file("hourly"));raw.getJSONArray("hours").getJSONObject(1).put("forecastTime",invalid);
                t.hourly=raw.toString();error(query(engine(t,new Cache(),clock),q));
            }
            for(Object invalid:new Object[]{2,-.1,"0.3",JSONObject.NULL}) {
                JSONObject raw=new JSONObject(file("hourly"));raw.getJSONArray("hours").getJSONObject(1).getJSONObject("temperature").put("value",invalid);
                if(invalid instanceof Number) raw.getJSONArray("hours").getJSONObject(1).getJSONObject("precipitation").put("probability",invalid);
                t.hourly=raw.toString();error(query(engine(t,new Cache(),clock),q));
            }
        } else if (mode.equals("bad_data")) {
            for(String type:new String[]{"unit","null","reversed","gap","empty","provider","truncated"}) {
                JSONObject raw=new JSONObject(file("daily"));JSONArray rows=raw.getJSONArray("days");JSONObject d=rows.getJSONObject(0);
                if(type.equals("unit"))d.getJSONObject("temperatureMin").put("unit","F");
                if(type.equals("null"))d.getJSONObject("temperatureMin").put("value",JSONObject.NULL);
                if(type.equals("reversed"))d.getJSONObject("temperatureMin").put("value",60);
                if(type.equals("gap"))d.put("forecastStartTime","2026-11-09T00:00+08:00");
                if(type.equals("empty"))raw.put("days",new JSONArray());
                if(type.equals("provider"))raw.put("error",new JSONObject().put("status",401));
                t.daily=type.equals("truncated")?"{":raw.toString();error(query(engine(t,new Cache(),clock),q));
            }
        } else if (mode.equals("cache")) {
            ok(query(e,q));q.put("force_refresh",true);ok(query(e,q));check(t.calls==2,"force refresh");
            t.status=429;r=query(e,q);ok(r);check(r.getBoolean("stale")&&r.getString("reason").equals("qweather_quota_exceeded"),"explicit quota/stale");
            clock.value+=WeatherContract.STALE_MS;error(query(e,q));
        } else if(mode.equals("rollback")) {
            ok(query(e,q));clock.value--;t.fail=true;error(query(e,q));
        } else if(mode.equals("corrupt_cache")) {
            c.data.put("forecast:v1:31.23171:121.47264:Asia/Shanghai",file("daily"));ok(query(e,q));check(t.calls==1,"isolated legacy cache");
            for(String k:new ArrayList<String>(c.data.keySet()))c.data.put(k,"{bad");ok(query(e,q));check(t.calls==2,"ignore corrupt cache");
        } else if(mode.equals("disk_failure")) { c.fail=true;ok(query(e,q)); }
        else if(mode.equals("range")) {
            q.put("offset",1);error(query(e,q));check(t.calls==0,"configured seven-day horizon");
            q.put("offset",0).put("days",1).put("date","2026-11-09");error(query(e,q));
        } else if(mode.equals("request")) {
            for(JSONObject invalid:new JSONObject[]{new JSONObject(q.toString()).put("kind","hourly").put("hours",2),
                    new JSONObject(q.toString()).put("days","7"),request(true).put("hours",3),request(true).put("forecast_type","daily"),
                    request(true).put("timezone",123),request(true).put("latitude",91),request(true).put("api_key",KEY)}) {
                error(query(e,invalid));
            }
            check(t.calls==0,"invalid requests do not fetch");
        } else if(mode.equals("cancel")) {
            t.interrupt=true;r=query(e,q);check(r.getString("error").equals("cancelled")&&c.writes==0,"cancel before cache commit");Thread.interrupted();
            Thread.currentThread().interrupt();r=query(e,q);Thread.interrupted();check(r.getString("error").equals("cancelled")&&t.calls==1,"early cancel");
        } else if(mode.equals("geo_bad")) {
            q.remove("latitude");q.remove("longitude");q.remove("timezone");
            t.geo="{\"code\":\"404\"}";error(query(e,q));
            t.geo=file("geo").replace("31.23171","NaN");error(query(e,q));
        } else throw new AssertionError(mode);
    }
    static void configCase(Path folder) throws Exception {
        QWeatherConfig config=QWeatherConfig.parse("{\"api_host\":\""+HOST+"\",\"api_key\":\""+KEY+"\"}");
        check(config.forecastDays()==7&&!config.toString().contains(KEY),"default/redaction");
        String[] bad={"https://"+HOST,HOST+":443",HOST+"/",HOST+".evil.test","user@"+HOST,"127.0.0.1","qweatherapi.com",HOST+"\n"};
        for(String h:bad){boolean failed=false;try{new QWeatherConfig(h,KEY);}catch(IllegalArgumentException x){failed=true;check(!x.toString().contains(KEY),"redacted");}check(failed,"host accepted: "+h);}
        for(String raw:new String[]{"{}","{","{\"api_host\":\""+HOST+"\",\"api_key\":\"x\\r\\ny\"}",
                "{\"api_host\":\""+HOST+"\",\"api_key\":\"x\",\"bearer_token\":\"y\"}",
                "{\"api_host\":\""+HOST+"\",\"api_key\":\"x\",\"forecast_days\":7.1}"}) {
            boolean failed=false;try{QWeatherConfig.parse(raw);}catch(IOException x){failed=true;}check(failed,"config accepted");
        }
        File f=folder.resolve(QWeatherConfig.FILE_NAME).toFile();
        try{QWeatherConfig.load(f);throw new AssertionError("missing");}catch(IOException x){check(x.getMessage().equals("qweather_not_configured"),"missing code");}
        Files.write(f.toPath(),("{\"api_host\":\""+HOST+"\",\"api_key\":\""+KEY+"\"}").getBytes("UTF-8"));
        check(QWeatherConfig.load(f).host().equals(HOST),"temporary config loaded");
        File link=folder.resolve("link.json").toFile();Files.createSymbolicLink(link.toPath(),f.toPath());
        try{QWeatherConfig.load(link);throw new AssertionError("symlink");}catch(IOException expected){}
    }
    static final class Connection extends HttpsURLConnection {
        byte[] bytes="{}".getBytes();int status=200;String encoding;boolean disconnected,closed;int length=-1;
        Connection(URL u){super(u);}
        public void disconnect(){disconnected=true;}public boolean usingProxy(){return false;}public void connect(){}
        public int getResponseCode(){return status;}public int getContentLength(){return length;}public String getContentEncoding(){return encoding;}
        public InputStream getInputStream(){return new ByteArrayInputStream(bytes){public void close()throws IOException{closed=true;super.close();}};}
        public String getCipherSuite(){return "fixture";}public Certificate[] getLocalCertificates(){return null;}public Certificate[] getServerCertificates(){return null;}
    }
    static final class Connections implements QWeatherHttp.Connections {
        Connection connection;int opens;
        public HttpsURLConnection open(URL u)throws IOException {opens++;if(connection==null)connection=new Connection(u);return connection;}
    }
    static byte[] gzip(byte[] bytes)throws Exception {ByteArrayOutputStream b=new ByteArrayOutputStream();GZIPOutputStream out=new GZIPOutputStream(b);out.write(bytes);out.close();return b.toByteArray();}
    static void httpCase(String mode)throws Exception {
        String good="https://"+HOST+"/weather/v1/hourly/31.23/121.47?hours=4&localTime=true&lang=zh";
        Connections cs=new Connections();QWeatherHttp h=new QWeatherHttp(new QWeatherConfig(HOST,KEY),cs);
        if(mode.equals("http_endpoints")) {
            for(String bad:new String[]{good.replace("https:","http:"),good.replace(HOST,HOST+".evil.test"),good.replace(HOST,HOST+":443"),
                    good.replace(HOST,"x@"+HOST),good+"#x",good+"&key=x",good.replace("/hourly/","/../hourly/"),good.replace("31.23","91"),
                    "https://ipwho.is/","https://"+HOST+"/other",good.replace("hours=4","hours=240")}) {
                try{h.get(bad);throw new AssertionError("accepted endpoint");}catch(IOException expected){}
            }
            check(cs.opens==0,"checked before open");
            h.get(good);check(cs.opens==1,"correct host opens");Connection c=cs.connection;
            check(KEY.equals(c.getRequestProperty("X-QW-Api-Key"))&&!good.contains(KEY),"key in header only");
            check(!c.getInstanceFollowRedirects()&&c.getConnectTimeout()==5000&&c.getReadTimeout()==6000,"network limits");
            check(c.disconnected&&c.closed,"cleanup");
            Connections bearer=new Connections();new QWeatherHttp(new QWeatherConfig(HOST,"bearer_token","fixture.jwt.token",7),bearer).get(good);
            check("Bearer fixture.jwt.token".equals(bearer.connection.getRequestProperty("Authorization")),"bearer header");
        } else if(mode.equals("http_status")) {
            for(int status:new int[]{301,302,401,402,403,404,429,500,503}) {
                cs.connection=new Connection(new URL(good));cs.connection.status=status;
                try{h.get(good);throw new AssertionError("status accepted");}catch(QWeatherHttp.Failure x){check(x.code.equals(QWeatherHttp.statusCode(status)),"status mapping");}
                check(cs.connection.disconnected,"status cleanup");
            }
        } else if(mode.equals("http_gzip")) {
            cs.connection=new Connection(new URL(good));cs.connection.bytes=gzip(file("hourly").getBytes("UTF-8"));cs.connection.encoding="gzip";
            check(new JSONObject(h.get(good)).getJSONArray("hours").length()==4,"gzip decoded");
            for(int type=0;type<3;type++) {
                cs.connection=new Connection(new URL(good));
                if(type==0){cs.connection.bytes=gzip(new byte[WeatherEngine.MAX_BODY+1]);cs.connection.encoding="gzip";}
                if(type==1)cs.connection.bytes=new byte[WeatherEngine.MAX_BODY+1];
                if(type==2){cs.connection.bytes=new byte[]{1,2,3};cs.connection.encoding="gzip";}
                try{h.get(good);throw new AssertionError("body accepted");}catch(IOException expected){}
                check(cs.connection.disconnected&&cs.connection.closed,"bad body cleanup");
            }
        } else throw new AssertionError(mode);
    }
    static final class Event extends IWeatherEvents.Stub {
        CountDownLatch done=new CountDownLatch(1);String result;
        public void onResult(String id,String raw){result=raw;done.countDown();}
    }
    static void serviceCase(Path folder)throws Exception {
        Context.files=folder.toFile();WeatherService s=new WeatherService();s.onCreate();
        try {
            IWeatherModule module=(IWeatherModule)s.onBind(new Intent(WeatherContract.ACTION));Event ev=new Event();
            check(module.query("config",request(true).toString(),ev),"missing config callback accepted");
            check(ev.done.await(2,TimeUnit.SECONDS)&&new JSONObject(ev.result).getString("error").equals("qweather_not_configured"),"configuration error");
        } finally{s.onDestroy();}
        Files.write(folder.resolve(QWeatherConfig.FILE_NAME),("{\"api_host\":\""+HOST+"\",\"api_key\":\""+KEY+"\"}").getBytes("UTF-8"));
        s=new WeatherService();s.onCreate();
        try {
            java.lang.reflect.Field field=WeatherService.class.getDeclaredField("engine");field.setAccessible(true);
            check(field.get(s) instanceof QWeatherEngine,"service wired to QWeather");
            field.set(s,engine(new Transport(),new Cache(),new Clock()));
            IWeatherModule module=(IWeatherModule)s.onBind(new Intent(WeatherContract.ACTION));Event ev=new Event();
            check(module.query("hourly",request(true).toString(),ev)&&ev.done.await(2,TimeUnit.SECONDS),"hourly worker");
            JSONObject r=new JSONObject(ev.result);ok(r);check(r.has("hours")&&!r.has("days"),"service actual hourly result");
        } finally{s.onDestroy();}
    }
    static final class Ip implements WeatherEngine.Transport {
        int calls;boolean fail;
        public String get(String url)throws IOException {
            check(url.equals("https://ipwho.is/"),"ip no auth endpoint");calls++;
            if(fail)throw new IOException("fixture");
            return "{\"success\":true,\"city\":\"Shanghai\",\"country_code\":\"CN\",\"latitude\":31.23171,\"longitude\":121.47264,\"timezone\":{\"id\":\"Asia/Shanghai\"}}";
        }
    }
    static void ipCase()throws Exception {
        Transport t=new Transport();Cache cache=new Cache();Clock clock=new Clock();Ip ip=new Ip();
        QWeatherEngine e=new QWeatherEngine(new QWeatherConfig(HOST,KEY),t,cache,clock,ip);
        JSONObject q=new JSONObject().put("version",1).put("location_mode","device_ip").put("when","未来两小时天气").put("forecast_type","hourly").put("hours",2);
        JSONObject r=query(e,q);ok(r);check(r.getJSONObject("location").getString("source").equals("ipwho.is"),"ip provenance");
        ok(query(e,q));check(ip.calls==2&&t.calls==1,"reobserve IP even on weather cache hit");
        ip.fail=true;error(query(e,q));q.put("fallback",request(true));r=query(e,q);ok(r);
        check(r.getJSONObject("location").getString("source").equals("configured_fallback")&&r.has("hours")&&!r.has("days"),"explicit hourly city fallback");
    }
    public static void main(String[] args)throws Exception {
        fixtures=Paths.get(args[1]);Path scratch=Paths.get(args[2]);
        if(args[0].equals("config"))configCase(scratch);
        else if(args[0].startsWith("http_"))httpCase(args[0]);
        else if(args[0].equals("service"))serviceCase(scratch);
        else if(args[0].equals("ip"))ipCase();
        else engineCase(args[0]);
        System.out.println("PASS "+args[0]);
    }
}
