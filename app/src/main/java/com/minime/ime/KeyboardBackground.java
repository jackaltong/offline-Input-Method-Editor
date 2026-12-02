package com.minime.ime;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.util.AtomicFile;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;

/** One bounded, private image. No URI grants or source paths are retained. */
final class KeyboardBackground {
    static File file(Context c) { return new File(c.getFilesDir(), "keyboard-background.png"); }
    static boolean exists(Context c) { return file(c).isFile(); }
    static int transparency(Context c) {
        return Math.max(0, Math.min(100, c.getSharedPreferences("minime", 0)
                .getInt("background_transparency", 65)));
    }
    static Bitmap load(Context c) {
        try { return BitmapFactory.decodeFile(file(c).getPath()); }
        catch (RuntimeException | OutOfMemoryError e) { return null; }
    }
    static void save(Context c, Bitmap image) throws IOException {
        AtomicFile target = new AtomicFile(file(c));
        FileOutputStream out = target.startWrite();
        try {
            if (!image.compress(Bitmap.CompressFormat.PNG, 100, out)) throw new IOException("encode");
            target.finishWrite(out);
        } catch (Exception e) {
            target.failWrite(out);
            throw new IOException(e);
        }
    }
    static RectF fit(int width, int height, RectF area) {
        float scale = Math.min(area.width() / width, area.height() / height);
        float w = width * scale, h = height * scale;
        return new RectF(area.centerX() - w / 2, area.centerY() - h / 2,
                area.centerX() + w / 2, area.centerY() + h / 2);
    }
    static void draw(Canvas canvas, Bitmap image, RectF area, int transparency) {
        if (image == null || image.isRecycled()) return;
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        p.setAlpha(Math.round(255 * (100 - transparency) / 100f));
        canvas.drawBitmap(image, null, fit(image.getWidth(), image.getHeight(), area), p);
    }
}
