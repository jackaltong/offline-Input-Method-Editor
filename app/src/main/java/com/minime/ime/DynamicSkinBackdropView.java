package com.minime.ime;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.View;

/**
 * Reusable live dynamic-skin backdrop view so the active dynamic skin renders
 * continuously across every IME panel (Settings, Emoji, Clipboard/Edit, Paste Hub,
 * Keyboard Picker, Segmentation, About) as well as companion UI screens.
 *
 * When constructed with a shared {@link DynamicSkinRenderer} (from {@link KeyboardView}),
 * zero duplicate bitmaps are allocated and particle motion flows seamlessly without
 * resetting when switching between typing and overlay panels.
 */
final class DynamicSkinBackdropView extends View {
    private static final long FRAME_MS = 33L;

    private final DynamicSkinRenderer renderer;
    private final boolean ownsRenderer;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final RectF area = new RectF();
    private final Paint veilPaint = new Paint();
    private int transparency = 65;
    private int veilColor = 0x38080D18;

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            if (!shouldAnimate()) return;
            invalidate();
            handler.postDelayed(this, FRAME_MS);
        }
    };

    DynamicSkinBackdropView(Context context) {
        this(context, null);
    }

    DynamicSkinBackdropView(Context context, DynamicSkinRenderer sharedRenderer) {
        super(context);
        float density = context.getResources().getDisplayMetrics().density;
        if (sharedRenderer != null) {
            this.renderer = sharedRenderer;
            this.ownsRenderer = false;
        } else {
            this.renderer = new DynamicSkinRenderer(context.getApplicationContext(), density);
            this.ownsRenderer = true;
        }
        setClickable(false);
        setFocusable(false);
        reload();
    }

    void setVeilColor(int color) {
        veilColor = color;
        invalidate();
    }

    void reload() {
        transparency = KeyboardBackground.transparency(getContext());
        if (ownsRenderer) {
            renderer.setSkin(DynamicSkinRenderer.currentId(getContext()));
        }
        syncLoop();
        invalidate();
    }

    boolean isSkinActive() {
        return renderer.isActive();
    }

    private boolean shouldAnimate() {
        return renderer.isActive() && isAttachedToWindow()
                && getVisibility() == VISIBLE && getWindowVisibility() == VISIBLE;
    }

    void syncLoop() {
        handler.removeCallbacks(tick);
        if (shouldAnimate()) {
            renderer.resetClock();
            handler.postDelayed(tick, FRAME_MS);
        }
    }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (!renderer.isActive()) return;
        area.set(0, 0, getWidth(), getHeight());
        renderer.draw(canvas, area, transparency, SystemClock.uptimeMillis());
        if ((veilColor >>> 24) != 0) {
            veilPaint.setColor(veilColor);
            canvas.drawRect(area, veilPaint);
        }
    }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        reload();
    }

    @Override protected void onVisibilityChanged(View changedView, int visibility) {
        super.onVisibilityChanged(changedView, visibility);
        syncLoop();
    }

    @Override protected void onWindowVisibilityChanged(int visibility) {
        super.onWindowVisibilityChanged(visibility);
        syncLoop();
    }

    @Override protected void onDetachedFromWindow() {
        handler.removeCallbacks(tick);
        if (ownsRenderer) renderer.release();
        super.onDetachedFromWindow();
    }
}
