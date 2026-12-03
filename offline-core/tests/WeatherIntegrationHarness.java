package com.xiaobai.core;

import android.os.*;
import android.content.*;
import android.content.pm.*;
import com.xiaobai.module.*;
import java.lang.reflect.*;
import java.util.*;
import java.util.concurrent.*;
import org.json.*;

/** Production ASR-result dispatch through weather Binder JSON and audio SPEAK. */
public final class WeatherIntegrationHarness {
    static CoreService service;
    static CoreController controller;
    static CoreState state;
    static ModuleClient audio;
    static final List<String> statuses = new ArrayList<String>();
    static final FakeWeather remote = new FakeWeather();
    static void check(boolean ok, String why) { if (!ok) throw new AssertionError(why); }
    static Object get(String name) throws Exception {
        Field f = CoreService.class.getDeclaredField(name); f.setAccessible(true); return f.get(service);
    }
    static void set(String name, Object value) throws Exception {
        Field f = CoreService.class.getDeclaredField(name); f.setAccessible(true); f.set(service, value);
    }
    static Object nested(String name, Class<?>[] types, Object... args) throws Exception {
        Constructor<?> c = Class.forName("com.xiaobai.core.CoreService$" + name).getDeclaredConstructor(types);
        c.setAccessible(true); return c.newInstance(args);
    }
    static final class FakeWeather extends IWeatherModule.Stub {
        final List<String> ids = new ArrayList<String>();
        final List<IWeatherEvents> callbacks = new ArrayList<IWeatherEvents>();
        final List<JSONObject> requests = new ArrayList<JSONObject>();
        int cancels;
        public int protocolVersion() { return WeatherContract.VERSION; }
        public boolean query(String id, String json, IWeatherEvents cb) {
            try { requests.add(new JSONObject(json)); } catch (JSONException e) { throw new AssertionError(e); }
            ids.add(id); callbacks.add(cb); return true;
        }
        public void cancel(String id) { cancels++; }
        void reply(int n, JSONObject value) throws Exception { callbacks.get(n).onResult(ids.get(n), value.toString()); Handler.drain(); }
    }
    static void setup() throws Exception {
        service = new CoreService();
        state = (CoreState)get("state");
        LocalRouter router = (LocalRouter)get("router"); router.setWeatherModuleEnabled(true);
        router.setMusicTitles(new String[]{"小星星", "两只老虎"}, new String[]{"music/twinkle.mp3", "music/tigers.mp3"});
        controller = new CoreController(router, state, service); set("controller", controller);
        set("mic", new MicCapture(service)); set("wakeLock", new PowerManager.WakeLock());
        ModuleClient.Listener listener = (ModuleClient.Listener)nested("AudioEvents", new Class<?>[]{CoreService.class, int.class}, service, 0);
        audio = new ModuleClient(service, new Handler(), listener); set("audio", audio);
        set("ready", true); set("audioReady", true); set("enabled", true);
        AssetStore store = new AssetStore(new java.io.File(service.getFilesDir(), "weather-content")); set("content", store);
        for (String path : new String[]{"prompts/voice_unavailable.mp3", "prompts/greet_1.mp3", "prompts/sleep_1.mp3", "music/tigers.mp3", "daily/reply_0_0.mp3", "daily/reply_0_1.mp3", "daily/reply_0_2.mp3"}) {
            java.io.File f = store.resolve(path); f.getParentFile().mkdirs(); java.nio.file.Files.write(f.toPath(), new byte[]{1,2,3,4});
        }
        service.observe(new CoreService.Observer() { public void status(String s) { statuses.add(s); } });
        ServiceInfo info = new ServiceInfo(); info.packageName = "weather"; info.name = "WeatherService";
        info.permission = WeatherContract.PERMISSION; info.metaData.putInt(WeatherContract.META_VERSION, WeatherContract.VERSION);
        ResolveInfo match = new ResolveInfo(); match.serviceInfo = info; service.pm.matches.add(match);
    }
    static void say(String text) throws Exception {
        // This fixture models a fresh result only while physical input is open.
        if (service.suppressMic()) Handler.advance(251);
        Object input = nested("DecodeTask", new Class<?>[]{CoreService.class, short[].class, long.class},
                service, new short[0], controller.revision());
        ((Runnable)nested("Decoded", new Class<?>[]{CoreService.class, input.getClass(), String.class, long.class},
                service, input, text, 5L)).run();
    }
    static void connect() { service.connection.onServiceConnected(new ComponentName("weather", "WeatherService"), remote); }
    static boolean status(String prefix) {
        for (String s : statuses) if (s.startsWith(prefix)) return true;
        return false;
    }
    static int speaks() { int n = 0; for (Bundle b : audio.sent) if (b.getInt("op") == LocalProtocol.SPEAK) n++; return n; }
    static Bundle lastSpeak() { for (int i=audio.sent.size()-1;i>=0;i--) if(audio.sent.get(i).getInt("op")==LocalProtocol.SPEAK)return audio.sent.get(i);throw new AssertionError("no SPEAK"); }
    static void event(long token, int kind) {
        Bundle b = new Bundle(); b.putInt("op", LocalProtocol.SPEAK); b.putInt("state", kind); b.putLong("generation", token); audio.listener.event(b);
    }
    static JSONObject result(int count, String source, boolean longSpeech) throws Exception {
        String today = WeatherDates.today(System.currentTimeMillis(), "Asia/Shanghai");
        JSONArray days = new JSONArray(); StringBuilder speech = new StringBuilder();
        if (source.equals("stale_cache")) speech.append("这是缓存天气，更新失败。 ");
        for (int i=0;i<count;i++) {
            String date = WeatherDates.plus(today, i);
            days.put(new JSONObject().put("date", date).put("min_c", 12).put("max_c", 21));
            speech.append("上海").append(date).append("多云，最低十二度，最高二十一度。");
            if (longSpeech) for (int j=0;j<6;j++) speech.append("出门记得留意天气变化，适当增减衣物。");
        }
        return new JSONObject().put("version", 1).put("ok", true).put("days", days)
            .put("location", new JSONObject().put("timezone", "Asia/Shanghai")).put("speech", speech.toString())
            .put("face", 104).put("source", source).put("stale", source.equals("stale_cache")).put("fetched_at_ms", System.currentTimeMillis());
    }
    static JSONObject ipResult(JSONObject q) throws Exception {
        com.xiaobai.weather.WeatherEngine.Clock clock = new com.xiaobai.weather.WeatherEngine.Clock() {
            public long now() { return System.currentTimeMillis(); }
        };
        com.xiaobai.weather.WeatherEngine.Cache cache = new com.xiaobai.weather.WeatherEngine.Cache() {
            public String get(String k) { return null; } public void put(String k, String v) { }
        };
        com.xiaobai.weather.WeatherEngine.Transport transport = new com.xiaobai.weather.WeatherEngine.Transport() {
            public String get(String url) throws java.io.IOException {
                try {
                    if(url.equals("https://ipwho.is/")) return "{\"success\":true,\"city\":\"上海\",\"country_code\":\"CN\",\"latitude\":31.23,\"longitude\":121.47,\"timezone\":{\"id\":\"Asia/Shanghai\"}}";
                    check(url.startsWith("https://api.open-meteo.com/v1/forecast?"),"fixed weather endpoint");
                    JSONArray dates=new JSONArray(),codes=new JSONArray(),min=new JSONArray(),max=new JSONArray(),rain=new JSONArray();
                    String today=WeatherDates.today(System.currentTimeMillis(),"Asia/Shanghai");
                    for(int i=0;i<16;i++){dates.put(WeatherDates.plus(today,i));codes.put(0);min.put(12);max.put(21);rain.put(20);}
                    return new JSONObject().put("timezone","Asia/Shanghai").put("daily_units",new JSONObject()
                        .put("temperature_2m_min","°C").put("temperature_2m_max","°C").put("precipitation_probability_max","%"))
                        .put("daily",new JSONObject().put("time",dates).put("weather_code",codes).put("temperature_2m_min",min)
                        .put("temperature_2m_max",max).put("precipitation_probability_max",rain)).toString();
                } catch(JSONException ex){throw new java.io.IOException(ex);}
            }
        };
        return new JSONObject(new com.xiaobai.weather.WeatherEngine(transport,cache,clock).query(q.toString()));
    }
    static void routing(String mode) {
        LocalRouter r = new LocalRouter(); r.setWeatherModuleEnabled(true);
        r.setMusicTitles(new String[]{"两只老虎", "播播放", "未来七天天天气", "小星星"},
                new String[]{"music/tigers.mp3", "music/title.mp3", "music/weather.mp3", "music/star.mp3"});
        if (mode.equals("route")) {
            for (String s : new String[]{"上海明天天气", "明天上海天气怎么样", "上海明天起未来三天天气", "北京下周一天气", "上海周末天气", "未来七天天气", "今天天气", "天气多少度", "会下雨吗", "公子小哥呀，查一下上海明天天气吧"}) {
                Decision d=r.route(s,false,false,0,50); check(d.kind.equals("weather_query"), s+" -> "+d.kind);
            }
            for (String s : new String[]{"不要查询上海天气", "故事里说上海天气", "上海昨天明天天气"})
                check(!r.route(s,false,false,0,50).kind.equals("weather_query"), "negative "+s);
            String[] q=LocalRouter.weatherIntent("上海明天起未来三天天气"); check(q[0].equals("上海")&&q[1].equals("明天起未来三天"), "city/range");
        } else if (mode.equals("asr-duplicates")) {
            check(r.route("公子小哥播播放两只老虎",false,false,0,50).localFile.equals("music/tigers.mp3"), "observed duplicate action");
            String[] q=LocalRouter.weatherIntent("未来七天天天气怎么样"); check(q!=null&&q[0].isEmpty()&&q[1].equals("未来七天"), "observed duplicate day");
            check(r.route("未来七天天天气怎么样",false,false,0,50).kind.equals("weather_query"),"day duplicate routing");
            check(r.route("明天天气怎么样",false,false,0,50).kind.equals("weather_query"),"normal tomorrow");
        } else {
            check(r.route("公子小哥播放播播放",false,false,0,50).localFile.equals("music/title.mp3"),"title preserved");
            check(r.route("公子小哥播放未来七天天天气",false,false,0,50).localFile.equals("music/weather.mp3"),"weather title preserved");
            for (String s : new String[]{"未来七天天天天气怎么样", "我听到未来七天天天气怎么样", "不要播播放两只老虎"})
                check(!r.route(s,false,false,0,50).kind.equals("weather_query"),"bounded duplication "+s);
            check(!r.route("公子小哥播放小心下",false,false,0,50).kind.equals("music"),"no title hard mapping");
        }
    }
    public static void main(String[] args) throws Exception {
        String mode=args[0];
        if(mode.equals("route")||mode.equals("asr-duplicates")||mode.equals("asr-negative")){routing(mode);System.out.println("PASS "+mode);return;}
        setup();
        try {
            if(mode.equals("missing-provider")) service.pm.matches.clear();
            if(mode.equals("configured")||mode.equals("explicit-city")||mode.equals("asr-chain")||mode.equals("invalid-coordinates")) service.getSharedPreferences("core",0).edit().putString("weather_city","杭州")
                .putString("weather_latitude","30.27").putString("weather_longitude","120.15").putString("weather_timezone","Asia/Shanghai").apply();
            if(mode.equals("invalid-coordinates")) service.getSharedPreferences("core",0).edit().putString("weather_latitude","NaN").apply();
            if (mode.startsWith("auto-") || mode.equals("explicit-city")) service.getSharedPreferences("core",0).edit().putBoolean("weather_network_location",true).apply();
            say(mode.equals("auto-seven") ? "未来七天天气" : mode.startsWith("auto-") ? "今天天气"
                : mode.equals("invalid-date") ? "上海未来八天天气" : mode.equals("asr-chain") ? "未来七天天天气怎么样"
                : mode.equals("missing-location")||mode.equals("configured")||mode.equals("invalid-coordinates") ? "明天天气怎么样" : "上海未来七天天气怎么样");
            if(mode.startsWith("auto-")) {
                check(speaks()==0&&controller.waitingForWeather(state.generation()),"wait for optional weather module");
                connect();check(remote.requests.size()==1,"one device-IP query");
                JSONObject q=remote.requests.get(0);
                check(q.getString("location_mode").equals("device_ip")&&!q.has("city")&&!q.has("date"),"location before destination-date parse");
                if(mode.equals("auto-stop")) {
                    say("停止");int before=speaks();remote.reply(0,ipResult(q));check(speaks()==before,"old automatic result inert");
                } else if(mode.equals("auto-bad-proof")) {
                    JSONObject r=ipResult(q);r.getJSONObject("location").remove("fetched_at_ms");
                    remote.reply(0,r);check(status("天气失败 generation=")&&!status("天气结果 source="),"invalid location proof filtered");
                } else {
                    JSONObject r=ipResult(q);int expected=mode.equals("auto-seven")?7:1;
                    check(r.getJSONArray("days").length()==expected,"engine returned complete auto range");
                    remote.reply(0,r);check(speaks()==1&&status("天气结果 source="),"ASR text -> core -> engine -> sourced location -> forecast -> SPEAK");
                    check(lastSpeak().getString("text").contains("网络出口"),"approximation reaches speech");
                }
            } else if(mode.equals("missing-provider")||mode.equals("missing-location")) {
                check(speaks()==1&&!controller.waitingForWeather(state.generation()),"bounded local explanation");
                check(status("天气失败 generation="),"failure status");
            } else if(mode.equals("bind-timeout")) {
                Handler.advance(5000);check(speaks()==1&&status("天气失败 generation="),"bind timeout speech");
            } else if(mode.equals("invalid-date")||mode.equals("invalid-coordinates")) {
                check(speaks()==1&&service.connection==null&&status("天气失败 generation="),"invalid local request never binds");
            } else if(mode.equals("replace-binding")) {
                say("北京明天天气"); connect();
                check(remote.requests.size()==1&&remote.requests.get(0).getString("city").equals("北京"),"only newest request after bind");
                remote.reply(0,result(1,"network",false));check(speaks()==1,"replacement binding speaks once");
            } else if(mode.equals("stop-binding")) {
                say("停止");connect();check(remote.requests.isEmpty()&&speaks()==0,"stopped binding never submits");
            } else {
                check(remote.requests.isEmpty(),"wait for asynchronous connect");connect();check(remote.requests.size()==1,"exact query");
                long token=state.generation(); Handler.advance(300);
                check(!service.suppressMic()&&!state.media()&&!state.active(SystemClock.time),"waiting is not media or speech, mic open");
                if(mode.equals("configured")) {
                    JSONObject q=remote.requests.get(0);check(q.getString("city").equals("杭州")&&q.getDouble("latitude")==30.27&&q.getInt("offset")==1,"configured request");
                } else if(mode.equals("explicit-city")) {
                    JSONObject q=remote.requests.get(0);check(q.getString("city").equals("上海")&&!q.has("latitude")&&!q.has("longitude"),"named city overrides configured location");
                } else if(mode.equals("asr-chain")) {
                    JSONObject q=remote.requests.get(0);check(q.getString("city").equals("杭州")&&q.getInt("days")==7,"observed JNI text to real seven-day request");
                    remote.reply(0,result(7,"network",true));check(speaks()==1&&lastSpeak().getString("text").length()<=512,"observed text enters chunked speech");
                } else if(mode.equals("timeout")) {
                    Handler.advance(30000);check(remote.cancels==1&&speaks()==1&&status("天气失败 generation="),"request timeout");
                    remote.reply(0,result(7,"network",false));check(speaks()==1,"late timeout reply silent");
                } else if(mode.equals("stop-wait")||mode.equals("new-command")||mode.equals("replace-query")||mode.equals("destroy")||mode.equals("audio-loss")||mode.equals("voice-sleep")) {
                    if(mode.equals("stop-wait")) {Handler.advance(20000);say("停止");}
                    else if(mode.equals("new-command")) {Handler.advance(20000);say("你好");}
                    else if(mode.equals("voice-sleep")) say("休眠");
                    else if(mode.equals("replace-query")) say("北京明天天气");
                    else if(mode.equals("destroy")) service.onDestroy();
                    else {audio.connected=false;audio.listener.unavailable("provider_died");Handler.drain();}
                    check(remote.cancels==1,"request cancelled by replacement/lifecycle");
                    int n=audio.sent.size(), logs=statuses.size();remote.reply(0,result(7,"network",false));
                    check(audio.sent.size()==n&&statuses.size()==logs,"late reply inert");
                    if(mode.equals("replace-query")){check(remote.requests.size()==2,"new weather queued");remote.reply(1,result(1,"cache",false));check(speaks()==1,"replacement speaks");}
                    if(mode.equals("new-command"))check(audio.sent.get(audio.sent.size()-1).getInt("op")==LocalProtocol.PLAY,"followup greeting dispatched");
                    if(mode.equals("destroy"))check(service.unbinds==1,"weather unbound before handler clear");
                } else if(mode.equals("business-error")||mode.equals("invalid-result")) {
                    JSONObject value=mode.equals("business-error")?new JSONObject().put("version",1).put("ok",false).put("error","network_unavailable"):result(1,"network",false).put("speech", " ");
                    remote.reply(0,value);check(speaks()==1&&status("天气失败 generation="),"weather-specific error speech");
                    check(!status("天气结果 source="),"no false success");
                } else {
                    boolean chunks=mode.equals("seven")||mode.equals("stop-chunks")||mode.equals("tts-failure");
                    String source=mode.equals("stale")?"stale_cache":"network";
                    JSONObject value=result(chunks?7:1,source,chunks);remote.reply(0,value);
                    check(speaks()==1&&status("天气结果 source="+source+" dates="),"success fact status and first speech");
                    check(status("天气播报 "),"speech status");
                    if(mode.equals("stop-chunks")){service.physicalStop();int n=speaks();event(token,LocalProtocol.COMPLETED);check(speaks()==n,"cancel remaining chunks");}
                    else if(mode.equals("tts-failure")){event(token,LocalProtocol.FAILED);int n=speaks();event(token,LocalProtocol.COMPLETED);check(speaks()==n,"failed chunk stops queue");}
                    else {
                        StringBuilder spoken=new StringBuilder();int loops=0;
                        while(true){Bundle b=lastSpeak();String speech=b.getString("text");check(speech.length()<=512&&!speech.isEmpty(),"audio protocol bound");spoken.append(speech);long t=b.getLong("generation");event(t,LocalProtocol.STARTED);int n=speaks();event(t,LocalProtocol.COMPLETED);int after=speaks();event(t,LocalProtocol.COMPLETED);check(speaks()==after,"duplicate terminal inert");if(after==n)break;check(++loops<12,"bounded chunks");}
                        check(spoken.toString().equals(value.getString("speech").trim()),"complete speech no truncation");
                        if(chunks)check(speaks()>1,"seven days segmented");
                    }
                }
            }
        } finally {service.onDestroy();ExecutorService worker=(ExecutorService)get("worker");worker.shutdownNow();check(worker.awaitTermination(2,TimeUnit.SECONDS),"worker closed");}
        System.out.println("PASS "+mode);
    }
}
