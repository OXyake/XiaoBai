package com.xiaobai.core;

import android.app.Activity;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.os.Bundle;
import android.os.IBinder;
import android.view.View;
import android.view.Gravity;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/** Quiet face home; the text console is an explicit, temporary local panel.
 * Hardware-module scenes still own expressive playback states. This home view
 * never sends a hardware command, changes listening, or plays a startup prompt.
 */
public final class CoreActivity extends Activity implements ServiceConnection,
        View.OnClickListener, View.OnLongClickListener, CoreService.Observer {
    private CoreService service;
    private TextView state;
    private EditText input;
    private Button listen;
    private EditText weatherCity, weatherTimezone;
    private TextView weatherCurrent, weatherFeedback;
    private Button weatherView, weatherSave, weatherClear, weatherNetwork;
    private boolean bound, controls;
    private String lastStatus = "准备离线资源和本地模块";

    @Override public void onCreate(Bundle saved) {
        super.onCreate(saved);
        // A long press opens settings on launch; returning to the face must not replay it.
        Intent launch = getIntent();
        if (launch != null && launch.getBooleanExtra("console", false)) showControls();
        else showFace();
        Intent intent = new Intent(this, CoreService.class);
        startService(intent); bound = bindService(intent, this, Context.BIND_AUTO_CREATE);
    }
    private void showFace() {
        CoreService.consoleVisible(this, false);
        controls = false; state = null; input = null; listen = null;
        weatherCity = null; weatherTimezone = null; weatherCurrent = null; weatherFeedback = null;
        weatherView = null; weatherSave = null; weatherClear = null; weatherNetwork = null;
        if (handScreenToDisplayModule()) return;
        View face = new HomeFace(this);
        face.setContentDescription("公子小哥待机面部；轻触停止，长按打开设置");
        face.setKeepScreenOn(true);
        face.setOnClickListener(this); face.setOnLongClickListener(this);
        setContentView(face);
    }
    /** Start the display module's face panel and hand over the foreground; true if it took over. */
    private boolean handScreenToDisplayModule() {
        try {
            Intent intent = new Intent();
            intent.setClassName("com.xiaobai.hardware", "com.xiaobai.hardware.SceneActivity");
            intent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
            intent.putExtra("face", 102);
            intent.putExtra("scene_mode", "idle");
            startActivity(intent);
            finish();
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }
    private void showControls() {
        CoreService.consoleVisible(this, true);
        controls = true;
        LinearLayout layout = new LinearLayout(this); layout.setOrientation(LinearLayout.VERTICAL);
        layout.setGravity(Gravity.CENTER); layout.setPadding(16, 10, 16, 10);
        state = new TextView(this); state.setTextSize(16);
        state.setText("公子小哥 · 本地设置\n" + lastStatus); layout.addView(state);
        input = new EditText(this); input.setSingleLine(true); input.setHint("本地测试：公子小哥你好");
        layout.addView(input, new LinearLayout.LayoutParams(-1, -2));
        LinearLayout buttons = new LinearLayout(this);
        listen = button("开启监听", 1); buttons.addView(listen);
        buttons.addView(button("立即停止", 2)); buttons.addView(button("本地发送", 3));
        buttons.addView(button("返回面部", 4));
        layout.addView(buttons);
        TextView heading = new TextView(this);
        heading.setText("天气地点（仅本地配置）\n天气时区仅供天气日期解析，不修改系统时区或报时。\n查看、保存、清除不发起查询、不播音、不改变监听。\n保存会移除旧经纬度；仅影响后续天气查询。");
        layout.addView(heading);
        weatherCurrent = new TextView(this); layout.addView(weatherCurrent);
        TextView cityLabel = new TextView(this); cityLabel.setText("天气城市"); layout.addView(cityLabel);
        weatherCity = new EditText(this); weatherCity.setSingleLine(true);
        weatherCity.setHint("例如：上海"); weatherCity.setContentDescription("天气城市");
        layout.addView(weatherCity, new LinearLayout.LayoutParams(-1, -2));
        TextView zoneLabel = new TextView(this); zoneLabel.setText("天气时区"); layout.addView(zoneLabel);
        weatherTimezone = new EditText(this); weatherTimezone.setSingleLine(true);
        weatherTimezone.setHint("例如：Asia/Shanghai"); weatherTimezone.setContentDescription("天气时区");
        layout.addView(weatherTimezone, new LinearLayout.LayoutParams(-1, -2));
        LinearLayout weatherButtons = new LinearLayout(this);
        weatherView = button("查看天气设置", 5); weatherButtons.addView(weatherView);
        weatherSave = button("保存天气设置", 6); weatherButtons.addView(weatherSave);
        weatherClear = button("清除天气设置", 7); weatherButtons.addView(weatherClear);
        layout.addView(weatherButtons);
        weatherNetwork = button("开启网络定位", 8); layout.addView(weatherNetwork);
        weatherFeedback = new TextView(this); layout.addView(weatherFeedback);
        ScrollView scroll = new ScrollView(this); scroll.addView(layout);
        setContentView(scroll); updateListeningLabel(); updateWeatherControls();
        if (service != null) displayWeatherSettings(service.weatherSettings(), true);
    }
    private void updateWeatherControls() {
        if (weatherView == null) return;
        boolean connected = service != null;
        weatherView.setEnabled(connected); weatherSave.setEnabled(connected); weatherClear.setEnabled(connected);
        weatherCity.setEnabled(connected); weatherTimezone.setEnabled(connected);
        weatherNetwork.setEnabled(connected);
        weatherNetwork.setText(connected && service.networkWeatherEnabled() ? "关闭网络定位" : "开启网络定位");
        if (!connected) {
            weatherCurrent.setText("天气设置：等待本地服务连接");
            weatherFeedback.setText("连接后可查看、保存或清除");
        } else weatherFeedback.setText("");
    }
    private void displayWeatherSettings(CoreService.WeatherSettings value, boolean fill) {
        if (weatherCurrent == null) return;
        weatherCurrent.setText("当前天气城市：" + (value.city.isEmpty() ? "未设置（请明确城市，或显式开启网络定位）" : value.city)
                + "\n当前天气时区：" + value.timezone
                + "\n网络定位：" + (service != null && service.networkWeatherEnabled()
                    ? "开启（粗略城市；失败使用保存城市）" : "关闭（使用保存城市）")
                + (value.coordinates ? "\n含旧经纬度；保存或清除会移除" : "")
                + (value.malformed ? "\n旧配置类型异常，请重新保存或清除" : ""));
        if (fill) { weatherCity.setText(value.city); weatherTimezone.setText(value.timezone); }
    }
    private void showWeatherResult(CoreService.WeatherSettingsResult result) {
        updateWeatherControls();
        displayWeatherSettings(result.settings, result.accepted);
        weatherFeedback.setText(result.message);
    }
    private Button button(String text, int id) {
        Button button = new Button(this); button.setText(text); button.setId(id); button.setOnClickListener(this); return button;
    }
    private void updateListeningLabel() {
        if (listen != null) {
            listen.setText(service != null && service.listening() ? "关闭监听" : "开启监听");
            listen.setEnabled(service != null);
        }
    }
    @Override public void onServiceConnected(ComponentName name, IBinder binder) {
        service = ((CoreService.LocalBinder)binder).service(); service.observe(this);
        updateListeningLabel();
        updateWeatherControls();
        if (weatherCurrent != null) displayWeatherSettings(service.weatherSettings(), true);
    }
    @Override public void onServiceDisconnected(ComponentName name) {
        service = null; updateListeningLabel(); updateWeatherControls();
    }
    @Override public boolean onLongClick(View view) {
        if (!controls) showControls();
        return true;
    }
    @Override public void onClick(View view) {
        if (!controls) { if (service != null) service.physicalStop(); return; }
        if (view.getId() == 4) { showFace(); return; }
        if (service == null) return;
        if (view.getId() == 1) {
            service.setListening(!service.listening()); updateListeningLabel();
        } else if (view.getId() == 2) service.physicalStop();
        else if (view.getId() == 3 && input != null) service.text(input.getText().toString());
        else if (view.getId() == 5) {
            displayWeatherSettings(service.weatherSettings(), true);
            weatherFeedback.setText("已读取当前本地值；未发起天气查询");
        } else if (view.getId() == 6 && weatherCity != null) {
            showWeatherResult(service.saveWeatherSettings(weatherCity.getText().toString(), weatherTimezone.getText().toString()));
        } else if (view.getId() == 7) showWeatherResult(service.clearWeatherSettings());
        else if (view.getId() == 8) showWeatherResult(service.setNetworkWeather(!service.networkWeatherEnabled()));
    }
    @Override public void onBackPressed() { showFace(); }
    @Override protected void onStop() {
        // Returning from a hardware expression, Home, or another app never
        // uncovers the developer text panel. No automatic speech/listen change.
        if (controls) showFace();
        super.onStop();
    }
    @Override public void status(String text) {
        lastStatus = text;
        if (state != null) state.setText("公子小哥 · 本地设置\n" + text);
    }
    @Override public void onDestroy() {
        CoreService.consoleVisible(this, false);
        if (service != null) service.clearObserver(this);
        if (bound) unbindService(this);
        service = null; bound = false;
        super.onDestroy();
    }
    /** Static, allocation-free drawing; no ticker, network or actuator access. */
    private static final class HomeFace extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF bounds = new RectF();
        HomeFace(Context context) { super(context); }
        @Override protected void onDraw(Canvas canvas) {
            super.onDraw(canvas); canvas.drawColor(Color.BLACK);
            float w = getWidth(), h = getHeight();
            paint.setColor(Color.CYAN); paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(Math.max(5f, h / 40f));
            paint.setStrokeCap(Paint.Cap.ROUND);
            for (int eye = 0; eye < 2; eye++) {
                float x = w * (eye == 0 ? .30f : .70f);
                bounds.set(x - w * .10f, h * .30f, x + w * .10f, h * .62f);
                canvas.drawArc(bounds, 0, 180, false, paint);
            }
            bounds.set(w * .43f, h * .59f, w * .57f, h * .77f);
            canvas.drawArc(bounds, 10, 160, false, paint);
        }
    }
}
