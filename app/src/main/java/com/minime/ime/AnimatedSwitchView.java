package com.minime.ime;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.view.animation.DecelerateInterpolator;

/**
 * Custom animated pill toggle switch matching the clean iOS/modern pill style:
 *   ON  -> solid theme-accent pill track + crisp white circular thumb on the right
 *   OFF -> subtle outlined pill track + soft muted circular thumb on the left
 *
 * Smoothly animates thumb position, track fill, and border across 180 ms with zero
 * allocation inside onDraw.
 */
final class AnimatedSwitchView extends View {

    interface OnCheckedChangeListener {
        void onCheckedChanged(boolean checked);
    }

    private final float density;
    private final Paint trackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint thumbPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF trackRect = new RectF();

    private KeyboardTheme theme;
    private boolean checked;
    private float progress; // 0f = OFF (left), 1f = ON (right)
    private ValueAnimator animator;
    private OnCheckedChangeListener listener;

    AnimatedSwitchView(Context context, KeyboardTheme theme, boolean initialChecked,
                       OnCheckedChangeListener listener) {
        super(context);
        this.density = context.getResources().getDisplayMetrics().density;
        this.theme = theme;
        this.checked = initialChecked;
        this.progress = initialChecked ? 1f : 0f;
        this.listener = listener;
        strokePaint.setStyle(Paint.Style.STROKE);
        setClickable(true);
        setFocusable(true);
        setOnClickListener(v -> toggle());
    }

    void setTheme(KeyboardTheme theme) {
        this.theme = theme;
        invalidate();
    }

    boolean isChecked() {
        return checked;
    }

    void setChecked(boolean value, boolean animate) {
        if (this.checked == value && (!animate || (animator == null && progress == (value ? 1f : 0f)))) {
            return;
        }
        this.checked = value;
        float target = value ? 1f : 0f;
        if (animator != null) {
            animator.cancel();
            animator = null;
        }
        if (!animate) {
            progress = target;
            invalidate();
            return;
        }
        animator = ValueAnimator.ofFloat(progress, target);
        animator.setDuration(180L);
        animator.setInterpolator(new DecelerateInterpolator(1.6f));
        animator.addUpdateListener(a -> {
            progress = (Float) a.getAnimatedValue();
            invalidate();
        });
        animator.start();
    }

    void toggle() {
        performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
        setChecked(!checked, true);
        if (listener != null) listener.onCheckedChanged(checked);
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int w = Math.round(44 * density);
        int h = Math.round(25 * density);
        setMeasuredDimension(resolveSize(w, widthMeasureSpec), resolveSize(h, heightMeasureSpec));
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float w = getWidth();
        float h = getHeight();
        float pad = 1.5f * density;
        float r = (h - pad * 2f) * 0.5f;
        trackRect.set(pad, pad, w - pad, h - pad);

        // OFF track: clean subtle pill with visible border; ON track: vivid solid accent fill
        int offFill = theme.night ? KeyboardTheme.blend(theme.background, Color.WHITE, 0.05f) : Color.WHITE;
        int onFill = theme.accent;
        trackPaint.setColor(blendColor(offFill, onFill, progress));
        canvas.drawRoundRect(trackRect, r, r, trackPaint);

        if (progress < 0.98f) {
            int offStroke = theme.night
                    ? KeyboardTheme.blend(theme.background, Color.WHITE, 0.28f)
                    : 0xFFD0D5DD;
            int alpha = Math.round((1f - progress) * Color.alpha(offStroke));
            strokePaint.setStrokeWidth(1.5f * density);
            strokePaint.setColor((alpha << 24) | (offStroke & 0x00FFFFFF));
            canvas.drawRoundRect(trackRect, r, r, strokePaint);
        }

        // Thumb circle smoothly glides from left to right
        float thumbMargin = 3.2f * density;
        float thumbR = r - thumbMargin + 0.4f * density;
        float minCx = pad + thumbMargin + thumbR;
        float maxCx = w - pad - thumbMargin - thumbR;
        float cx = minCx + (maxCx - minCx) * progress;
        float cy = h * 0.5f;

        int offThumb = theme.night
                ? KeyboardTheme.blend(theme.background, Color.WHITE, 0.52f)
                : 0xFFC5CBD3;
        int onThumb = Color.WHITE;
        thumbPaint.setColor(blendColor(offThumb, onThumb, progress));
        canvas.drawCircle(cx, cy, thumbR, thumbPaint);
    }

    private static int blendColor(int a, int b, float t) {
        float clamped = t < 0f ? 0f : (t > 1f ? 1f : t);
        int ar = Color.red(a), ag = Color.green(a), ab = Color.blue(a), aa = Color.alpha(a);
        int br = Color.red(b), bg = Color.green(b), bb = Color.blue(b), ba = Color.alpha(b);
        return Color.argb(
                Math.round(aa + (ba - aa) * clamped),
                Math.round(ar + (br - ar) * clamped),
                Math.round(ag + (bg - ag) * clamped),
                Math.round(ab + (bb - ab) * clamped));
    }

    @Override
    protected void onDetachedFromWindow() {
        if (animator != null) {
            animator.cancel();
            animator = null;
        }
        super.onDetachedFromWindow();
    }
}
