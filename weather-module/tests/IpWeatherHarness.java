import com.xiaobai.weather.*;
import com.xiaobai.module.*;
import org.json.*;
import java.io.*;
import java.util.*;

/** Synthetic coordinates/data; executes the real engine with clock/HTTP doubles. */
public final class IpWeatherHarness {
    static void check(boolean v, String why) { if (!v) throw new AssertionError(why); }
    static final class Clock implements WeatherEngine.Clock {
        long value = 1794182400000L;
        public long now() { return value; }
    }
    static final class Memory implements WeatherEngine.Cache {
        Map<String,String> entries = new HashMap<String,String>();
        public String get(String k) { return entries.get(k); }
        public void put(String k, String v) { entries.put(k, v); }
    }
    static JSONObject ip() throws Exception {
        return new JSONObject().put("success", true).put("ip", "198.51.100.42")
            .put("city", "上海").put("country_code", "CN").put("latitude", 31.23)
            .put("longitude", 121.47).put("timezone", new JSONObject().put("id", "Asia/Shanghai"));
    }
    static final class Transport implements WeatherEngine.Transport {
        Clock clock; JSONObject geo; int ipCalls, forecasts; boolean ipFail, forecastFail, cancelIp, cancelForecast;
        boolean malformedForecast; long delay;
        Transport(Clock c) throws Exception { clock=c; geo=ip(); }
        public String get(String url) throws IOException {
            try {
                if (url.equals("https://ipwho.is/")) {
                    ipCalls++; if (ipFail) throw new IOException("fixture_ip_down");
                    clock.value+=delay;
                    if (cancelIp) Thread.currentThread().interrupt();
                    return geo.toString();
                }
                check(url.startsWith("https://api.open-meteo.com/v1/forecast?"), "no extra service or host proxy");
                forecasts++; if(forecastFail) throw new IOException("fixture_weather_down");
                if(cancelForecast) Thread.currentThread().interrupt();
                String zone=geo.getJSONObject("timezone").getString("id");
                JSONObject f=WeatherHarness.forecast(WeatherDates.today(clock.now(),zone)).put("timezone",zone);
                if(malformedForecast)f.getJSONObject("daily").getJSONArray("time").put(0,"2000-01-01");
                return f.toString();
            } catch(JSONException e) { throw new IOException(e); }
            catch(Exception e) { if(e instanceof IOException)throw (IOException)e;throw new IOException(e); }
        }
    }
    static JSONObject request(String when) throws Exception {
        return new JSONObject().put("version",1).put("location_mode","device_ip").put("when",when);
    }
    static JSONObject query(WeatherEngine e, JSONObject q) throws Exception { return new JSONObject(e.query(q.toString())); }
    static void valid(JSONObject r, int n, String date) throws Exception {
        check(r.getBoolean("ok"),"query successful: "+r);
        check(r.getJSONArray("days").length()==n,"complete range");
        check(r.getJSONArray("days").getJSONObject(0).getString("date").equals(date),"destination date");
        JSONObject l=r.getJSONObject("location");
        check(l.getString("source").equals("ipwho.is")&&l.getString("method").equals("egress_ip"),"provenance");
        check(l.getString("source_url").equals("https://ipwho.is/"),"source URL");
        check(l.getString("accuracy").equals("city_approximate"),"not GPS");
        check(l.getLong("fetched_at_ms")>0&&l.getLong("expires_at_ms")>l.getLong("fetched_at_ms"),"location timestamps");
        check(!l.has("ip"),"raw egress IP not retained");
        check(r.getString("speech").startsWith("按当前网络出口估算城市，"),"spoken approximation");
    }
    public static void main(String[] args) throws Exception {
        String mode=args[0]; Clock clock=new Clock(); Memory cache=new Memory(); Transport t=new Transport(clock);
        WeatherEngine e=new WeatherEngine(t,cache,clock); JSONObject q=request("今天天气");
        if(mode.equals("configured-fallback") || mode.equals("fallback-cancel")) {
            JSONObject fixed=new JSONObject().put("version",1).put("city","上海").put("latitude",31.23)
                .put("longitude",121.47).put("timezone","Asia/Shanghai").put("days",7);
            q.put("fallback",fixed);t.ipFail=true;
            if(mode.equals("fallback-cancel"))Thread.currentThread().interrupt();
            JSONObject r=query(e,q);Thread.interrupted();
            if(mode.equals("fallback-cancel"))check(!r.getBoolean("ok")&&t.forecasts==0,"cancel no fallback IO");
            else check(r.getBoolean("ok")&&r.getJSONArray("days").length()==7
                &&r.getJSONObject("location").getString("source").equals("configured_fallback")
                &&r.getString("speech").startsWith("网络定位暂未成功"),"configured fallback labelled");
        } else if(mode.equals("today")) {
            JSONObject r=query(e,q);valid(r,1,"2026-11-09");check(t.ipCalls==1&&t.forecasts==1,"closed loop");
            check(cache.entries.containsKey("location:device-ip:v1"),"sourced location variable retained privately");
        } else if(mode.equals("seven"))valid(query(e,request("未来七天天气")),7,"2026-11-09");
        else if(mode.equals("tomorrow"))valid(query(e,request("明天起未来三天天气")),3,"2026-11-10");
        else if(mode.equals("timezone")) {
            t.geo.getJSONObject("timezone").put("id","America/Los_Angeles");
            t.geo.put("city","Los Angeles").put("latitude",34.05).put("longitude",-118.24);
            valid(query(e,request("周一天气")),1,"2026-11-09");
            valid(query(e,q),1,"2026-11-08");
        } else if(mode.equals("midnight")) {
            clock.value=1794239999000L; t.delay=2000; // crosses midnight in Shanghai
            valid(query(e,q),1,"2026-11-10");
        } else if(mode.equals("cache")) {
            query(e,q); clock.value+=1000;JSONObject r=query(e,q);valid(r,1,"2026-11-09");
            check(t.ipCalls==2&&t.forecasts==1&&r.getString("source").equals("cache"),"IP re-observed; forecast cache reused");
            check(r.getJSONObject("location").getLong("fetched_at_ms")==clock.now(),"location timestamp independent");
            check(r.getLong("fetched_at_ms")==clock.now()-1000,"forecast timestamp preserved");
        } else if(mode.equals("switch")) {
            query(e,q);t.geo.put("city","杭州").put("latitude",30.27).put("longitude",120.15);
            JSONObject r=query(e,q);valid(r,1,"2026-11-09");
            check(t.forecasts==2&&r.getJSONObject("location").getString("city").equals("杭州"),"network relocation not old city cache");
        } else if(mode.equals("ip-failure")) {
            query(e,q);t.ipFail=true;JSONObject r=query(e,q);
            check(!r.getBoolean("ok")&&t.forecasts==1&&!r.has("days"),"last location never assumed current");
        } else if(mode.equals("forecast-failure")) {
            t.forecastFail=true;JSONObject r=query(e,q);check(!r.getBoolean("ok")&&r.has("location")&&!r.has("days"),"location success remains visible; forecast fails");
        } else if(mode.equals("stale")) {
            query(e,q);clock.value+=WeatherContract.FRESH_MS;t.forecastFail=true;
            JSONObject r=query(e,q);valid(r,1,"2026-11-09");check(r.getBoolean("stale"),"weather stale labelled");
            clock.value+=WeatherContract.STALE_MS;check(!query(e,q).getBoolean("ok"),"24h expires");
        } else if(mode.equals("rollback")) {
            query(e,q);clock.value--;t.forecastFail=true;check(!query(e,q).getBoolean("ok"),"future forecast rejected");
        } else if(mode.equals("bad-ip")) {
            for(String field:new String[]{"city","latitude","longitude","timezone","country_code","success"}) {
                t.geo=ip(); t.geo.put(field,JSONObject.NULL);
                check(!query(e,q).getBoolean("ok"),"missing field "+field);
            }
            t.geo=ip().put("success",false);check(!query(e,q).getBoolean("ok"),"provider failure");
            t.geo=ip().put("latitude","31.23");check(!query(e,q).getBoolean("ok"),"strict numeric type");
            t.geo=ip().put("longitude",181);check(!query(e,q).getBoolean("ok"),"coordinate bound");
            t.geo=ip().put("city","...");check(!query(e,q).getBoolean("ok"),"non-letter city");
            t.geo=ip();t.geo.getJSONObject("timezone").put("id","Bogus/Zone");check(!query(e,q).getBoolean("ok"),"unknown timezone");
            check(t.forecasts==0,"bad geo never queries weather");
        } else if(mode.equals("bad-request")) {
            for(String field:new String[]{"city","latitude","ip","timezone","offset","days","date","url"}) {
                JSONObject bad=request("今天").put(field,field.equals("city")?"上海":1);
                check(!query(e,bad).getBoolean("ok"),"exclusive auto input "+field);
            }
            check(!query(e,request("今天").put("when",true)).getBoolean("ok"),"typed date text");
            check(!query(e,request("今天").put("location_mode","host_ip")).getBoolean("ok"),"mode allowlist");
            check(t.ipCalls==0&&t.forecasts==0,"shape errors before network");
        } else if(mode.equals("bad-date")) {
            for(String when:new String[]{"未来八天","昨天","下个月","明天和后天"})
                check(!query(e,request(when)).getBoolean("ok"),"date error "+when);
            check(t.forecasts==0,"bad range never requests forecast");
        } else if(mode.equals("force")) {
            query(e,q);query(e,q.put("force_refresh",true));check(t.ipCalls==2&&t.forecasts==2,"force both stages");
        } else if(mode.equals("cancel-before")) {
            Thread.currentThread().interrupt();JSONObject r=query(e,q);Thread.interrupted();
            check(!r.getBoolean("ok")&&t.ipCalls==0&&cache.entries.isEmpty(),"cancel before I/O");
        } else if(mode.equals("cancel-ip")) {
            t.cancelIp=true;JSONObject r=query(e,q);Thread.interrupted();
            check(!r.getBoolean("ok")&&t.forecasts==0&&cache.entries.isEmpty(),"cancel after IP before publication");
        } else if(mode.equals("cancel-forecast")) {
            t.cancelForecast=true;JSONObject r=query(e,q);Thread.interrupted();
            check(!r.getBoolean("ok")&&!r.has("days"),"cancel after weather");
            for(String k:cache.entries.keySet())check(!k.startsWith("forecast:"),"cancel no weather write");
        } else if(mode.equals("malformed-forecast")) {
            t.malformedForecast=true;check(!query(e,q).getBoolean("ok"),"date coverage checked");
        } else if(mode.equals("endpoint")) {
            for(String url:new String[]{"http://ipwho.is/","https://ipwho.is/8.8.8.8","https://ipwho.is/?ip=8.8.8.8","https://ipwho.is/#x","https://x@ipwho.is/","https://ipwho.is:443/","https://ipwho.is.evil/"}) {
                boolean invalid=false;try{new WeatherHttp().get(url);}catch(IOException ex){invalid=ex.getMessage().equals("endpoint_invalid");}
                check(invalid,"reject endpoint before I/O: "+url);
            }
        } else throw new AssertionError(mode);
        System.out.println("PASS "+mode);
    }
}
