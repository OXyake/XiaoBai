package com.xiaobai.core;

import android.content.*;
import android.content.pm.*;
import android.os.*;
import android.widget.*;
import android.view.View;
import com.xiaobai.module.*;
import java.lang.reflect.*;
import java.util.*;
import java.util.concurrent.*;
import org.json.*;

/** Real production methods; only Android, disk/IPC and audio boundaries doubled. */
public final class G16SettingsHarness {
    static CoreService service;
    static ModuleClient audio, hardware;
    static CoreState state;
    static CoreController controller;
    static CoreActivity activity;
    static int assertions;
    static void check(boolean value, String message) {
        assertions++;
        if (!value) throw new AssertionError(message);
    }
    static Object field(Object owner, String name) throws Exception {
        Field f = owner.getClass().getDeclaredField(name); f.setAccessible(true); return f.get(owner);
    }
    static void set(String name, Object value) throws Exception {
        Field f = CoreService.class.getDeclaredField(name); f.setAccessible(true); f.set(service, value);
    }
    static SharedPreferences prefs() { return service.getSharedPreferences("core", 0); }
    static void setup() throws Exception {
        service = new CoreService();
        state = (CoreState)field(service, "state");
        LocalRouter router = (LocalRouter)field(service, "router"); router.setWeatherModuleEnabled(true);
        controller = new CoreController(router, state, service); set("controller", controller);
        set("mic", new MicCapture(service)); set("wakeLock", new PowerManager.WakeLock());
        ModuleClient.Listener listener = new ModuleClient.Listener() {
            public void connected(int c) { }
            public void unavailable(String r) { }
            public void event(Bundle b) { }
        };
        audio = new ModuleClient(service, new Handler(), listener); set("audio", audio);
        hardware = new ModuleClient(service, new Handler(), listener); set("hardware", hardware);
    }
    static void seed() {
        prefs().edit().putBoolean("enabled", true).putString("unrelated", "retain")
            .putString("weather_city", "杭州").putString("weather_timezone", "Asia/Shanghai")
            .putString("weather_latitude", "30.27").putString("weather_longitude", "120.15").commit();
        SharedPreferences.edits = SharedPreferences.commits = SharedPreferences.applies = SharedPreferences.nonOwnerWrites = 0;
    }
    static void quiet() throws Exception {
        check(audio.sent.isEmpty(), "settings send zero audio commands, including STOP");
        check(hardware.sent.isEmpty(), "settings send zero hardware commands");
        check(service.binds == 0 && field(service, "weather") == null, "no weather creation/binding");
        check(!service.listening() && !service.ready(), "no listening/readiness changes while unready");
        check(android.media.AudioRecord.created.get() == 0, "no capture created");
        check(SharedPreferences.nonOwnerWrites == 0, "only CoreService wrote preferences");
        check(SharedPreferences.applies == 0, "durability result uses commit, not apply");
    }
    static void launchConsole() {
        activity = new CoreActivity();
        activity.setIntent(new Intent().putExtra("console", true));
        activity.onCreate(null);
        check(activity.content instanceof ScrollView && !activity.finished && activity.lastLaunch == null,
                "explicit launch opens settings without handing off the display");
    }
    static void connect() {
        check(activity.connection != null, "console requested service binding");
        activity.connection.onServiceConnected(null, service.onBind(null));
    }
    static void open() { launchConsole(); connect(); }
    static void idleHandoff(int attempts) {
        Intent out = activity.lastLaunch;
        check(Context.startedActivities == attempts && out != null && "com.xiaobai.hardware".equals(out.pkg)
                && "com.xiaobai.hardware.SceneActivity".equals(out.cls) && out.getIntExtra("face", -1) == 102
                && "idle".equals(out.getStringExtra("scene_mode")), "handoff to the display module's idle face");
    }
    static View button(View v, int id) {
        if (v.getId() == id) return v;
        if (v instanceof ScrollView) return button(((ScrollView)v).getChildAt(0), id);
        if (v instanceof LinearLayout) for (View child : ((LinearLayout)v).children) {
            View result = button(child, id); if (result != null) return result;
        }
        return null;
    }
    static void click(int id) { View b = button(activity.content, id); check(b != null && b.click != null, "button " + id); b.click.onClick(b); }
    static TextView text(String name) throws Exception { return (TextView)field(activity, name); }
    static void edit(String city, String zone) throws Exception {
        text("weatherCity").setText(city); text("weatherTimezone").setText(zone);
    }
    static String value(String name) throws Exception { return text(name).getText().toString(); }
    static void saved(String city, String zone) {
        CoreService.WeatherSettings v = service.weatherSettings();
        check(v.city.equals(city) && v.timezone.equals(zone), "readback " + city + "/" + zone);
        check(!v.coordinates, "stale coordinates removed");
    }
    static void preserved() {
        check(prefs().getBoolean("enabled", false) && prefs().getString("unrelated", "").equals("retain"), "unrelated and listening preference retained");
    }
    static void missing() {
        for (String key : new String[]{"weather_city", "weather_timezone", "weather_latitude", "weather_longitude"})
            check(!prefs().contains(key), "removed key " + key);
        saved("", "Asia/Shanghai");
    }
    static void warning(CoreService.WeatherSettingsResult r) {
        check(r.accepted && !r.persisted && r.message.contains("持久化未确认") && r.message.contains("内存"), "uncertain disk result, not rollback/success");
    }
    static final class Remote extends IWeatherModule.Stub {
        JSONObject request; int queries;
        public int protocolVersion() { return WeatherContract.VERSION; }
        public boolean query(String id, String json, IWeatherEvents callback) {
            queries++; try { request = new JSONObject(json); } catch (JSONException e) { throw new AssertionError(e); }
            return true;
        }
        public void cancel(String id) { }
    }
    static Remote query(String text) throws Exception {
        ServiceInfo info = new ServiceInfo(); info.packageName = "weather"; info.name = "WeatherService";
        info.permission = WeatherContract.PERMISSION; info.metaData.putInt(WeatherContract.META_VERSION, WeatherContract.VERSION);
        ResolveInfo match = new ResolveInfo(); match.serviceInfo = info; service.pm.matches.add(match);
        set("ready", true); set("audioReady", true);
        Remote remote = new Remote(); service.text(text);
        check(service.binds == 1, "only explicit subsequent query binds weather");
        service.connection.onServiceConnected(new ComponentName("weather", "WeatherService"), remote);
        check(remote.queries == 1, "one subsequent query"); return remote;
    }
    public static void main(String[] args) throws Exception {
        String mode = args[0]; setup();
        try {
            if (mode.equals("network-mode")) {
                seed();check(!service.networkWeatherEnabled(),"network disabled by default");
                check(service.setNetworkWeather(true).persisted,"explicit enable persisted");
                check(service.networkWeatherEnabled(),"read enabled");quiet();
                Remote remote=query("未来七天天气");JSONObject q=remote.request;
                check(q.getString("location_mode").equals("device_ip"),"saved city does not override opt-in");
                check(q.getJSONObject("fallback").getString("city").equals("杭州"),"saved fallback retained");
                service.clearWeatherSettings();check(!service.networkWeatherEnabled(),"clear does not enable location");
            } else if (mode.equals("defaults")) {
                saved("", "Asia/Shanghai"); check(SharedPreferences.edits == 0, "view is read only"); quiet();
            } else if (mode.equals("existing")) {
                seed(); CoreService.WeatherSettings v = service.weatherSettings();
                check(v.city.equals("杭州") && v.timezone.equals("Asia/Shanghai") && v.coordinates, "existing keys visible");
                open(); check(value("weatherCurrent").contains("旧经纬度"), "legacy coordinate disclosure");
                check(value("weatherCity").equals("杭州") && value("weatherTimezone").equals("Asia/Shanghai"), "existing UI readback");
                check(SharedPreferences.edits == 0, "open/view is read only"); quiet();
            } else if (mode.equals("save")) {
                seed(); CoreService.WeatherSettingsResult r = service.saveWeatherSettings("  New York  ", " America/New_York ");
                check(r.accepted && r.persisted, "save committed"); saved("New York", "America/New_York");
                check(SharedPreferences.edits == 1 && SharedPreferences.commits == 1, "one atomic editor/commit"); preserved(); quiet();
            } else if (mode.equals("valid-city")) {
                for (String city : new String[]{"上海", "Xi'an", "New York", "Saint-Étienne", "St. Louis", "Sa\u0303o Paulo", new String(new char[64]).replace('\0', 'a')}) {
                    check(service.saveWeatherSettings(city, "UTC").persisted, "valid provider city shape"); saved(city, "UTC");
                }
                quiet();
            } else if (mode.equals("partial-coordinates")) {
                for (String key : new String[]{"weather_latitude", "weather_longitude"}) {
                    prefs().edit().putString(key, "NaN").commit(); SharedPreferences.nonOwnerWrites = 0;
                    check(service.weatherSettings().coordinates, "one stale coordinate disclosed");
                    check(service.saveWeatherSettings("上海", "UTC").persisted, "save repairs partial coordinate pair"); saved("上海", "UTC");
                    prefs().edit().putString(key, "NaN").commit(); SharedPreferences.nonOwnerWrites = 0;
                    service.clearWeatherSettings(); missing();
                }
                quiet();
            } else if (mode.equals("clear")) {
                seed(); check(service.clearWeatherSettings().persisted, "clear committed"); missing(); preserved();
                check(SharedPreferences.commits == 1, "one clear transaction");
                check(service.clearWeatherSettings().persisted, "repeat clear succeeds"); missing(); quiet();
            } else if (mode.equals("invalid-city") || mode.equals("invalid-zone")) {
                seed(); Map<String,Object> before = prefs().snapshot();
                String[] values = mode.equals("invalid-city")
                    ? new String[]{null, "", "   ", ".'-", "123", "上海\n北京", "北京?", "上海/北京", "北京😀", new String(new char[65]).replace('\0', 'a')}
                    : new String[]{null, "", "   ", "asia/shanghai", "Mars/Olympus", "GMT+99:00", "Asia/Shanghai\nUTC"};
                for (String v : values) {
                    CoreService.WeatherSettingsResult r = mode.equals("invalid-city")
                        ? service.saveWeatherSettings(v, "Asia/Shanghai") : service.saveWeatherSettings("上海", v);
                    check(!r.accepted && !r.persisted && !r.message.isEmpty(), "bad input diagnosed");
                    check(prefs().snapshot().equals(before), "bad input has no partial mutation");
                }
                check(SharedPreferences.edits == 0, "validate both values before edit"); quiet();
            } else if (mode.equals("malformed")) {
                prefs().edit().putInt("weather_city", 4).putBoolean("weather_timezone", true).commit();
                SharedPreferences.nonOwnerWrites = 0;
                open(); check(service.weatherSettings().malformed && value("weatherCurrent").contains("类型异常"), "malformed types visible without crash");
                edit("上海", "UTC"); click(6); saved("上海", "UTC"); check(!service.weatherSettings().malformed, "malformed repaired"); quiet();
            } else if (mode.equals("false-save") || mode.equals("false-clear") || mode.equals("throw-commit")) {
                seed(); SharedPreferences.failWrites = !mode.equals("throw-commit"); SharedPreferences.throwAfterMemory = mode.equals("throw-commit");
                CoreService.WeatherSettingsResult r = mode.equals("false-clear") ? service.clearWeatherSettings() : service.saveWeatherSettings("北京", "UTC");
                warning(r);
                if (mode.equals("false-clear")) missing(); else saved("北京", "UTC");
                check(SharedPreferences.commits == 1, "no invented rollback or retry transaction");
                SharedPreferences.failWrites = SharedPreferences.throwAfterMemory = false;
                SharedPreferences.reloadDisk(); check(service.weatherSettings().city.equals("杭州"), "failed persistence retains older disk value on restart"); quiet();
            } else if (mode.equals("owner")) {
                final List<Throwable> errors = new ArrayList<Throwable>();
                Thread thread = new Thread(new Runnable() { public void run() {
                    try { service.saveWeatherSettings("上海", "UTC"); } catch (Throwable e) { errors.add(e); }
                    try { service.clearWeatherSettings(); } catch (Throwable e) { errors.add(e); }
                    try { service.weatherSettings(); } catch (Throwable e) { errors.add(e); }
                }}); thread.start(); thread.join();
                check(errors.size() == 3, "all entry points enforce main owner");
                for (Throwable error : errors) check(error instanceof IllegalStateException, "owner error");
                check(SharedPreferences.edits == 0, "off-owner has zero edits"); quiet();
            } else if (mode.equals("destroyed")) {
                seed(); set("destroyed", true);
                check(!service.saveWeatherSettings("北京", "UTC").accepted, "destroyed save ignored");
                check(!service.clearWeatherSettings().accepted, "destroyed clear ignored");
                check(SharedPreferences.edits == 0 && service.weatherSettings().city.equals("杭州"), "destroyed no mutation"); quiet();
            } else if (mode.equals("ui-roundtrip")) {
                open(); edit(" 上海 ", " Asia/Shanghai "); click(6); saved("上海", "Asia/Shanghai");
                check(value("weatherFeedback").contains("已保存"), "save feedback");
                activity.displayAvailable = false;
                activity.onBackPressed(); idleHandoff(1);
                View face = activity.content;
                check(!activity.finished && face != null && face.getClass().getSimpleName().equals("HomeFace")
                        && face.keep, "missing display module leaves a local face");
                check(face.longClick != null && face.longClick.onLongClick(face), "fallback face long press opens settings");
                check(value("weatherCity").equals("上海"), "reopen reads saved");
                edit("draft", "UTC"); click(5); check(value("weatherCity").equals("上海"), "explicit view reloads");
                click(7); missing(); check(value("weatherCity").isEmpty() && value("weatherFeedback").contains("已清除"), "clear UI");
                activity.displayAvailable = true;
                activity.onStop(); idleHandoff(2);
                check(activity.finished && field(activity, "weatherCity") == null, "display takes over and background releases panel");
                activity.onDestroy(); open(); check(value("weatherCity").isEmpty(), "fresh console sees cleared city"); quiet();
            } else if (mode.equals("ui-status")) {
                open(); edit("draft", "UTC"); activity.status("ASR fixture status");
                check(value("weatherCity").equals("draft") && value("weatherTimezone").equals("UTC"), "status does not overwrite draft");
                edit("上海", "UTC"); click(6); String message = value("weatherFeedback"); activity.status("later status");
                check(value("weatherFeedback").equals(message), "status does not erase settings result"); quiet();
            } else if (mode.equals("ui-disconnect")) {
                launchConsole();
                for (int id = 5; id <= 7; id++) check(!button(activity.content, id).enabled, "disabled before bind");
                check(!text("weatherCity").enabled && !text("weatherTimezone").enabled, "disabled editors");
                connect();
                for (int id = 5; id <= 7; id++) check(button(activity.content, id).enabled, "enabled on connect");
                activity.connection.onServiceDisconnected(null);
                for (int id = 5; id <= 7; id++) { check(!button(activity.content, id).enabled, "disabled on disconnect"); click(id); }
                check(SharedPreferences.edits == 0, "disconnected click no mutation");
                connect(); edit("上海", "UTC"); click(6);
                saved("上海", "UTC"); activity.onDestroy(); check(field(service, "observer") == null, "observer released"); quiet();
            } else if (mode.equals("ui-invalid")) {
                seed(); open(); edit("北京", "Bad/Zone"); click(6);
                check(value("weatherCity").equals("北京") && value("weatherTimezone").equals("Bad/Zone"), "invalid draft retained");
                check(value("weatherCurrent").contains("杭州") && value("weatherFeedback").contains("有效"), "actual value and validation error distinct");
                check(SharedPreferences.edits == 0, "invalid UI never writes"); quiet();
            } else if (mode.equals("ui-false-save") || mode.equals("ui-false-clear")) {
                seed(); open(); edit("北京", "UTC"); SharedPreferences.failWrites = true;
                click(mode.equals("ui-false-clear") ? 7 : 6);
                check(value("weatherFeedback").contains("持久化未确认") && value("weatherFeedback").contains("内存"), "failure warning shown");
                check(value("weatherCity").equals(mode.equals("ui-false-clear") ? "" : "北京"), "UI reflects actual memory after false commit");
                SharedPreferences.failWrites = false; click(mode.equals("ui-false-clear") ? 7 : 6);
                check(!value("weatherFeedback").contains("持久化未确认"), "explicit retry can confirm persistence"); quiet();
            } else if (mode.equals("pending")) {
                set("enabled", true); set("ready", true); set("audioReady", true);
                JSONObject old = new JSONObject().put("city", "杭州"); set("pendingWeather", old); set("weatherToken", 55L);
                set("outputPending", true); set("outputToken", 88L); long rev = controller.revision();
                service.saveWeatherSettings("北京", "UTC"); service.clearWeatherSettings();
                check(field(service, "pendingWeather") == old && ((Long)field(service, "weatherToken")) == 55L, "existing queued request unchanged");
                check((Boolean)field(service, "outputPending") && ((Long)field(service, "outputToken")) == 88L, "existing playback unchanged");
                check(controller.revision() == rev && service.listening(), "generation and listening unchanged");
                check(audio.sent.isEmpty() && hardware.sent.isEmpty() && service.binds == 0, "no module effects");
            } else if (mode.equals("query-consumes") || mode.equals("query-explicit") || mode.equals("timezone-consumes")) {
                seed();
                long now = System.currentTimeMillis();
                String zone = "America/New_York";
                if (mode.equals("timezone-consumes")) {
                    // The two extremes span 26h. Select a date unlike Shanghai's
                    // so silently using the old/default timezone fails every hour.
                    String shanghai = WeatherDates.today(now, "Asia/Shanghai");
                    zone = WeatherDates.today(now, "Pacific/Kiritimati").equals(shanghai) ? "Etc/GMT+12" : "Pacific/Kiritimati";
                    check(!WeatherDates.today(now, zone).equals(shanghai), "timezone fixture crosses a calendar boundary");
                }
                service.saveWeatherSettings("北京", zone); quiet();
                String date = WeatherDates.plus(WeatherDates.today(now, zone), 3);
                Remote remote = query(mode.equals("query-explicit") ? "上海明天天气" : mode.equals("timezone-consumes") ? date + "天气" : "明天天气");
                check(remote.request.getString("city").equals(mode.equals("query-explicit") ? "上海" : "北京"), "next query consumes new city or explicit override");
                check(!remote.request.has("latitude") && !remote.request.has("longitude"), "no legacy coordinates on next request");
                check(!remote.request.getBoolean("force_refresh"), "query cache behavior preserved");
                if (mode.equals("timezone-consumes")) check(remote.request.getInt("offset") == 3 && remote.request.getString("date").equals(date), "saved weather timezone feeds absolute date parser");
            } else if (mode.equals("query-cleared")) {
                seed(); service.clearWeatherSettings(); quiet(); set("ready", true); set("audioReady", true);
                service.text("明天天气"); check(service.binds == 0 && field(service, "weather") == null, "cleared location never guessed from cache or host");
            } else if (mode.equals("disk-write")) {
                check(service.saveWeatherSettings("上海", "Asia/Shanghai").persisted, "disk written by service"); quiet();
            } else if (mode.equals("disk-read")) {
                saved("上海", "Asia/Shanghai"); check(SharedPreferences.edits == 0, "fresh JVM reads without edit"); quiet();
            } else if (mode.equals("disk-clear")) {
                check(service.clearWeatherSettings().persisted, "disk clear"); missing(); quiet();
            } else if (mode.equals("disk-cleared")) {
                missing(); check(SharedPreferences.edits == 0, "fresh JVM sees clear"); quiet();
            } else throw new AssertionError("unknown scenario " + mode);
        } finally {
            // No Service.onCreate(): isolate settings from unrelated ASR startup.
            // Close the constructor's worker without emitting lifecycle STOP.
            ((ExecutorService)field(service, "worker")).shutdownNow();
        }
        System.out.println("PASS " + mode + " assertions=" + assertions);
    }
}
