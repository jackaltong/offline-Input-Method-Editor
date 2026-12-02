package com.minime.ime;

import android.app.Activity;
import android.content.Intent;
import android.graphics.*;
import android.view.View;
import android.widget.*;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.*;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, manifest = Config.NONE)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class BackgroundTest {
    private void snapshot(BackgroundActivity activity, String name, int width, int height) throws Exception {
        View root = ((android.view.ViewGroup)activity.findViewById(android.R.id.content)).getChildAt(0);
        java.io.File fontFile = new java.io.File("/usr/share/fonts/truetype/wqy/wqy-zenhei.ttc");
        if (fontFile.isFile()) setFont(root, Typeface.createFromFile(fontFile));
        root.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY));
        root.layout(0, 0, width, height);
        Bitmap bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
        root.draw(new Canvas(bitmap));
        java.io.File dir = new java.io.File("/tmp/minime-previews-1.19.0"); dir.mkdirs();
        try (java.io.FileOutputStream out = new java.io.FileOutputStream(new java.io.File(dir, name + ".png"))) {
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, out);
        }
    }
    private void setFont(View view, Typeface font) {
        if (view instanceof TextView) ((TextView)view).setTypeface(font);
        if (view instanceof android.view.ViewGroup) {
            android.view.ViewGroup group = (android.view.ViewGroup)view;
            for (int i = 0; i < group.getChildCount(); i++) setFont(group.getChildAt(i), font);
        }
    }
    private void finishWork(BackgroundActivity activity) throws Exception {
        java.lang.reflect.Field field = BackgroundActivity.class.getDeclaredField("worker");
        field.setAccessible(true);
        ((java.util.concurrent.ExecutorService)field.get(activity)).submit(() -> {}).get(5, java.util.concurrent.TimeUnit.SECONDS);
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
    }
    private Button button(View view, String label) {
        if (view instanceof Button && label.equals(((Button)view).getText().toString())) return (Button)view;
        if (view instanceof android.view.ViewGroup) {
            android.view.ViewGroup group = (android.view.ViewGroup)view;
            for (int i = 0; i < group.getChildCount(); i++) {
                Button result = button(group.getChildAt(i), label);
                if (result != null) return result;
            }
        }
        return null;
    }
    @Test public void imageSelectionDecodeSaveAndBadImageRecovery() throws Exception {
        android.content.Context c = RuntimeEnvironment.getApplication();
        new android.util.AtomicFile(KeyboardBackground.file(c)).delete();
        java.io.File input = new java.io.File(c.getCacheDir(), "input-test.png");
        Bitmap source = Bitmap.createBitmap(1600, 800, Bitmap.Config.ARGB_8888);
        source.eraseColor(Color.CYAN);
        try (java.io.FileOutputStream out = new java.io.FileOutputStream(input)) {
            source.compress(Bitmap.CompressFormat.PNG, 100, out);
        }
        org.robolectric.android.controller.ActivityController<BackgroundActivity> controller =
                Robolectric.buildActivity(BackgroundActivity.class).setup();
        BackgroundActivity activity = controller.get();
        activity.onActivityResult(7, Activity.RESULT_OK, new Intent().setData(android.net.Uri.fromFile(input)));
        finishWork(activity);
        Button save = button(activity.getWindow().getDecorView(), "保存并返回键盘");
        assertTrue(save.isEnabled());
        snapshot(activity, "crop-editor", 360, 720);
        snapshot(activity, "crop-editor-landscape", 720, 360);
        // Failure must leave the last valid draft available, with no saved-image mutation.
        java.io.File bad = new java.io.File(c.getCacheDir(), "bad-test.txt");
        try (java.io.FileOutputStream out = new java.io.FileOutputStream(bad)) { out.write(new byte[]{1, 2, 3}); }
        activity.onActivityResult(7, Activity.RESULT_OK, new Intent().setData(android.net.Uri.fromFile(bad)));
        finishWork(activity);
        assertTrue(save.isEnabled()); assertFalse(KeyboardBackground.exists(c));
        button(activity.getWindow().getDecorView(), "整图自适应").performClick();
        save.performClick(); finishWork(activity);
        assertTrue(activity.isFinishing());
        Bitmap result = KeyboardBackground.load(c);
        assertEquals(1600, result.getWidth()); assertEquals(800, result.getHeight());
        assertEquals(65, KeyboardBackground.transparency(c));
        controller.pause().stop().destroy();
        new android.util.AtomicFile(KeyboardBackground.file(c)).delete();
    }

    @Test public void privateImageRoundTripsAndFitPreservesWholePicture() throws Exception {
        android.content.Context c = RuntimeEnvironment.getApplication();
        c.getSharedPreferences("minime", 0).edit().clear().commit();
        assertEquals(65, KeyboardBackground.transparency(c));
        Bitmap source = Bitmap.createBitmap(400, 200, Bitmap.Config.ARGB_8888);
        source.eraseColor(Color.RED);
        KeyboardBackground.save(c, source);
        Bitmap loaded = KeyboardBackground.load(c);
        assertEquals(400, loaded.getWidth()); assertEquals(200, loaded.getHeight());
        RectF fit = KeyboardBackground.fit(400, 200, new RectF(0, 0, 300, 300));
        assertEquals(new RectF(0, 75, 300, 225), fit);
        Bitmap output = Bitmap.createBitmap(300, 300, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(output); canvas.drawColor(Color.WHITE);
        KeyboardBackground.draw(canvas, loaded, new RectF(0, 0, 300, 300), 100);
        assertEquals(Color.WHITE, output.getPixel(150, 150));
        KeyboardBackground.draw(canvas, loaded, new RectF(0, 0, 300, 300), 0);
        assertTrue(Color.red(output.getPixel(150, 150)) > 240);
        assertTrue(Color.green(output.getPixel(150, 150)) < 15);
        assertEquals(Color.WHITE, output.getPixel(150, 10));
        source.eraseColor(Color.TRANSPARENT);
        KeyboardBackground.save(c, source);
        assertEquals(0, Color.alpha(KeyboardBackground.load(c).getPixel(0, 0)));
        new android.util.AtomicFile(KeyboardBackground.file(c)).delete();
        assertNull(KeyboardBackground.load(c));
    }

    @Test public void cropFillsRatioAndClampsDragWhileFitKeepsFullImage() throws Exception {
        org.robolectric.android.controller.ActivityController<BackgroundActivity> controller =
                Robolectric.buildActivity(BackgroundActivity.class, new Intent()
                        .putExtra("ratio", 1.2f)).setup();
        BackgroundActivity activity = controller.get();
        java.lang.reflect.Field field = BackgroundActivity.class.getDeclaredField("crop");
        field.setAccessible(true);
        BackgroundActivity.CropView crop = (BackgroundActivity.CropView)field.get(activity);
        crop.image = Bitmap.createBitmap(800, 400, Bitmap.Config.ARGB_8888);
        Canvas src = new Canvas(crop.image);
        src.drawColor(Color.BLUE);
        Paint p = new Paint(); p.setColor(Color.RED); src.drawRect(0, 0, 200, 400, p);
        crop.layout(0, 0, 360, 300);
        assertEquals(new RectF(0, 0, 360, 300), crop.frame);
        crop.offsetX = 10000; crop.offsetY = -10000; crop.constrain();
        assertEquals(120, crop.offsetX, .1); assertEquals(0, crop.offsetY, .1);
        Bitmap result = crop.output();
        assertEquals(1200, result.getWidth()); assertEquals(1000, result.getHeight());
        assertEquals(Color.RED, result.getPixel(20, 200));
        assertEquals(Color.BLUE, result.getPixel(1100, 200));
        crop.cropped = false;
        result = crop.output();
        assertEquals(800, result.getWidth()); assertEquals(400, result.getHeight());
        assertEquals(Color.RED, result.getPixel(0, 0));
        assertEquals(Color.BLUE, result.getPixel(799, 399));
        crop.image = null;
        controller.pause().stop().destroy();
    }

    @Test public void pickerRequestsOnlyImagesAndCancelKeepsExistingBackground() throws Exception {
        android.content.Context c = RuntimeEnvironment.getApplication();
        Bitmap source = Bitmap.createBitmap(20, 10, Bitmap.Config.ARGB_8888);
        source.eraseColor(Color.GREEN); KeyboardBackground.save(c, source);
        org.robolectric.android.controller.ActivityController<BackgroundActivity> controller =
                Robolectric.buildActivity(BackgroundActivity.class).setup();
        BackgroundActivity activity = controller.get();
        Intent picker = Shadows.shadowOf(activity).getNextStartedActivityForResult().intent;
        assertEquals(Intent.ACTION_OPEN_DOCUMENT, picker.getAction());
        assertEquals("image/*", picker.getType());
        assertTrue(picker.getBooleanExtra(Intent.EXTRA_LOCAL_ONLY, false));
        activity.onActivityResult(7, Activity.RESULT_CANCELED, null);
        assertTrue(activity.isFinishing());
        assertEquals(20, KeyboardBackground.load(c).getWidth());
        controller.pause().stop().destroy();
        new android.util.AtomicFile(KeyboardBackground.file(c)).delete();
    }
}
