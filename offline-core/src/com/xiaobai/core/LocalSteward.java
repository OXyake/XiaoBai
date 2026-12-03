package com.xiaobai.core;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.TimeZone;

/** Single-owner local steward. AlarmManager is only an adapter, not the policy clock. */
public final class LocalSteward implements LocalRouter.Extension {
    public static final long LATE_GRACE_MS = 5 * 60000L;
    public interface Store { StewardState load() throws Exception; void save(StewardState state) throws Exception; }
    public interface Port {
        void schedule(long at); // zero cancels the single wakeup
        boolean busy();
        boolean available();
        void ring(String text);
        void hourly(String text);
        void status(String text);
    }
    private final Store store;
    private final Port port;
    private StewardState state;
    private final ArrayList<Long> ringing = new ArrayList<Long>();
    private boolean healthy = true;
    public LocalSteward(Store store, Port port) {
        this.store=store; this.port=port;
        try { state=store.load(); if (state==null) throw new IllegalStateException("empty_state"); }
        catch (Exception e) { state=new StewardState(); healthy=false; port.status("管家存储损坏或不可读，未覆盖原数据；请修复存储后重启服务"); }
    }
    public StewardState snapshot() { return state.copy(); }
    public boolean healthy() { return healthy; }
    public boolean ringing() { return !ringing.isEmpty(); }
    public void dismiss() { ringing.clear(); }
    public boolean quiet(long now, TimeZone zone) {
        return now < state.quietUntil || (state.dnd && StewardTime.quiet(now,zone,state.quietStart,state.quietEnd));
    }
    @Override public Decision route(String text, boolean admitted, boolean woke, long now) {
        TimeZone zone=TimeZone.getDefault();
        if (text.isEmpty() && woke && quiet(now,zone)) return new Decision("ignore","","",0,false);
        if (ringing() && text.matches("停止|停下|别吵|安静"))
            return new Decision("steward","停止闹钟","",104,woke);
        if (text.matches("(?:取消|删掉|删除|不要)闹钟(?:了)?"))
            return new Decision("reply", "要取消几号闹钟？可以说取消十三号闹钟，或者取消所有闹钟。", "", 104, woke);
        StewardCommand c=StewardCommand.parse(text,now,zone);
        if (c==null) return null;
        // Mutations need the normal wake/session gate. Only a ringing response bypasses it.
        if (!admitted && !(ringing() && (c.ringResponse() || text.equals("停止"))))
            return new Decision("ignore","","",0,false);
        return new Decision("steward",text,"",104,admitted&&woke);
    }
    private boolean commit(StewardState next) {
        try { store.save(next.copy()); state=next; return true; }
        catch (Exception e) { port.status("管家保存失败，未确认新设置"); return false; }
    }
    public String command(String raw,long now,TimeZone zone) {
        StewardCommand c=StewardCommand.parse(raw,now,zone);
        if (c==null) return "请说完整的管家指令。";
        if (!c.error.isEmpty()) return c.error;
        if (!healthy) return "管家存储未就绪，设置没有变更。";
        if (c.kind.equals("list")) return list(zone);
        if (c.kind.equals("settings")) return "整点报时"+(state.hourly?"已开启":"已关闭")
                +"，夜间勿扰"+(state.dnd?"已开启":"已关闭")+"，时间为"+state.quietStart/60+"点到"+state.quietEnd/60
                +"点，当前"+(quiet(now,zone)?"勿扰中":"非勿扰")+"。明确设置的闹钟仍会响铃。";
        if (c.kind.equals("dismiss")) { boolean active=ringing(); dismiss(); return active?"好的，闹钟已停止。":"当前没有正在响铃的闹钟。"; }
        if (c.kind.equals("snooze")&&!ringing()) return "当前没有正在响铃的闹钟。";
        StewardState n=state.copy(); String response;
        if (c.kind.equals("create")) {
            // Retire old one-shot history only when capacity is needed.
            if (n.alarms.size()>=StewardState.MAX_ALARMS) {
                for (int i=n.alarms.size()-1;i>=0;i--) if (!n.alarms.get(i).status.equals("scheduled")) n.alarms.remove(i);
            }
            if (n.alarms.size()>=StewardState.MAX_ALARMS || n.nextId>=1000000000L) return "闹钟数量已达上限，请先删除旧闹钟。";
            StewardState.Alarm a=new StewardState.Alarm(); a.id=n.nextId++; a.at=c.at; a.daily=c.daily; a.hour=c.hour; a.minute=c.minute; a.label=c.label;
            n.alarms.add(a); response="已保存"+a.id+"号闹钟，"+c.label+(c.label.isEmpty()?"":"，")+(a.daily?"每天"+a.hour+"点"+a.minute+"分":StewardTime.display(a.at,zone))+"。";
        } else if (c.kind.equals("delete")) {
            boolean found=false;
            for (int i=n.alarms.size()-1;i>=0;i--) if (n.alarms.get(i).id==c.id) { n.alarms.remove(i); found=true; }
            if (!found) return "没有这个编号的闹钟，请先查询闹钟。";
            response="已删除"+c.id+"号闹钟。";
        } else if (c.kind.equals("clear")) { n.alarms.clear(); response="已删除所有闹钟。";
        } else if (c.kind.equals("snooze")) {
            // Snooze the occurrence, preserving a daily alarm's next civil-time recurrence.
            for (Long id:ringing) {
                StewardState.Alarm original=null;
                for (StewardState.Alarm a:n.alarms) if (a.id==id.longValue()) original=a;
                if (original==null) continue;
                if (original.daily) {
                    if (n.alarms.size()>=StewardState.MAX_ALARMS || n.nextId>=1000000000L) return "闹钟数量已达上限，稍后提醒未设置。";
                    StewardState.Alarm a=new StewardState.Alarm(); a.id=n.nextId++; a.at=now+300000L; a.hour=-1; n.alarms.add(a);
                } else { original.at=now+300000L; original.status="scheduled"; original.hour=-1; }
            }
            response="好的，五分钟后再叫你。";
        } else if (c.kind.equals("hourly_on")) { n.hourly=true; n.hourlyHandled=0; response="已开启整点报时，忙碌或勿扰时会跳过。";
        } else if (c.kind.equals("hourly_off")) { n.hourly=false; response="已关闭整点报时。";
        } else if (c.kind.equals("dnd_on")) { n.dnd=true; response="已开启夜间勿扰，明确设置的闹钟仍会响铃。";
        } else if (c.kind.equals("dnd_off")) { n.dnd=false; n.quietUntil=0; response="已关闭勿扰。";
        } else if (c.kind.equals("quiet_now")) {
            n.quietUntil=StewardTime.next(now,zone,n.quietEnd/60,n.quietEnd%60);
            response="晚安，勿扰持续到"+StewardTime.display(n.quietUntil,zone)+"，闹钟仍会响铃。";
        } else if (c.kind.equals("window")) { n.quietStart=c.start; n.quietEnd=c.end; n.dnd=true; response="夜间勿扰时间已保存并开启。";
        } else return "暂不支持这条管家指令。";
        if (!commit(n)) return "保存失败，管家设置没有确认，请稍后重试。";
        if (c.kind.equals("snooze") || c.kind.equals("clear") || c.kind.equals("delete")) dismiss();
        try { reschedule(now,zone); }
        catch (RuntimeException e) { return "设置已保存，但系统调度失败；请重启服务后查询确认。"; }
        return response;
    }
    private String list(TimeZone zone) {
        ArrayList<StewardState.Alarm> sorted=new ArrayList<StewardState.Alarm>(state.alarms);
        Collections.sort(sorted,new Comparator<StewardState.Alarm>() {
            @Override public int compare(StewardState.Alarm a,StewardState.Alarm b) { return a.at<b.at?-1:a.at==b.at?0:1; }
        });
        if (sorted.isEmpty()) return "目前没有闹钟。";
        StringBuilder b=new StringBuilder(); int shown=0;
        for (StewardState.Alarm a:sorted) {
            if (shown++==5) { b.append("其余").append(sorted.size()-5).append("个可按编号删除。"); break; }
            b.append(a.id).append("号，").append(a.daily?"每天"+a.hour+"点"+a.minute+"分":StewardTime.display(a.at,zone))
                    .append(a.status.equals("missed")?"，已错过":a.status.equals("fired")?"，已触发":"，待响铃").append("。");
        }
        return b.toString();
    }
    /** Boot/time-change calls recompute daily civil times; one-shots keep their absolute instant. */
    public void recover(long now,TimeZone zone,boolean clockChanged) {
        if (!healthy) { port.schedule(0); return; }
        if (clockChanged) {
            StewardState n=state.copy();
            for (StewardState.Alarm a:n.alarms) if (a.daily && a.at>now) a.at=StewardTime.next(now,zone,a.hour,a.minute);
            n.hourlyHandled=0;
            if (!commit(n)) { port.schedule(now+60000L); return; }
        }
        tick(now,zone,0);
    }
    /** Delivered alarm time is not trusted as 'now'. Duplicate and stale events are harmless. */
    public void tick(long now,TimeZone zone,long expected) {
        if (!healthy) { port.schedule(0); return; }
        StewardState n=state.copy(); ArrayList<Long> due=new ArrayList<Long>(); boolean changed=false;
        for (StewardState.Alarm a:n.alarms) {
            if (!a.status.equals("scheduled") || a.at>now) continue;
            // Wait at most the grace period for the audio transport, not the ASR engine.
            if (now-a.at<=LATE_GRACE_MS && !port.available()) continue;
            boolean fresh=now-a.at<=LATE_GRACE_MS;
            if (fresh) due.add(Long.valueOf(a.id));
            else port.status("闹钟 "+a.id+" 已错过，未补响");
            a.status=fresh?"fired":"missed";
            if (a.daily) { a.at=StewardTime.next(now,zone,a.hour,a.minute); a.status="scheduled"; }
            changed=true;
        }
        // Hourly output only from the matching current whole-hour delivery, never boot/restart catch-up.
        java.util.Calendar c=StewardTime.calendar(expected,zone);
        boolean hour=n.hourly && expected>0 && expected<=now && now-expected<60000L
                && c.get(java.util.Calendar.MINUTE)==0 && c.get(java.util.Calendar.SECOND)==0
                && c.get(java.util.Calendar.MILLISECOND)==0 && expected>n.hourlyHandled;
        if (hour) { n.hourlyHandled=expected; changed=true; }
        if (changed && !commit(n)) { port.schedule(now+60000L); return; }
        // Consumption is durable BEFORE requesting playback: crash recovery is at-most-once, not a replay storm.
        if (!due.isEmpty()) {
            ringing.clear(); ringing.addAll(due);
            StringBuilder label = new StringBuilder();
            for (Long id : due) for (StewardState.Alarm a : state.alarms)
                if (a.id == id.longValue() && !a.label.isEmpty()) {
                    if (label.length() > 0) label.append("、");
                    label.append(a.label);
                    break;
                }
            port.ring(label.length() > 0
                    ? "提醒时间到了，" + label + "。可以说我醒了，或者再睡五分钟。"
                    : "闹钟时间到了，该起床或处理提醒啦。可以说我醒了，或者再睡五分钟。");
        } else if (hour && port.available() && !port.busy() && !ringing() && !quiet(now,zone)) {
            port.hourly("现在是"+c.get(java.util.Calendar.HOUR_OF_DAY)+"点整。记得喝点水，活动一下哦。");
        }
        reschedule(now,zone);
    }
    public void reschedule(long now,TimeZone zone) {
        if (!healthy) { port.schedule(0); return; }
        long at=state.hourly?StewardTime.nextHour(now,zone):Long.MAX_VALUE;
        for (StewardState.Alarm a:state.alarms) if (a.status.equals("scheduled"))
            at=Math.min(at,a.at<=now?now+10000L:a.at);
        if (state.dnd) {
            at=Math.min(at,StewardTime.next(now,zone,state.quietStart/60,state.quietStart%60));
            at=Math.min(at,StewardTime.next(now,zone,state.quietEnd/60,state.quietEnd%60));
        }
        if (state.quietUntil>now) at=Math.min(at,state.quietUntil);
        port.schedule(at==Long.MAX_VALUE?0:at);
    }
}
