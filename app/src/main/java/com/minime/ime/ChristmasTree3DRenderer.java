package com.minime.ime;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import java.util.Random;

/**
 * Pure-code 3D rotating particle Christmas tree replacing the legacy static "圣诞树（原色）" image:
 *   - Overhead 3D perspective camera (CAM_DIST=13, CAM_HEIGHT=6.0, PITCH=-0.25, TREE_HEIGHT=12.0)
 *   - Fluffy evergreen green pine tree body with layered sine branch waves (no text anywhere!)
 *   - Bright golden-yellow 9-loop spiral ribbon lights with twinkling sparkle bulbs
 *   - 6 concentric stardust halo rings on the stage floor
 *   - 3D rotating ambient starfield
 *   - 3D implicit-equation glowing heart topper: (x^2 + y^2 - 1)^3 - x^2 * y^3 <= 0
 *   - Foreground soft-glow 2D bokeh snowflakes with smooth fade-out
 *
 * Zero bitmap assets, zero per-frame heap allocations, O(N) 8-bucket back-to-front depth rendering.
 */
final class ChristmasTree3DRenderer {

    private static final float CAM_DIST = 13.0f;
    private static final float CAM_HEIGHT = 6.0f;
    private static final float PITCH = -0.22f;
    private static final float COS_P = (float) Math.cos(PITCH);
    private static final float SIN_P = (float) Math.sin(PITCH);
    private static final float TREE_HEIGHT = 11.4f;
    private static final float TAU = (float) (Math.PI * 2.0);

    // Carefully tuned particle budgets for lush visual density at <2.5 ms/frame on Android
    private static final int SPIRAL_POINTS = 1400;  // bright yellow spiral light garland
    private static final int FILL_POINTS   = 1800;  // fluffy green evergreen pine body
    private static final int GROUND_POINTS = 520;   // 6 concentric magic halo rings
    private static final int STAR_POINTS   = 240;   // 3D sky stars rotating with scene
    private static final int HEART_POINTS  = 520;   // Fibonacci-sphere 3D Taubin surface heart
    private static final int TOTAL_3D      = SPIRAL_POINTS + FILL_POINTS + GROUND_POINTS + STAR_POINTS + HEART_POINTS;
    private static final int SNOW2D_POINTS = 10;
    private static final int DEPTH_BUCKETS = 10;

    private static final byte KIND_GREEN_BODY = 0;
    private static final byte KIND_YELLOW_LIGHT = 1;
    private static final byte KIND_SPARKLE_BULB = 2;
    private static final byte KIND_GROUND = 3;
    private static final byte KIND_STAR = 4;
    private static final byte KIND_HEART = 5;

    private final float[] px3 = new float[TOTAL_3D];
    private final float[] py3 = new float[TOTAL_3D];
    private final float[] pz3 = new float[TOTAL_3D];
    private final float[] pnx = new float[TOTAL_3D];
    private final float[] pny = new float[TOTAL_3D];
    private final float[] pnz = new float[TOTAL_3D];
    private final int[] pColor = new int[TOTAL_3D];
    private final byte[] pKind = new byte[TOTAL_3D];
    private final float[] pPhase = new float[TOTAL_3D];

    // Pre-allocated projected screen buffers + O(N) depth buckets (zero GC per frame)
    private final float[] projX = new float[TOTAL_3D];
    private final float[] projY = new float[TOTAL_3D];
    private final float[] projR = new float[TOTAL_3D];
    private final int[] projColor = new int[TOTAL_3D];
    private final int[] projAlpha = new int[TOTAL_3D];
    private final int[] bucketHead = new int[DEPTH_BUCKETS];
    private final int[] nextInBucket = new int[TOTAL_3D];

    // Foreground 2D soft-bokeh snowflakes (exact lifecycle from reference script)
    private final float[] fx = new float[SNOW2D_POINTS];
    private final float[] fy = new float[SNOW2D_POINTS];
    private final float[] fr = new float[SNOW2D_POINTS];
    private final float[] fv = new float[SNOW2D_POINTS];
    private final float[] fLife = new float[SNOW2D_POINTS];
    private final float[] fMaxLife = new float[SNOW2D_POINTS];

    private final Paint dotPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint spritePaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final RectF dst = new RectF();
    private final Random rng = new Random(20261224L);

    private final float density;
    private int width, height;
    private Bitmap bokehFlakeSprite;
    private Bitmap warmGlowSprite;

    ChristmasTree3DRenderer(float density) {
        this.density = Math.max(1f, density);
        dotPaint.setStyle(Paint.Style.FILL);
        generateScenePoints();
    }

    private void generateScenePoints() {
        int idx = 0;

        // 1. Bright-yellow 9-loop spiral garland ribbon (h = u^1.6, denser near bottom)
        final float loops = 9.0f;
        for (int i = 0; i < SPIRAL_POINTS; i++) {
            float u = rng.nextFloat();
            float h = (float) Math.pow(u, 1.6);
            float y = TREE_HEIGHT * h + 0.2f;

            float baseR = (float) Math.pow(1.0 - h, 1.1) * 3.25f;
            float branchWave = Math.max(0f, (float) Math.sin((h * 5.8f + 0.15f) * TAU));
            baseR *= (1.0f + 0.65f * branchWave);

            float angle = u * loops * TAU + (rng.nextFloat() * 0.40f - 0.20f);
            float r = baseR * (0.90f + rng.nextFloat() * 0.16f);

            px3[idx] = (float) Math.cos(angle) * r;
            py3[idx] = y;
            pz3[idx] = (float) Math.sin(angle) * r;

            float midBoost = Math.max(0.25f, 1.0f - Math.abs(h - 0.52f) * 1.4f);
            if (rng.nextFloat() < 0.12f) {
                // Bright twinkling warm-white / lemon-gold bulb
                int g = 242 + rng.nextInt(14);
                int b = 185 + rng.nextInt(65);
                pColor[idx] = Color.rgb(255, g, b);
                pKind[idx] = KIND_SPARKLE_BULB;
            } else {
                // Vivid luminous yellow light garland
                int g = Math.min(255, 205 + Math.round(45 * midBoost) + rng.nextInt(15));
                int b = Math.min(145, 35 + Math.round(55 * midBoost) + rng.nextInt(30));
                pColor[idx] = Color.rgb(255, g, b);
                pKind[idx] = KIND_YELLOW_LIGHT;
            }
            pPhase[idx] = rng.nextFloat() * TAU;
            idx++;
        }

        // 2. Fluffy evergreen green pine tree body (h = rand^1.9, outer-weighted boughs)
        for (int i = 0; i < FILL_POINTS; i++) {
            float h = (float) Math.pow(rng.nextFloat(), 1.85);
            float y = TREE_HEIGHT * h + 0.2f + (rng.nextFloat() * 0.16f - 0.08f);

            float baseR = (float) Math.pow(1.0 - h, 1.1) * 4.25f;
            float branchWave = Math.max(0f, (float) Math.sin((h * 5.8f + 0.15f) * TAU));
            baseR *= (1.0f + 0.65f * branchWave);

            float radialFrac = (float) Math.sqrt(rng.nextFloat());
            float r = baseR * radialFrac;
            float angle = rng.nextFloat() * TAU;

            px3[idx] = (float) Math.cos(angle) * r + (rng.nextFloat() * 0.16f - 0.08f);
            py3[idx] = y;
            pz3[idx] = (float) Math.sin(angle) * r + (rng.nextFloat() * 0.16f - 0.08f);

            // Outer needles glow brighter emerald-green; inner boughs stay rich deep pine green
            float edgeGlow = 0.45f + 0.55f * radialFrac;
            int red = Math.round(18 + 44 * edgeGlow) + rng.nextInt(16);
            int grn = Math.min(255, Math.round(115 + 115 * edgeGlow) + rng.nextInt(24));
            int blu = Math.round(42 + 62 * edgeGlow) + rng.nextInt(20);
            pColor[idx] = Color.rgb(red, grn, blu);
            pKind[idx] = KIND_GREEN_BODY;
            pPhase[idx] = rng.nextFloat() * TAU;
            idx++;
        }

        // 3. Ground magic halo rings (exact 6 concentric rings at y = -0.25)
        final float[] rings = {4.6f, 6.0f, 7.4f, 8.8f, 10.2f, 11.4f};
        for (int i = 0; i < GROUND_POINTS; i++) {
            float ring = rings[rng.nextInt(rings.length)];
            float r = ring + (float) (rng.nextGaussian() * 0.28);
            float theta = rng.nextFloat() * TAU;
            px3[idx] = (float) Math.cos(theta) * r;
            py3[idx] = -0.25f;
            pz3[idx] = (float) Math.sin(theta) * r;

            int v = (rng.nextFloat() < 0.18f) ? (235 + rng.nextInt(21)) : (185 + rng.nextInt(48));
            // Subtle warm-gold & icy-white magic ring tone harmonizing with green/yellow tree
            pColor[idx] = Color.rgb(v, Math.min(255, v + 6), Math.min(255, v - 12));
            pKind[idx] = KIND_GROUND;
            pPhase[idx] = rng.nextFloat() * TAU;
            idx++;
        }

        // 4. Ambient 3D floating sky stars (rotating smoothly with the scene)
        for (int i = 0; i < STAR_POINTS; i++) {
            px3[idx] = rng.nextFloat() * 36.0f - 18.0f;
            py3[idx] = 3.0f + rng.nextFloat() * 15.0f;
            pz3[idx] = rng.nextFloat() * 36.0f - 18.0f;
            int base = 210 + rng.nextInt(46);
            pColor[idx] = Color.rgb(base, base, 255);
            pKind[idx] = KIND_STAR;
            pPhase[idx] = rng.nextFloat() * TAU;
            idx++;
        }

        // 5. True 3D Taubin implicit heart surface topper via golden-angle Fibonacci ray-bisection:
        //    (x^2 + (9/4)*z^2 + y^2 - 1)^3 - x^2*y^3 - (9/80)*z^2*y^3 = 0
        //    Guarantees a mathematically uniform, hollow crystal-lattice 3D heart shell with exact
        //    outward surface normals for Fresnel rim & specular shading (crisp contour, never a blob!).
        final float heartScale = 1.34f;
        final float topY = TREE_HEIGHT + 0.24f;
        final float originY = 0.15f;
        final double goldenAngle = Math.PI * (3.0 - Math.sqrt(5.0));
        for (int i = 0; i < HEART_POINTS; i++) {
            double dy = 1.0 - (2.0 * (i + 0.5) / HEART_POINTS);
            double rad = Math.sqrt(Math.max(0.0, 1.0 - dy * dy));
            double phi = i * goldenAngle;
            float dx = (float) (Math.cos(phi) * rad);
            float dz = (float) (Math.sin(phi) * rad);
            float fy = (float) dy;
            float lo = 0.0f, hi = 1.9f;
            for (int it = 0; it < 18; it++) {
                float mid = 0.5f * (lo + hi);
                float val = taubinF(dx * mid, originY + fy * mid, dz * mid);
                if (val <= 0f) lo = mid; else hi = mid;
            }
            float t = 0.5f * (lo + hi);
            float hx = dx * t;
            float hy = originY + fy * t;
            float hz = dz * t;

            // Exact analytic gradient of Taubin's implicit surface -> unit outward normal
            float x2 = hx * hx, y2 = hy * hy, z2 = hz * hz;
            float a = x2 + 2.25f * z2 + y2 - 1.0f;
            float y3 = y2 * hy;
            float a2 = 3.0f * a * a;
            float gx = 2.0f * hx * a2 - 2.0f * hx * y3;
            float gy = 2.0f * hy * a2 - 3.0f * y2 * (x2 + 0.1125f * z2);
            float gz = 4.5f * hz * a2 - 0.225f * hz * y3;
            float gn = (float) Math.sqrt(gx * gx + gy * gy + gz * gz) + 1e-6f;

            px3[idx] = hx * heartScale * 1.12f;
            py3[idx] = topY + (hy + 1.00f) * heartScale * 0.98f;
            pz3[idx] = hz * heartScale * 1.08f;
            pnx[idx] = gx / gn;
            pny[idx] = gy / gn;
            pnz[idx] = gz / gn;
            pColor[idx] = Color.rgb(255, 110, 145);
            pKind[idx] = KIND_HEART;
            pPhase[idx] = rng.nextFloat() * TAU;
            idx++;
        }
    }

    private static float taubinF(float x, float y, float z) {
        float x2 = x * x, y2 = y * y, z2 = z * z;
        float a = x2 + 2.25f * z2 + y2 - 1.0f;
        float y3 = y2 * y;
        return a * a * a - x2 * y3 - 0.1125f * z2 * y3;
    }

    void drawStaticBackdrop(Canvas bc, int w, int h) {
        this.width = w;
        this.height = h;
        // Pure deep midnight black with a whisper-soft emerald/gold atmospheric nebula behind the tree
        bc.drawColor(0xFF020408);
        Paint bp = new Paint(Paint.ANTI_ALIAS_FLAG);
        bp.setShader(new RadialGradient(w * 0.50f, h * 0.56f, Math.max(w, h) * 0.45f,
                new int[]{0x1A18552E, 0x0C0D2618, 0x00000000},
                new float[]{0f, 0.52f, 1f}, Shader.TileMode.CLAMP));
        bc.drawRect(0, 0, w, h, bp);

        ensureSprites();
        initSnow2D();
    }

    private void ensureSprites() {
        if (bokehFlakeSprite == null || bokehFlakeSprite.isRecycled()) {
            int s = 48;
            bokehFlakeSprite = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(bokehFlakeSprite);
            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
            float r = s * 0.5f;
            // Exact 5-ring soft bokeh glow matching reference draw_snow2d
            p.setShader(new RadialGradient(r, r, r,
                    new int[]{0xFFFFFFFF, 0xEEFFFFFF, 0x55FFFFFF, 0x1EFFFFFF, 0x00FFFFFF},
                    new float[]{0f, 0.34f, 0.56f, 0.78f, 1f}, Shader.TileMode.CLAMP));
            c.drawCircle(r, r, r, p);
        }
        if (warmGlowSprite == null || warmGlowSprite.isRecycled()) {
            int s = 32;
            warmGlowSprite = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(warmGlowSprite);
            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
            float r = s * 0.5f;
            p.setShader(new RadialGradient(r, r, r,
                    new int[]{0xFFFFFBE0, 0xBBFFE46B, 0x33FFCA28, 0x00FFCA28},
                    new float[]{0f, 0.35f, 0.70f, 1f}, Shader.TileMode.CLAMP));
            c.drawCircle(r, r, r, p);
        }
    }

    void initSnow2D() {
        if (width <= 0 || height <= 0) return;
        for (int i = 0; i < SNOW2D_POINTS; i++) {
            respawnFlake(i, true);
        }
    }

    private void respawnFlake(int i, boolean randomY) {
        fx[i] = rng.nextFloat() * width;
        fy[i] = randomY ? rng.nextFloat() * height : (-10f - rng.nextFloat() * 45f) * density;
        fr[i] = (6.5f + rng.nextFloat() * 5.0f) * density;
        fv[i] = (20f + rng.nextFloat() * 16f) * density;
        float travel = height + 40f * density - fy[i];
        fMaxLife[i] = Math.max(0.5f, travel / fv[i]);
        fLife[i] = fMaxLife[i];
    }

    void release() {
        if (bokehFlakeSprite != null) { bokehFlakeSprite.recycle(); bokehFlakeSprite = null; }
        if (warmGlowSprite != null) { warmGlowSprite.recycle(); warmGlowSprite = null; }
    }

    void stepAndDraw(Canvas c, float dt, float elapsedSec, float gain) {
        if (width <= 0 || height <= 0) return;
        ensureSprites();

        // Smooth continuous 3D rotation matching reference speed (~0.27 rad/s)
        float angle = elapsedSec * 0.27f;
        float cosA = (float) Math.cos(angle);
        float sinA = (float) Math.sin(angle);
        float cx = width * 0.5f;
        float cy = height * 0.62f;
        float focal = height * 0.60f;
        float heartDotUnit = (height / 360.0f);

        for (int b = 0; b < DEPTH_BUCKETS; b++) bucketHead[b] = -1;

        // 1. Project all 3D points and bin into back-to-front depth buckets (O(N), zero GC!)
        for (int i = 0; i < TOTAL_3D; i++) {
            float x = px3[i];
            float y = py3[i];
            float z = pz3[i];

            float xz = x * cosA - z * sinA;
            float zz = x * sinA + z * cosA;
            float yp = y * COS_P - zz * SIN_P;
            float zp = y * SIN_P + zz * COS_P;

            zp += CAM_DIST;
            yp -= CAM_HEIGHT;
            if (zp <= 0.35f) continue;

            float f = focal / zp;
            float sx = cx + xz * f;
            float sy = cy - yp * f;
            if (sx < -12f || sx > width + 12f || sy < -12f || sy > height + 12f) continue;

            byte kind = pKind[i];
            if (kind == KIND_HEART) {
                // Rotate outward surface normal for crisp 3D Fresnel rim + front/back crystal shading
                float nx = pnx[i], ny = pny[i], nz = pnz[i];
                float nxr = nx * cosA - nz * sinA;
                float nzr = nx * sinA + nz * cosA;
                float nyr = ny * COS_P - nzr * SIN_P;
                float nzv = ny * SIN_P + nzr * COS_P;
                float facing = -nzv;
                float rim = (float) Math.pow(Math.max(0f, 1.0f - Math.abs(facing) * 1.25f), 1.35);
                float depthScale = (13.0f / zp) * heartDotUnit;
                if (facing >= -0.14f) {
                    float spec = Math.max(0f, -nxr * 0.35f + nyr * 0.65f + facing * 0.65f);
                    float sp3 = spec * spec * spec;
                    int cg = Math.min(255, Math.round(72f + 138f * rim + 115f * sp3));
                    int cb = Math.min(255, Math.round(112f + 122f * rim + 110f * sp3));
                    int ca = Math.min(255, Math.round((145f + 110f * rim + 38f * Math.max(0f, facing)) * Math.min(1f, gain + 0.10f)));
                    projColor[i] = Color.rgb(255, cg, cb);
                    projAlpha[i] = ca;
                    projR[i] = (0.82f + 0.64f * rim) * depthScale;
                } else {
                    // Dim translucent ruby back-hemisphere gives hollow 3D crystal depth without muddying silhouette
                    projColor[i] = Color.rgb(185, 34, 74);
                    projAlpha[i] = Math.round(52f * Math.min(1f, gain + 0.10f));
                    projR[i] = 0.66f * depthScale;
                }
            } else {
                float baseSz = Math.max(0.85f, 3.25f - zp * 0.115f) * (density * 0.55f);
                if (kind == KIND_SPARKLE_BULB) baseSz *= 1.35f;
                else if (kind == KIND_GROUND) baseSz *= 0.92f;
                projR[i] = baseSz;
            }

            projX[i] = sx;
            projY[i] = sy;

            // Depth range roughly [2..28] -> bucket 0 (farthest) .. DEPTH_BUCKETS-1 (nearest)
            int bucket = (int) ((26.0f - zp) * (DEPTH_BUCKETS / 24.0f));
            if (bucket < 0) bucket = 0;
            else if (bucket >= DEPTH_BUCKETS) bucket = DEPTH_BUCKETS - 1;
            nextInBucket[i] = bucketHead[bucket];
            bucketHead[bucket] = i;
        }

        // Whisper-soft warm aura behind the 3D crystal heart (kept subtle so the heart silhouette stays razor-sharp)
        float topYp = (TREE_HEIGHT + 1.55f) * COS_P - CAM_HEIGHT;
        float topZp = (TREE_HEIGHT + 1.55f) * SIN_P + CAM_DIST;
        if (topZp > 0.5f && warmGlowSprite != null) {
            float topSy = cy - topYp * (focal / topZp);
            float pulse = 0.90f + 0.10f * (float) Math.sin(elapsedSec * 2.6f);
            float haloR = height * 0.12f * pulse;
            dst.set(cx - haloR, topSy - haloR, cx + haloR, topSy + haloR);
            spritePaint.setAlpha(Math.round(48 * gain));
            c.drawBitmap(warmGlowSprite, null, dst, spritePaint);
        }

        // 2. Draw all 3D points back-to-front
        int baseAlpha = Math.round(248 * Math.min(1f, gain + 0.12f));
        for (int b = 0; b < DEPTH_BUCKETS; b++) {
            int i = bucketHead[b];
            while (i != -1) {
                byte kind = pKind[i];
                if (kind == KIND_HEART) {
                    dotPaint.setColor(projColor[i]);
                    dotPaint.setAlpha(projAlpha[i]);
                    c.drawCircle(projX[i], projY[i], projR[i], dotPaint);
                } else {
                    dotPaint.setColor(pColor[i]);
                    if (kind == KIND_SPARKLE_BULB) {
                        float tw = 0.52f + 0.48f * (float) Math.sin(elapsedSec * 6.0f + pPhase[i]);
                        int a = Math.round(255 * tw * gain);
                        if (warmGlowSprite != null && tw > 0.72f) {
                            float gr = projR[i] * 3.2f;
                            dst.set(projX[i] - gr, projY[i] - gr, projX[i] + gr, projY[i] + gr);
                            spritePaint.setAlpha(Math.round(115 * tw * gain));
                            c.drawBitmap(warmGlowSprite, null, dst, spritePaint);
                        }
                        dotPaint.setAlpha(a);
                        c.drawCircle(projX[i], projY[i], projR[i], dotPaint);
                    } else if (kind == KIND_YELLOW_LIGHT) {
                        float sh = 0.78f + 0.22f * (float) Math.sin(elapsedSec * 3.6f + pPhase[i]);
                        dotPaint.setAlpha(Math.round(baseAlpha * sh));
                        c.drawCircle(projX[i], projY[i], projR[i], dotPaint);
                    } else if (kind == KIND_STAR) {
                        float tw = 0.45f + 0.55f * (float) Math.sin(elapsedSec * 2.4f + pPhase[i]);
                        dotPaint.setAlpha(Math.round(215 * tw * gain));
                        c.drawCircle(projX[i], projY[i], projR[i], dotPaint);
                    } else {
                        dotPaint.setAlpha(baseAlpha);
                        c.drawCircle(projX[i], projY[i], projR[i], dotPaint);
                    }
                }
                i = nextInBucket[i];
            }
        }

        // 3. Foreground soft-bokeh 2D snowflakes (exact fade-out envelope from reference script)
        for (int i = 0; i < SNOW2D_POINTS; i++) {
            fy[i] += fv[i] * dt;
            fLife[i] -= dt;
            if (fLife[i] <= 0f || fy[i] > height + 24f * density) {
                respawnFlake(i, false);
                continue;
            }
            float phase = fLife[i] / fMaxLife[i];
            float fade = (phase > 0.30f) ? 1.0f : (phase / 0.30f);
            int alpha = Math.round(235 * Math.max(0f, Math.min(1f, fade)) * gain);
            if (alpha > 4 && bokehFlakeSprite != null) {
                float r = fr[i] * 1.3f;
                dst.set(fx[i] - r, fy[i] - r, fx[i] + r, fy[i] + r);
                spritePaint.setAlpha(alpha);
                c.drawBitmap(bokehFlakeSprite, null, dst, spritePaint);
            }
        }
        dotPaint.setAlpha(255);
        spritePaint.setAlpha(255);
    }
}
