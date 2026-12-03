package com.xiaobai.core;

import java.util.ArrayList;
import java.util.HashSet;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Versioned private snapshot. Copy-on-write means failed persistence cannot arm a new alarm. */
public final class StewardState {
    public static final int MAX_ALARMS = 20;
    public long nextId = 1, hourlyHandled, quietUntil;
    public boolean hourly, dnd;
    public int quietStart = 22 * 60, quietEnd = 8 * 60;
    public final ArrayList<Alarm> alarms = new ArrayList<Alarm>();
    public static final class Alarm {
        public long id, at;
        public int hour, minute;
        public boolean daily;
        public String status = "scheduled";
        public String label = "";
        Alarm copy() { Alarm a = new Alarm(); a.id=id; a.at=at; a.hour=hour; a.minute=minute; a.daily=daily; a.status=status; a.label=label; return a; }
    }
    public StewardState copy() {
        StewardState s = new StewardState();
        s.nextId=nextId; s.hourlyHandled=hourlyHandled; s.quietUntil=quietUntil;
        s.hourly=hourly; s.dnd=dnd; s.quietStart=quietStart; s.quietEnd=quietEnd;
        for (Alarm a : alarms) s.alarms.add(a.copy());
        return s;
    }
    public String encode() throws JSONException {
        JSONArray rows = new JSONArray();
        for (Alarm a : alarms) rows.put(new JSONObject().put("id",a.id).put("at",a.at)
                .put("hour",a.hour).put("minute",a.minute).put("daily",a.daily).put("status",a.status)
                .put("label",a.label));
        return new JSONObject().put("version",1).put("next_id",nextId).put("hourly",hourly)
                .put("hourly_handled",hourlyHandled).put("dnd",dnd).put("quiet_until",quietUntil)
                .put("quiet_start",quietStart).put("quiet_end",quietEnd).put("alarms",rows).toString();
    }
    private static long integer(JSONObject o, String key) throws JSONException {
        Object v=o.get(key);
        if (!(v instanceof Integer) && !(v instanceof Long)) throw new JSONException("integer_required:"+key);
        return ((Number)v).longValue();
    }
    private static boolean bool(JSONObject o,String key) throws JSONException {
        Object v=o.get(key); if (!(v instanceof Boolean)) throw new JSONException("boolean_required:"+key);
        return ((Boolean)v).booleanValue();
    }
    public static StewardState decode(String raw) throws JSONException {
        if (raw == null || raw.length() > 16384) throw new JSONException("snapshot_size");
        JSONObject o=new JSONObject(raw); StewardState s=new StewardState();
        if (integer(o,"version")!=1) throw new JSONException("snapshot_version");
        s.nextId=integer(o,"next_id"); s.hourly=bool(o,"hourly"); s.dnd=bool(o,"dnd");
        s.hourlyHandled=integer(o,"hourly_handled"); s.quietUntil=integer(o,"quiet_until");
        long start=integer(o,"quiet_start"), end=integer(o,"quiet_end");
        if (s.nextId<1 || s.nextId>1000000000L || start<0 || start>=1440 || end<0 || end>=1440
                || start==end || s.hourlyHandled<0 || s.quietUntil<0) throw new JSONException("snapshot_settings");
        s.quietStart=(int)start; s.quietEnd=(int)end;
        JSONArray rows=o.getJSONArray("alarms");
        if (rows.length()>MAX_ALARMS) throw new JSONException("snapshot_capacity");
        HashSet<Long> ids=new HashSet<Long>();
        for (int i=0;i<rows.length();i++) {
            JSONObject r=rows.getJSONObject(i); Alarm a=new Alarm();
            a.id=integer(r,"id"); a.at=integer(r,"at"); a.daily=bool(r,"daily");
            long hour=integer(r,"hour"), minute=integer(r,"minute");
            a.status=r.getString("status");
            a.label=r.optString("label","");
            if (a.label.length()>40) throw new JSONException("snapshot_alarm_label");
            if (a.id<1 || a.id>=s.nextId || !ids.add(Long.valueOf(a.id)) || a.at<=0
                    || hour < -1 || hour>23 || minute<0 || minute>59 || (a.daily && hour<0)
                    || !a.status.matches("scheduled|fired|missed")) throw new JSONException("snapshot_alarm");
            a.hour=(int)hour; a.minute=(int)minute; s.alarms.add(a);
        }
        return s;
    }
}
