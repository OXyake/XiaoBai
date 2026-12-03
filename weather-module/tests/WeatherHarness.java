import com.xiaobai.weather.*;
import com.xiaobai.module.*;
import org.json.*;
import java.io.*;
import java.util.*;

/** Executes production engine against real JSON and private disk, using only injected I/O/clock. */
public final class WeatherHarness {
    static void check(boolean value, String why) { if (!value) throw new AssertionError(why); }
    static final class Clock implements WeatherEngine.Clock {
        long value = 1794182400000L; // 2026-11-09 08:00 Asia/Shanghai
        public long now() { return value; }
    }
    static final class Memory implements WeatherEngine.Cache {
        Map<String,String> values = new HashMap<String,String>();
        public String get(String key) { return values.get(key); }
        public void put(String key, String raw) { values.put(key, raw); }
    }
    static JSONObject forecast(String first) throws Exception {
        JSONObject daily = new JSONObject();
        JSONArray dates = new JSONArray(), codes = new JSONArray(), min = new JSONArray(), max = new JSONArray(), rain = new JSONArray();
        for (int i = 0; i < 16; i++) {
            dates.put(WeatherDates.plus(first, i)); codes.put(i == 1 ? 61 : 0); min.put(10 + i); max.put(20 + i); rain.put(i * 5);
        }
        daily.put("time", dates).put("weather_code", codes).put("temperature_2m_min", min).put("temperature_2m_max", max).put("precipitation_probability_max", rain);
        return new JSONObject().put("timezone", "Asia/Shanghai").put("daily", daily).put("daily_units", new JSONObject()
                .put("temperature_2m_min", "°C").put("temperature_2m_max", "°C").put("precipitation_probability_max", "%"));
    }
    static final class Transport implements WeatherEngine.Transport {
        int calls, geo; boolean fail; JSONObject response;
        Transport(String first) throws Exception { response = forecast(first); }
        public String get(String url) throws IOException {
            calls++; if (fail) throw new IOException("network_down");
            if (url.contains("geocoding-api")) {
                geo++; return "{\"results\":[{\"name\":\"上海\",\"latitude\":31.23,\"longitude\":121.47,\"timezone\":\"Asia/Shanghai\"}]}";
            }
            check(url.contains("forecast_days=16") && url.contains("precipitation_probability_max"), "complete forecast request");
            return response.toString();
        }
    }
    static JSONObject request() throws Exception {
        return new JSONObject().put("version", 1).put("city", "上海").put("latitude", 31.23).put("longitude", 121.47)
                .put("timezone", "Asia/Shanghai").put("offset", 0).put("days", 3);
    }
    static JSONObject query(WeatherEngine engine, JSONObject request) throws Exception { return new JSONObject(engine.query(request.toString())); }
    static void dates(String mode) throws Exception {
        long monday = 1794182400000L;
        if (mode.equals("relative")) {
            String[] text = {"今天", "明天天气", "后天天气", "大后天天气", "明天起未来三天", "未来七天", "周五", "下周一"};
            int[] offsets = {0,1,2,3,1,0,4,7}, days = {1,1,1,1,3,7,1,1};
            for (int i=0;i<text.length;i++) { WeatherDates.Range r=WeatherDates.parse(text[i],"Asia/Shanghai",monday); check(r.offset==offsets[i]&&r.days==days[i],text[i]); }
        } else if (mode.equals("calendar")) {
            check("2024-02-29".equals(WeatherDates.plus("2024-02-28",1)),"leap day");
            check("2027-01-01".equals(WeatherDates.plus("2026-12-31",1)),"year rollover");
            check("2026-11-08".equals(WeatherDates.today(monday,"America/Los_Angeles")),"destination date");
            check("2026-03-09".equals(WeatherDates.plus("2026-03-08",1)),"DST date");
            check(WeatherDates.parse("周末", "Asia/Shanghai", monday).days==2,"weekend");
            check(WeatherDates.parse("周末", "Asia/Shanghai", monday+6*86400000L).days==1,"Sunday");
        } else if (mode.equals("date_invalid")) {
            for(String text:new String[]{"昨天","未来八天","2026-02-30","2026-11-01","2026-12-01"}) {
                boolean failed=false; try{WeatherDates.parse(text,"Asia/Shanghai",monday);}catch(IllegalArgumentException e){failed=true;}
                check(failed,text);
            }
            boolean failed=false;try{WeatherDates.zone("Bogus/Zone");}catch(IllegalArgumentException e){failed=true;}check(failed,"timezone");
        }
    }
    public static void main(String[] args) throws Exception {
        String mode=args[0];
        if (mode.equals("live")) {
            WeatherEngine e = new WeatherEngine(new WeatherHttp(), new WeatherCache(new File(args[1])), new WeatherEngine.Clock(){ public long now(){return System.currentTimeMillis();} });
            JSONObject q=request().put("days",7);
            JSONObject r=query(e,q); System.out.println(r.toString());check(r.getBoolean("ok")&&r.getJSONArray("days").length()==7,"live forecast");
            JSONObject cached=query(e,q);System.out.println(cached.toString());check("cache".equals(cached.getString("source")),"live cache hit");
            System.out.println("PASS live");return;
        }
        if(mode.equals("relative")||mode.equals("calendar")||mode.equals("date_invalid")){dates(mode);System.out.println("PASS "+mode);return;}
        Clock clock=new Clock();Transport transport=new Transport(WeatherDates.today(clock.now(),"Asia/Shanghai"));Memory cache=new Memory();
        WeatherEngine engine=new WeatherEngine(transport,cache,clock);JSONObject q=request();
        if(mode.equals("multiday")) {
            JSONObject r=query(engine,q.put("offset",1).put("days",7));
            check(r.getBoolean("ok")&&r.getJSONArray("days").length()==7,"seven days");
            check("2026-11-10".equals(r.getJSONArray("days").getJSONObject(0).getString("date")),"tomorrow not current");
            check(r.getString("speech").contains("小雨")&&r.getInt("face")==122,"speech face");
            check(!r.getString("speech").contains("当前气温"),"no fake observation");
        } else if(mode.equals("fresh")) {
            query(engine,q); clock.value+=WeatherContract.FRESH_MS-1;
            JSONObject r=query(engine,q);check("cache".equals(r.getString("source"))&&transport.calls==1,"TTL hit");
            clock.value++;query(engine,q);check(transport.calls==2,"TTL exact expiry");
        } else if(mode.equals("force")) {
            query(engine,q);JSONObject r=query(engine,q.put("force_refresh",true));check(transport.calls==2&&"network".equals(r.getString("source")),"forced");
        } else if(mode.equals("stale")) {
            JSONObject first=query(engine,q);clock.value+=WeatherContract.FRESH_MS;transport.fail=true;
            JSONObject r=query(engine,q);check(r.getBoolean("stale")&&r.getString("speech").contains("缓存预报"),"stale marked");
            check(r.getLong("fetched_at_ms")==first.getLong("fetched_at_ms"),"age not renewed");
            clock.value=first.getLong("fetched_at_ms")+WeatherContract.STALE_MS;check(!query(engine,q).getBoolean("ok"),"stale expiry");
        } else if(mode.equals("rollback")) {
            query(engine,q);clock.value--;transport.fail=true;check(!query(engine,q).getBoolean("ok"),"future cache invalid");
        } else if(mode.equals("midnight")) {
            query(engine,q);clock.value+=86400000L;transport.fail=true;
            check(!query(engine,q).getBoolean("ok"),"24h stale expired");
            clock.value-=1000;JSONObject r=query(engine,q);check(r.getJSONArray("days").getJSONObject(0).getString("date").equals("2026-11-10"),"select by actual date");
        } else if(mode.equals("bad_arrays")) {
            transport.response.getJSONObject("daily").put("temperature_2m_min",new JSONArray().put(10));
            check(!query(engine,q).getBoolean("ok")&&cache.values.size()==0,"misaligned not cached");
        } else if(mode.equals("null_temperature")) {
            transport.response.getJSONObject("daily").getJSONArray("temperature_2m_min").put(0,JSONObject.NULL);
            check(!query(engine,q).getBoolean("ok"),"null not zero");
        } else if(mode.equals("null_rain")) {
            transport.response.getJSONObject("daily").getJSONArray("precipitation_probability_max").put(0,JSONObject.NULL);
            JSONObject r=query(engine,q.put("days",1));check(r.getBoolean("ok")&&!r.getString("speech").contains("概率"),"unknown probability");
        } else if(mode.equals("bad_units")) {
            transport.response.getJSONObject("daily_units").put("temperature_2m_min","°F");check(!query(engine,q).getBoolean("ok"),"units");
        } else if(mode.equals("bad_dates")) {
            transport.response.getJSONObject("daily").getJSONArray("time").put(1,"2026-11-09");check(!query(engine,q).getBoolean("ok"),"duplicate date");
        } else if(mode.equals("bad_request")) {
            for (JSONObject bad:new JSONObject[]{request().put("latitude","31.23"),request().put("latitude",91),request().put("days",8),request().put("offset",15),request().put("force_refresh","true"),request().put("extra",true),request().put("city",""),request().put("version",2),request().put("timezone","BAD")})
                check(!query(engine,bad).getBoolean("ok"),bad.toString());
            check(transport.calls==0,"validation before network");
        } else if(mode.equals("date_range")) {
            check(!query(engine,q.put("date","2026-11-08")).getBoolean("ok"),"past date");
            check(!query(engine,q.put("date","2026-11-24")).getBoolean("ok"),"last day plus range");
            check(query(engine,q.put("date","2026-11-24").put("days",1)).getBoolean("ok"),"horizon end");
        } else if(mode.equals("geocode")) {
            q.remove("latitude");q.remove("longitude");q.remove("timezone");query(engine,q);query(engine,q);
            check(transport.geo==1&&transport.calls==2,"persistent geocode reuse");
        } else if(mode.equals("corrupt_cache")) {
            query(engine,q);for(String key:cache.values.keySet())cache.values.put(key,"broken{");
            check(query(engine,q).getBoolean("ok")&&transport.calls==2,"bad disk replaced");
        } else if(mode.equals("cache_timestamp")) {
            query(engine,q);
            for(String key:cache.values.keySet()) { JSONObject entry=new JSONObject(cache.values.get(key));entry.remove("fetched_at_ms");cache.values.put(key,entry.toString()); }
            check(query(engine,q).getBoolean("ok")&&transport.calls==2,"missing timestamp refreshed");
        } else if(mode.equals("disk")) {
            WeatherCache disk=new WeatherCache(new File(args[1]));disk.put("../city","old");disk.put("../city","new");
            check("new".equals(new WeatherCache(new File(args[1])).get("../city")),"restart atomic write");
            for(int i=0;i<40;i++)disk.put("city"+i,"value");
            check(new File(args[1]).list().length==32,"bounded disk");
        } else if(mode.equals("cancel")) {
            Thread.currentThread().interrupt();check(!query(engine,q).getBoolean("ok")&&cache.values.isEmpty(),"cancel no write");Thread.interrupted();
        } else if(mode.equals("endpoints")) {
            for(String url:new String[]{"http://api.open-meteo.com/v1/forecast","https://example.com/","https://api.open-meteo.com:444/"}) {
                boolean fail=false;try{new WeatherHttp().get(url);}catch(IOException e){fail=true;}check(fail,"endpoint allowlist");
            }
        } else if(mode.equals("wmo")) {
            for(int code:new int[]{56,57,66,67,77,85,86,95,96,99})check(!WeatherEngine.description(code).contains("待确认"),"WMO "+code);
        } else throw new IllegalArgumentException(mode);
        System.out.println("PASS "+mode);
    }
}
