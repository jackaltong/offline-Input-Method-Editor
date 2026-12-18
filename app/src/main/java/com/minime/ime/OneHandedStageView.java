package com.minime.ime;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.view.animation.OvershootInterpolator;

/**
 * Interactive miniature phone preview for the One-Handed Mode card inside the
 * "键盘" picker panel. Smoothly glides the mini keyboard between full-width,
 * right-docked (with left "右单" rail), and left-docked (with right "左单" rail).
 * Tapping the preview itself playfully toggles hands (or enables right-hand mode).
 */
final class OneHandedStageView extends View {

    private final float density;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF phoneRect = new RectF();
    private final RectF screenRect = new RectF();
    private final RectF kbRect = new RectF();
    private final RectF railRect = new RectF();
    private final RectF keyCell = new RectF();

    private KeyboardTheme theme;
    private int mode;
    // Animated normalized parameters: kbLeftFrac in [0, 0.22], kbWidthFrac in [0.78, 1.0], railAlpha in [0, 1]
    private float curLeftFrac;
    private float curWidthFrac = 1f;
    private float curRailAlpha;
    private float fromLeftFrac, fromWidthFrac, fromRailAlpha;
    private float toLeftFrac, toWidthFrac, toRailAlpha;
    private ValueAnimator animator;

    OneHandedStageView(Context context, KeyboardTheme theme, int initialMode, Runnable onTap) {
        super(context);
        this.density = context.getResources().getDisplayMetrics().density;
        this.theme = theme;
        this.mode = OneHandedLayout.sanitizeMode(initialMode);
        this.strokePaint.setStyle(Paint.Style.STROKE);
        this.textPaint.setTextAlign(Paint.Align.CENTER);
        applyImmediate(this.mode);
        setClickable(true);
        setFocusable(true);
        setContentDescription("单手模式交互预览，点击可切换左右手");
        setOnClickListener(v -> {
            performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
            if (onTap != null) onTap.run();
        });
    }

    void setTheme(KeyboardTheme theme) {
        this.theme = theme;
        invalidate();
    }

    void setMode(int newMode, boolean animate) {
        int next = OneHandedLayout.sanitizeMode(newMode);
        this.mode = next;
        if (!animate) {
            if (animator != null) {
                animator.cancel();
                animator = null;
            }
            applyImmediate(next);
            invalidate();
            return;
        }
        fromLeftFrac = curLeftFrac;
        fromWidthFrac = curWidthFrac;
        fromRailAlpha = curRailAlpha;
        toLeftFrac = targetLeft(next);
        toWidthFrac = targetWidth(next);
        toRailAlpha = next == OneHandedLayout.MODE_OFF ? 0f : 1f;
        if (animator != null) animator.cancel();
        animator = ValueAnimator.ofFloat(0f, 1f);
        animator.setDuration(240L);
        animator.setInterpolator(new OvershootInterpolator(1.05f));
        animator.addUpdateListener(a -> {
            float t = (Float) a.getAnimatedValue();
            curLeftFrac = fromLeftFrac + (toLeftFrac - fromLeftFrac) * t;
            curWidthFrac = fromWidthFrac + (toWidthFrac - fromWidthFrac) * t;
            float clamped = t < 0f ? 0f : (t > 1f ? 1f : t);
            curRailAlpha = fromRailAlpha + (toRailAlpha - fromRailAlpha) * clamped;
            invalidate();
        });
        animator.start();
    }

    private void applyImmediate(int m) {
        curLeftFrac = targetLeft(m);
        curWidthFrac = targetWidth(m);
        curRailAlpha = m == OneHandedLayout.MODE_OFF ? 0f : 1f;
    }

    private static float targetLeft(int m) {
        if (m == OneHandedLayout.MODE_RIGHT) return 0.24f;
        return 0f;
    }

    private static float targetWidth(int m) {
        return m == OneHandedLayout.MODE_OFF ? 1f : 0.76f;
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int w = Math.round(56 * density);
        int h = Math.round(58 * density);
        setMeasuredDimension(resolveSize(w, widthMeasureSpec), resolveSize(h, heightMeasureSpec));
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        boolean dark = theme.night || ImePanels.isDynamicSkin(getContext());
        int accent = ImePanels.panelAccent(getContext(), theme);
        int muted = ImePanels.panelMuted(getContext(), theme);
        int fg = ImePanels.panelText(getContext(), theme);

        float w = getWidth(), h = getHeight();
        float pad = 2f * density;
        phoneRect.set(pad, pad, w - pad, h - pad);

        // Phone body shell
        paint.setColor(dark ? 0xFF0E1524 : Color.WHITE);
        canvas.drawRoundRect(phoneRect, 9f * density, 9f * density, paint);
        strokePaint.setStrokeWidth(1.4f * density);
        strokePaint.setColor(mode == OneHandedLayout.MODE_OFF
                ? (dark ? 0x44FFFFFF : 0x33000000)
                : ((0xAA << 24) | (accent & 0x00FFFFFF)));
        canvas.drawRoundRect(phoneRect, 9f * density, 9f * density, strokePaint);

        // Top mini speaker notch
        float notchW = 12f * density;
        paint.setColor(dark ? 0x44FFFFFF : 0x26000000);
        canvas.drawRoundRect(w * 0.5f - notchW * 0.5f, pad + 3.2f * density,
                w * 0.5f + notchW * 0.5f, pad + 5.0f * density, 1f * density, 1f * density, paint);

        // Inner screen area
        float inPad = 4.5f * density;
        screenRect.set(phoneRect.left + inPad, phoneRect.top + 8f * density,
                phoneRect.right - inPad, phoneRect.bottom - inPad);
        float kbTop = screenRect.top + screenRect.height() * 0.34f;
        float kbH = screenRect.bottom - kbTop;
        float sw = screenRect.width();

        // Animated mini keyboard block
        float kl = screenRect.left + Math.max(0f, Math.min(0.26f, curLeftFrac)) * sw;
        float kw = Math.max(0.68f, Math.min(1f, curWidthFrac)) * sw;
        if (kl + kw > screenRect.right) kl = screenRect.right - kw;
        kbRect.set(kl, kbTop, kl + kw, screenRect.bottom);

        int kbFill = mode == OneHandedLayout.MODE_OFF
                ? (dark ? 0xFF1D2940 : 0xFFE6ECF5)
                : ((0x30 << 24) | (accent & 0x00FFFFFF));
        paint.setColor(kbFill);
        canvas.drawRoundRect(kbRect, 4f * density, 4f * density, paint);
        strokePaint.setStrokeWidth(1f * density);
        strokePaint.setColor(mode == OneHandedLayout.MODE_OFF
                ? (dark ? 0x33FFFFFF : 0x22000000)
                : accent);
        canvas.drawRoundRect(kbRect, 4f * density, 4f * density, strokePaint);

        // Mini keycap grid (3 rows x 4 mini dots) inside kbRect
        int keyColor = mode == OneHandedLayout.MODE_OFF
                ? (dark ? 0x55FFFFFF : 0x44334155)
                : ((0xAA << 24) | (accent & 0x00FFFFFF));
        paint.setColor(keyColor);
        float kPad = 2.6f * density;
        float kGap = 1.6f * density;
        float innerW = Math.max(4f * density, kbRect.width() - kPad * 2f);
        float innerH = Math.max(4f * density, kbH - kPad * 2f);
        float cellW = (innerW - kGap * 3f) / 4f;
        float cellH = (innerH - kGap * 2f) / 3f;
        for (int r = 0; r < 3; r++) {
            float cy = kbRect.top + kPad + r * (cellH + kGap);
            if (r == 2) {
                keyCell.set(kbRect.left + kPad + cellW * 0.5f, cy,
                        kbRect.right - kPad - cellW * 0.5f, cy + cellH);
                canvas.drawRoundRect(keyCell, 1.3f * density, 1.3f * density, paint);
            } else {
                for (int c = 0; c < 4; c++) {
                    float cx = kbRect.left + kPad + c * (cellW + kGap);
                    keyCell.set(cx, cy, cx + cellW, cy + cellH);
                    canvas.drawRoundRect(keyCell, 1.3f * density, 1.3f * density, paint);
                }
            }
        }

        // Animated side-rail mini pill in the blank opposite column when one-handed is active
        if (curRailAlpha > 0.05f) {
            int alpha = Math.round(curRailAlpha * 220f);
            boolean onLeft = curLeftFrac > 0.10f;
            float rl = onLeft ? screenRect.left : (kbRect.right + 1.8f * density);
            float rr = onLeft ? (kbRect.left - 1.8f * density) : screenRect.right;
            if (rr - rl >= 4f * density) {
                railRect.set(rl, kbTop + 2f * density, rr, screenRect.bottom - 2f * density);
                paint.setColor((Math.round(curRailAlpha * 70f) << 24) | (accent & 0x00FFFFFF));
                canvas.drawRoundRect(railRect, 2.5f * density, 2.5f * density, paint);
                textPaint.setTextSize(6.5f * density);
                textPaint.setFakeBoldText(true);
                textPaint.setColor((alpha << 24) | (fg & 0x00FFFFFF));
                String tag = mode == OneHandedLayout.MODE_LEFT ? "左" : "右";
                canvas.drawText(tag, railRect.centerX(),
                        railRect.centerY() - (textPaint.descent() + textPaint.ascent()) * 0.5f, textPaint);
            }
        } else {
            // Subtle "全" indicator in top screen space when OFF
            textPaint.setTextSize(7.5f * density);
            textPaint.setFakeBoldText(false);
            textPaint.setColor((0xAA << 24) | (muted & 0x00FFFFFF));
            canvas.drawText("全宽", screenRect.centerX(),
                    screenRect.top + (kbTop - screenRect.top) * 0.58f, textPaint);
        }
    }

    @Override
    protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        if (animator != null) {
            animator.cancel();
            animator = null;
        }
    }
}
