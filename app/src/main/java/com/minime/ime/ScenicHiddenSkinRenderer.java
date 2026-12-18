package com.minime.ime;

import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import java.util.Random;

/**
 * Pure-code procedural renderer for the hidden Aerial Ocean-View Ferris Wheel dynamic skin
 * ({@link SkinRedeemStore#SKIN_OCEAN_FERRIS}, unlocked via redeem code).
 *
 * Zero image assets and zero per-frame object allocations.
 */
final class ScenicHiddenSkinRenderer {

    private static final int WAVE_COUNT = 48;

    private final float density;
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();
    private final RectF rect = new RectF();
    private final Random rng = new Random(20260919L);

    private int width, height;

    private final float[] px = new float[WAVE_COUNT];
    private final float[] py = new float[WAVE_COUNT];
    private final float[] pvx = new float[WAVE_COUNT];
    private final float[] pSize = new float[WAVE_COUNT];
    private final float[] pPhase = new float[WAVE_COUNT];

    ScenicHiddenSkinRenderer(float density) {
        this.density = Math.max(1f, density);
        fill.setStyle(Paint.Style.FILL);
        stroke.setStyle(Paint.Style.STROKE);
        stroke.setStrokeCap(Paint.Cap.ROUND);
        stroke.setStrokeJoin(Paint.Join.ROUND);
    }

    void drawStaticBackdrop(Canvas bc, String skinId, int w, int h) {
        this.width = w;
        this.height = h;
        if (SkinRedeemStore.SKIN_OCEAN_FERRIS.equals(skinId)) {
            bakeOceanFerrisBackdrop(bc, w, h);
        }
        initParticles();
    }

    void initParticles() {
        if (width <= 0 || height <= 0) return;
        for (int i = 0; i < WAVE_COUNT; i++) {
            px[i] = rng.nextFloat() * width;
            py[i] = height * (0.28f + rng.nextFloat() * 0.70f);
            pvx[i] = (4f + rng.nextFloat() * 12f) * density * (i % 2 == 0 ? 1f : -1f);
            pSize[i] = (5f + rng.nextFloat() * 14f) * density;
            pPhase[i] = rng.nextFloat() * 6.283f;
        }
    }

    void stepAndDraw(Canvas c, String skinId, float dt, float elapsedSec, float gain) {
        if (width <= 0 || height <= 0) return;
        if (SkinRedeemStore.SKIN_OCEAN_FERRIS.equals(skinId)) {
            drawOceanFerrisLive(c, dt, elapsedSec, gain);
        }
        fill.setAlpha(255);
        stroke.setAlpha(255);
    }

    private void bakeOceanFerrisBackdrop(Canvas bc, int w, int h) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        float horizonY = h * 0.25f;

        p.setShader(new LinearGradient(0, 0, 0, horizonY,
                new int[]{0xFF061124, 0xFF14274A, 0xFF3E305C, 0xFFCC6E52},
                new float[]{0f, 0.42f, 0.78f, 1f}, Shader.TileMode.CLAMP));
        bc.drawRect(0, 0, w, horizonY + 2, p);

        Random r = new Random(202L);
        for (int i = 0; i < 24; i++) {
            fill.setColor(0xAADCEBFF);
            bc.drawCircle(r.nextFloat() * w, r.nextFloat() * horizonY * 0.75f,
                    (0.8f + r.nextFloat() * 1.1f) * density, fill);
        }
        float moonX = w * 0.16f, moonY = horizonY * 0.42f, moonR = h * 0.042f;
        p.setShader(new RadialGradient(moonX, moonY, moonR * 3.8f,
                new int[]{0x55FFF2CC, 0x18FFE0A0, 0x00000000},
                new float[]{0f, 0.45f, 1f}, Shader.TileMode.CLAMP));
        bc.drawCircle(moonX, moonY, moonR * 3.8f, p);
        p.setShader(null);
        fill.setColor(0xFFFFF6D6);
        bc.drawCircle(moonX, moonY, moonR, fill);

        p.setShader(new LinearGradient(0, horizonY, 0, h,
                new int[]{0xFF2B3B62, 0xFF0E2C52, 0xFF082240, 0xFF041326},
                new float[]{0f, 0.22f, 0.62f, 1f}, Shader.TileMode.CLAMP));
        bc.drawRect(0, horizonY, w, h, p);

        p.setShader(new RadialGradient(w * 0.50f, horizonY + h * 0.03f, w * 0.55f,
                new int[]{0x48E8835C, 0x18B55B54, 0x00000000},
                new float[]{0f, 0.50f, 1f}, Shader.TileMode.CLAMP));
        bc.drawRect(0, horizonY, w, horizonY + h * 0.25f, p);
        p.setShader(null);

        float pierY = h * 0.70f;
        fill.setColor(0xFF101B2E);
        path.rewind();
        path.moveTo(0, h * 0.52f);
        path.quadTo(w * 0.14f, h * 0.56f, w * 0.28f, pierY - h * 0.02f);
        path.lineTo(w * 0.72f, pierY - h * 0.02f);
        path.quadTo(w * 0.78f, pierY + h * 0.03f, w * 0.66f, pierY + h * 0.07f);
        path.lineTo(0, h * 0.78f);
        path.close();
        bc.drawPath(path, fill);

        stroke.setColor(0xAAFFCF7A);
        stroke.setStrokeWidth(Math.max(1.2f, 1.4f * density));
        bc.drawLine(w * 0.18f, pierY, w * 0.71f, pierY, stroke);
        for (int i = 0; i < 8; i++) {
            float lx = w * (0.16f + i * 0.075f);
            float ly = pierY + (i < 2 ? -h * 0.03f : 0f);
            fill.setColor(0x55FFD678);
            bc.drawCircle(lx, ly, 4.5f * density, fill);
            fill.setColor(0xFFFFF5D0);
            bc.drawCircle(lx, ly, 1.5f * density, fill);
        }
    }

    private void drawOceanFerrisLive(Canvas c, float dt, float elapsedSec, float gain) {
        float wheelCx = width * 0.54f;
        float wheelCy = height * 0.43f;
        float wheelR = Math.min(width * 0.26f, height * 0.34f);
        float pierY = height * 0.71f;

        float huePhase = (elapsedSec * 0.22f) % 3.0f;
        int ringColor = blendCyclic(huePhase, 0xFFFFD46E, 0xFF5CE6FF, 0xFFFF7EB6);
        int spokeColor = blendCyclic((huePhase + 1.0f) % 3.0f, 0xFFFFE599, 0xFF8EF0FF, 0xFFFFB3D9);

        for (int i = 0; i < WAVE_COUNT; i++) {
            px[i] += pvx[i] * dt;
            if (px[i] < -pSize[i]) px[i] = width + pSize[i];
            else if (px[i] > width + pSize[i]) px[i] = -pSize[i];

            float shimmer = 0.30f + 0.70f * (0.5f + 0.5f * (float) Math.sin(elapsedSec * 2.6f + pPhase[i]));
            float distFromWheel = Math.abs(px[i] - wheelCx) / (width * 0.35f);
            boolean inReflectZone = (py[i] > pierY + height * 0.02f && distFromWheel < 1.0f);
            if (inReflectZone) {
                stroke.setColor(ringColor);
                stroke.setAlpha(Math.round(135 * (1f - distFromWheel * 0.6f) * shimmer * gain));
                stroke.setStrokeWidth(Math.max(1.2f, 1.8f * density));
            } else {
                stroke.setColor(0xFF7CB8E8);
                stroke.setAlpha(Math.round(62 * shimmer * gain));
                stroke.setStrokeWidth(Math.max(0.8f, 1.0f * density));
            }
            c.drawLine(px[i] - pSize[i] * 0.5f, py[i], px[i] + pSize[i] * 0.5f, py[i], stroke);
        }

        for (int band = 0; band < 7; band++) {
            float ry = pierY + height * (0.045f + band * 0.036f);
            float halfBand = wheelR * (0.78f - band * 0.08f);
            float waveDx = (float) Math.sin(elapsedSec * 2.8f + band * 1.1f) * 6f * density;
            stroke.setColor(ringColor);
            stroke.setAlpha(Math.round((85 - band * 9) * gain));
            stroke.setStrokeWidth(Math.max(1.6f, 2.4f * density));
            c.drawLine(wheelCx - halfBand + waveDx, ry, wheelCx + halfBand + waveDx, ry, stroke);
        }
        stroke.setAlpha(255);

        stroke.setColor(0xFF9FB8D6);
        stroke.setAlpha(Math.round(220 * gain));
        stroke.setStrokeWidth(Math.max(2.0f, 2.6f * density));
        c.drawLine(wheelCx - wheelR * 0.44f, pierY, wheelCx, wheelCy, stroke);
        c.drawLine(wheelCx + wheelR * 0.44f, pierY, wheelCx, wheelCy, stroke);
        stroke.setStrokeWidth(Math.max(1.0f, 1.3f * density));
        c.drawLine(wheelCx - wheelR * 0.24f, (wheelCy + pierY) * 0.52f,
                wheelCx + wheelR * 0.24f, (wheelCy + pierY) * 0.52f, stroke);

        float rot = elapsedSec * 0.20f;
        int cabins = 16;

        stroke.setColor(ringColor);
        stroke.setAlpha(Math.round(62 * gain));
        stroke.setStrokeWidth(Math.max(5.5f, 8.0f * density));
        c.drawCircle(wheelCx, wheelCy, wheelR, stroke);

        stroke.setColor(spokeColor);
        stroke.setAlpha(Math.round(165 * gain));
        stroke.setStrokeWidth(Math.max(0.9f, 1.1f * density));
        for (int i = 0; i < cabins; i++) {
            float a = rot + i * (float) (Math.PI * 2.0 / cabins);
            c.drawLine(wheelCx, wheelCy,
                    wheelCx + (float) Math.cos(a) * wheelR,
                    wheelCy + (float) Math.sin(a) * wheelR, stroke);
        }
        stroke.setColor(ringColor);
        stroke.setAlpha(Math.round(235 * gain));
        stroke.setStrokeWidth(Math.max(1.8f, 2.2f * density));
        c.drawCircle(wheelCx, wheelCy, wheelR, stroke);
        stroke.setAlpha(Math.round(170 * gain));
        stroke.setStrokeWidth(Math.max(1.2f, 1.4f * density));
        c.drawCircle(wheelCx, wheelCy, wheelR * 0.72f, stroke);
        c.drawCircle(wheelCx, wheelCy, wheelR * 0.36f, stroke);

        fill.setColor(ringColor);
        fill.setAlpha(Math.round(110 * gain));
        c.drawCircle(wheelCx, wheelCy, wheelR * 0.14f, fill);
        fill.setColor(0xFFFFFBF0);
        fill.setAlpha(Math.round(245 * gain));
        c.drawCircle(wheelCx, wheelCy, wheelR * 0.065f, fill);

        float cabW = Math.max(4.5f, wheelR * 0.105f);
        float cabH = cabW * 1.15f;
        for (int i = 0; i < cabins; i++) {
            float a = rot + i * (float) (Math.PI * 2.0 / cabins);
            float gx = wheelCx + (float) Math.cos(a) * wheelR;
            float gy = wheelCy + (float) Math.sin(a) * wheelR;

            fill.setColor(0xFFFFFFFF);
            fill.setAlpha(Math.round(240 * gain));
            c.drawCircle(gx, gy, 1.6f * density, fill);

            stroke.setColor(0xFFDCE8F8);
            stroke.setAlpha(Math.round(200 * gain));
            stroke.setStrokeWidth(Math.max(0.8f, 0.9f * density));
            c.drawLine(gx, gy, gx, gy + cabH * 0.35f, stroke);

            fill.setColor(0xFF24344E);
            fill.setAlpha(Math.round(235 * gain));
            rect.set(gx - cabW * 0.5f, gy + cabH * 0.30f, gx + cabW * 0.5f, gy + cabH * 1.25f);
            c.drawRoundRect(rect, cabW * 0.35f, cabW * 0.35f, fill);

            fill.setColor(0xFFFFE18A);
            fill.setAlpha(Math.round(225 * gain));
            rect.set(gx - cabW * 0.32f, gy + cabH * 0.48f, gx + cabW * 0.32f, gy + cabH * 0.96f);
            c.drawRoundRect(rect, cabW * 0.16f, cabW * 0.16f, fill);
        }
    }

    private static int blendCyclic(float phase, int c0, int c1, int c2) {
        int a, b;
        float t;
        if (phase < 1f) { a = c0; b = c1; t = phase; }
        else if (phase < 2f) { a = c1; b = c2; t = phase - 1f; }
        else { a = c2; b = c0; t = phase - 2f; }
        int r = Math.round(Color.red(a) + (Color.red(b) - Color.red(a)) * t);
        int g = Math.round(Color.green(a) + (Color.green(b) - Color.green(a)) * t);
        int bl = Math.round(Color.blue(a) + (Color.blue(b) - Color.blue(a)) * t);
        return Color.rgb(r, g, bl);
    }
}
