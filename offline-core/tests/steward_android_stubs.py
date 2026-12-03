"""Deterministic framework-only doubles shared by lifecycle and P3 tests."""

def extend(stubs):
    stubs['android/app/AlarmManager.java'] = '''package android.app;
public class AlarmManager {public static final int RTC_WAKEUP=0;public int sets,cancels;public long at;public PendingIntent pending;public boolean fail;
public void setExact(int t,long when,PendingIntent p){if(fail)throw new SecurityException();if(t!=RTC_WAKEUP)throw new AssertionError();sets++;at=when;pending=p;}public void cancel(PendingIntent p){cancels++;at=0;pending=null;}}'''
    stubs['android/app/PendingIntent.java'] = '''package android.app;
public class PendingIntent {public static final int FLAG_UPDATE_CURRENT=1;public android.content.Intent intent;public int code;
public static PendingIntent getActivity(android.content.Context c,int n,android.content.Intent i,int f){return new PendingIntent();}
public static PendingIntent getService(android.content.Context c,int n,android.content.Intent i,int f){PendingIntent p=new PendingIntent();p.intent=i;p.code=n;return p;}}'''
    stubs['android/util/AtomicFile.java'] = '''package android.util;
import java.io.*;
public class AtomicFile {final File base,backup;public AtomicFile(File b){base=b;backup=new File(b.getPath()+".bak");}
public FileInputStream openRead()throws IOException{if(backup.exists()){base.delete();backup.renameTo(base);}return new FileInputStream(base);}
public FileOutputStream startWrite()throws IOException{if(base.exists()){if(backup.exists())base.delete();else if(!base.renameTo(backup))throw new IOException();}return new FileOutputStream(base);}
public void finishWrite(FileOutputStream o)throws IOException{o.close();backup.delete();}
public void failWrite(FileOutputStream o)throws IOException{o.close();base.delete();backup.renameTo(base);}}'''
    stubs['android/os/PowerManager.java'] = stubs['android/os/PowerManager.java'].replace(
        'public void acquire(){', 'public void acquire(long timeout){acquire();}public void acquire(){')
    stubs['android/content/Context.java'] = stubs['android/content/Context.java'].replace(
        'public class Context {', 'public class Context {public static final String ALARM_SERVICE="alarm";private android.app.AlarmManager _alarm;private android.app.AlarmManager alarmMgr(){if(_alarm==null)_alarm=new android.app.AlarmManager();return _alarm;}').replace(
        'return POWER_SERVICE.equals(k)?', 'return ALARM_SERVICE.equals(k)?alarmMgr():POWER_SERVICE.equals(k)?')
    stubs['android/content/Intent.java'] = stubs['android/content/Intent.java'].replace(
        'public class Intent {', '''public class Intent {public static final String ACTION_TIME_CHANGED="android.intent.action.TIME_SET",ACTION_TIMEZONE_CHANGED="android.intent.action.TIMEZONE_CHANGED",ACTION_MY_PACKAGE_REPLACED="android.intent.action.MY_PACKAGE_REPLACED",ACTION_BOOT_COMPLETED="android.intent.action.BOOT_COMPLETED";''')
    return stubs
