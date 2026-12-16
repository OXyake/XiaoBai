package com.xiaobai.player;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.util.Log;

public class TouchReceiver extends BroadcastReceiver {
    private static final String TAG = "XiaobaiPlayer";
    private final PlayerService service;
    private long lastTouchTime = 0;
    private int touchCount = 0;

    public TouchReceiver(PlayerService service) {
        this.service = service;
    }

    @Override
    public void onReceive(Context context, Intent intent) {
        String action = intent == null ? "" : intent.getAction();
        if ("com.gowild.action.clickUp_action".equals(action) || "com.gowild.action.voicecontrol.answer".equals(action)) {
            long now = System.currentTimeMillis();
            if (now - lastTouchTime < 2500) {
                touchCount++;
            } else {
                touchCount = 1;
            }
            lastTouchTime = now;
            Log.i(TAG, "Robot head touched! count=" + touchCount + " action=" + action);

            if (service != null) {
                service.stopPlayback("touch_stop");
                service.markConversationActive();
                StandaloneBrain.getInstance(service).touchWake();
                if (touchCount >= 2) {
                    touchCount = 0;
                    service.playUrl("file:///data/local/tmp/prompts/touch_double.mp3", "别挠我痒痒");
                    try {
                        Intent face = new Intent("com.gowild.action.face_gif");
                        face.putExtra("status", 104);
                        context.sendBroadcast(face);
                    } catch (Exception ignored) {}
                } else {
                    service.playUrl("file:///data/local/tmp/prompts/zaine.mp3", "在呢");
                    try {
                        Intent face = new Intent("com.gowild.action.face_gif");
                        face.putExtra("status", 104);
                        context.sendBroadcast(face);
                    } catch (Exception ignored) {}
                }
            }
        }
    }
}
