"""Real StandaloneBrain on a local JVM; Android/ASR/HTTP/file boundaries doubled.

No ADB, JNI, network, credentials, services or hardware are used. Production
source is copied verbatim except explicit file-boundary paths and redacted
built-in credentials. All fixture output uses [REDACTED].
"""
import json
import os
from pathlib import Path
import re
import subprocess
import tempfile
import unittest
from urllib.parse import parse_qs, urlsplit

ROOT = Path(__file__).resolve().parents[1]
SOURCE = ROOT / 'player/src/com/xiaobai/player/StandaloneBrain.java'
SCRATCH = Path(os.environ.get('TMPDIR', '/root/.hermes/cache/scratch'))

STUBS = {
'android/os/Looper.java': r'''package android.os;
import java.util.concurrent.*;
public class Looper {
 private static final Looper MAIN = new Looper();
 private static final ExecutorService EXEC = Executors.newSingleThreadExecutor(new ThreadFactory(){public Thread newThread(Runnable r){Thread t=new Thread(r,"AndroidMain");t.setDaemon(true);return t;}});
 public static Looper getMainLooper(){return MAIN;}
 public static Looper myLooper(){return "AndroidMain".equals(Thread.currentThread().getName())?MAIN:null;}
 public static void check(){if(myLooper()!=MAIN)throw new AssertionError("Not on Android main Looper");}
 public static void post(Runnable r){EXEC.execute(r);}
 public static void sync(final Runnable r)throws Exception{if(myLooper()==MAIN){r.run();return;}EXEC.submit(r).get(3,TimeUnit.SECONDS);}
 public static void flush()throws Exception{sync(new Runnable(){public void run(){}});}
}''',
'android/os/Handler.java': r'''package android.os;
import java.util.*;
public class Handler {
 private static final List<Delayed> DELAYED=new ArrayList<Delayed>();
 private static class Delayed {final Handler owner;final Runnable r;Delayed(Handler h,Runnable r){owner=h;this.r=r;}}
 public Handler(){}public Handler(Looper l){}
 public boolean post(Runnable r){Looper.post(r);return true;}
 public boolean postDelayed(Runnable r,long delay){synchronized(DELAYED){DELAYED.add(new Delayed(this,r));}return true;}
 public void removeCallbacksAndMessages(Object token){synchronized(DELAYED){for(Iterator<Delayed> it=DELAYED.iterator();it.hasNext();)if(it.next().owner==this)it.remove();}}
 public void removeCallbacks(Runnable r){synchronized(DELAYED){for(Iterator<Delayed> it=DELAYED.iterator();it.hasNext();)if(it.next().r==r)it.remove();}}
 public static void fireDelayed()throws Exception{List<Delayed> copy;synchronized(DELAYED){copy=new ArrayList<Delayed>(DELAYED);DELAYED.clear();}for(final Delayed d:copy)Looper.sync(d.r);}
}''',
'android/os/SystemClock.java': 'package android.os;public class SystemClock {public static long elapsedRealtime(){return System.nanoTime()/1000000;}public static long uptimeMillis(){return elapsedRealtime();}}',
'android/os/BatteryManager.java': 'package android.os;public class BatteryManager {public static final String EXTRA_LEVEL="level",EXTRA_SCALE="scale",EXTRA_STATUS="status";public static final int BATTERY_STATUS_CHARGING=2,BATTERY_STATUS_FULL=5;}',
'android/content/Context.java': r'''package android.content;
public class Context {
 public static Intent battery;
 public Intent registerReceiver(Object receiver,IntentFilter filter){return battery;}
 public Context getApplicationContext(){return this;}
 public void sendBroadcast(Intent i){android.os.Looper.check();}
}''',
'android/content/IntentFilter.java': 'package android.content;public class IntentFilter {public IntentFilter(String a){}}',
'android/content/Intent.java': r'''package android.content;
import java.util.*;
public class Intent {
 public static final String ACTION_BATTERY_CHANGED="android.intent.action.BATTERY_CHANGED";
 public final Map<String,Object> extras=new HashMap<String,Object>();private String action;
 public Intent(String a){action=a;}public String getAction(){return action;}
 public Intent putExtra(String k,int v){extras.put(k,Integer.valueOf(v));return this;}
 public Intent putExtra(String k,String v){extras.put(k,v);return this;}
 public int getIntExtra(String k,int d){Object v=extras.get(k);return v instanceof Integer?((Integer)v).intValue():d;}
 public String getStringExtra(String k){Object v=extras.get(k);return v==null?null:String.valueOf(v);}
}''',
'android/util/Log.java': 'package android.util;public class Log {public static int i(String t,String m){return 0;}public static int w(String t,String m){return 0;}public static int e(String t,String m){return 0;}public static int e(String t,String m,Throwable e){return 0;}}',
'android/util/Base64.java': 'package android.util;public class Base64 {public static final int NO_WRAP=2;public static String encodeToString(byte[] b,int flags){return java.util.Base64.getEncoder().encodeToString(b);}}',
'org/json/JSONObject.java': r'''package org.json;
import java.util.*;
public class JSONObject {
 final Map<String,Object> values;
 public JSONObject(){values=new LinkedHashMap<String,Object>();}
 @SuppressWarnings("unchecked") public JSONObject(String s){Object v=new Parser(s).parse();if(!(v instanceof Map))throw new IllegalArgumentException("Not an object");values=(Map<String,Object>)v;}
 JSONObject(Map<String,Object> v){values=v;}
 public JSONObject put(String k,Object v){values.put(k,v);return this;}
 public Object get(String k){if(!values.containsKey(k))throw new IllegalArgumentException("Missing "+k);return wrap(values.get(k));}
 static Object wrap(Object v){if(v instanceof Map)return new JSONObject((Map<String,Object>)v);if(v instanceof List)return new JSONArray((List<Object>)v);return v;}
 public JSONObject getJSONObject(String k){return (JSONObject)get(k);}public JSONArray getJSONArray(String k){return (JSONArray)get(k);}
 public JSONObject optJSONObject(String k){Object v=wrap(values.get(k));return v instanceof JSONObject?(JSONObject)v:null;}
 public JSONArray optJSONArray(String k){Object v=wrap(values.get(k));return v instanceof JSONArray?(JSONArray)v:null;}
 public String getString(String k){return String.valueOf(get(k));}public long getLong(String k){return ((Number)get(k)).longValue();}
 public String optString(String k){return optString(k,"");}public String optString(String k,String d){Object v=values.get(k);return v==null?d:String.valueOf(v);}
 public int optInt(String k){return optInt(k,0);}public int optInt(String k,int d){Object v=values.get(k);return v instanceof Number?((Number)v).intValue():d;}
 public boolean optBoolean(String k,boolean d){Object v=values.get(k);return v instanceof Boolean?((Boolean)v).booleanValue():d;}
 public String toString(){return render(values);}
 static String render(Object v){if(v instanceof JSONObject)return render(((JSONObject)v).values);if(v instanceof JSONArray)return render(((JSONArray)v).values);if(v==null)return "null";if(v instanceof String)return "\""+((String)v).replace("\\","\\\\").replace("\"","\\\"").replace("\n","\\n")+"\"";if(v instanceof Map){StringBuilder b=new StringBuilder("{");for(Object k:((Map)v).keySet()){if(b.length()>1)b.append(',');b.append(render(k)).append(':').append(render(((Map)v).get(k)));}return b.append('}').toString();}if(v instanceof List){StringBuilder b=new StringBuilder("[");for(Object x:(List)v){if(b.length()>1)b.append(',');b.append(render(x));}return b.append(']').toString();}return String.valueOf(v);}
 static class Parser {
  final String s;int p;Parser(String s){this.s=s;}
  void space(){while(p<s.length()&&Character.isWhitespace(s.charAt(p)))p++;}
  Object parse(){space();if(p>=s.length())throw new IllegalArgumentException("Empty JSON");char c=s.charAt(p);if(c=='{'){p++;Map<String,Object> m=new LinkedHashMap<String,Object>();space();if(s.charAt(p)=='}'){p++;return m;}while(true){space();String k=string();space();if(s.charAt(p++)!=':')throw new IllegalArgumentException("Colon");m.put(k,parse());space();char end=s.charAt(p++);if(end=='}')return m;if(end!=',')throw new IllegalArgumentException("Comma");}}if(c=='['){p++;List<Object> a=new ArrayList<Object>();space();if(s.charAt(p)==']'){p++;return a;}while(true){a.add(parse());space();char end=s.charAt(p++);if(end==']')return a;if(end!=',')throw new IllegalArgumentException("Comma");}}if(c=='"')return string();if(s.startsWith("true",p)){p+=4;return Boolean.TRUE;}if(s.startsWith("false",p)){p+=5;return Boolean.FALSE;}if(s.startsWith("null",p)){p+=4;return null;}int start=p;while(p<s.length()&&"-0123456789.eE+".indexOf(s.charAt(p))>=0)p++;if(start==p)throw new IllegalArgumentException("Invalid JSON");return Long.valueOf(s.substring(start,p));}
  String string(){if(s.charAt(p++)!='"')throw new IllegalArgumentException("String");StringBuilder b=new StringBuilder();while(p<s.length()){char c=s.charAt(p++);if(c=='"')return b.toString();if(c=='\\'){c=s.charAt(p++);if(c=='n')c='\n';else if(c=='r')c='\r';else if(c=='t')c='\t';else if(c=='u'){c=(char)Integer.parseInt(s.substring(p,p+4),16);p+=4;}}b.append(c);}throw new IllegalArgumentException("Unclosed string");}
 }
}''',
'org/json/JSONArray.java': r'''package org.json;
import java.util.*;
public class JSONArray {
 final List<Object> values;
 public JSONArray(){values=new ArrayList<Object>();}
 @SuppressWarnings("unchecked") public JSONArray(String s){values=(List<Object>)new JSONObject.Parser(s).parse();}
 JSONArray(List<Object> v){values=v;}
 public JSONArray put(Object v){values.add(v);return this;}public int length(){return values.size();}
 public JSONObject getJSONObject(int i){return (JSONObject)JSONObject.wrap(values.get(i));}public String getString(int i){return String.valueOf(values.get(i));}
 public String toString(){return JSONObject.render(values);}
}''',
'com/xiaobai/player/PlayerService.java': r'''package com.xiaobai.player;
import android.content.*;import android.os.*;import java.util.*;
public class PlayerService extends Context {
 private static volatile PlayerService current;private static volatile long generation=1;
 public static volatile boolean isTTS=false;
 public volatile boolean alive=true;public boolean busy=false;
 public final List<String> events=Collections.synchronizedList(new ArrayList<String>());
 public PlayerService(){current=this;}
 public static long interactionGeneration(){return generation;}public static void invalidateVoiceReplies(){generation++;}
 public boolean acceptsInteraction(long g){return alive&&current==this&&g==generation;}
 public long beginVoiceInteraction(){Looper.check();generation++;busy=false;return generation;}
 public void markConversationActive(){}
 public boolean isMediaBusy(){return busy;}
 public boolean handleAlarm(String text,long g){Looper.check();if(!text.contains("闹钟")||!acceptsInteraction(g))return false;events.add("ALARM|"+text);return true;}
 private void scoped(final long g,final Runnable r){Runnable guarded=new Runnable(){public void run(){Looper.check();if(acceptsInteraction(g))r.run();}};if(Looper.myLooper()==Looper.getMainLooper())guarded.run();else new Handler(Looper.getMainLooper()).post(guarded);}
 public void applyLocalAction(final String a,final long g){scoped(g,new Runnable(){public void run(){events.add("ACTION|"+a);if("stop".equals(a)){busy=false;generation++;}else if("pause".equals(a))busy=false;else if("resume".equals(a))busy=true;}});}
 public void speakForGeneration(final String s,long g){scoped(g,new Runnable(){public void run(){events.add("TTS|"+s);}});}
 public void playForGeneration(final String u,final String title,long g){scoped(g,new Runnable(){public void run(){events.add("PLAY|"+u+"|"+title);busy=true;}});}
 public void emitForGeneration(final Intent i,long g){scoped(g,new Runnable(){public void run(){events.add("EMIT|"+i.getAction()+"|"+i.getIntExtra("count",i.getIntExtra("status",-1)));}});}
 public void sendBroadcast(Intent i){events.add("UNSCOPED|broadcast");events.add("EMIT|"+i.getAction()+"|"+i.getIntExtra("count",i.getIntExtra("status",-1)));}
 public void playUrl(String u,String t){events.add("UNSCOPED|play");events.add("PLAY|"+u+"|"+t);busy=true;}
 public void stopPlayback(String why){events.add("UNSCOPED|stop");events.add("ACTION|stop");generation++;busy=false;}
 public void destroy(){alive=false;generation++;}
}''',
'com/xiaobai/player/OfflineTts.java': r'''package com.xiaobai.player;
public class OfflineTts {private static PlayerService service;public static void init(android.content.Context s){service=(PlayerService)s;}public static boolean speak(String s){service.events.add("UNSCOPED|tts");service.events.add("TTS|"+s);return true;}}''',
'com/neovisionaries/ws/client/WebSocketException.java': 'package com.neovisionaries.ws.client;public class WebSocketException extends Exception {public WebSocketException(String s){super(s);}}',
'com/neovisionaries/ws/client/WebSocketAdapter.java': 'package com.neovisionaries.ws.client;public class WebSocketAdapter {public void onTextMessage(WebSocket w,String t){}public void onError(WebSocket w,WebSocketException e){}}',
'com/xiaobai/player/VerifiedTls.java': (ROOT / 'player/src/com/xiaobai/player/VerifiedTls.java').read_text(),
'com/neovisionaries/ws/client/WebSocketFactory.java': 'package com.neovisionaries.ws.client;public class WebSocketFactory {public static javax.net.ssl.SSLSocketFactory applied;public static boolean verifies=true;public WebSocketFactory setConnectionTimeout(int t){return this;}public void setSSLContext(javax.net.ssl.SSLContext s){}public void setVerifyHostname(boolean v){verifies=v;}public WebSocketFactory setSSLSocketFactory(javax.net.ssl.SSLSocketFactory f){applied=f;return this;}public WebSocket createSocket(String u){return new WebSocket();}}',
'com/neovisionaries/ws/client/WebSocket.java': r'''package com.neovisionaries.ws.client;
import java.util.concurrent.*;
public class WebSocket {
 public static volatile String text="";public static volatile CountDownLatch entered,release;public static int connects=0;public static boolean disconnected=false;
 private WebSocketAdapter listener;
 public void addListener(WebSocketAdapter l){listener=l;}
 public void connect()throws Exception{connects++;if(entered!=null){entered.countDown();if(!release.await(3,TimeUnit.SECONDS))throw new Exception("Fixture ASR timeout");}}
 public static int frames=0;
 public void sendText(String frame){frames++;if(frame.contains("\"status\":2"))listener.onTextMessage(this,"{\"code\":0,\"data\":{\"status\":2,\"result\":{\"ws\":[{\"cw\":[{\"w\":\""+text+"\"}]}]}}}");}
 public void disconnect(){disconnected=true;}
}''',
'FixtureTransport.java': r'''import java.net.*;import java.io.*;import java.util.*;import java.util.concurrent.*;import javax.net.ssl.*;import java.security.cert.Certificate;
public class FixtureTransport {
 public static final List<String> urls=Collections.synchronizedList(new ArrayList<String>());
 public static final Map<String,Queue<Response>> responses=new HashMap<String,Queue<Response>>();
 public static class Response {public final String text;public final int code;public final CountDownLatch entered,release;public Response(String t,int c){this(t,c,null,null);}public Response(String t,int c,CountDownLatch e,CountDownLatch r){text=t;code=c;entered=e;release=r;}}
 public static synchronized void add(String host,Response r){Queue<Response> q=responses.get(host);if(q==null){q=new ArrayDeque<Response>();responses.put(host,q);}q.add(r);}
 public static void install(){URL.setURLStreamHandlerFactory(new URLStreamHandlerFactory(){public URLStreamHandler createURLStreamHandler(final String protocol){return new URLStreamHandler(){protected URLConnection openConnection(URL u)throws IOException{urls.add(u.toString());try{u.toURI();}catch(Exception e){throw new IOException("Invalid fixture URI");}Response r; synchronized(FixtureTransport.class){Queue<Response> q=responses.get(u.getHost());r=q==null?null:q.poll();}if(r==null)throw new IOException("No fixture response; real network forbidden");return new Connection(u,r);}};}});}
 static class Connection extends HttpsURLConnection {
  final Response response;boolean waited=false;public static SSLSocketFactory applied;Connection(URL u,Response r){super(u);response=r;}
  public void setSSLSocketFactory(SSLSocketFactory f){super.setSSLSocketFactory(f);applied=f;}
  void waitResponse()throws IOException{if(waited)return;waited=true;if(response.entered!=null){response.entered.countDown();try{if(!response.release.await(3,TimeUnit.SECONDS))throw new IOException("Fixture HTTP timeout");}catch(InterruptedException e){Thread.currentThread().interrupt();throw new IOException("Fixture interrupted");}}}
  public int getResponseCode()throws IOException{waitResponse();return response.code;}
  public InputStream getInputStream()throws IOException{waitResponse();if(response.code!=200||response.text==null)throw new IOException("Fixture HTTP failure");return new ByteArrayInputStream(response.text.getBytes("UTF-8"));}
  public OutputStream getOutputStream(){return new ByteArrayOutputStream();}
  public void connect(){}public void disconnect(){}public boolean usingProxy(){return false;}
  public String getCipherSuite(){return "fixture";}public Certificate[] getLocalCertificates(){return null;}public Certificate[] getServerCertificates(){return null;}
 }
}''',
'StandaloneHarness.java': r'''import com.xiaobai.player.*;import android.os.*;import java.lang.reflect.*;
public class StandaloneHarness {
 static void intent(final StandaloneBrain b,final String s,final long g)throws Exception{Looper.sync(new Runnable(){public void run(){try{Method m=StandaloneBrain.class.getDeclaredMethod("handleIntent",String.class,long.class);m.setAccessible(true);m.invoke(b,s,g);}catch(Exception e){throw new RuntimeException(e);}}});}
 static void settle()throws Exception{Thread.sleep(150);Looper.flush();}
 static void dump(PlayerService s,StandaloneBrain b)throws Exception{Looper.flush();synchronized(s.events){for(String e:s.events)System.out.println(e);}for(String u:FixtureTransport.urls)System.out.println("REQUEST|"+u);Field f=StandaloneBrain.class.getDeclaredField("isAwake");f.setAccessible(true);System.out.println("WAKE|"+f.get(b));}
 static void reset(PlayerService s)throws Exception{try{StandaloneBrain.class.getMethod("resetForService",PlayerService.class).invoke(null,s);}catch(NoSuchMethodException ignored){}}
 public static void main(String[] args)throws Exception{
  FixtureTransport.install();javax.net.ssl.SSLSocketFactory originalFactory=javax.net.ssl.HttpsURLConnection.getDefaultSSLSocketFactory();javax.net.ssl.HostnameVerifier originalVerifier=javax.net.ssl.HttpsURLConnection.getDefaultHostnameVerifier();PlayerService s=new PlayerService();StandaloneBrain b=StandaloneBrain.getInstance(s);
  try{
   if("tls_defaults".equals(args[0])){
    if(originalFactory!=javax.net.ssl.HttpsURLConnection.getDefaultSSLSocketFactory()||originalVerifier!=javax.net.ssl.HttpsURLConnection.getDefaultHostnameVerifier())throw new AssertionError("constructing the real router must not replace global TLS or hostname defaults");
    System.out.println("TLS_DEFAULTS|unchanged");
   }else if("tls_per_connection".equals(args[0])){
    com.neovisionaries.ws.client.WebSocket.text="公子小哥";b.processAudio(new byte[16000],PlayerService.interactionGeneration());settle();
    if(com.neovisionaries.ws.client.WebSocketFactory.applied!=VerifiedTls.socketFactory()||!com.neovisionaries.ws.client.WebSocketFactory.verifies)throw new AssertionError("authenticated WSS must use VerifiedTls and retain hostname verification");
    FixtureTransport.add("ai.newbee.bond",new FixtureTransport.Response("{\"choices\":[{\"message\":{\"content\":\"测试回答\"}}]}",200));
    intent(b,"公子小哥，帮我设计一个游戏规则",PlayerService.interactionGeneration());settle();
    if(FixtureTransport.Connection.applied!=VerifiedTls.socketFactory())throw new AssertionError("authenticated HTTPS must set VerifiedTls on the exact connection");
    System.out.println("TLS_CONNECTIONS|verified_https_and_wss");
   }else if("missing_asr_config".equals(args[0])){b.processAudio(new byte[16000],PlayerService.interactionGeneration());settle();System.out.println("CONNECTS|"+com.neovisionaries.ws.client.WebSocket.connects);}
   else if("asr_race".equals(args[0])){
    final StandaloneBrain captured=b;final long g=PlayerService.interactionGeneration();
    com.neovisionaries.ws.client.WebSocket.text="公子小哥，你真棒";
    com.neovisionaries.ws.client.WebSocket.entered=new java.util.concurrent.CountDownLatch(1);
    com.neovisionaries.ws.client.WebSocket.release=new java.util.concurrent.CountDownLatch(1);
    Thread worker=new Thread(new Runnable(){public void run(){captured.processAudio(new byte[16000],g);}},"FixtureASR");worker.start();
    if(!com.neovisionaries.ws.client.WebSocket.entered.await(2,java.util.concurrent.TimeUnit.SECONDS))throw new AssertionError("ASR not entered");
    intent(b,"停止",PlayerService.interactionGeneration());s.events.clear();com.neovisionaries.ws.client.WebSocket.release.countDown();worker.join(3000);if(worker.isAlive())throw new AssertionError("ASR did not terminate");settle();System.out.println("FRAMES|"+com.neovisionaries.ws.client.WebSocket.frames);
   }
   else if("battery".equals(args[0])){android.content.Context.battery=new android.content.Intent(android.content.Intent.ACTION_BATTERY_CHANGED).putExtra("level",Integer.parseInt(args[1])).putExtra("scale",Integer.parseInt(args[2]));intent(b,"还有多少电",PlayerService.interactionGeneration());settle();}
   else if("config_valid".equals(args[0])){com.neovisionaries.ws.client.WebSocket.text="公子小哥，现在几点";b.processAudio(new byte[16000],PlayerService.interactionGeneration());settle();System.out.println("CONNECTS|"+com.neovisionaries.ws.client.WebSocket.connects);}
   else if("worker_asr".equals(args[0])){final StandaloneBrain captured=b;final long g=PlayerService.interactionGeneration();com.neovisionaries.ws.client.WebSocket.text="公子小哥，提醒闹钟";Thread worker=new Thread(new Runnable(){public void run(){captured.processAudio(new byte[16000],g);}},"FixtureASR");worker.start();worker.join(3000);settle();}
   else if("async_race".equals(args[0])){
    final java.util.concurrent.CountDownLatch entered=new java.util.concurrent.CountDownLatch(1),release=new java.util.concurrent.CountDownLatch(1);
    String mode=args[1];String host="music".equals(mode)?"music.163.com":("weather".equals(mode)?"wttr.in":"ai.newbee.bond");
    String payload="weather".equals(mode)?"小雨 +8°C 12km/h":("music".equals(mode)?"{\"result\":{\"songs\":[{\"id\":11,\"name\":\"迟到歌曲\"}]}}":"{\"choices\":[{\"message\":{\"content\":\"迟到回答\"}}]}");
    FixtureTransport.add(host,new FixtureTransport.Response(payload,200,entered,release));
    intent(b,"music".equals(mode)?"公子小哥，播放测试歌":("weather".equals(mode)?"公子小哥，天气预报":"公子小哥，宇宙有多大"),PlayerService.interactionGeneration());
    if(!entered.await(2,java.util.concurrent.TimeUnit.SECONDS))throw new AssertionError("Async fixture did not enter");
    PlayerService old=s;
    if("replace".equals(args[2])){s=new PlayerService();b=StandaloneBrain.getInstance(s);}else if("destroy".equals(args[2]))s.destroy();else intent(b,"停止",PlayerService.interactionGeneration());
    old.events.clear();s.events.clear();release.countDown();settle();Thread.sleep(100);Handler.fireDelayed();
    if(old!=s){s.events.addAll(old.events);System.out.println("OLD_OWNER_CHECKED|true");}
   }
   else if("playlist".equals(args[0])){String songs="{\"result\":{\"songs\":[{\"id\":11,\"name\":\"第一首\"},{\"id\":12,\"name\":\"第二首\"}]}}";FixtureTransport.add("music.163.com",new FixtureTransport.Response(songs,200));intent(b,"公子小哥，放点儿歌听听看",PlayerService.interactionGeneration());settle();s.events.clear();intent(b,"下一首",PlayerService.interactionGeneration());settle();intent(b,"下一首",PlayerService.interactionGeneration());settle();}
   else if("sleep".equals(args[0])){intent(b,args[1],PlayerService.interactionGeneration());intent(b,"播放测试歌",PlayerService.interactionGeneration());settle();}
   else if("latent_head_helper".equals(args[0])){
    try{java.lang.reflect.Method m=StandaloneBrain.class.getDeclaredMethod("turnHead",int.class,long.class);m.setAccessible(true);m.invoke(b,0,PlayerService.interactionGeneration());}
    catch(NoSuchMethodException removed){System.out.println("HEAD_HELPER|removed");}
    try{Class<?> task=Class.forName("com.xiaobai.player.StandaloneBrain$CenterTask");java.lang.reflect.Constructor<?> c=task.getDeclaredConstructor(StandaloneBrain.class,long.class);c.setAccessible(true);((Runnable)c.newInstance(b,PlayerService.interactionGeneration())).run();}
    catch(ClassNotFoundException removed){System.out.println("CENTER_TASK|removed");}
    settle();
   }
   else if("head_race".equals(args[0])){intent(b,"公子小哥，你真棒",PlayerService.interactionGeneration());intent(b,"停止",PlayerService.interactionGeneration());s.events.clear();Handler.fireDelayed();Thread.sleep(2700);}
   else if("noise".equals(args[0])){intent(b,"公子小哥",PlayerService.interactionGeneration());s.events.clear();java.lang.reflect.Field f=StandaloneBrain.class.getDeclaredField("wakeExpireTime");f.setAccessible(true);long before=f.getLong(b);for(String noise:new String[]{"。","嗯","我","啊"})intent(b,noise,PlayerService.interactionGeneration());settle();System.out.println("NOISE_REFRESH|"+(before!=f.getLong(b)));}
   else if("lifecycle".equals(args[0])){try{StandaloneBrain.class.getMethod("touchWake").invoke(b);settle();System.out.println("TOUCH|true");Field awake=StandaloneBrain.class.getDeclaredField("isAwake");awake.setAccessible(true);System.out.println("TOUCH_AWAKE|"+awake.get(b));StandaloneBrain.class.getMethod("resetForService",PlayerService.class).invoke(null,s);StandaloneBrain rebound=StandaloneBrain.getInstance(s);System.out.println("RESET|"+(rebound!=b));b=rebound;}catch(NoSuchMethodException e){System.out.println("LIFECYCLE|missing");}}
   else if("owner".equals(args[0])){PlayerService old=s;s=new PlayerService();StandaloneBrain rebound=StandaloneBrain.getInstance(s);System.out.println("REBIND|"+(b!=rebound));intent(rebound,"公子小哥，现在几点",PlayerService.interactionGeneration());b=rebound;}
   else if("clock_zone".equals(args[0])){java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("UTC"));java.util.Calendar c=java.util.Calendar.getInstance(java.util.TimeZone.getTimeZone("Asia/Shanghai"));int h=c.get(java.util.Calendar.HOUR_OF_DAY);System.out.println("CLOCK_EXPECT|"+"现在是北京时间"+(h<12?"上午":(h<18?"下午":"晚上"))+(h%12==0?12:h%12)+"点");intent(b,"现在几点",PlayerService.interactionGeneration());settle();}
   else if("weather".equals(args[0])){FixtureTransport.add("wttr.in",new FixtureTransport.Response(args[1],Integer.parseInt(args[2])));intent(b,"公子小哥，天气预报",PlayerService.interactionGeneration());settle();}
   else if("utterance".equals(args[0])){intent(b,args[1],PlayerService.interactionGeneration());settle();}
   else throw new AssertionError("Unknown fixture scenario");
   dump(s,b);
  }finally{reset(s);}
 }
}''',
}


class StandaloneRegression(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.temp = tempfile.TemporaryDirectory(prefix='xiaobai-standalone-jvm-', dir=SCRATCH)
        cls.work = Path(cls.temp.name)
        sources = []
        for name, code in STUBS.items():
            path = cls.work / name
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text(code, encoding='utf-8')
            sources.append(str(path))
        source = SOURCE.read_text(encoding='utf-8')
        source = re.sub(r'(private String xfyun(?:AppId|ApiKey|ApiSecret) = ")([^"]*)(";)',
                        lambda m: m.group(1) + ('[REDACTED]' if m.group(2) else '') + m.group(3), source)
        for production, fixture in [('/data/local/tmp/xiaobai-config.json', 'fixture-config.json'),
                                    ('/data/local/tmp/xiaobai-qa.json', 'fixture-qa.json'),
                                    ('/sys/class/power_supply/battery/capacity', 'fixture-capacity')]:
            source = source.replace(production, str(cls.work / fixture))
        path = cls.work / 'com/xiaobai/player/StandaloneBrain.java'
        path.write_text(source, encoding='utf-8')
        sources.append(str(path))
        sources.append(str(ROOT / 'player/src/com/xiaobai/player/EmotionPolicy.java'))
        sources.append(str(ROOT / 'player/src/com/xiaobai/player/EmotionReplies.java'))
        result = subprocess.run(['javac', '-encoding', 'UTF-8', '-Xlint:none', '-d', str(cls.work), *sources], capture_output=True, text=True)
        if result.returncode:
            raise RuntimeError(result.stderr)

    @classmethod
    def tearDownClass(cls):
        cls.temp.cleanup()

    def run_case(self, *args):
        qa = self.work / 'fixture-qa.json'
        qa.write_text(json.dumps([{'keywords': ['天空为什么是蓝'], 'aliases': ['蓝天的秘密'], 'answer': '天空的测试解释', 'face': 136},
                                  {'keywords': ['月亮为什么跟着人走'], 'answer': '月亮的测试解释', 'face': 136}]), encoding='utf-8')
        config = self.work / 'fixture-config.json'
        if args[0] in ('async_race', 'asr_race', 'worker_asr', 'config_valid', 'tls_per_connection'):
            config.write_text(json.dumps({'xfyun_appid': '[REDACTED]', 'xfyun_api_key': '[REDACTED]',
                                         'xfyun_api_secret': '[REDACTED]', 'llm_api_key': '[REDACTED]'}), encoding='utf-8')
        elif config.exists():
            config.unlink()
        result = subprocess.run(['java', '-cp', str(self.work), 'StandaloneHarness', *args], capture_output=True, text=True, timeout=12)
        self.assertEqual(0, result.returncode, result.stdout + result.stderr)
        return result.stdout.splitlines()

    def test_router_construction_leaves_global_tls_defaults_unchanged(self):
        self.assertIn('TLS_DEFAULTS|unchanged', self.run_case('tls_defaults'))

    def test_authenticated_connections_use_verified_tls_per_connection(self):
        self.assertIn('TLS_CONNECTIONS|verified_https_and_wss', self.run_case('tls_per_connection'))

    def test_music_and_llm_late_results_cannot_restart_after_stop(self):
        for mode in ['music', 'llm']:
            with self.subTest(mode=mode):
                events = self.run_case('async_race', mode, 'stop')
                self.assertFalse(any(e.startswith(('PLAY|', 'TTS|', 'EMIT|', 'UNSCOPED|')) for e in events), events)

    def test_beijing_time_uses_explicit_shanghai_timezone(self):
        events = self.run_case('clock_zone')
        expected = next(e.split('|', 1)[1] for e in events if e.startswith('CLOCK_EXPECT|'))
        self.assertTrue(any(e.startswith('TTS|' + expected) for e in events), events)

    def test_battery_uses_observed_scale_and_rejects_invalid_values(self):
        events = self.run_case('battery', '17', '100')
        self.assertTrue(any('TTS|当前电量百分之17' in e and '请及时充电' in e for e in events), events)
        self.assertIn('EMIT|com.gowild.action.face_gif|133', events)
        events = self.run_case('battery', '100', '200')
        self.assertTrue(any('TTS|当前电量百分之50' in e for e in events), events)
        for level, scale in [('101', '100'), ('-1', '100'), ('1', '0')]:
            events = self.run_case('battery', level, scale)
            self.assertTrue(any(e.startswith('TTS|') and '无法' in e for e in events), events)
            self.assertFalse(any('百分之100' in e for e in events), events)

    def test_existing_asr_config_is_loaded_without_modifying_its_values(self):
        events = self.run_case('config_valid')
        self.assertIn('CONNECTS|1', events)
        self.assertTrue(any(e.startswith('TTS|现在是北京时间') for e in events), events)
        saved = json.loads((self.work / 'fixture-config.json').read_text(encoding='utf-8'))
        for key in ['xfyun_appid', 'xfyun_api_key', 'xfyun_api_secret']:
            self.assertEqual('[REDACTED]', saved[key])

    def test_missing_llm_config_is_honest_without_unauthorized_request(self):
        events = self.run_case('utterance', '公子小哥，宇宙有多大')
        self.assertTrue(any(e.startswith('TTS|') and '配置' in e and '无法' in e for e in events), events)
        self.assertFalse(any(e.startswith(('REQUEST|', 'UNSCOPED|')) for e in events), events)

    def test_wake_filler_preserves_command_and_noise_does_not_refresh_session(self):
        for text in ['喂，公子小哥，向左看一下吧', '小哥小哥！', '喂，公子小哥呀']:
            with self.subTest(text=text):
                events = self.run_case('utterance', text)
                if '向左' in text:
                    self.assertFalse(any(e.startswith('EMIT|com.gowild.action.turn') for e in events), events)
                    self.assertTrue(any(e.startswith('TTS|') and '头部运动暂时关闭' in e for e in events), events)
                else:
                    self.assertTrue(any('zaine.mp3' in e for e in events), events)
                self.assertFalse(any(e.startswith(('REQUEST|', 'UNSCOPED|')) for e in events), events)
        events = self.run_case('noise')
        self.assertIn('NOISE_REFRESH|false', events)
        self.assertFalse(any(e.startswith(('PLAY|', 'TTS|', 'EMIT|', 'REQUEST|')) for e in events), events)

    def test_all_async_results_and_heads_are_guarded_by_generation_and_owner(self):
        for mode in ['music', 'llm', 'weather']:
            for outcome in ['stop', 'destroy', 'replace']:
                with self.subTest(mode=mode, outcome=outcome):
                    events = self.run_case('async_race', mode, outcome)
                    self.assertFalse(any(e.startswith(('PLAY|', 'TTS|', 'EMIT|', 'UNSCOPED|')) for e in events), events)
                    if outcome == 'replace':
                        self.assertIn('OLD_OWNER_CHECKED|true', events)

    def test_stop_during_asr_sends_no_more_frames_or_late_effects(self):
        events = self.run_case('asr_race')
        self.assertIn('FRAMES|0', events)
        self.assertFalse(any(e.startswith(('PLAY|', 'TTS|', 'EMIT|', 'UNSCOPED|')) for e in events), events)

    def test_asr_worker_dispatches_intent_and_alarm_hook_on_main(self):
        events = self.run_case('worker_asr')
        self.assertIn('ALARM|提醒闹钟', events)
        self.assertFalse(any(e.startswith(('REQUEST|', 'UNSCOPED|')) for e in events), events)

    def test_playlist_next_uses_top_five_cache_and_reports_end_honestly(self):
        events = self.run_case('playlist')
        requests = [e.split('|', 1)[1] for e in events if e.startswith('REQUEST|')]
        self.assertEqual(1, len(requests), events)
        self.assertEqual(['5'], parse_qs(urlsplit(requests[0]).query)['limit'])
        self.assertEqual(['经典儿歌'], parse_qs(urlsplit(requests[0]).query)['s'])
        self.assertEqual(1, sum(e.startswith('PLAY|') and 'id=12.mp3' in e for e in events), events)
        self.assertTrue(any(e.startswith('TTS|') and '没有' in e and '下一首' in e for e in events), events)
        self.assertFalse(any(e.startswith('UNSCOPED|') for e in events), events)

    def test_qa_natural_aliases_remain_local(self):
        for text, answer in [('为什么天空是蓝色的呀', '天空的测试解释'), ('蓝天的秘密', '天空的测试解释'),
                             ('月亮为啥一直跟着我走呢', '月亮的测试解释')]:
            with self.subTest(text=text):
                events = self.run_case('utterance', '公子小哥，' + text)
                self.assertIn('TTS|' + answer, events)
                self.assertFalse(any(e.startswith(('REQUEST|', 'UNSCOPED|')) for e in events), events)

    def test_sleep_stops_audio_and_closes_session_without_replaying_ack(self):
        for text in ['公子小哥，去睡觉吧', '公子小哥，休息一下', '公子小哥，晚安']:
            with self.subTest(text=text):
                events = self.run_case('sleep', text)
                self.assertIn('ACTION|stop', events)
                self.assertIn('WAKE|false', events)
                self.assertFalse(any(e.startswith(('PLAY|', 'TTS|', 'REQUEST|', 'UNSCOPED|')) for e in events), events)

    def test_touch_wake_and_service_reset_have_lifecycle_hooks(self):
        events = self.run_case('lifecycle')
        self.assertIn('TOUCH|true', events)
        self.assertIn('TOUCH_AWAKE|true', events)
        self.assertIn('RESET|true', events)
        self.assertIn('WAKE|false', events)
        # The receiver owns single/double-tap audio. A queued state-only wake
        # must never replace its double-tap prompt with a second wake sound.
        self.assertFalse(any(e.startswith(('PLAY|', 'TTS|', 'REQUEST|', 'UNSCOPED|')) for e in events), events)

    def test_new_service_rebinds_brain_and_executes_only_on_current_owner(self):
        events = self.run_case('owner')
        self.assertIn('REBIND|true', events)
        self.assertTrue(any(e.startswith('TTS|现在是北京时间') for e in events), events)
        self.assertFalse(any(e.startswith('UNSCOPED|') for e in events), events)

    def test_delayed_head_action_is_cancelled_by_stop(self):
        events = self.run_case('head_race')
        self.assertFalse(any(e.startswith(('EMIT|', 'UNSCOPED|')) for e in events), events)

    def test_weather_failures_never_invent_sunshine_or_read_error_page(self):
        for payload, code in [('', '200'), ('service unavailable', '503'), ('<html>error</html>', '200')]:
            with self.subTest(code=code, payload=payload):
                events = self.run_case('weather', payload, code)
                speech = [e for e in events if e.startswith('TTS|')]
                self.assertEqual(['TTS|暂时无法查询天气，请稍后再试。'], speech)
                self.assertFalse(any('晴朗' in e or e.startswith('UNSCOPED|') for e in events), events)

    def test_weather_url_encodes_percent_and_plus_and_reports_observed_result(self):
        events = self.run_case('weather', '小雨 +8°C 12km/h', '200')
        requests = [e.split('|', 1)[1] for e in events if e.startswith('REQUEST|')]
        self.assertEqual(1, len(requests))
        self.assertEqual(['%C+%t+%w'], parse_qs(urlsplit(requests[0]).query)['format'])
        self.assertTrue(any(e.startswith('TTS|') and '小雨 +8°C' in e for e in events), events)
        self.assertFalse(any(e.startswith('UNSCOPED|') for e in events), events)

    def test_resume_is_explicit_not_pause_toggle(self):
        events = self.run_case('utterance', '公子小哥，继续播放')
        self.assertIn('ACTION|resume', events)
        self.assertFalse(any(e.startswith(('REQUEST|', 'UNSCOPED|', 'TTS|')) for e in events), events)

    def test_volume_complaints_and_requests_dispatch_once(self):
        for text, action in [('声音太大', 'vol_down'), ('音量太小', 'vol_up'), ('听不清', 'vol_up'),
                             ('小点声', 'vol_down'), ('声音大一点', 'vol_up'), ('音量降低', 'vol_down')]:
            with self.subTest(text=text):
                events = self.run_case('utterance', '公子小哥，' + text)
                self.assertEqual(['ACTION|' + action], [e for e in events if e.startswith('ACTION|')])
                self.assertFalse(any(e.startswith(('REQUEST|', 'UNSCOPED|', 'PLAY|', 'TTS|')) for e in events), events)

    def test_local_time_date_and_unknown_battery_bypass_wake(self):
        for text, expected in [('现在几点', '现在是北京时间'), ('报时', '现在是北京时间'),
                               ('今天几日', '今天是'), ('礼拜几', '今天是'),
                               ('还有多少电', '无法'), ('充满了吗', '无法')]:
            with self.subTest(text=text):
                events = self.run_case('utterance', text)
                self.assertTrue(any(e.startswith('TTS|') and expected in e for e in events), events)
                self.assertFalse(any(e.startswith(('REQUEST|', 'UNSCOPED|')) or '百分之100' in e for e in events), events)

    def test_missing_asr_config_fails_honestly_without_connecting(self):
        events = self.run_case('missing_asr_config')
        self.assertIn('CONNECTS|0', events)
        self.assertTrue(any(e.startswith('TTS|') and '配置' in e and '无法' in e for e in events), events)
        self.assertFalse(any(e.startswith('UNSCOPED|') for e in events), events)

    def test_pause_bypasses_wake_without_toggling_or_speaking(self):
        for text in ['暂停', '暂停一下', '停一下', '先停一会儿', '公子小哥，暂停']:
            with self.subTest(text=text):
                events = self.run_case('utterance', text)
                self.assertIn('ACTION|pause', events)
                self.assertFalse(any(e.startswith(('PLAY|', 'TTS|', 'REQUEST|', 'UNSCOPED|')) for e in events), events)

    def test_emergency_stop_bypasses_wake_and_never_plays_ack(self):
        for text in ['停止', '闭嘴', '别放了', '别说了', '不要播放了', '公子小哥，停止']:
            with self.subTest(text=text):
                events = self.run_case('utterance', text)
                self.assertIn('ACTION|stop', events)
                self.assertIn('WAKE|false', events)
                self.assertFalse(any(e.startswith(('PLAY|', 'TTS|', 'REQUEST|', 'UNSCOPED|')) for e in events), events)

    def test_compound_and_suffix_wake_execute_scoped_time_query(self):
        for text in ['公子小哥，现在几点了？', '现在几点了，公子小哥！']:
            with self.subTest(text=text):
                events = self.run_case('utterance', text)
                self.assertTrue(any(e.startswith('TTS|现在是北京时间') for e in events), events)
                self.assertFalse(any('zaine.mp3' in e or e.startswith('UNSCOPED|') for e in events), events)


if __name__ == '__main__':
    unittest.main(verbosity=2)
