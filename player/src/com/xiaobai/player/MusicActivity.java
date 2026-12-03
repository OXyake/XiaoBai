package com.xiaobai.player;

import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Bundle;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;

public class MusicActivity extends Activity implements View.OnClickListener {
    public static final String ACTION_CLOSE_UI = "com.xiaobai.player.CLOSE_MUSIC_UI";
    private static MusicActivity instance;
    private VisualizerView visualizerView;
    private CloseReceiver closeReceiver;

    private static class CloseReceiver extends BroadcastReceiver {
        private final java.lang.ref.WeakReference<MusicActivity> activityRef;

        CloseReceiver(MusicActivity activity) {
            this.activityRef = new java.lang.ref.WeakReference<MusicActivity>(activity);
        }

        @Override
        public void onReceive(Context context, Intent intent) {
            MusicActivity activity = activityRef.get();
            if (activity != null) {
                activity.finish();
            }
        }
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        instance = this;

        // 全屏沉浸式无标题 + 系统顶级悬浮窗口（确保盖过底层的 GifActivity 眼睛）
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        getWindow().setType(WindowManager.LayoutParams.TYPE_SYSTEM_ALERT);
        getWindow().setFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN,
                WindowManager.LayoutParams.FLAG_FULLSCREEN);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        visualizerView = new VisualizerView(this);
        String title = getIntent().getStringExtra("title");
        if (title != null) {
            visualizerView.setTitle(title);
        }
        visualizerView.setEmotion(getIntent().getIntExtra("emotion", 104));

        // 点击屏幕任意位置即可掐断播放并退出
        visualizerView.setOnClickListener(this);
        setContentView(visualizerView);

        closeReceiver = new CloseReceiver(this);
        registerReceiver(closeReceiver, new IntentFilter(ACTION_CLOSE_UI));
    }

    @Override
    public void onClick(View v) {
        Intent stopIntent = new Intent(this, PlayerService.class);
        stopIntent.setAction(PlayerService.ACTION_STOP);
        startService(stopIntent);
        finish();
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        if (intent != null && visualizerView != null) {
            setIntent(intent);
            String title = intent.getStringExtra("title");
            if (title != null) {
                visualizerView.setTitle(title);
            }
            visualizerView.setEmotion(intent.getIntExtra("emotion", 104));
        }
    }

    @Override
    protected void onDestroy() {
        if (visualizerView != null) {
            visualizerView.stopAnimation();
        }
        try {
            if (closeReceiver != null) {
                unregisterReceiver(closeReceiver);
            }
        } catch (Exception ignored) {}
        if (instance == this) {
            instance = null;
        }
        super.onDestroy();
    }

    public static void close() {
        if (instance != null) {
            instance.finish();
        }
    }
}
