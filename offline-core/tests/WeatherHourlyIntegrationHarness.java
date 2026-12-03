package com.xiaobai.core;

import android.os.*;
import com.xiaobai.module.*;
import com.xiaobai.weather.WeatherEngine;
import org.json.*;
import static com.xiaobai.core.WeatherIntegrationHarness.*;

/** Real service/client/engine, only Android/Binder/HTTP boundaries are doubles. */
public final class WeatherHourlyIntegrationHarness {
    static JSONObject forecast(long now) throws Exception {
        JSONArray times=new JSONArray(), temps=new JSONArray(), codes=new JSONArray(), rain=new JSONArray();
        for(int i=0;i<4;i++){
            times.put((now/3600000L+i)*3600);temps.put(18+i);codes.put(61);rain.put(60);
        }
        return new JSONObject().put("hourly_units",new JSONObject().put("time","unixtime")
                .put("temperature_2m","°C").put("precipitation_probability","%"))
                .put("hourly",new JSONObject().put("time",times).put("temperature_2m",temps)
                    .put("weather_code",codes).put("precipitation_probability",rain));
    }
    static JSONObject engine(JSONObject q, final boolean failIp) throws Exception {
        WeatherEngine e=new WeatherEngine(new WeatherEngine.Transport(){
            public String get(String url) throws java.io.IOException {
                try {
                    if(url.equals("https://ipwho.is/")){
                        if(failIp)throw new java.io.IOException("ip_offline");
                        return "{\"success\":true,\"city\":\"上海\",\"country_code\":\"CN\",\"latitude\":31.23,\"longitude\":121.47,\"timezone\":{\"id\":\"Asia/Shanghai\"}}";
                    }
                    if(url.startsWith("https://geocoding-api.open-meteo.com/"))return "{\"results\":[{\"name\":\"上海\",\"latitude\":31.23,\"longitude\":121.47,\"timezone\":\"Asia/Shanghai\"}]}";
                    check(url.contains("&hourly=")&&!url.contains("&daily="),"hourly HTTP only");
                    return forecast(System.currentTimeMillis()).toString();
                } catch(Exception ex){throw new java.io.IOException(ex);}
            }
        },new WeatherEngine.Cache(){public String get(String k){return null;}public void put(String k,String v){}},
          new WeatherEngine.Clock(){public long now(){return System.currentTimeMillis();}});
        return new JSONObject(e.query(q.toString()));
    }
    public static void main(String[] args) throws Exception {
        String mode=args[0];setup();
        try {
            boolean automatic=mode.startsWith("auto"), configured=mode.equals("configured")||mode.equals("explicit")||mode.equals("auto-fallback");
            if(configured)service.getSharedPreferences("core",0).edit().putString("weather_city","杭州")
                .putString("weather_latitude","30.27").putString("weather_longitude","120.15").putString("weather_timezone","Asia/Shanghai").apply();
            if(automatic||mode.equals("explicit"))service.getSharedPreferences("core",0).edit().putBoolean("weather_network_location",true).apply();
            boolean bare=automatic||mode.equals("configured")||mode.equals("missing-location");
            say((bare?"":"上海")+"接下来两个小时会不会下雨");
            if(mode.equals("missing-location")){
                check(service.connection==null&&speaks()==1&&status("天气失败 generation="),"location prompt before bind");
                System.out.println("PASS "+mode);return;
            }
            connect();check(remote.requests.size()==1,"one query after bind");
            JSONObject q=remote.requests.get(0);
            check(q.getString("forecast_type").equals("hourly")&&q.getInt("hours")==2&&!q.has("days")&&!q.has("offset")&&!q.has("date"),"hourly protocol shape "+q);
            if(automatic)check(q.getString("location_mode").equals("device_ip")&&q.getString("when").equals("未来2小时"),"automatic preserves hourly intent");
            if(mode.equals("configured"))check(q.getDouble("latitude")==30.27&&q.getString("city").equals("杭州"),"configured location");
            if(mode.equals("explicit"))check(!q.has("latitude")&&!q.has("location_mode")&&q.getString("city").equals("上海"),"spoken city priority");
            if(mode.equals("auto-fallback"))check(q.getJSONObject("fallback").getInt("hours")==2,"fallback preserves range");
            JSONObject value=engine(q,mode.equals("auto-fallback"));check(value.getBoolean("ok"),"engine success "+value);
            long token=state.generation();
            if(mode.equals("stop")||mode.equals("replace")||mode.equals("destroy")||mode.equals("timeout")){
                if(mode.equals("stop"))say("停止");
                else if(mode.equals("replace"))say("北京明天天气");
                else if(mode.equals("destroy"))service.onDestroy();
                else Handler.advance(30000);
                int before=speaks();remote.reply(0,value);
                check(speaks()==before&&remote.cancels==1&&!status("天气结果 source="),"cancelled result inert");
                if(mode.equals("replace")){remote.reply(1,result(1,"cache",false));check(speaks()==1&&status("天气结果 source=cache dates="),"daily replacement independent");}
            } else {
                if(mode.equals("wrong-kind"))value=result(1,"network",false);
                else if(mode.equals("empty"))value.put("hours",new JSONArray());
                else if(mode.equals("missing-hour"))value.put("hours",new JSONArray().put(value.getJSONArray("hours").get(0)));
                else if(mode.equals("mixed"))value.put("days",result(1,"network",false).getJSONArray("days"));
                else if(mode.equals("bad-time"))value.getJSONArray("hours").getJSONObject(1).put("time_ms",value.getJSONArray("hours").getJSONObject(0).getLong("time_ms"));
                else if(mode.equals("bad-temp"))value.getJSONArray("hours").getJSONObject(0).put("temperature_c","18");
                else if(mode.equals("bad-rain"))value.getJSONArray("hours").getJSONObject(0).put("precipitation_probability",101);
                else if(mode.equals("bad-window"))value.put("end_at_ms",value.getLong("start_at_ms")+3600000L);
                else if(mode.equals("stale"))value.put("stale",true).put("source","stale_cache");
                else if(mode.equals("expired"))value.put("fetched_at_ms",System.currentTimeMillis()-600001);
                else if(mode.equals("auto-bad-proof"))value.getJSONObject("location").remove("expires_at_ms");
                else if(mode.equals("null-rain"))value.getJSONArray("hours").getJSONObject(0).put("precipitation_probability",JSONObject.NULL);
                boolean bad=mode.startsWith("bad-")||mode.equals("wrong-kind")||mode.equals("empty")||mode.equals("missing-hour")||mode.equals("mixed")||mode.equals("stale")||mode.equals("expired")||mode.equals("auto-bad-proof");
                remote.reply(0,value);
                if(bad)check(speaks()==1&&status("天气失败 generation=")&&!status("天气结果 source="),"malformed result filtered: "+mode);
                else {
                    check(speaks()==1&&status("天气结果 source=network forecast_type=hourly times="),"hourly success status and SPEAK");
                    check(lastSpeak().getString("text").equals(value.getString("speech")),"complete hourly speech");
                    if(mode.equals("auto-fallback"))check(lastSpeak().getString("text").contains("按已保存城市"),"fallback explained");
                    int before=speaks();remote.reply(0,value);check(speaks()==before,"duplicate result inert");
                    event(token,LocalProtocol.STARTED);event(token,LocalProtocol.COMPLETED);
                    check(!controller.waitingForWeather(token),"completion clears weather wait");
                }
            }
        } finally {service.onDestroy();Handler.drain();}
        System.out.println("PASS "+mode);
    }
}
