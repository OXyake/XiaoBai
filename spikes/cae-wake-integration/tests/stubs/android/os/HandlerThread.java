package android.os;
public class HandlerThread extends Thread { private final Looper looper=new Looper(); public HandlerThread(String s){super(s);} public Looper getLooper(){return looper;} public void run(){} public boolean quit(){looper.executor.shutdownNow(); return true;} }
