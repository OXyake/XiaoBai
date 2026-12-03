package com.xiaobai.voice;

import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.net.ConnectivityManager;
import android.net.NetworkInfo;
import android.os.IBinder;
import android.os.RemoteException;
import android.util.Log;
import com.xiaobai.module.IVoiceModule;
import java.io.File;

public final class VoiceService extends Service {
    private static final String TAG = "XiaobaiVoiceService";
    private volatile XfyunEngine engine;

    @Override public void onCreate() {
        super.onCreate();
        engine = new XfyunEngine(new File(getFilesDir(), "config.json"));
        Log.i(TAG, "VoiceService created, iFlytek engine ready=" + engine.ready());
    }

    private boolean networkAvailable() {
        try {
            ConnectivityManager manager = (ConnectivityManager) getSystemService(Context.CONNECTIVITY_SERVICE);
            NetworkInfo network = manager == null ? null : manager.getActiveNetworkInfo();
            return network != null && network.isConnected();
        } catch (RuntimeException e) {
            // Fail closed when Android cannot report connectivity; never probe via DNS/TLS.
            return false;
        }
    }

    private final IVoiceModule.Stub binder = new IVoiceModule.Stub() {
        @Override public String transcribe(byte[] pcm, int count) throws RemoteException {
            XfyunEngine current = engine;
            if (current == null || !networkAvailable()) return "";
            if (!current.ready()) current.reload();
            return current.transcribe(pcm, count);
        }
        // 流式：用户在说话时就建连并持续喂帧，说完只剩末帧与最终结果。
        @Override public String streamBegin() throws RemoteException {
            XfyunEngine current = engine;
            if (current == null || !networkAvailable()) return "offline";
            if (!current.ready()) current.reload();
            String opened = current.beginStream();
            if (!opened.isEmpty()) Log.i(TAG, "streamBegin refused=" + opened);
            return opened;
        }
        @Override public String streamFeed(byte[] pcm, int count) throws RemoteException {
            XfyunEngine current = engine;
            if (current == null) return "";
            try { return current.feedStream(pcm, count); }
            catch (RuntimeException e) { return ""; }
        }
        @Override public String streamFinish() throws RemoteException {
            XfyunEngine current = engine;
            if (current == null) return "";
            try { return current.finishStream(); }
            catch (RuntimeException e) { return ""; }
        }
    };

    @Override public IBinder onBind(Intent intent) { return binder; }

    @Override public void onDestroy() {
        XfyunEngine current = engine;
        engine = null;
        if (current != null) current.close();
        super.onDestroy();
    }
}
