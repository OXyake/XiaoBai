package com.xiaobai.core;

import java.util.*;
import org.json.*;

/** Real pure-Java policies; fake clock, durable store and output port only. */
public final class StewardHarness {
    static final TimeZone Z=TimeZone.getTimeZone("Asia/Shanghai");
    static long time(String value) throws Exception {
        java.text.SimpleDateFormat f=new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss",Locale.US); f.setTimeZone(Z); return f.parse(value).getTime();
    }
    static void check(boolean v,String m) { if(!v)throw new AssertionError(m); }
    static class Store implements LocalSteward.Store {
        StewardState saved=new StewardState(); boolean fail,corrupt; int writes;
        public StewardState load()throws Exception {if(corrupt)throw new Exception();return StewardState.decode(saved.encode());}
        public void save(StewardState s)throws Exception {if(fail)throw new Exception();saved=StewardState.decode(s.encode());writes++;}
    }
    static class Port implements LocalSteward.Port {
        long at; int rings,hours; boolean busy,available=true,fail; String status="";
        public void schedule(long n){if(fail)throw new SecurityException();at=n;}
        public boolean busy(){return busy;}public boolean available(){return available;}
        public void ring(String t){rings++;}public void hourly(String t){hours++;}public void status(String t){status=t;}
    }
    static Store store; static Port p; static LocalSteward s; static long now;
    static String cmd(String t){return s.command(t,now,Z);}
    static StewardState.Alarm alarm(){return s.snapshot().alarms.get(0);}
    static void setup()throws Exception {TimeZone.setDefault(Z);now=time("2026-11-10 23:59:30");store=new Store();p=new Port();s=new LocalSteward(store,p);}
    static void parser(String mode)throws Exception {
        if(mode.equals("parse-chinese")) {
            for(String word:new String[]{"明天早上七点半叫我起床","设置明天早上7:30的闹钟","明天早上七点三十分叫醒我"}) {
                StewardCommand c=StewardCommand.parse(word,now,Z);check(c!=null&&c.error.isEmpty()&&c.at==time("2026-11-11 07:30:00"),word);
            }
            check(StewardCommand.number("二十三")==23&&StewardCommand.number("零五")==5,"numbers");
        } else if(mode.equals("parse-period")) {
            check(StewardCommand.parse("明天下午三点闹钟",now,Z).hour==15,"PM");
            check(StewardCommand.parse("明天上午十二点闹钟",now,Z).hour==0,"AM midnight");
            check(StewardCommand.parse("明天中午十二点闹钟",now,Z).hour==12,"noon");
            check(StewardCommand.parse("明天七点一刻闹钟",now,Z).minute==15,"quarter");
        } else if(mode.equals("parse-invalid")) {
            for(String word:new String[]{"明天25点闹钟","明天7点60分闹钟","明天下午13点闹钟","今天七点闹钟","零分钟后提醒我","121分钟后提醒我"}) {
                StewardCommand c=StewardCommand.parse(word,now,Z);check(c!=null&&!c.error.isEmpty(),word);
            }
        } else if(mode.equals("parse-negative")) {
            // Compound requests are refused whole: the second half must never be folded into the
            // alarm label (that silently lost "删除所有闹钟" and still created an alarm).
            for(String word:new String[]{"不要设置明天七点闹钟","他说明天七点闹钟","播放明天七点闹钟","设置明天七点闹钟然后删除所有闹钟","取消七点的闹钟","设置明天七点闹钟，然后帮我把所有闹钟删了","明天七点提醒我带伞然后关闭整点报时","十分钟后提醒我喝水然后删除所有闹钟",null})
                check(StewardCommand.parse(word,now,Z)==null,word);
            check(StewardCommand.parse(new String(new char[10000]),now,Z)==null,"bounded");
            // Absolute reminders stay supported (product behaviour: alarm labelled 吃药).
            StewardCommand medicine=StewardCommand.parse("明天七点提醒我吃药",now,Z);
            check(medicine!=null&&"吃药".equals(medicine.label)&&medicine.at==time("2026-11-11 07:00:00"),"absolute reminder");
        } else if(mode.equals("parse-relative")) {
            check(StewardCommand.parse("五分钟后提醒我",now,Z).at==now+300000,"relative");
            check(StewardCommand.parse("120分钟后设闹钟",now,Z).at==now+7200000,"relative max");
        } else throw new AssertionError(mode);
    }
    public static void main(String[] args)throws Exception {
        setup();String mode=args[0];
        if(mode.startsWith("parse-"))parser(mode);
        else if(mode.equals("midnight")) {
            cmd("零点闹钟");check(alarm().at==time("2026-11-11 00:00:00"),"cross midnight date");
            check(p.at==alarm().at,"exact scheduled");
        } else if(mode.equals("create-list-delete")) {
            check(cmd("明天七点闹钟").contains("1号"),"id ack");cmd("明天八点闹钟");
            check(cmd("查询闹钟").contains("2号"),"list");cmd("删除一号闹钟");
            check(s.snapshot().alarms.size()==1&&alarm().id==2,"stable IDs");cmd("删除所有闹钟");check(p.at==0,"cancel last");
        } else if(mode.equals("capacity")) {
            for(int i=0;i<20;i++)cmd("明天七点闹钟");check(cmd("明天八点闹钟").contains("上限"),"bounded");
            check(s.snapshot().alarms.size()==20,"no extra");
        } else if(mode.equals("durable-restart")) {
            cmd("明天七点闹钟");long at=alarm().at;s=new LocalSteward(store,p);s.recover(now,Z,false);
            check(alarm().at==at&&p.at==at,"restored");s.tick(at,Z,at);s=new LocalSteward(store,p);s.tick(at,Z,at);check(p.rings==1,"no duplicate restart");
        } else if(mode.equals("storage-failure")) {
            store.fail=true;check(cmd("明天七点闹钟").contains("失败"),"no success");check(s.snapshot().alarms.isEmpty()&&p.at==0,"no arm");
            store.fail=false;cmd("明天七点闹钟");long at=alarm().at;store.fail=true;s.tick(at,Z,at);
            check(p.rings==0&&alarm().status.equals("scheduled")&&p.at==at+60000,"consume failure retries silently");
            store.fail=false;s.tick(at+60000,Z,p.at);check(p.rings==1,"retry after durable commit");
        } else if(mode.equals("corrupt-store")) {
            store.corrupt=true;s=new LocalSteward(store,p);s.recover(now,Z,false);check(!s.healthy()&&p.at==0,"fail closed");cmd("明天七点闹钟");check(store.writes==0,"not overwritten");
        } else if(mode.equals("schema")) {
            cmd("明天七点闹钟");String raw=store.saved.encode();check(StewardState.decode(raw).alarms.size()==1,"roundtrip");
            String[] invalid={raw.replace("\"version\":1","\"version\":2"),raw.replace("\"hourly\":false","\"hourly\":\"false\""),raw.replace("\"id\":1","\"id\":0"),raw.replace("\"minute\":0","\"minute\":60"),"{}","null"};
            for(String v:invalid)try{StewardState.decode(v);throw new AssertionError(v);}catch(JSONException expected){}
            JSONObject o=new JSONObject(raw);o.getJSONArray("alarms").put(o.getJSONArray("alarms").get(0));try{StewardState.decode(o.toString());throw new AssertionError("duplicate");}catch(JSONException expected){}
        } else if(mode.equals("due-duplicate")) {
            cmd("明天七点闹钟");long at=alarm().at;s.tick(at-1,Z,at);check(p.rings==0,"early event");
            s.tick(at,Z,at);s.tick(at,Z,at);check(p.rings==1&&s.ringing(),"once");
        } else if(mode.equals("missed")) {
            cmd("明天七点闹钟");long at=alarm().at;s.tick(at+300001,Z,at);
            check(p.rings==0&&alarm().status.equals("missed")&&cmd("查询闹钟").contains("错过"),"no surprise catchup");
        } else if(mode.equals("grace-boundary")) {
            cmd("明天七点闹钟");long at=alarm().at;s.tick(at+300000,Z,at);check(p.rings==1,"inclusive grace");
        } else if(mode.equals("audio-unavailable")) {
            cmd("明天七点闹钟");long at=alarm().at;p.available=false;s.tick(at,Z,at);
            check(p.rings==0&&alarm().status.equals("scheduled")&&p.at==at+10000,"wait audio");
            p.available=true;s.tick(at+10000,Z,p.at);check(p.rings==1,"recovers");
        } else if(mode.equals("daily-next")) {
            cmd("每天七点闹钟");long at=alarm().at;s.tick(at,Z,at);
            check(alarm().at==time("2026-11-12 07:00:00")&&alarm().status.equals("scheduled"),"next civil day");
        } else if(mode.equals("daily-missed")) {
            cmd("每天七点闹钟");s.recover(time("2026-11-15 12:00:00"),Z,false);
            check(p.rings==0&&alarm().at==time("2026-11-16 07:00:00"),"no daily storm");
        } else if(mode.equals("snooze")) {
            cmd("明天七点闹钟");now=alarm().at;s.tick(now,Z,now);check(cmd("再睡五分钟").contains("五分钟"),"snooze ack");
            check(alarm().at==now+300000&&!s.ringing(),"same one-shot");s.tick(now+300000,Z,0);check(p.rings==2,"snoozed fire");
        } else if(mode.equals("daily-snooze")) {
            cmd("每天七点闹钟");now=alarm().at;s.tick(now,Z,now);long next=alarm().at;cmd("再睡五分钟");
            check(alarm().at==next&&s.snapshot().alarms.size()==2&&p.at==now+300000,"daily retained");
        } else if(mode.equals("same-time")) {
            cmd("明天七点闹钟");cmd("明天七点闹钟");now=alarm().at;s.tick(now,Z,now);check(p.rings==1,"coalesced");cmd("再睡五分钟");
            for(StewardState.Alarm a:s.snapshot().alarms)check(a.at==now+300000,"snooze group");
        } else if(mode.equals("dismiss")) {
            cmd("明天七点闹钟");now=alarm().at;s.tick(now,Z,now);cmd("我醒了");check(!s.ringing()&&cmd("再睡五分钟").contains("没有"),"dismiss");
        } else if(mode.equals("hourly-default")) {
            s.recover(now,Z,false);check(!s.snapshot().hourly&&!s.snapshot().dnd&&p.at==0,"quiet defaults");
            cmd("开启整点报时");check(p.at==time("2026-11-11 00:00:00"),"next whole hour");cmd("关闭整点报时");check(p.at==0,"off cancels");
        } else if(mode.equals("hourly-once")) {
            now=time("2026-11-10 09:10:00");cmd("开启整点报时");long at=p.at;s.tick(at,Z,at);s.tick(at,Z,at);
            check(p.hours==1,"duplicate hourly");s=new LocalSteward(store,p);s.tick(at,Z,at);check(p.hours==1,"restart hourly");
        } else if(mode.equals("hourly-busy")) {
            now=time("2026-11-10 09:10:00");cmd("开启整点报时");long at=p.at;p.busy=true;s.tick(at,Z,at);p.busy=false;s.tick(at+1000,Z,at);
            check(p.hours==0,"skip never defer into user session");
        } else if(mode.equals("hourly-stale")) {
            cmd("开启整点报时");long at=p.at;s.recover(at,Z,false);s.tick(at+60000,Z,at);check(p.hours==0,"no boot/catchup");
        } else if(mode.equals("hourly-alarm-priority")) {
            now=time("2026-11-10 09:10:00");cmd("开启整点报时");cmd("十点闹钟");long at=p.at;s.tick(at,Z,at);check(p.rings==1&&p.hours==0,"alarm priority");
        } else if(mode.equals("dnd-boundary")) {
            cmd("开启夜间勿扰");check(s.quiet(time("2026-11-10 22:00:00"),Z),"start inclusive");check(!s.quiet(time("2026-11-11 08:00:00"),Z),"end exclusive");
            check(!s.quiet(time("2026-11-10 21:59:59"),Z),"before");check(s.quiet(time("2026-11-11 07:59:59"),Z),"overnight");
            cmd("夜间勿扰从九点到十七点");check(s.quiet(time("2026-11-10 12:00:00"),Z),"same day");
            check(cmd("夜间勿扰从八点到八点").contains("不同"),"empty invalid");
        } else if(mode.equals("dnd-output")) {
            cmd("开启整点报时");cmd("开启夜间勿扰");long at=time("2026-11-11 00:00:00");s.tick(at,Z,at);check(p.hours==0,"quiet hourly");
            cmd("明天一点闹钟");at=alarm().at;s.tick(at,Z,at);check(p.rings==1,"explicit alarms bypass");
        } else if(mode.equals("goodnight")) {
            cmd("晚安");check(s.quiet(now,Z)&&!s.quiet(time("2026-11-11 08:00:00"),Z),"until morning");
            s=new LocalSteward(store,p);check(s.quiet(now,Z),"persists");cmd("退出勿扰");check(!s.quiet(now,Z),"disable");
        } else if(mode.equals("route-gate")) {
            LocalRouter r=new LocalRouter();r.setExtension(s);
            check(r.route("明天七点闹钟",false,false,now,50).kind.equals("ignore"),"no background mutation");
            check(r.route("公子小哥明天七点闹钟",false,false,now,50).kind.equals("steward"),"prefix");
            check(r.route("明天七点闹钟公子小哥",false,false,now,50).kind.equals("steward"),"suffix");
            cmd("晚安");check(r.route("公子小哥",false,false,now,50).kind.equals("ignore"),"quiet wake");
            check(r.route("公子小哥现在几点",false,false,now,50).kind.equals("time"),"explicit still works");
            cmd("明天七点闹钟");now=alarm().at;s.tick(now,Z,now);
            check(r.route("我醒了",false,false,now,50).kind.equals("steward"),"ring response no wake");
        } else if(mode.equals("timezone")) {
            cmd("每天七点闹钟");long old=alarm().at;TimeZone utc=TimeZone.getTimeZone("UTC");s.recover(now,utc,true);
            check(alarm().at!=old&&StewardTime.calendar(alarm().at,utc).get(Calendar.HOUR_OF_DAY)==7,"daily local zone");
            cmd("明天八点闹钟");long once=s.snapshot().alarms.get(1).at;s.recover(now,utc,true);check(s.snapshot().alarms.get(1).at==once,"one-shot fixed instant");
        } else if(mode.equals("dst")) {
            TimeZone ny=TimeZone.getTimeZone("America/New_York");java.text.SimpleDateFormat f=new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss",Locale.US);f.setTimeZone(ny);
            long before=f.parse("2026-03-07 07:00:00").getTime(), next=StewardTime.next(before,ny,7,0);
            check(next-before==23*3600000L,"spring civil not 24h");
            before=f.parse("2026-10-31 07:00:00").getTime();next=StewardTime.next(before,ny,7,0);check(next-before==25*3600000L,"fall civil not 24h");
            before=f.parse("2026-03-08 00:00:00").getTime();try{StewardTime.at(before,ny,0,2,30);throw new AssertionError("gap");}catch(IllegalArgumentException expected){}
        } else if(mode.equals("schedule-failure")) {
            p.fail=true;check(cmd("明天七点闹钟").contains("调度失败"),"honest scheduler result");check(s.snapshot().alarms.size()==1,"saved not lost");
        } else throw new AssertionError(mode);
        System.out.println("PASS "+mode);
    }
}
