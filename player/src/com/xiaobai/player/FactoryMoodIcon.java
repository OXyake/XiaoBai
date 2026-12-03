package com.xiaobai.player;

import android.content.Context;
import android.content.res.Resources;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;

/** Small original factory eye asset inside the existing music visualizer. */
public final class FactoryMoodIcon {
    private Resources resources;
    private Bitmap bitmap;
    private int selectedFace;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final RectF target = new RectF();

    public FactoryMoodIcon(Context context) {
        try {
            resources = context.createPackageContext("com.gowild.gif", Context.CONTEXT_IGNORE_SECURITY).getResources();
        } catch (Exception ignored) { resources = null; }
    }

    public void setFace(int face) {
        if (face == selectedFace) return;
        close();
        selectedFace = face;
        if (resources == null) return;
        String name;
        switch (face) {
            case 121: name = "sad_6"; break;
            case 135: name = "leftheart"; break;
            case 137: name = "xieyan_8"; break;
            case 136: name = "seriously_6"; break;
            default: name = "smile_8"; break;
        }
        try {
            int id = resources.getIdentifier(name, "drawable", "com.gowild.gif");
            if (id == 0) return;
            BitmapFactory.Options options = new BitmapFactory.Options();
            options.inSampleSize = 4;
            options.inScaled = false;
            bitmap = BitmapFactory.decodeResource(resources, id, options);
        } catch (RuntimeException ignored) { bitmap = null; }
    }

    public void draw(Canvas canvas, float left, float top, float width, float height, long timeMillis) {
        if (bitmap == null || bitmap.isRecycled()) return;
        float pulse = (float)(0.90 + 0.08 * Math.sin(timeMillis / 400.0));
        canvas.save();
        canvas.scale(pulse, pulse, left + width / 2, top + height / 2);
        if (selectedFace == 135) {
            target.set(left + width * 0.10f, top + height * 0.08f, left + width * 0.43f, top + height * 0.85f);
            canvas.drawBitmap(bitmap, null, target, paint);
            target.set(left + width * 0.57f, top + height * 0.08f, left + width * 0.90f, top + height * 0.85f);
            canvas.drawBitmap(bitmap, null, target, paint);
        } else {
            target.set(left, top, left + width, top + height);
            canvas.drawBitmap(bitmap, null, target, paint);
        }
        canvas.restore();
    }

    public void close() {
        if (bitmap != null && !bitmap.isRecycled()) bitmap.recycle();
        bitmap = null;
    }
}
