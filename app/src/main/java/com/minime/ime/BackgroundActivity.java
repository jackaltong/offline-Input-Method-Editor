package com.minime.ime;

import android.app.Activity;
import android.content.Intent;
import android.graphics.*;
import android.net.Uri;
import android.os.Bundle;
import android.view.*;
import android.widget.*;
import java.io.*;

/** Local photo picker and in-process crop editor; cancellation never replaces the saved image. */
public final class BackgroundActivity extends Activity {
    private CropView crop;
    private LinearLayout root;
    private Button save;
    private TextView status;
    private boolean busy;
    private File draft;
    private float ratio;
    private int transparency;
    private boolean cropped = true;
    private float restoredZoom = 1, restoredX, restoredY;
    private final java.util.concurrent.ExecutorService worker =
            java.util.concurrent.Executors.newSingleThreadExecutor();

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN);
        ratio = getIntent().getFloatExtra("ratio", 1.18f);
        ratio = Math.max(.6f, Math.min(4f, ratio));
        transparency = state == null ? KeyboardBackground.transparency(this) : state.getInt("transparency", 65);
        cropped = state == null || state.getBoolean("cropped", true);
        if (state != null) {
            restoredZoom = state.getFloat("zoom", 1);
            restoredX = state.getFloat("offset_x", 0); restoredY = state.getFloat("offset_y", 0);
        }
        draft = new File(getCacheDir(), "background-draft");
        KeyboardTheme theme = KeyboardTheme.load(this);
        root = ImePanels.column(this);
        root.setPadding(dp(20), dp(16), dp(20), dp(16));
        root.setBackgroundColor(theme.background);
        getWindow().setStatusBarColor(theme.background);
        getWindow().setNavigationBarColor(theme.background);
        ImePanels.button(this, root, "‹ 返回键盘", this::finish);
        TextView title = ImePanels.text(this, root, "让键盘，带一点你的风景");
        title.setTextSize(23);
        status = ImePanels.text(this, root, "拖动调整位置 · 双指缩放 · 保存后生效");
        status.setTextSize(13); status.setTextColor(theme.muted());
        crop = new CropView();
        root.addView(crop, new LinearLayout.LayoutParams(-1, -2));
        LinearLayout modes = ImePanels.row(this, root);
        Button cropButton = ImePanels.button(this, modes, "裁剪适配", () -> {});
        Button fitButton = ImePanels.button(this, modes, "整图自适应", () -> {});
        Runnable updateModes = () -> {
            crop.cropped = cropped; crop.reset();
            cropButton.setText(cropped ? "✓ 裁剪适配" : "裁剪适配");
            fitButton.setText(cropped ? "整图自适应" : "✓ 整图自适应");
            status.setText(cropped ? "拖动调整位置 · 双指缩放" : "保留完整图片 · 居中等比缩放，留白使用主题底色");
        };
        cropButton.setOnClickListener(v -> { cropped = true; updateModes.run(); });
        fitButton.setOnClickListener(v -> { cropped = false; updateModes.run(); });
        updateModes.run();
        TextView alpha = ImePanels.text(this, root, "");
        SeekBar slider = new SeekBar(this); slider.setMax(100); slider.setProgress(transparency);
        alpha.setText("图片透明度  " + transparency + "%");
        root.addView(slider, new LinearLayout.LayoutParams(-1, dp(48)));
        slider.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onStartTrackingTouch(SeekBar s) {}
            public void onStopTrackingTouch(SeekBar s) {}
            public void onProgressChanged(SeekBar s, int value, boolean user) {
                transparency = value; alpha.setText("图片透明度  " + value + "%"); crop.invalidate();
            }
        });
        LinearLayout actions = ImePanels.row(this, root);
        ImePanels.button(this, actions, "重新选图", this::pick);
        save = ImePanels.button(this, actions, "保存并返回键盘", this::save);
        save.setEnabled(false);
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true); scroll.setBackgroundColor(theme.background); scroll.addView(root);
        setContentView(scroll);
        if (android.os.Build.VERSION.SDK_INT >= 23 && theme.text() == 0xFF17232E)
            getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR);
        if (state != null && draft.isFile()) decodeDraft();
        else pick();
    }
    private int dp(int n) { return Math.round(n * getResources().getDisplayMetrics().density); }
    private void pick() {
        if (busy) return;
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("image/*");
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.putExtra(Intent.EXTRA_LOCAL_ONLY, true);
        try { startActivityForResult(intent, 7); }
        catch (android.content.ActivityNotFoundException e) {
            Toast.makeText(this, "未找到系统图片选择器", Toast.LENGTH_LONG).show();
            if (crop.image == null) finish();
        }
    }
    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request != 7) return;
        if (result != RESULT_OK || data == null || data.getData() == null) {
            if (crop.image == null) finish();
            return;
        }
        Uri uri = data.getData();
        restoredZoom = 1; restoredX = restoredY = 0;
        busy = true; save.setEnabled(false); status.setText("正在读取本地图片…");
        worker.execute(() -> {
            try {
                try (InputStream in = getContentResolver().openInputStream(uri);
                     OutputStream out = new FileOutputStream(draft)) {
                    if (in == null) throw new IOException("missing");
                    byte[] buffer = new byte[16384]; int n, total = 0;
                    while ((n = in.read(buffer)) != -1) {
                        total += n;
                        if (total > 40 * 1024 * 1024) throw new IOException("too large");
                        out.write(buffer, 0, n);
                    }
                }
                decode();
            } catch (Exception | OutOfMemoryError e) { failed(); }
        });
    }
    private void decodeDraft() {
        busy = true;
        worker.execute(() -> { try { decode(); } catch (Exception | OutOfMemoryError e) { failed(); } });
    }
    private void decode() throws IOException {
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inJustDecodeBounds = true; BitmapFactory.decodeFile(draft.getPath(), options);
        if (options.outWidth <= 0 || options.outHeight <= 0) throw new IOException("unsupported");
        options.inSampleSize = 1;
        while (Math.max(options.outWidth, options.outHeight) / options.inSampleSize > 2048)
            options.inSampleSize *= 2;
        options.inJustDecodeBounds = false;
        Bitmap image = BitmapFactory.decodeFile(draft.getPath(), options);
        if (image == null) throw new IOException("decode");
        int orientation = 1;
        try {
            orientation = new android.media.ExifInterface(draft.getPath()).getAttributeInt(
                    android.media.ExifInterface.TAG_ORIENTATION, 1);
        } catch (IOException ignored) {}
        Matrix matrix = new Matrix();
        switch (orientation) {
            case 2: matrix.setScale(-1, 1); break;
            case 3: matrix.setRotate(180); break;
            case 4: matrix.setScale(1, -1); break;
            case 5: matrix.setRotate(90); matrix.postScale(-1, 1); break;
            case 6: matrix.setRotate(90); break;
            case 7: matrix.setRotate(270); matrix.postScale(-1, 1); break;
            case 8: matrix.setRotate(270); break;
            default: break;
        }
        Bitmap oriented = Bitmap.createBitmap(image, 0, 0, image.getWidth(), image.getHeight(), matrix, true);
        if (oriented != image) image.recycle();
        runOnUiThread(() -> {
            if (isDestroyed() || isFinishing()) { oriented.recycle(); return; }
            Bitmap old = crop.image;
            crop.image = oriented; crop.reset();
            crop.zoom = restoredZoom;
            crop.offsetX = restoredX * crop.frame.width();
            crop.offsetY = restoredY * crop.frame.height();
            crop.constrain(); crop.invalidate();
            if (old != null) old.recycle();
            busy = false; save.setEnabled(true);
            status.setText(cropped ? "拖动调整位置 · 双指缩放" : "保留完整图片 · 居中等比缩放");
        });
    }
    private void failed() {
        runOnUiThread(() -> {
            if (isDestroyed() || isFinishing()) return;
            busy = false; save.setEnabled(crop.image != null);
            status.setText("图片无法读取，请重选（支持系统可解码的图片，最大 40 MB）");
        });
    }
    private void save() {
        if (busy || crop.image == null) return;
        // Snapshot the crop on the UI thread; the worker only encodes this small independent bitmap.
        Bitmap output;
        try { output = crop.output(); }
        catch (RuntimeException | OutOfMemoryError e) { failed(); return; }
        busy = true; save.setEnabled(false); status.setText("正在保存…");
        worker.execute(() -> {
            try {
                KeyboardBackground.save(this, output);
                DynamicSkinRenderer.saveId(this, DynamicSkinRenderer.SKIN_NONE);
                getSharedPreferences("minime", 0).edit().putInt("background_transparency", transparency).commit();
                runOnUiThread(this::finish);
            } catch (IOException e) { failed(); }
            finally { output.recycle(); }
        });
    }
    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putInt("transparency", transparency); state.putBoolean("cropped", cropped);
        state.putFloat("zoom", crop.zoom);
        state.putFloat("offset_x", crop.frame.width() == 0 ? 0 : crop.offsetX / crop.frame.width());
        state.putFloat("offset_y", crop.frame.height() == 0 ? 0 : crop.offsetY / crop.frame.height());
    }
    @Override protected void onDestroy() {
        super.onDestroy();
        if (isFinishing()) worker.execute(() -> draft.delete());
        worker.shutdown();
        if (crop != null && crop.image != null) crop.image.recycle();
    }

    final class CropView extends View {
        Bitmap image;
        boolean cropped = true;
        float zoom = 1, offsetX, offsetY, lastX, lastY;
        final RectF frame = new RectF();
        final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        final ScaleGestureDetector scaling;
        CropView() {
            super(BackgroundActivity.this);
            setContentDescription("键盘背景预览，拖动或双指缩放裁剪");
            scaling = new ScaleGestureDetector(getContext(), new ScaleGestureDetector.SimpleOnScaleGestureListener() {
                @Override public boolean onScale(ScaleGestureDetector d) {
                    zoom = Math.max(1, Math.min(5, zoom * d.getScaleFactor())); constrain(); invalidate(); return true;
                }
            });
        }
        void reset() { zoom = 1; offsetX = offsetY = 0; invalidate(); }
        @Override protected void onMeasure(int widthSpec, int heightSpec) {
            int width = View.MeasureSpec.getSize(widthSpec);
            int height = Math.min(dp(320), Math.round(width / ratio));
            setMeasuredDimension(width, resolveSize(height, heightSpec));
        }
        @Override protected void onSizeChanged(int w, int h, int ow, int oh) {
            float fw = Math.min(w, h * ratio), fh = fw / ratio;
            frame.set((w - fw) / 2, (h - fh) / 2, (w + fw) / 2, (h + fh) / 2);
            constrain();
        }
        float scale() {
            return image == null ? 1 : Math.max(frame.width() / image.getWidth(),
                    frame.height() / image.getHeight()) * zoom;
        }
        void constrain() {
            if (image == null) return;
            float x = Math.max(0, (image.getWidth() * scale() - frame.width()) / 2);
            float y = Math.max(0, (image.getHeight() * scale() - frame.height()) / 2);
            offsetX = Math.max(-x, Math.min(x, offsetX)); offsetY = Math.max(-y, Math.min(y, offsetY));
        }
        RectF destination() {
            if (!cropped) return KeyboardBackground.fit(image.getWidth(), image.getHeight(), frame);
            float w = image.getWidth() * scale(), h = image.getHeight() * scale();
            return new RectF(frame.centerX() + offsetX - w / 2, frame.centerY() + offsetY - h / 2,
                    frame.centerX() + offsetX + w / 2, frame.centerY() + offsetY + h / 2);
        }
        @Override protected void onDraw(Canvas c) {
            KeyboardTheme t = KeyboardTheme.load(getContext());
            paint.setColor(t.background); paint.setAlpha(255); c.drawRect(frame, paint);
            if (image != null) {
                c.save(); c.clipRect(frame);
                paint.setAlpha(Math.round(255 * (100 - transparency) / 100f));
                c.drawBitmap(image, null, destination(), paint); c.restore();
            }
            paint.setAlpha(255); paint.setColor(t.accent); paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(dp(1)); c.drawRoundRect(frame, dp(8), dp(8), paint);
            paint.setStyle(Paint.Style.FILL);
            if (image == null) {
                paint.setTextSize(dp(16)); paint.setTextAlign(Paint.Align.CENTER);
                c.drawText("选择一张本地图片", frame.centerX(), frame.centerY(), paint);
            }
        }
        @Override public boolean onTouchEvent(MotionEvent event) {
            if (image == null || !cropped) return true;
            scaling.onTouchEvent(event);
            if (event.getActionMasked() == MotionEvent.ACTION_MOVE && !scaling.isInProgress() && event.getPointerCount() == 1) {
                offsetX += event.getX() - lastX; offsetY += event.getY() - lastY; constrain(); invalidate();
            }
            int index = event.getActionMasked() == MotionEvent.ACTION_POINTER_UP
                    && event.getActionIndex() == 0 && event.getPointerCount() > 1 ? 1 : 0;
            lastX = event.getX(index); lastY = event.getY(index);
            return true;
        }
        Bitmap output() {
            if (!cropped) return image.copy(Bitmap.Config.ARGB_8888, false);
            int w = 1200, h = Math.round(w / ratio);
            Bitmap result = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(result); c.scale(w / frame.width(), h / frame.height());
            c.translate(-frame.left, -frame.top);
            Paint p = new Paint(Paint.FILTER_BITMAP_FLAG);
            c.drawBitmap(image, null, destination(), p);
            return result;
        }
    }
}
