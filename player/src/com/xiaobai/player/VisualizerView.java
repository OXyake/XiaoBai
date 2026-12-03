package com.xiaobai.player;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.util.AttributeSet;
import android.view.View;

public class VisualizerView extends View {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rectF = new RectF();

    private String songTitle = "正在播放音乐";
    private float diskAngle = 0.0f;
    private final float[] barHeights = new float[20];
    private final float[] barVelocities = new float[20];
    private long lastAnimTime = 0;
    private boolean isAnimating = true;
    private FactoryMoodIcon moodIcon;

    public VisualizerView(Context context) {
        super(context);
        init();
    }

    public VisualizerView(Context context, AttributeSet attrs) {
        super(context, attrs);
        init();
    }

    private void init() {
        setBackgroundColor(Color.BLACK);
        textPaint.setTextAlign(Paint.Align.CENTER);
        textPaint.setTypeface(Typeface.DEFAULT_BOLD);
        moodIcon = new FactoryMoodIcon(getContext());
        moodIcon.setFace(104);
    }

    public void setEmotion(int face) {
        if (moodIcon != null) moodIcon.setFace(face);
        postInvalidate();
    }

    public void setTitle(String title) {
        if (title != null && title.length() > 0) {
            this.songTitle = title;
        }
        postInvalidate();
    }

    public void startAnimation() {
        isAnimating = true;
        postInvalidate();
    }

    public void stopAnimation() {
        isAnimating = false;
        if (moodIcon != null) moodIcon.close();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        int w = getWidth();
        int h = getHeight();
        if (w == 0 || h == 0) return;

        long now = System.currentTimeMillis();
        if (moodIcon != null) moodIcon.draw(canvas, w * 0.39f, 0f, w * 0.22f, h * 0.14f, now);
        float dt = (lastAnimTime == 0) ? 0.03f : (now - lastAnimTime) / 1000.0f;
        lastAnimTime = now;

        // 1. 旋转黑胶唱片 (中心在 400, 200)
        float cx = w * 0.5f;
        float cy = h * 0.45f;
        float diskRadius = Math.min(w, h) * 0.32f;

        diskAngle = (diskAngle + dt * 45.0f) % 360.0f; // 约 30 RPM 匀速旋转

        canvas.save();
        canvas.rotate(diskAngle, cx, cy);

        // 唱片外圈与黑胶纹理
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(Color.parseColor("#151515"));
        canvas.drawCircle(cx, cy, diskRadius, paint);

        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(2f);
        paint.setColor(Color.parseColor("#2a2a2a"));
        canvas.drawCircle(cx, cy, diskRadius * 0.88f, paint);
        canvas.drawCircle(cx, cy, diskRadius * 0.74f, paint);
        canvas.drawCircle(cx, cy, diskRadius * 0.60f, paint);

        // 中心专辑光盘贴纸 (亮青色荧光胶片)
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(Color.parseColor("#00e5ff"));
        canvas.drawCircle(cx, cy, diskRadius * 0.36f, paint);

        paint.setColor(Color.parseColor("#0091ea"));
        canvas.drawCircle(cx, cy, diskRadius * 0.22f, paint);

        paint.setColor(Color.BLACK);
        canvas.drawCircle(cx, cy, diskRadius * 0.08f, paint);

        // 旋转音符图标
        paint.setColor(Color.WHITE);
        paint.setTextSize(diskRadius * 0.25f);
        paint.setTextAlign(Paint.Align.CENTER);
        canvas.drawText("♫", cx, cy + diskRadius * 0.09f, paint);

        canvas.restore();

        // 2. 两侧动态跳动音浪柱 (左侧 8 柱，右侧 8 柱)
        int numBars = 8;
        float barWidth = 14f;
        float barSpacing = 10f;
        float leftStartX = cx - diskRadius - 30f - (numBars * (barWidth + barSpacing));
        float rightStartX = cx + diskRadius + 30f;
        float maxBarH = h * 0.35f;

        double timeSec = now / 1000.0;

        for (int i = 0; i < numBars; i++) {
            // 用谐波混合生成类似真实音乐的动感起伏
            double wave = Math.abs(Math.sin(timeSec * 3.5 + i * 0.6) * Math.cos(timeSec * 2.1 + i * 0.3));
            float targetH = (float) (20.0 + wave * (maxBarH - 20.0));

            // 左侧音浪柱
            drawSpectrumBar(canvas, leftStartX + i * (barWidth + barSpacing), cy, barWidth, targetH);

            // 右侧对称镜像音浪柱
            double waveR = Math.abs(Math.sin(timeSec * 3.2 - i * 0.5) * Math.cos(timeSec * 2.4 + i * 0.4));
            float targetHR = (float) (20.0 + waveR * (maxBarH - 20.0));
            drawSpectrumBar(canvas, rightStartX + i * (barWidth + barSpacing), cy, barWidth, targetHR);
        }

        // 3. 底部歌曲标题与律动光带
        textPaint.setColor(Color.WHITE);
        textPaint.setTextSize(26f);
        String displayTitle = songTitle;
        if (displayTitle.length() > 22) {
            displayTitle = displayTitle.substring(0, 20) + "...";
        }
        canvas.drawText("🎵 " + displayTitle, cx, h - 55f, textPaint);

        textPaint.setColor(Color.parseColor("#00e5ff"));
        textPaint.setTextSize(14f);
        canvas.drawText("♪ 正在播放精彩音频 · 触碰屏幕或说“停止”即可退出 ♪", cx, h - 25f, textPaint);

        // 底部渐变律动能量线条
        float lineProgress = (float) ((Math.sin(timeSec * 2.0) + 1.0) * 0.5);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(3f);
        paint.setShader(new LinearGradient(cx - 200, 0, cx + 200, 0,
                Color.parseColor("#00e5ff"), Color.parseColor("#d500f9"), Shader.TileMode.CLAMP));
        canvas.drawLine(cx - 200 * lineProgress, h - 10f, cx + 200 * lineProgress, h - 10f, paint);
        paint.setShader(null);

        if (isAnimating) {
            postInvalidateDelayed(33); // 约 30 FPS 丝滑动画
        }
    }

    private void drawSpectrumBar(Canvas canvas, float x, float cy, float width, float barHeight) {
        rectF.set(x, cy - barHeight * 0.5f, x + width, cy + barHeight * 0.5f);
        paint.setStyle(Paint.Style.FILL);
        paint.setShader(new LinearGradient(x, rectF.top, x, rectF.bottom,
                Color.parseColor("#00e5ff"), Color.parseColor("#7c4dff"), Shader.TileMode.CLAMP));
        canvas.drawRoundRect(rectF, width * 0.5f, width * 0.5f, paint);
        paint.setShader(null);

        // 顶部悬浮亮色白帽
        paint.setColor(Color.parseColor("#ffffff"));
        canvas.drawCircle(x + width * 0.5f, rectF.top - 4f, 2.5f, paint);
    }
}
