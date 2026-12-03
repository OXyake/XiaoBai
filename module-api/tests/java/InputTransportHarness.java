import android.content.*;
import android.content.pm.*;
import android.os.*;
import com.xiaobai.module.*;
import com.xiaobai.input.LocalInputService;
import java.util.*;
import java.lang.reflect.*;

public final class InputTransportHarness {
    static final String RELEASE = "com.gowild.action.clickUp_action";
    static void check(boolean ok,String why){if(!ok)throw new AssertionError(why);}
    static final class Events extends ILocalEvents.Stub {
        final List<Bundle> values = new ArrayList<Bundle>();
        public void onEvent(Bundle b){values.add(b);}
    }
    static final class Listener implements ModuleClient.Listener {
        int connected, events;String reason;
        public void connected(int c){connected=c;}public void unavailable(String r){reason=r;}public void event(Bundle b){events++;}
    }
    static ResolveInfo info(String name) {
        ResolveInfo r=new ResolveInfo();r.serviceInfo=new ServiceInfo();r.serviceInfo.packageName=name;
        r.serviceInfo.metaData.putInt(LocalProtocol.META_VERSION,1);return r;
    }
    static Bundle event(String session) {
        Bundle b=new Bundle();b.putString("session",session);b.putInt("version",1);b.putInt("op",LocalProtocol.INPUT);
        b.putInt("kind",LocalProtocol.INPUT_PRESS);b.putLong("sequence",1);b.putLong("elapsed_ms",SystemClock.time);return b;
    }
    static Object field(Object o,String key)throws Exception{Field f=o.getClass().getDeclaredField(key);f.setAccessible(true);return f.get(o);}
    public static void main(String[] args)throws Exception {
        String mode=args[0];
        if(mode.equals("gate")) {
            InputGate g=new InputGate();
            check(g.accept(LocalProtocol.INPUT_PRESS,1,0,0),"first uptime-zero event");
            check(!g.accept(LocalProtocol.INPUT_PRESS,2,299,299),"299ms bounce");
            check(!g.accept(LocalProtocol.INPUT_PRESS,2,300,300),"consumed serial");
            check(g.accept(LocalProtocol.INPUT_PRESS,3,300,300),"300ms boundary");
            check(!g.accept(999,4,600,600),"unknown kind");
            check(!g.accept(LocalProtocol.INPUT_WAKE,4,601,600),"future");
            check(!g.accept(LocalProtocol.INPUT_WAKE,4,-1,600),"negative");
            check(!g.accept(LocalProtocol.INPUT_WAKE,4,0,751),"stale");
            check(g.accept(LocalProtocol.INPUT_WAKE,4,0,750),"age boundary");
            check(g.accept(LocalProtocol.INPUT_STOP,5,750,750),"stop priority");
            check(!g.accept(LocalProtocol.INPUT_WAKE,6,750,750),"stop wins");
            g.close();check(!g.accept(LocalProtocol.INPUT_STOP,7,2000,2000),"closed");
        } else if(mode.startsWith("provider-")) {
            LocalInputService p=new LocalInputService();
            p.failRegister=mode.equals("provider-register-failure");p.onCreate();
            ILocalModule remote=(ILocalModule)p.onBind(new Intent(LocalProtocol.INPUT_SERVICE));Events e=new Events();
            check(p.onBind(new Intent("wrong"))==null,"wrong service action");
            if(mode.equals("provider-session")) {
                p.emit(RELEASE,true,false);check(remote.open("a",e),"open");Handler.drain();check(e.values.isEmpty(),"no disconnected replay");
                SystemClock.time+=400;p.emit(RELEASE,true,false);check(e.values.size()==1,"current owner");
                remote.close("a");SystemClock.time+=400;p.emit(RELEASE,true,false);check(e.values.size()==1,"close suppresses");
                Handler.drain();Events second=new Events();check(remote.open("b",second),"reopen");
                SystemClock.time+=400;p.emit(RELEASE,true,false);check(second.values.size()==1 && second.values.get(0).getString("session").equals("b"),"new session");
                second.death.binderDied();SystemClock.time+=400;p.emit(RELEASE,true,false);check(second.values.size()==1,"death suppresses");
            } else if(mode.equals("provider-signature")) {
                Binder.uid=999;try{remote.open("bad",e);throw new AssertionError("unsigned accepted");}catch(SecurityException expected){}
                Binder.uid=100;p.denyPermission=true;try{remote.open("bad",e);throw new AssertionError("permission missing");}catch(SecurityException expected){}
                p.denyPermission=false;check(remote.open("good",e),"signed owner");
                check(!remote.command(new Bundle(),null),"no command executor");
                p.emit(RELEASE,false,false);p.emit(LocalProtocol.INPUT_WAKE_ACTION,false,false);check(e.values.isEmpty(),"ordinary sender filtered");
                p.emitPermission(RELEASE,LocalProtocol.PERMISSION,false);
                p.emitPermission(LocalProtocol.INPUT_WAKE_ACTION,"android.permission.DEVICE_POWER",false);
                check(e.values.isEmpty(),"system and app permissions remain distinct");
                check(p.registrations.get(0).permission.equals("android.permission.DEVICE_POWER"),"system power sender permission");
                check(p.registrations.get(1).permission.equals(LocalProtocol.PERMISSION),"signed wake sender permission");
            } else {
                check(remote.open("a",e),"open");
                if(mode.equals("provider-stop")) {
                    p.emit(RELEASE,true,false);p.emit(RELEASE,true,false);
                    check(e.values.size()==1 && e.values.get(0).getInt("kind")==LocalProtocol.INPUT_PRESS,"single normalized press");
                    check(e.values.get(0).size()==6 && e.values.get(0).getLong("elapsed_ms")==SystemClock.time,"primitive locally stamped envelope");
                } else if(mode.equals("provider-wake")) {
                    p.emit(LocalProtocol.INPUT_WAKE_ACTION,true,false);
                    check(e.values.size()==1 && e.values.get(0).getInt("kind")==LocalProtocol.INPUT_WAKE,"signed wake only");
                } else if(mode.equals("provider-sticky")) {
                    p.emit(RELEASE,true,true);p.emit(LocalProtocol.INPUT_WAKE_ACTION,true,true);p.emit("wrong",true,false);
                    check(e.values.isEmpty(),"sticky and wrong action inert");p.emit(RELEASE,true,false);check(e.values.size()==1,"fresh works");
                } else if(mode.equals("provider-destroy")) {
                    BroadcastReceiver late=p.registrations.get(0).r;p.onDestroy();p.onDestroy();late.onReceive(p,new Intent(RELEASE));
                    check(p.unregistered==2 && p.registrations.isEmpty() && e.values.isEmpty(),"paired cleanup and late delivery");
                } else if(mode.equals("provider-register-failure")) {
                    check(p.registrations.isEmpty(),"registration failure closed");p.onDestroy();check(p.unregistered==0,"no unmatched unregister");
                } else throw new AssertionError(mode);
            }
            p.onDestroy();
        } else if(mode.startsWith("client-")) {
            Context context=new Context();Listener listener=new Listener();
            ModuleClient client=new ModuleClient(context,new Handler(Looper.getMainLooper()),listener);
            if(mode.equals("client-discovery")) {
                context.packages.matches.add(info("hostile"));check(!client.connect(LocalProtocol.INPUT_SERVICE)&&context.binds==0,"wrong signer excluded");
                context.packages.matches.clear();context.packages.matches.add(info("one"));context.packages.matches.add(info("two"));
                check(!client.connect(LocalProtocol.INPUT_SERVICE)&&context.binds==0&&listener.reason.equals("provider_ambiguous"),"ambiguity closed");
                context.packages.matches.remove(1);context.packages.matches.get(0).serviceInfo.permission="other";
                check(!client.connect(LocalProtocol.INPUT_SERVICE),"wrong permission excluded");
                context.packages.matches.get(0).serviceInfo.permission=LocalProtocol.PERMISSION;
                check(client.connect(LocalProtocol.INPUT_SERVICE)&&context.binds==1,"unique signed discovery");
            } else {
                context.packages.matches.add(info("signed"));check(client.connect(LocalProtocol.INPUT_SERVICE),"connect");
                LocalInputService provider=new LocalInputService();provider.onCreate();
                client.onServiceConnected(new ComponentName("signed","Input"),provider.onBind(new Intent(LocalProtocol.INPUT_SERVICE)));
                check(client.ready()&&listener.connected==LocalProtocol.CAP_INPUT,"signed handshake");
                ILocalEvents callback=(ILocalEvents)field(client,"callback");String session=(String)field(client,"session");
                if(mode.equals("client-session")) {
                    callback.onEvent(event("wrong"));Bundle bad=event(session);bad.putInt("version",99);callback.onEvent(bad);Handler.drain();
                    check(listener.events==0,"wrong session/version");provider.emit(RELEASE,true,false);check(listener.events==0,"posted not inline");
                    Handler.drain();check(listener.events==1,"production provider to production client");
                } else if(mode.equals("client-bounded")) {
                    Bundle oversized=event(session);oversized.putString("bad",new String(new char[513]));callback.onEvent(oversized);
                    for(int i=0;i<1000;i++)callback.onEvent(event(session));
                    check(Handler.queue.size()==32,"bounded event queue");Handler.drain();check(listener.events==32,"bounded delivery");
                    callback.onEvent(event(session));Handler.drain();check(listener.events==33,"queue slot reclaimed");
                } else if(mode.equals("client-close")) {
                    callback.onEvent(event(session));client.close();Handler.drain();check(listener.events==0&&!client.ready(),"late queued event after close");
                    callback.onEvent(event(session));check(Handler.queue.isEmpty(),"closed callback no queue allocation");
                } else throw new AssertionError(mode);
                provider.onDestroy();
            }
            client.close();
        } else throw new AssertionError(mode);
        System.out.println("PASS "+mode);
    }
}
