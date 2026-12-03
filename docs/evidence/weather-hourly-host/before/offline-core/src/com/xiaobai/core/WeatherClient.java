package com.xiaobai.core;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.content.pm.ServiceInfo;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.RemoteException;
import com.xiaobai.module.IWeatherEvents;
import com.xiaobai.module.IWeatherModule;
import com.xiaobai.module.WeatherContract;
import com.xiaobai.module.WeatherDates;
import java.util.List;
import java.util.UUID;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Optional weather port; owner explicitly connects/queries. Existing routing stays unchanged. */
public final class WeatherClient {
    public interface Listener {
        void connected();
        void unavailable(String reason);
        void result(long generation, JSONObject result);
        void failed(long generation, String reason);
    }
    private final Context context;
    private final Handler main;
    private final Listener listener;
    private Link link;
    private IWeatherModule remote;
    private boolean closed;
    private boolean requestDeviceIp;
    private String fallbackCity;
    private String requestId;
    private long generation;
    private final Runnable requestTimeout = new RequestTimeout(this);
    private static final class RequestTimeout implements Runnable {
        final WeatherClient owner;
        RequestTimeout(WeatherClient owner) { this.owner = owner; }
        public void run() {
            if (owner.requestId != null) { long old = owner.generation; owner.cancel(); owner.listener.failed(old, "timeout"); }
        }
    }
    public WeatherClient(Context context, Handler main, Listener listener) {
        if (main.getLooper() != Looper.getMainLooper()) throw new IllegalArgumentException("main_handler_required");
        this.context = context.getApplicationContext(); this.main = main; this.listener = listener;
    }
    private void owner() {
        if (Looper.myLooper() != main.getLooper()) throw new IllegalStateException("main_thread_required");
    }
    public boolean connect() {
        owner(); if (closed || link != null) return false;
        PackageManager packages = context.getPackageManager();
        try {
            List<ResolveInfo> matches = packages.queryIntentServices(new Intent(WeatherContract.ACTION), PackageManager.GET_META_DATA);
            ServiceInfo selected = null;
            if (matches != null) for (ResolveInfo match : matches) {
                ServiceInfo info = match.serviceInfo;
                if (info == null || !info.exported || !info.enabled || info.applicationInfo == null || !info.applicationInfo.enabled
                        || !WeatherContract.PERMISSION.equals(info.permission) || info.metaData == null
                        || info.metaData.getInt(WeatherContract.META_VERSION, 0) != WeatherContract.VERSION
                        || packages.checkSignatures(context.getPackageName(), info.packageName) != PackageManager.SIGNATURE_MATCH) continue;
                if (selected != null) { listener.unavailable("provider_ambiguous"); return false; }
                selected = info;
            }
            if (selected == null) { listener.unavailable("provider_missing"); return false; }
            Link current = new Link(this); link = current;
            Intent target = new Intent(WeatherContract.ACTION).setComponent(new ComponentName(selected.packageName, selected.name));
            current.bound = context.bindService(target, current, Context.BIND_AUTO_CREATE);
            if (!current.bound) { disconnect("bind_failed"); return false; }
            main.postDelayed(current.timeout, 5000);
            return true;
        } catch (RuntimeException e) { disconnect("bind_failed"); return false; }
    }
    public boolean ready() { owner(); return !closed && remote != null; }
    /** Coordinates are explicit/configured device location, never guessed from the host. */
    public static JSONObject request(String city, Double latitude, Double longitude, String timezone,
                                     String text, long now, boolean refresh) throws JSONException {
        WeatherDates.Range range = WeatherDates.parse(text, timezone, now);
        JSONObject q = new JSONObject().put("version", WeatherContract.VERSION).put("city", city)
                .put("days", range.days).put("offset", range.offset).put("force_refresh", refresh);
        if (range.date != null) q.put("date", range.date);
        if (latitude != null || longitude != null) {
            if (latitude == null || longitude == null) throw new IllegalArgumentException("coordinates_pair");
            q.put("latitude", latitude.doubleValue()).put("longitude", longitude.doubleValue()).put("timezone", timezone);
        }
        return q;
    }
    /** One in-flight query; replacement cancels the old one and ignores any late reply. */
    public boolean query(JSONObject request, long generation) {
        owner();
        if (!ready()) { listener.failed(generation, "not_connected"); return false; }
        String raw = request == null ? "" : request.toString();
        if (raw.length() < 2 || raw.length() > WeatherContract.MAX_REQUEST) { listener.failed(generation, "request_size"); return false; }
        cancel(); this.generation = generation;
        requestDeviceIp = "device_ip".equals(request.optString("location_mode", ""));
        JSONObject fallback = request.optJSONObject("fallback");
        fallbackCity = fallback == null ? null : fallback.optString("city", null);
        final String id = UUID.randomUUID().toString(); requestId = id;
        final Link current = link;
        IWeatherEvents callback = new Callback(this, current, id);
        main.postDelayed(requestTimeout, WeatherContract.TIMEOUT_MS);
        try {
            if (remote.query(id, raw, callback)) return true;
            requestId = null; main.removeCallbacks(requestTimeout); listener.failed(generation, "request_rejected");
        } catch (RemoteException | RuntimeException e) { disconnect("transport_failed"); }
        return false;
    }
    private static final class Callback extends IWeatherEvents.Stub {
        final WeatherClient owner; final Link link; final String id;
        Callback(WeatherClient owner, Link link, String id) { this.owner = owner; this.link = link; this.id = id; }
        public void onResult(String returnedId, String raw) {
            if (!id.equals(returnedId) || raw == null || raw.length() > WeatherContract.MAX_RESULT) return;
            owner.main.post(new Delivery(owner, link, id, raw));
        }
    }
    private static final class Delivery implements Runnable {
        final WeatherClient owner; final Link link; final String id, raw;
        Delivery(WeatherClient owner, Link link, String id, String raw) { this.owner = owner; this.link = link; this.id = id; this.raw = raw; }
        public void run() { owner.deliver(link, id, raw); }
    }
    private static final class BindTimeout implements Runnable {
        final WeatherClient owner; final Link link;
        BindTimeout(WeatherClient owner, Link link) { this.owner = owner; this.link = link; }
        public void run() { if (owner.link == link && owner.remote == null) owner.disconnect("bind_timeout"); }
    }
    private void deliver(Link current, String id, String raw) {
        if (closed || link != current || requestId == null || !requestId.equals(id)) return;
        long token = generation; requestId = null; main.removeCallbacks(requestTimeout);
        JSONObject value;
        try {
            value = new JSONObject(raw);
            if (value.getInt("version") != WeatherContract.VERSION || !(value.get("ok") instanceof Boolean)) throw new JSONException("result_version");
            if (value.getBoolean("ok")) {
                JSONArray days = value.getJSONArray("days");
                if (days.length() < 1 || days.length() > WeatherContract.MAX_DAYS || value.getString("speech").length() > 4000
                        || value.getLong("fetched_at_ms") <= 0 || !(value.get("stale") instanceof Boolean)) throw new JSONException("result_shape");
                JSONObject location = value.getJSONObject("location");
                WeatherDates.zone(location.getString("timezone"));
                if (requestDeviceIp && "configured_fallback".equals(location.optString("source"))) {
                    if (fallbackCity == null || !fallbackCity.equals(location.getString("requested_city"))
                            || !"configured_city".equals(location.getString("method"))
                            || !"network_location_failed".equals(value.getString("location_failure")))
                        throw new JSONException("fallback_provenance");
                } else if (requestDeviceIp) {
                    long now = System.currentTimeMillis();
                    Object fetched = location.get("fetched_at_ms"), expires = location.get("expires_at_ms");
                    if (!(fetched instanceof Long || fetched instanceof Integer)
                            || !(expires instanceof Long || expires instanceof Integer)) throw new JSONException("location_timestamp_type");
                    long at = ((Number)fetched).longValue(), until = ((Number)expires).longValue();
                    if (at <= 0 || now < at || now >= until || until - at != 600000L
                            || !"ipwho.is".equals(location.get("source"))
                            || !"egress_ip".equals(location.get("method"))
                            || !"city_approximate".equals(location.get("accuracy"))
                            || !location.getString("city").matches("[\\p{L}\\p{M} .'-]{1,64}")
                            || !location.getString("city").matches(".*\\p{L}.*")) throw new JSONException("location_provenance");
                    Object latitude = location.get("latitude"), longitude = location.get("longitude");
                    if (!(latitude instanceof Number) || !(longitude instanceof Number)) throw new JSONException("location_coordinates");
                    double lat = ((Number)latitude).doubleValue(), lon = ((Number)longitude).doubleValue();
                    if (Double.isNaN(lat) || Double.isInfinite(lat) || lat < -90 || lat > 90
                            || Double.isNaN(lon) || Double.isInfinite(lon) || lon < -180 || lon > 180)
                        throw new JSONException("location_coordinates");
                }
                String previous = null;
                for (int i = 0; i < days.length(); i++) {
                    JSONObject day = days.getJSONObject(i); String date = WeatherDates.plus(day.getString("date"), 0);
                    if (previous != null && !WeatherDates.plus(previous, 1).equals(date)) throw new JSONException("result_dates");
                    previous = date;
                    double min = day.getDouble("min_c"), max = day.getDouble("max_c");
                    if (Double.isNaN(min) || Double.isNaN(max) || min < -100 || max > 70 || min > max) throw new JSONException("result_temperature");
                }
            } else if (value.getString("error").length() > 80) throw new JSONException("result_error");
        } catch (JSONException | IllegalArgumentException e) { listener.failed(token, "invalid_result"); return; }
        listener.result(token, value);
    }
    public void cancel() {
        owner(); String old = requestId; requestId = null; main.removeCallbacks(requestTimeout);
        if (old != null && remote != null) try { remote.cancel(old); } catch (RemoteException | RuntimeException ignored) { }
    }
    private void disconnect(String reason) {
        long oldGeneration = generation; boolean pending = requestId != null;
        cancel(); remote = null; Link old = link; link = null;
        if (old != null) {
            main.removeCallbacks(old.timeout);
            if (old.bound) try { context.unbindService(old); } catch (RuntimeException ignored) { }
        }
        if (!closed) { if (pending) listener.failed(oldGeneration, reason); listener.unavailable(reason); }
    }
    public void close() { owner(); if (closed) return; closed = true; disconnect("closed"); }
    private static final class Link implements ServiceConnection {
        final WeatherClient owner;
        Link(WeatherClient owner) { this.owner = owner; timeout = new BindTimeout(owner, this); }
        boolean bound;
        final Runnable timeout;
        public void onServiceConnected(ComponentName name, IBinder binder) {
            if (owner.closed || owner.link != this) return;
            owner.main.removeCallbacks(timeout);
            try {
                IWeatherModule candidate = IWeatherModule.Stub.asInterface(binder);
                if (candidate == null || candidate.protocolVersion() != WeatherContract.VERSION) { owner.disconnect("protocol_mismatch"); return; }
                owner.remote = candidate;
            } catch (RemoteException | RuntimeException e) { owner.disconnect("provider_failed"); return; }
            owner.listener.connected();
        }
        public void onServiceDisconnected(ComponentName name) { if (owner.link == this) owner.disconnect("provider_died"); }
    }
}
