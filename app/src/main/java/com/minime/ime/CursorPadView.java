package com.minime.ime;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.os.Handler;
import android.os.Looper;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;

/**
 * Remote-control circular D-pad with a tactile draggable center joystick.
 *
 * Supports two natural ways to move the cursor (or extend selection):
 *   1. Tap or press-and-hold the four outer sectors (up / down / left / right)
 *   2. Drag the center knob in any direction like a mini analog joystick
 *
 * Tapping the center knob without dragging toggles manual selection mode.
 */
final class CursorPadView extends View {

    static final int DIR_NONE = 0;
    static final int DIR_UP = 1;
    static final int DIR_DOWN = 2;
    static final int DIR_LEFT = 3;
    static final int DIR_RIGHT = 4;

    interface Listener {
        void onStep(int dir);
        void onCenterTap();
    }

    private final float density;
    private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint arrowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF ringRect = new RectF();
    private final Path arrowPath = new Path();
    private final Handler handler = new Handler(Looper.getMainLooper());

    private KeyboardTheme theme;
    private Listener listener;
    private boolean selectionActive;
    private boolean autoSelectSetting;

    private int activeDir = DIR_NONE;
    private boolean touchingCenter;
    private boolean draggingJoystick;
    private float downX, downY;
    private float knobOffsetX, knobOffsetY;
    private float knobDeflectRatio;

    private final Runnable repeatStep = new Runnable() {
        @Override
        public void run() {
            if (activeDir == DIR_NONE) return;
            fireStep(activeDir);
            long interval = draggingJoystick
                    ? (knobDeflectRatio > 0.72f ? 75L : 135L)
                    : 85L;
            handler.postDelayed(this, interval);
        }
    };

    CursorPadView(Context context, KeyboardTheme theme, Listener listener) {
        super(context);
        this.density = context.getResources().getDisplayMetrics().density;
        this.theme = theme;
        this.listener = listener;
        setContentDescription("光标遥控圆盘");

        strokePaint.setStyle(Paint.Style.STROKE);
        arrowPaint.setStyle(Paint.Style.STROKE);
        arrowPaint.setStrokeCap(Paint.Cap.ROUND);
        arrowPaint.setStrokeJoin(Paint.Join.ROUND);
        arrowPaint.setStrokeWidth(2.2f * density);
        textPaint.setTextAlign(Paint.Align.CENTER);
        textPaint.setFakeBoldText(true);
    }

    void setTheme(KeyboardTheme theme) {
        this.theme = theme;
        invalidate();
    }

    void setSelectionState(boolean active, boolean autoSelectOnMove) {
        this.selectionActive = active;
        this.autoSelectSetting = autoSelectOnMove;
        invalidate();
    }

    private void fireStep(int dir) {
        performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
        if (listener != null) listener.onStep(dir);
    }

    private float outerRadius() {
        return Math.max(1f, Math.min(getWidth(), getHeight()) * 0.485f);
    }

    private float centerRadius() {
        return outerRadius() * 0.44f;
    }

    private static int directionOf(float dx, float dy) {
        if (Math.abs(dx) >= Math.abs(dy)) {
            return dx < 0 ? DIR_LEFT : DIR_RIGHT;
        }
        return dy < 0 ? DIR_UP : DIR_DOWN;
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float cx = getWidth() * 0.5f;
        float cy = getHeight() * 0.5f;
        float outerR = outerRadius();
        float innerR = centerRadius();

        boolean dyn = DynamicSkinRenderer.isEnabled(DynamicSkinRenderer.currentId(getContext()));
        int fg = dyn ? 0xFFF2F6FC : theme.text();
        int accent = dyn ? theme.accentOnDark() : theme.accent;
        // 1. Outer circular disc
        int discBg = dyn ? 0xC4151E30 : theme.surface();
        int borderColor = dyn ? 0x38FFFFFF : KeyboardTheme.blend(theme.background, theme.accent, 0.24f);
        fillPaint.setColor(discBg);
        canvas.drawCircle(cx, cy, outerR, fillPaint);
        strokePaint.setStrokeWidth(1.2f * density);
        strokePaint.setColor(borderColor);
        canvas.drawCircle(cx, cy, outerR - 0.6f * density, strokePaint);

        // 2. Highlighted active sector arc when pressed or joystick tilted
        if (activeDir != DIR_NONE) {
            float startAngle;
            if (activeDir == DIR_UP) startAngle = 225f;
            else if (activeDir == DIR_RIGHT) startAngle = 315f;
            else if (activeDir == DIR_DOWN) startAngle = 45f;
            else startAngle = 135f;
            ringRect.set(cx - outerR + density, cy - outerR + density,
                    cx + outerR - density, cy + outerR - density);
            fillPaint.setColor(dyn ? ((0x4A << 24) | (accent & 0x00FFFFFF))
                    : KeyboardTheme.blend(discBg, accent, 0.26f));
            canvas.drawArc(ringRect, startAngle, 90f, true, fillPaint);
        }

        // 3. Subtle diagonal sector dividers on the outer ring
        strokePaint.setStrokeWidth(1f * density);
        strokePaint.setColor(dyn ? 0x22FFFFFF : KeyboardTheme.blend(discBg, fg, 0.08f));
        float dIn = innerR + 4 * density;
        float dOut = outerR - 6 * density;
        float k = 0.70710678f;
        for (int sx = -1; sx <= 1; sx += 2) {
            for (int sy = -1; sy <= 1; sy += 2) {
                canvas.drawLine(cx + sx * dIn * k, cy + sy * dIn * k,
                        cx + sx * dOut * k, cy + sy * dOut * k, strokePaint);
            }
        }

        // 4. Crisp vector directional chevrons (^ v < >)
        float arrowDist = (innerR + outerR) * 0.51f;
        float sz = Math.max(5.5f * density, outerR * 0.085f);
        drawChevron(canvas, cx, cy - arrowDist, sz, DIR_UP, activeDir == DIR_UP, fg, accent);
        drawChevron(canvas, cx, cy + arrowDist, sz, DIR_DOWN, activeDir == DIR_DOWN, fg, accent);
        drawChevron(canvas, cx - arrowDist, cy, sz, DIR_LEFT, activeDir == DIR_LEFT, fg, accent);
        drawChevron(canvas, cx + arrowDist, cy, sz, DIR_RIGHT, activeDir == DIR_RIGHT, fg, accent);

        // 5. Center joystick socket shadow
        fillPaint.setColor(dyn ? 0xAA0B101D : KeyboardTheme.blend(theme.background, discBg, 0.35f));
        canvas.drawCircle(cx, cy, innerR + 2f * density, fillPaint);

        // 6. Draggable center joystick knob
        float kx = cx + knobOffsetX;
        float ky = cy + knobOffsetY;
        boolean accentKnob = selectionActive || autoSelectSetting;
        int knobColor;
        if (dyn) {
            knobColor = accentKnob ? KeyboardTheme.blend(0xFF151E30, accent, 0.30f)
                    : (touchingCenter ? 0xE025344E : 0xD81B273D);
        } else {
            knobColor = accentKnob
                    ? KeyboardTheme.blend(discBg, accent, 0.28f)
                    : KeyboardTheme.blend(discBg, fg, touchingCenter ? 0.14f : 0.06f);
        }
        fillPaint.setColor(knobColor);
        canvas.drawCircle(kx, ky, innerR - 1.5f * density, fillPaint);
        strokePaint.setStrokeWidth((accentKnob ? 1.8f : 1.2f) * density);
        strokePaint.setColor(accentKnob ? accent : (dyn ? 0x44FFFFFF : KeyboardTheme.blend(discBg, accent, 0.32f)));
        canvas.drawCircle(kx, ky, innerR - 1.5f * density, strokePaint);

        // Center label ("选择" / "选字中") + tiny subtle icon bar
        textPaint.setColor(accentKnob ? accent : fg);
        textPaint.setTextSize((accentKnob ? 12.5f : 13.5f) * density);
        String label = accentKnob ? "选字中" : "选择";
        float textY = ky - (textPaint.ascent() + textPaint.descent()) * 0.5f;
        canvas.drawText(label, kx, textY, textPaint);
    }

    private void drawChevron(Canvas canvas, float cx, float cy, float sz, int dir, boolean active,
                             int fg, int accent) {
        arrowPaint.setColor(active ? accent : fg);
        arrowPath.reset();
        if (dir == DIR_UP) {
            arrowPath.moveTo(cx - sz, cy + sz * 0.45f);
            arrowPath.lineTo(cx, cy - sz * 0.55f);
            arrowPath.lineTo(cx + sz, cy + sz * 0.45f);
        } else if (dir == DIR_DOWN) {
            arrowPath.moveTo(cx - sz, cy - sz * 0.45f);
            arrowPath.lineTo(cx, cy + sz * 0.55f);
            arrowPath.lineTo(cx + sz, cy - sz * 0.45f);
        } else if (dir == DIR_LEFT) {
            arrowPath.moveTo(cx + sz * 0.45f, cy - sz);
            arrowPath.lineTo(cx - sz * 0.55f, cy);
            arrowPath.lineTo(cx + sz * 0.45f, cy + sz);
        } else {
            arrowPath.moveTo(cx - sz * 0.45f, cy - sz);
            arrowPath.lineTo(cx + sz * 0.55f, cy);
            arrowPath.lineTo(cx - sz * 0.45f, cy + sz);
        }
        canvas.drawPath(arrowPath, arrowPaint);
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        float cx = getWidth() * 0.5f;
        float cy = getHeight() * 0.5f;
        float dx = event.getX() - cx;
        float dy = event.getY() - cy;
        float dist = (float) Math.hypot(dx, dy);
        float outerR = outerRadius();
        float innerR = centerRadius();

        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN: {
                if (dist > outerR + 6 * density) return false;
                if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
                handler.removeCallbacks(repeatStep);
                downX = event.getX();
                downY = event.getY();
                knobOffsetX = 0f;
                knobOffsetY = 0f;
                knobDeflectRatio = 0f;
                draggingJoystick = false;
                if (dist <= innerR + 2 * density) {
                    touchingCenter = true;
                    activeDir = DIR_NONE;
                } else {
                    touchingCenter = false;
                    activeDir = directionOf(dx, dy);
                    fireStep(activeDir);
                    handler.postDelayed(repeatStep, 360L);
                }
                invalidate();
                return true;
            }
            case MotionEvent.ACTION_MOVE: {
                if (touchingCenter) {
                    float mdx = event.getX() - downX;
                    float mdy = event.getY() - downY;
                    float mdist = (float) Math.hypot(mdx, mdy);
                    float deadzone = 10f * density;
                    float maxDeflect = Math.max(12f * density, (outerR - innerR) * 0.48f);
                    if (mdist > deadzone) {
                        draggingJoystick = true;
                        float clamped = Math.min(mdist, maxDeflect);
                        knobOffsetX = (mdx / mdist) * clamped;
                        knobOffsetY = (mdy / mdist) * clamped;
                        knobDeflectRatio = clamped / maxDeflect;
                        int nextDir = directionOf(mdx, mdy);
                        if (nextDir != activeDir) {
                            activeDir = nextDir;
                            handler.removeCallbacks(repeatStep);
                            fireStep(activeDir);
                            handler.postDelayed(repeatStep, 180L);
                        }
                    } else if (draggingJoystick) {
                        knobOffsetX = mdx * 0.4f;
                        knobOffsetY = mdy * 0.4f;
                        knobDeflectRatio = 0f;
                        activeDir = DIR_NONE;
                        handler.removeCallbacks(repeatStep);
                    }
                    invalidate();
                    return true;
                }
                if (activeDir != DIR_NONE) {
                    if (dist <= innerR || dist > outerR + 18 * density) {
                        activeDir = DIR_NONE;
                        handler.removeCallbacks(repeatStep);
                        invalidate();
                    } else {
                        int nextDir = directionOf(dx, dy);
                        if (nextDir != activeDir) {
                            activeDir = nextDir;
                            handler.removeCallbacks(repeatStep);
                            fireStep(activeDir);
                            handler.postDelayed(repeatStep, 260L);
                            invalidate();
                        }
                    }
                    return true;
                }
                return true;
            }
            case MotionEvent.ACTION_UP: {
                handler.removeCallbacks(repeatStep);
                boolean shouldCenterTap = touchingCenter && !draggingJoystick;
                resetTouch();
                if (shouldCenterTap) {
                    performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
                    if (listener != null) listener.onCenterTap();
                }
                return true;
            }
            case MotionEvent.ACTION_CANCEL: {
                handler.removeCallbacks(repeatStep);
                resetTouch();
                return true;
            }
            default:
                return super.onTouchEvent(event);
        }
    }

    private void resetTouch() {
        touchingCenter = false;
        draggingJoystick = false;
        activeDir = DIR_NONE;
        knobOffsetX = 0f;
        knobOffsetY = 0f;
        knobDeflectRatio = 0f;
        invalidate();
    }

    @Override
    protected void onDetachedFromWindow() {
        handler.removeCallbacks(repeatStep);
        resetTouch();
        super.onDetachedFromWindow();
    }
}
