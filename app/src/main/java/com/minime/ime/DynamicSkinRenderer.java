package com.minime.ime;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import java.util.Random;

/**
 * High-efficiency procedural dynamic keyboard skin renderer.
 *
 * Architecture:
 *   1. Offscreen cached backdrop bitmap (gradients + static silhouettes like the glowing
 *      Christmas tree) rebuilt ONLY when skin ID or keyboard bounds change.
 *   2. Pre-baked soft radial glow & sakura-petal sprites (avoiding expensive per-frame
 *      BlurMaskFilter / Shader allocations).
 *   3. Zero-GC flat primitive particle pools updated at ~30 fps, paused automatically
 *      whenever the keyboard is hidden, covered by an overlay panel, or detached.
 */
final class DynamicSkinRenderer {

    static final String PREF_KEY = "dynamic_skin";
    static final String SKIN_NONE = "none";
    static final String SKIN_METEOR = "meteor";
    static final String SKIN_CHRISTMAS = "christmas";
    static final String SKIN_SPARKS = "sparks";
    static final String SKIN_SAKURA = "sakura";
    static final String SKIN_FIREWORKS = "fireworks";

    static final String[] SKIN_IDS = {
            SKIN_NONE, SKIN_METEOR, SKIN_CHRISTMAS, SKIN_SPARKS, SKIN_SAKURA, SKIN_FIREWORKS
    };
    static final String[] SKIN_LABELS = {
            "关闭动态皮肤", "✦ 流星夜空", "🎄 发光圣诞树", "✨ 火树银花", "🌸 樱花飘落", "🎆 新年烟花"
    };

    static String currentId(Context c) {
        String id = c.getSharedPreferences("minime", 0).getString(PREF_KEY, SKIN_NONE);
        for (String known : SKIN_IDS) if (known.equals(id)) return id;
        return SKIN_NONE;
    }

    static void saveId(Context c, String id) {
        c.getSharedPreferences("minime", 0).edit().putString(PREF_KEY, id == null ? SKIN_NONE : id).apply();
    }

    static boolean isEnabled(String id) {
        return id != null && !SKIN_NONE.equals(id);
    }

    private final float density;
    private final Random rng = new Random();
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final Paint linePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF dst = new RectF();
    private final Matrix matrix = new Matrix();

    private String skinId = SKIN_NONE;
    private int width, height;
    private long lastTickMs;

    // Cached offscreen backdrop & pre-baked sprites
    private Bitmap backdrop;
    private Bitmap[] sprites;

    // Zero-GC flat particle pools (max 140 particles)
    private static final int MAX_P = 140;
    private final float[] px = new float[MAX_P];
    private final float[] py = new float[MAX_P];
    private final float[] vx = new float[MAX_P];
    private final float[] vy = new float[MAX_P];
    private final float[] pSize = new float[MAX_P];
    private final float[] pLife = new float[MAX_P];
    private final float[] pMaxLife = new float[MAX_P];
    private final float[] pPhase = new float[MAX_P];
    private final float[] pRot = new float[MAX_P];
    private final float[] pVrot = new float[MAX_P];
    private final int[] pSprite = new int[MAX_P];
    private final int[] pColor = new int[MAX_P];
    private int activeCount;

    // Dedicated meteor / firework rocket slots (up to 6)
    private static final int MAX_S = 6;
    private final float[] sx = new float[MAX_S];
    private final float[] sy = new float[MAX_S];
    private final float[] svx = new float[MAX_S];
    private final float[] svy = new float[MAX_S];
    private final float[] sLife = new float[MAX_S];
    private final float[] sMaxLife = new float[MAX_S];
    private final float[] sTargetY = new float[MAX_S];
    private final int[] sColor = new int[MAX_S];
    private final int[] sSprite = new int[MAX_S];
    private float elapsedSec;

    DynamicSkinRenderer(float density) {
        this.density = Math.max(1f, density);
        linePaint.setStrokeCap(Paint.Cap.ROUND);
    }

    String skinId() { return skinId; }
    boolean isActive() { return isEnabled(skinId); }

    void setSkin(String id) {
        if (id == null) id = SKIN_NONE;
        if (id.equals(skinId)) return;
        skinId = id;
        lastTickMs = 0;
        elapsedSec = 0;
        releaseBitmaps();
        if (width > 0 && height > 0 && isActive()) {
            rebuildResources();
            initParticles();
        }
    }

    void resetClock() {
        lastTickMs = 0;
    }

    void release() {
        releaseBitmaps();
        width = height = 0;
        lastTickMs = 0;
    }

    private void releaseBitmaps() {
        if (backdrop != null) { backdrop.recycle(); backdrop = null; }
        if (sprites != null) {
            for (Bitmap b : sprites) if (b != null) b.recycle();
            sprites = null;
        }
    }

    /** Advances particle physics using clamped dt and draws backdrop + effect layer. */
    void draw(Canvas canvas, RectF area, int transparency, long nowMs) {
        if (!isActive() || area.width() < 4 || area.height() < 4) return;
        int w = Math.round(area.width());
        int h = Math.round(area.height());
        if (w != width || h != height || backdrop == null) {
            width = w;
            height = h;
            rebuildResources();
            initParticles();
            lastTickMs = nowMs;
        }

        float dt = lastTickMs == 0 ? 0.033f : (nowMs - lastTickMs) / 1000f;
        if (dt < 0f || dt > 0.1f) dt = 0.033f;
        lastTickMs = nowMs;
        elapsedSec += dt;

        // Keep night-sky backdrop rich while allowing the transparency slider to soften effect brightness.
        float effectGain = Math.max(0.28f, Math.min(1.0f, 1.0f - transparency * 0.0055f));

        canvas.save();
        canvas.clipRect(area);
        canvas.translate(area.left, area.top);

        if (backdrop != null && !backdrop.isRecycled()) {
            paint.setAlpha(255);
            canvas.drawBitmap(backdrop, 0f, 0f, paint);
        }

        if (SKIN_METEOR.equals(skinId)) {
            stepAndDrawMeteor(canvas, dt, effectGain);
        } else if (SKIN_CHRISTMAS.equals(skinId)) {
            stepAndDrawChristmas(canvas, dt, effectGain);
        } else if (SKIN_SPARKS.equals(skinId)) {
            stepAndDrawSparks(canvas, dt, effectGain);
        } else if (SKIN_SAKURA.equals(skinId)) {
            stepAndDrawSakura(canvas, dt, effectGain);
        } else if (SKIN_FIREWORKS.equals(skinId)) {
            stepAndDrawFireworks(canvas, dt, effectGain);
        }

        canvas.restore();
        paint.setAlpha(255);
    }

    // --------------------------------------------------- resource generation

    private void rebuildResources() {
        releaseBitmaps();
        if (width <= 0 || height <= 0 || !isActive()) return;
        backdrop = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
        Canvas bc = new Canvas(backdrop);
        Paint bp = new Paint(Paint.ANTI_ALIAS_FLAG);

        if (SKIN_METEOR.equals(skinId)) {
            bp.setShader(new LinearGradient(0, 0, width * 0.25f, height,
                    new int[]{0xFF060B1A, 0xFF10193A, 0xFF1C1F42},
                    new float[]{0f, 0.55f, 1f}, Shader.TileMode.CLAMP));
            bc.drawRect(0, 0, width, height, bp);
            bp.setShader(new RadialGradient(width * 0.72f, height * 0.28f, width * 0.55f,
                    0x304882FF, 0x00000000, Shader.TileMode.CLAMP));
            bc.drawRect(0, 0, width, height, bp);
            sprites = new Bitmap[]{
                    makeGlowSprite(36, 0xFFFFFFFF, 0xCC9BE4FF, 0x004A8BFF),
                    makeGlowSprite(24, 0xFFFFF8DC, 0x99FFE094, 0x00FFD066)
            };
        } else if (SKIN_CHRISTMAS.equals(skinId)) {
            bp.setShader(new LinearGradient(0, 0, 0, height,
                    new int[]{0xFF061321, 0xFF0C2236, 0xFF123042},
                    new float[]{0f, 0.6f, 1f}, Shader.TileMode.CLAMP));
            bc.drawRect(0, 0, width, height, bp);
            drawCachedChristmasTree(bc);
            sprites = new Bitmap[]{
                    makeGlowSprite(28, 0xFFFFF4C2, 0xDDFFD25A, 0x00FFA800), // warm gold
                    makeGlowSprite(28, 0xFFFFD6DD, 0xDDFF4D6D, 0x00D90429), // festive red
                    makeGlowSprite(28, 0xFFD9F7FF, 0xDD5CE1FF, 0x000096C7), // ice blue
                    makeGlowSprite(28, 0xFFD8FFE3, 0xDD5EF29A, 0x001B9956), // emerald
                    makeGlowSprite(20, 0xFFFFFFFF, 0xBBE8F6FF, 0x00FFFFFF)  // snow
            };
        } else if (SKIN_SPARKS.equals(skinId)) {
            bp.setShader(new LinearGradient(0, 0, 0, height,
                    new int[]{0xFF0A070C, 0xFF170F14, 0xFF281710},
                    new float[]{0f, 0.55f, 1f}, Shader.TileMode.CLAMP));
            bc.drawRect(0, 0, width, height, bp);
            bp.setShader(new RadialGradient(width * 0.5f, height * 1.02f, width * 0.6f,
                    0x55FF9E3D, 0x00000000, Shader.TileMode.CLAMP));
            bc.drawRect(0, 0, width, height, bp);
            sprites = new Bitmap[]{
                    makeGlowSprite(32, 0xFFFFFFFF, 0xEEFFD978, 0x00FF7B00),
                    makeGlowSprite(26, 0xFFFFF0B8, 0xCCFF9E2C, 0x00D43800)
            };
        } else if (SKIN_SAKURA.equals(skinId)) {
            bp.setShader(new LinearGradient(0, 0, width * 0.3f, height,
                    new int[]{0xFF211428, 0xFF341E3A, 0xFF4B2A48},
                    new float[]{0f, 0.52f, 1f}, Shader.TileMode.CLAMP));
            bc.drawRect(0, 0, width, height, bp);
            bp.setShader(new RadialGradient(width * 0.8f, height * 0.18f, width * 0.5f,
                    0x38FFB8D9, 0x00000000, Shader.TileMode.CLAMP));
            bc.drawRect(0, 0, width, height, bp);
            sprites = new Bitmap[]{
                    makeSakuraPetalSprite(40),
                    makeGlowSprite(36, 0x66FFE6F2, 0x33FFAAD0, 0x00FF85B8)
            };
        } else if (SKIN_FIREWORKS.equals(skinId)) {
            bp.setShader(new LinearGradient(0, 0, 0, height,
                    new int[]{0xFF0B0613, 0xFF1C0C1E, 0xFF2E121D},
                    new float[]{0f, 0.58f, 1f}, Shader.TileMode.CLAMP));
            bc.drawRect(0, 0, width, height, bp);
            bp.setShader(new RadialGradient(width * 0.5f, height * 1.05f, width * 0.65f,
                    0x40FF5252, 0x00000000, Shader.TileMode.CLAMP));
            bc.drawRect(0, 0, width, height, bp);
            sprites = new Bitmap[]{
                    makeGlowSprite(30, 0xFFFFFFFF, 0xEEFFD75E, 0x00FF8800), // gold
                    makeGlowSprite(30, 0xFFFFFFFF, 0xEEFF5E78, 0x00D90429), // red
                    makeGlowSprite(30, 0xFFFFFFFF, 0xEE5EE7FF, 0x00008CFF), // cyan
                    makeGlowSprite(30, 0xFFFFFFFF, 0xEEFF7BE8, 0x00B5179E), // magenta
                    makeGlowSprite(30, 0xFFFFFFFF, 0xEE7CFFAE, 0x0000B86B)  // jade
            };
        }
    }

    private void drawCachedChristmasTree(Canvas c) {
        float cx = width * 0.50f;
        float topY = height * 0.11f;
        float groundY = height * 0.90f;
        float treeH = groundY - topY;
        float maxW = Math.min(width * 0.34f, treeH * 0.66f);

        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);

        // 1. Soft snowy hill & moonlight ground at bottom
        Path snowHill = new Path();
        snowHill.moveTo(0f, groundY + treeH * 0.04f);
        snowHill.quadTo(cx * 0.45f, groundY - treeH * 0.035f, cx, groundY - treeH * 0.015f);
        snowHill.quadTo(width * 0.78f, groundY + treeH * 0.01f, width, groundY - treeH * 0.025f);
        snowHill.lineTo(width, height);
        snowHill.lineTo(0f, height);
        snowHill.close();
        p.setShader(new LinearGradient(0f, groundY - treeH * 0.04f, 0f, height,
                0x36DCEEFF, 0x1A6B95B8, Shader.TileMode.CLAMP));
        c.drawPath(snowHill, p);
        p.setShader(null);

        // 2. Warm atmospheric glow behind the tree
        p.setShader(new RadialGradient(cx, topY + treeH * 0.50f, maxW * 1.45f,
                0x34FFE090, 0x00000000, Shader.TileMode.CLAMP));
        c.drawCircle(cx, topY + treeH * 0.50f, maxW * 1.45f, p);
        p.setShader(null);

        // 3. Soft contact shadow under tree, gifts, and Santa hat
        p.setColor(0x55040E18);
        c.drawOval(new RectF(cx - maxW * 0.88f, groundY - treeH * 0.03f,
                cx + maxW * 0.88f, groundY + treeH * 0.06f), p);

        // 4. Natural tapered wooden bark trunk
        float trunkTopY = groundY - treeH * 0.17f;
        float trunkBotY = groundY + treeH * 0.02f;
        Path trunk = new Path();
        trunk.moveTo(cx - maxW * 0.075f, trunkTopY);
        trunk.lineTo(cx + maxW * 0.075f, trunkTopY);
        trunk.lineTo(cx + maxW * 0.115f, trunkBotY);
        trunk.quadTo(cx, trunkBotY + treeH * 0.025f, cx - maxW * 0.115f, trunkBotY);
        trunk.close();
        p.setShader(new LinearGradient(cx - maxW * 0.11f, trunkTopY, cx + maxW * 0.11f, trunkTopY,
                new int[]{0xFF331B0E, 0xFF6B3E22, 0xFF3D2212},
                new float[]{0f, 0.42f, 1f}, Shader.TileMode.CLAMP));
        c.drawPath(trunk, p);
        p.setShader(null);

        // 5. Realistic evergreen pine tree: 6 lush organic tiered boughs (bottom -> top)
        //    with irregular drooping branch clusters, multi-tone pine needles & frosted snow tips
        int tiers = 6;
        for (int tier = tiers - 1; tier >= 0; tier--) {
            float frac = tier / (float) (tiers - 1); // 0 = crown, 1 = bottom bough
            float tierTopY = topY + treeH * (0.03f + frac * 0.58f);
            float tierBotY = topY + treeH * (0.24f + frac * 0.64f);
            float halfW = maxW * (0.20f + frac * 0.78f);
            int lobes = 5 + tier; // denser hanging branch clusters on lower tiers
            drawOrganicPineTier(c, p, cx, tierTopY, tierBotY, halfW, lobes, tier);
        }

        // 6. Delicate draped micro fairy-light garland wires (5 gentle catenary swags)
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(0.95f * density);
        p.setColor(0x52FFE29A);
        for (int g = 0; g < 5; g++) {
            float[] arc = christmasGarlandArc(cx, topY, treeH, maxW, g);
            Path wire = new Path();
            wire.moveTo(arc[0], arc[1]);
            wire.quadTo(arc[2], arc[3], arc[4], arc[5]);
            c.drawPath(wire, p);
        }
        p.setStyle(Paint.Style.FILL);

        // 7. Glossy miniature ornaments tucked into the pine boughs
        float[][] ornaments = {
                {-0.18f, 0.27f, 0}, {0.16f, 0.31f, 1},
                {-0.30f, 0.42f, 1}, {0.04f, 0.45f, 0}, {0.32f, 0.44f, 2},
                {-0.46f, 0.58f, 2}, {-0.14f, 0.61f, 0}, {0.22f, 0.59f, 1}, {0.48f, 0.62f, 0},
                {-0.56f, 0.76f, 1}, {-0.22f, 0.78f, 2}, {0.14f, 0.77f, 0}, {0.52f, 0.75f, 1}
        };
        int[] ornMain = {0xFFD92638, 0xFFE6B54A, 0xFFB8DAF5};
        int[] ornDark = {0xFF7D0E1B, 0xFF8C6214, 0xFF567D9E};
        float ornR = Math.max(2.6f * density, maxW * 0.042f);
        for (float[] o : ornaments) {
            float ox = cx + o[0] * maxW;
            float oy = topY + o[1] * treeH;
            int colIdx = (int) o[2];
            p.setShader(new RadialGradient(ox - ornR * 0.32f, oy - ornR * 0.32f, ornR * 1.35f,
                    ornMain[colIdx], ornDark[colIdx], Shader.TileMode.CLAMP));
            c.drawCircle(ox, oy, ornR, p);
            p.setShader(null);
            // Tiny crisp specular highlight
            p.setColor(0xB8FFFFFF);
            c.drawCircle(ox - ornR * 0.32f, oy - ornR * 0.34f, ornR * 0.28f, p);
        }

        // 8. Wrapped gift boxes stacked beside the left base of the tree
        float giftScale = Math.min(maxW, width * 0.28f);
        drawGiftBox(c, p, cx - maxW * 0.98f, groundY + treeH * 0.01f,
                giftScale * 0.36f, giftScale * 0.30f, 0xFFC8283B, 0xFF8A1624, 0xFFF2C96B);
        drawGiftBox(c, p, cx - maxW * 0.56f, groundY + treeH * 0.03f,
                giftScale * 0.28f, giftScale * 0.22f, 0xFF225C9C, 0xFF153B66, 0xFFE6F1FC);
        drawGiftBox(c, p, cx - maxW * 0.76f, groundY + treeH * 0.045f,
                giftScale * 0.22f, giftScale * 0.18f, 0xFF1D7A52, 0xFF104C32, 0xFFE84855);

        // 9. Plush red-and-white Santa hat resting beside the right base of the tree
        drawSantaHat(c, p, cx + maxW * 0.74f, groundY + treeH * 0.025f, giftScale * 0.42f);

        // 10. 3D-shaded 5-pointed golden star topper
        float starR = Math.max(7.5f * density, maxW * 0.125f);
        p.setShader(new RadialGradient(cx, topY, starR * 2.5f,
                0xCCFFF2B0, 0x00FFD040, Shader.TileMode.CLAMP));
        c.drawCircle(cx, topY, starR * 2.5f, p);
        p.setShader(null);
        drawFivePointStar(c, p, cx, topY, starR, starR * 0.44f, 0xFFFFD452);
        drawFivePointStar(c, p, cx, topY, starR * 0.62f, starR * 0.28f, 0xFFFFF8D6);
    }

    /** Returns {x0, y0, ctrlX, ctrlY, x1, y1} for draped Christmas tree fairy-light garland g (0..4). */
    private static float[] christmasGarlandArc(float cx, float topY, float treeH, float maxW, int g) {
        float yL = topY + treeH * (0.20f + g * 0.145f);
        float yR = topY + treeH * (0.23f + g * 0.145f);
        float wL = maxW * (0.16f + g * 0.145f);
        float wR = maxW * (0.18f + g * 0.148f);
        float sag = treeH * (0.048f + g * 0.009f);
        float x0 = (g % 2 == 0) ? (cx - wL) : (cx - wR * 0.96f);
        float x1 = (g % 2 == 0) ? (cx + wR) : (cx + wL * 1.04f);
        float ctrlX = cx + ((g % 2 == 0) ? maxW * 0.04f : -maxW * 0.04f);
        float ctrlY = Math.max(yL, yR) + sag;
        return new float[]{x0, yL, ctrlX, ctrlY, x1, yR};
    }

    /** Draws one organic, feathery evergreen pine bough tier with shadow, needle tufts & snow dusting. */
    private void drawOrganicPineTier(Canvas c, Paint p, float cx, float yTop, float yBot,
                                     float halfW, int lobes, int tier) {
        float h = yBot - yTop;
        // A. Deep shadow silhouette with organic curved drooping sides & scalloped branch tips
        Path shadow = buildScallopedBoughPath(cx, yTop, yBot + h * 0.06f, halfW * 1.03f, lobes, tier * 17);
        p.setColor(0xFF071E16);
        c.drawPath(shadow, p);

        // B. Main lush spruce body with rich vertical-diagonal depth shading
        Path body = buildScallopedBoughPath(cx, yTop, yBot, halfW, lobes, tier * 17);
        p.setShader(new LinearGradient(cx - halfW * 0.2f, yTop, cx + halfW * 0.25f, yBot,
                new int[]{0xFF1F6947, 0xFF124631, 0xFF0A2A1F},
                new float[]{0f, 0.55f, 1f}, Shader.TileMode.CLAMP));
        c.drawPath(body, p);
        p.setShader(null);

        // C. Feathered individual pine-needle fronds radiating outward for realistic texture
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeCap(Paint.Cap.ROUND);
        int sprigs = lobes * 3;
        for (int i = 0; i <= sprigs; i++) {
            float u = i / (float) sprigs; // 0..1 left to right
            float nx = (u - 0.5f) * 2f;   // -1..1
            float bx = cx + nx * halfW * 0.88f;
            float arch = (float) Math.cos(nx * 1.35f);
            float by = yTop + h * (0.28f + 0.58f * (1f - 0.25f * arch));
            float len = Math.max(4f * density, h * (0.22f + 0.10f * (1f - Math.abs(nx))));
            float dx = nx * len * 0.72f;
            float dy = len * 0.65f;
            p.setStrokeWidth(Math.max(1.2f * density, halfW * 0.022f));
            p.setColor((i % 2 == 0) ? 0x80257B50 : 0x60144C34);
            c.drawLine(bx - dx * 0.35f, by - dy * 0.45f, bx + dx * 0.55f, by + dy * 0.55f, p);
        }
        p.setStyle(Paint.Style.FILL);

        // D. Upper sunlit pine highlights & delicate frosted snow puffs on outer branch ledges
        for (int i = 0; i < lobes; i++) {
            float u = (i + 0.5f) / (float) lobes;
            float nx = (u - 0.5f) * 2f;
            float px = cx + nx * halfW * 0.82f;
            float droop = (1f - nx * nx) * h * 0.14f;
            float py = yBot - h * 0.16f + droop;
            float rx = halfW / (lobes * 1.15f);
            float ry = h * 0.12f;
            // Warm emerald bough volume
            p.setColor(0x482D8C5B);
            c.drawOval(new RectF(px - rx, py - ry * 1.4f, px + rx, py + ry * 0.6f), p);
            // Soft frosted snow dusting on outer tips
            if (Math.abs(nx) > 0.35f || i % 2 == 0) {
                p.setColor(0x4ADFF1FF);
                c.drawOval(new RectF(px - rx * 0.72f, py - ry * 0.95f,
                        px + rx * 0.72f, py - ry * 0.05f), p);
            }
        }
    }

    private Path buildScallopedBoughPath(float cx, float yTop, float yBot,
                                         float halfW, int lobes, int seed) {
        Path path = new Path();
        float h = yBot - yTop;
        path.moveTo(cx, yTop);
        // Right organic concave drooping slope (not a stiff straight triangle edge)
        path.quadTo(cx + halfW * 0.36f, yTop + h * 0.54f, cx + halfW, yBot - h * 0.12f);
        // Bottom scalloped hanging branch lobes from right to left
        for (int i = lobes - 1; i >= 0; i--) {
            float u1 = (i + 1) / (float) lobes;
            float u0 = i / (float) lobes;
            float um = (u0 + u1) * 0.5f;
            float xLeft = cx + (u0 * 2f - 1f) * halfW;
            float xMid = cx + (um * 2f - 1f) * halfW;
            float archMid = (1f - (um * 2f - 1f) * (um * 2f - 1f)) * h * 0.16f;
            float archLeft = (1f - (u0 * 2f - 1f) * (u0 * 2f - 1f)) * h * 0.16f;
            float jitter = (((i * 31 + seed) % 5) - 2) * h * 0.018f;
            float tipY = yBot + archMid + h * 0.09f + jitter;
            float notchY = yBot - h * 0.07f + archLeft;
            path.quadTo(xMid, tipY, xLeft, i == 0 ? (yBot - h * 0.12f) : notchY);
        }
        // Left organic concave drooping slope back to crown
        path.quadTo(cx - halfW * 0.36f, yTop + h * 0.54f, cx, yTop);
        path.close();
        return path;
    }

    private void drawGiftBox(Canvas c, Paint p, float centerX, float bottomY,
                             float boxW, float boxH, int frontColor, int darkColor, int ribbonColor) {
        float left = centerX - boxW * 0.5f;
        float right = centerX + boxW * 0.5f;
        float top = bottomY - boxH;
        float r = 2.2f * density;

        // Ground shadow
        p.setColor(0x4A030B14);
        c.drawOval(new RectF(left - 2 * density, bottomY - 2 * density,
                right + 3 * density, bottomY + 3.5f * density), p);

        // Box body with subtle 3D horizontal shading
        p.setShader(new LinearGradient(left, top, right, bottomY,
                frontColor, darkColor, Shader.TileMode.CLAMP));
        c.drawRoundRect(new RectF(left, top + boxH * 0.20f, right, bottomY), r, r, p);
        p.setShader(null);

        // Overhanging lid
        float lidH = boxH * 0.24f;
        p.setColor(frontColor);
        c.drawRoundRect(new RectF(left - 1.5f * density, top, right + 1.5f * density, top + lidH), r, r, p);
        // Lid cast shadow line
        p.setColor(0x45000000);
        c.drawRect(left, top + lidH, right, top + lidH + 1.4f * density, p);

        // Crossed satin ribbons
        float ribW = Math.max(2.6f * density, boxW * 0.17f);
        p.setColor(ribbonColor);
        c.drawRect(centerX - ribW * 0.5f, top, centerX + ribW * 0.5f, bottomY, p);
        c.drawRect(left, top + boxH * 0.52f - ribW * 0.4f, right, top + boxH * 0.52f + ribW * 0.4f, p);

        // Twin curved ribbon bow loops on top
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(Math.max(1.6f * density, ribW * 0.48f));
        float bowW = boxW * 0.24f;
        float bowH = boxH * 0.24f;
        Path bowL = new Path();
        bowL.moveTo(centerX, top);
        bowL.cubicTo(centerX - bowW * 1.15f, top - bowH * 1.1f,
                centerX - bowW * 1.25f, top + bowH * 0.15f, centerX, top);
        c.drawPath(bowL, p);
        Path bowR = new Path();
        bowR.moveTo(centerX, top);
        bowR.cubicTo(centerX + bowW * 1.15f, top - bowH * 1.1f,
                centerX + bowW * 1.25f, top + bowH * 0.15f, centerX, top);
        c.drawPath(bowR, p);
        p.setStyle(Paint.Style.FILL);
        c.drawCircle(centerX, top, ribW * 0.36f, p);
    }

    private void drawSantaHat(Canvas c, Paint p, float centerX, float bottomY, float size) {
        float brimW = size * 1.05f;
        float brimH = size * 0.28f;
        float hatH = size * 0.92f;

        // Soft contact shadow on snow
        p.setColor(0x4A030B14);
        c.drawOval(new RectF(centerX - brimW * 0.56f, bottomY - brimH * 0.22f,
                centerX + brimW * 0.68f, bottomY + brimH * 0.35f), p);

        // Curved red velvet hat body with drooping tip to the right
        float tipX = centerX + brimW * 0.62f;
        float tipY = bottomY - hatH * 0.32f;
        Path cone = new Path();
        cone.moveTo(centerX - brimW * 0.44f, bottomY - brimH * 0.35f);
        cone.cubicTo(centerX - brimW * 0.30f, bottomY - hatH * 1.02f,
                centerX + brimW * 0.32f, bottomY - hatH * 1.08f,
                tipX, tipY);
        cone.quadTo(centerX + brimW * 0.36f, bottomY - hatH * 0.42f,
                centerX + brimW * 0.44f, bottomY - brimH * 0.35f);
        cone.close();
        p.setShader(new LinearGradient(centerX - brimW * 0.4f, bottomY - hatH,
                centerX + brimW * 0.5f, bottomY,
                new int[]{0xFFE63946, 0xFFC1121F, 0xFF7A0B14},
                new float[]{0f, 0.58f, 1f}, Shader.TileMode.CLAMP));
        c.drawPath(cone, p);
        p.setShader(null);

        // Subtle velvet fold highlight
        p.setColor(0x36FFFFFF);
        Path fold = new Path();
        fold.moveTo(centerX - brimW * 0.28f, bottomY - brimH * 0.55f);
        fold.quadTo(centerX - brimW * 0.05f, bottomY - hatH * 0.82f,
                centerX + brimW * 0.26f, bottomY - hatH * 0.68f);
        fold.quadTo(centerX + brimW * 0.02f, bottomY - hatH * 0.68f,
                centerX - brimW * 0.16f, bottomY - brimH * 0.50f);
        fold.close();
        c.drawPath(fold, p);

        // Fluffy scalloped white fur brim (overlapping soft circles)
        int puffs = 6;
        float puffR = brimH * 0.62f;
        for (int i = 0; i < puffs; i++) {
            float u = i / (float) (puffs - 1);
            float px = centerX - brimW * 0.44f + u * brimW * 0.88f;
            float py = bottomY - brimH * 0.24f - (float) Math.sin(u * Math.PI) * brimH * 0.16f;
            p.setColor(0xFFC5D2E0);
            c.drawCircle(px, py + 1.2f * density, puffR, p);
            p.setColor(0xFFF5F8FC);
            c.drawCircle(px, py, puffR * 0.94f, p);
        }

        // Fluffy white pom-pom at drooping tip
        float pomR = size * 0.17f;
        p.setShader(new RadialGradient(tipX - pomR * 0.25f, tipY - pomR * 0.25f, pomR * 1.25f,
                0xFFFFFFFF, 0xFFC8D6E5, Shader.TileMode.CLAMP));
        c.drawCircle(tipX, tipY, pomR, p);
        p.setShader(null);
    }

    private void drawFivePointStar(Canvas c, Paint p, float cx, float cy,
                                   float outerR, float innerR, int color) {
        Path star = new Path();
        for (int i = 0; i < 10; i++) {
            double angle = Math.toRadians(-90 + i * 36);
            float r = (i % 2 == 0) ? outerR : innerR;
            float x = cx + (float) (Math.cos(angle) * r);
            float y = cy + (float) (Math.sin(angle) * r);
            if (i == 0) star.moveTo(x, y);
            else star.lineTo(x, y);
        }
        star.close();
        p.setColor(color);
        c.drawPath(star, p);
    }

    private static Bitmap makeGlowSprite(int size, int inner, int mid, int outer) {
        Bitmap bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(bmp);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        float r = size * 0.5f;
        p.setShader(new RadialGradient(r, r, r,
                new int[]{inner, mid, outer}, new float[]{0f, 0.35f, 1f}, Shader.TileMode.CLAMP));
        c.drawCircle(r, r, r, p);
        return bmp;
    }

    private static Bitmap makeSakuraPetalSprite(int size) {
        Bitmap bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(bmp);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        float s = size;
        Path path = new Path();
        // Notched sakura petal silhouette
        path.moveTo(s * 0.50f, s * 0.88f);
        path.cubicTo(s * 0.14f, s * 0.68f, s * 0.14f, s * 0.24f, s * 0.42f, s * 0.12f);
        path.lineTo(s * 0.50f, s * 0.24f);
        path.lineTo(s * 0.58f, s * 0.12f);
        path.cubicTo(s * 0.86f, s * 0.24f, s * 0.86f, s * 0.68f, s * 0.50f, s * 0.88f);
        path.close();
        p.setShader(new LinearGradient(s * 0.5f, s * 0.1f, s * 0.5f, s * 0.9f,
                0xFFFFD1E6, 0xFFFF88BA, Shader.TileMode.CLAMP));
        c.drawPath(path, p);
        return bmp;
    }

    // --------------------------------------------------- particle init

    private void initParticles() {
        activeCount = 0;
        for (int i = 0; i < MAX_S; i++) sLife[i] = 0f;

        if (SKIN_METEOR.equals(skinId)) {
            // 42 twinkling stars
            activeCount = 42;
            for (int i = 0; i < activeCount; i++) {
                px[i] = rng.nextFloat() * width;
                py[i] = rng.nextFloat() * height;
                pSize[i] = (3.5f + rng.nextFloat() * 5.5f) * density;
                pPhase[i] = rng.nextFloat() * 6.283f;
                pVrot[i] = 1.2f + rng.nextFloat() * 2.2f;
                pSprite[i] = (i % 4 == 0) ? 1 : 0;
            }
            for (int i = 0; i < 4; i++) {
                sLife[i] = -rng.nextFloat() * 1.8f; // staggered spawn delay
            }
        } else if (SKIN_CHRISTMAS.equals(skinId)) {
            // 35 delicate micro fairy-light bulbs placed precisely along the 5 curved garlands + 32 snowflakes
            float cx = width * 0.50f;
            float topY = height * 0.11f;
            float treeH = height * 0.79f;
            float maxW = Math.min(width * 0.34f, treeH * 0.66f);
            int idx = 0;
            int[] bulbsPerGarland = {4, 6, 7, 8, 10};
            for (int g = 0; g < 5; g++) {
                float[] arc = christmasGarlandArc(cx, topY, treeH, maxW, g);
                int count = bulbsPerGarland[g];
                for (int b = 0; b < count; b++) {
                    float u = (b + 0.5f) / (float) count;
                    float inv = 1f - u;
                    // Quadratic Bezier point along garland wire
                    px[idx] = inv * inv * arc[0] + 2f * inv * u * arc[2] + u * u * arc[4];
                    py[idx] = inv * inv * arc[1] + 2f * inv * u * arc[3] + u * u * arc[5];
                    pSize[idx] = (4.8f + (idx % 3) * 1.1f) * density;
                    pPhase[idx] = idx * 0.68f;
                    pVrot[idx] = 1.5f + (idx % 4) * 0.45f;
                    // Mostly warm golden micro-lights with subtle ruby/emerald accents
                    pSprite[idx] = (idx % 5 == 0) ? 1 : (idx % 7 == 0) ? 3 : 0;
                    pColor[idx] = 1; // kind=1 fairy light
                    idx++;
                }
            }
            int lights = idx;
            int snow = 32;
            activeCount = lights + snow;
            for (int i = lights; i < activeCount; i++) {
                px[i] = rng.nextFloat() * width;
                py[i] = rng.nextFloat() * height;
                vy[i] = (14f + rng.nextFloat() * 22f) * density;
                pSize[i] = (3.5f + rng.nextFloat() * 5.2f) * density;
                pPhase[i] = rng.nextFloat() * 6.283f;
                pVrot[i] = 0.8f + rng.nextFloat() * 1.4f;
                pSprite[i] = 4;
                pColor[i] = 0; // kind=0 snow
            }
        } else if (SKIN_SPARKS.equals(skinId)) {
            // 85 golden iron-flower fountain sparks
            activeCount = 85;
            for (int i = 0; i < activeCount; i++) {
                spawnIronSpark(i, true);
            }
        } else if (SKIN_SAKURA.equals(skinId)) {
            // 32 petals + 10 soft bokeh orbs
            activeCount = 42;
            for (int i = 0; i < 32; i++) {
                spawnPetal(i, true);
            }
            for (int i = 32; i < 42; i++) {
                px[i] = rng.nextFloat() * width;
                py[i] = rng.nextFloat() * height;
                vx[i] = (rng.nextFloat() - 0.5f) * 6f * density;
                vy[i] = -(4f + rng.nextFloat() * 8f) * density;
                pSize[i] = (18f + rng.nextFloat() * 26f) * density;
                pPhase[i] = rng.nextFloat() * 6.283f;
                pSprite[i] = 1;
                pColor[i] = 1; // bokeh
            }
        } else if (SKIN_FIREWORKS.equals(skinId)) {
            activeCount = MAX_P;
            for (int i = 0; i < MAX_P; i++) pLife[i] = 0f;
            for (int i = 0; i < 3; i++) {
                sLife[i] = -i * 0.75f; // staggered launches
            }
        }
    }

    // ----------------------------------------------- per-skin render & physics

    private void stepAndDrawMeteor(Canvas c, float dt, float gain) {
        // 1. Twinkling stars
        for (int i = 0; i < activeCount; i++) {
            float tw = 0.35f + 0.65f * (0.5f + 0.5f * (float) Math.sin(elapsedSec * pVrot[i] + pPhase[i]));
            int a = Math.round(235 * tw * gain);
            drawSprite(c, sprites[pSprite[i]], px[i], py[i], pSize[i] * (0.85f + 0.3f * tw), a);
        }
        // 2. Meteors with luminous head + tapered tail
        for (int i = 0; i < 4; i++) {
            if (sLife[i] <= 0f) {
                sLife[i] += dt;
                if (sLife[i] > 0f) {
                    sx[i] = width * (0.20f + rng.nextFloat() * 0.85f);
                    sy[i] = -10 * density + rng.nextFloat() * height * 0.35f;
                    float speed = (210f + rng.nextFloat() * 140f) * density;
                    float angle = (float) Math.toRadians(140f + rng.nextFloat() * 18f);
                    svx[i] = (float) Math.cos(angle) * speed;
                    svy[i] = (float) Math.sin(angle) * speed;
                    sMaxLife[i] = 0.55f + rng.nextFloat() * 0.45f;
                    sLife[i] = sMaxLife[i];
                }
                continue;
            }
            sx[i] += svx[i] * dt;
            sy[i] += svy[i] * dt;
            sLife[i] -= dt;
            if (sLife[i] <= 0f || sx[i] < -80 * density || sy[i] > height + 60 * density) {
                sLife[i] = -(0.7f + rng.nextFloat() * 1.9f);
                continue;
            }
            float progress = 1f - sLife[i] / sMaxLife[i];
            float fade = progress < 0.2f ? (progress / 0.2f) : (sLife[i] / (sMaxLife[i] * 0.8f));
            fade = Math.max(0f, Math.min(1f, fade)) * gain;
            float tailLen = (52f + 26f * fade) * density;
            float mag = (float) Math.hypot(svx[i], svy[i]);
            float tx = sx[i] - (svx[i] / mag) * tailLen;
            float ty = sy[i] - (svy[i] / mag) * tailLen;

            // Layered glowing tail (no per-frame Shader allocation)
            linePaint.setColor(0xFF9EE6FF);
            linePaint.setStrokeWidth(2.6f * density);
            linePaint.setAlpha(Math.round(95 * fade));
            c.drawLine(sx[i], sy[i], tx, ty, linePaint);

            linePaint.setColor(0xFFFFFFFF);
            linePaint.setStrokeWidth(1.3f * density);
            linePaint.setAlpha(Math.round(220 * fade));
            c.drawLine(sx[i], sy[i], sx[i] + (tx - sx[i]) * 0.55f, sy[i] + (ty - sy[i]) * 0.55f, linePaint);

            drawSprite(c, sprites[0], sx[i], sy[i], 16f * density, Math.round(255 * fade));
        }
    }

    private void stepAndDrawChristmas(Canvas c, float dt, float gain) {
        // Tree apex star gentle pulse
        float apexPulse = 0.65f + 0.35f * (float) Math.sin(elapsedSec * 2.4f);
        drawSprite(c, sprites[0], width * 0.50f, height * 0.11f,
                (18f + 7f * apexPulse) * density, Math.round(220 * apexPulse * gain));

        for (int i = 0; i < activeCount; i++) {
            if (pColor[i] == 1) {
                // Breathing fairy light on tree
                float pulse = 0.30f + 0.70f * (0.5f + 0.5f * (float) Math.sin(elapsedSec * pVrot[i] + pPhase[i]));
                drawSprite(c, sprites[pSprite[i]], px[i], py[i],
                        pSize[i] * (0.82f + 0.36f * pulse), Math.round(245 * pulse * gain));
            } else {
                // Drifting snowflake
                py[i] += vy[i] * dt;
                px[i] += (float) Math.sin(elapsedSec * pVrot[i] + pPhase[i]) * 12f * density * dt;
                if (py[i] > height + 10 * density) {
                    py[i] = -8 * density;
                    px[i] = rng.nextFloat() * width;
                }
                drawSprite(c, sprites[4], px[i], py[i], pSize[i], Math.round(205 * gain));
            }
        }
    }

    private void spawnIronSpark(int i, boolean randomAge) {
        int nozzle = i % 3;
        float nx = width * (nozzle == 0 ? 0.50f : nozzle == 1 ? 0.28f : 0.72f);
        px[i] = nx + (rng.nextFloat() - 0.5f) * 14f * density;
        py[i] = height + 2 * density;
        float spread = (rng.nextFloat() - 0.5f) * 1.45f;
        float speed = (135f + rng.nextFloat() * 140f) * density;
        vx[i] = (float) Math.sin(spread) * speed;
        vy[i] = -(float) Math.cos(spread * 0.6f) * speed;
        pMaxLife[i] = 0.9f + rng.nextFloat() * 1.1f;
        pLife[i] = randomAge ? rng.nextFloat() * pMaxLife[i] : pMaxLife[i];
        pSize[i] = (5f + rng.nextFloat() * 7.5f) * density;
        pSprite[i] = (i % 3 == 0) ? 0 : 1;
        if (randomAge) {
            float age = pMaxLife[i] - pLife[i];
            px[i] += vx[i] * age * 0.7f;
            py[i] += vy[i] * age + 0.5f * 175f * density * age * age;
            vy[i] += 175f * density * age;
        }
    }

    private void stepAndDrawSparks(Canvas c, float dt, float gain) {
        float gravity = 175f * density;
        float drag = (float) Math.pow(0.72, dt);
        for (int i = 0; i < activeCount; i++) {
            float prevX = px[i], prevY = py[i];
            vx[i] *= drag;
            vy[i] = vy[i] * drag + gravity * dt;
            px[i] += vx[i] * dt;
            py[i] += vy[i] * dt;
            pLife[i] -= dt;
            if (pLife[i] <= 0f || py[i] > height + 24 * density || px[i] < -20 * density || px[i] > width + 20 * density) {
                spawnIronSpark(i, false);
                continue;
            }
            float ratio = pLife[i] / pMaxLife[i];
            float fade = ratio > 0.85f ? (1f - ratio) / 0.15f : ratio;
            float flicker = 0.78f + 0.22f * (float) Math.sin(elapsedSec * 22f + i);
            float alpha = Math.max(0f, Math.min(1f, fade * flicker)) * gain;

            // Golden velocity-aligned streak trail
            float tx = prevX - vx[i] * 0.045f;
            float ty = prevY - vy[i] * 0.045f;
            linePaint.setColor(pSprite[i] == 0 ? 0xFFFFE599 : 0xFFFFAE42);
            linePaint.setStrokeWidth((1.2f + 1.1f * ratio) * density);
            linePaint.setAlpha(Math.round(185 * alpha));
            c.drawLine(px[i], py[i], tx, ty, linePaint);

            drawSprite(c, sprites[pSprite[i]], px[i], py[i], pSize[i] * (0.55f + 0.65f * ratio),
                    Math.round(240 * alpha));
        }
    }

    private void spawnPetal(int i, boolean randomY) {
        px[i] = rng.nextFloat() * (width + 60 * density) - 30 * density;
        py[i] = randomY ? rng.nextFloat() * height : -18 * density - rng.nextFloat() * 30 * density;
        vx[i] = -(12f + rng.nextFloat() * 18f) * density;
        vy[i] = (18f + rng.nextFloat() * 24f) * density;
        pSize[i] = (8f + rng.nextFloat() * 9f) * density;
        pPhase[i] = rng.nextFloat() * 6.283f;
        pRot[i] = rng.nextFloat() * 360f;
        pVrot[i] = (rng.nextBoolean() ? 1f : -1f) * (28f + rng.nextFloat() * 48f);
        pSprite[i] = 0;
        pColor[i] = 0;
    }

    private void stepAndDrawSakura(Canvas c, float dt, float gain) {
        Bitmap petal = sprites[0];
        Bitmap bokeh = sprites[1];
        float pw = petal.getWidth(), ph = petal.getHeight();
        for (int i = 0; i < activeCount; i++) {
            if (pColor[i] == 1) {
                px[i] += vx[i] * dt;
                py[i] += vy[i] * dt;
                if (py[i] < -pSize[i]) { py[i] = height + pSize[i]; px[i] = rng.nextFloat() * width; }
                float pulse = 0.55f + 0.45f * (float) Math.sin(elapsedSec * 1.1f + pPhase[i]);
                drawSprite(c, bokeh, px[i], py[i], pSize[i], Math.round(180 * pulse * gain));
                continue;
            }
            float sway = (float) Math.sin(elapsedSec * 1.6f + pPhase[i]) * 18f * density;
            px[i] += (vx[i] + sway) * dt;
            py[i] += vy[i] * dt;
            pRot[i] += pVrot[i] * dt;
            if (py[i] > height + 20 * density || px[i] < -30 * density) {
                spawnPetal(i, false);
                px[i] = rng.nextFloat() * (width + 40 * density);
                continue;
            }
            float flutter = 0.45f + 0.55f * Math.abs((float) Math.cos(elapsedSec * 2.1f + pPhase[i]));
            float scaleX = (pSize[i] / pw) * flutter;
            float scaleY = pSize[i] / ph;
            matrix.reset();
            matrix.postTranslate(-pw * 0.5f, -ph * 0.5f);
            matrix.postScale(scaleX, scaleY);
            matrix.postRotate(pRot[i]);
            matrix.postTranslate(px[i], py[i]);
            paint.setAlpha(Math.round(225 * gain));
            c.drawBitmap(petal, matrix, paint);
        }
    }

    private void stepAndDrawFireworks(Canvas c, float dt, float gain) {
        final int[] palette = {0xFFFFD966, 0xFFFF5E78, 0xFF5EE7FF, 0xFFFF7BE8, 0xFF7CFFAE};
        // 1. Rockets climbing to burst altitude
        for (int i = 0; i < 3; i++) {
            if (sLife[i] <= 0f) {
                sLife[i] += dt;
                if (sLife[i] > 0f) {
                    sx[i] = width * (0.16f + rng.nextFloat() * 0.68f);
                    sy[i] = height + 4 * density;
                    sTargetY[i] = height * (0.16f + rng.nextFloat() * 0.34f);
                    svx[i] = (rng.nextFloat() - 0.5f) * 28f * density;
                    svy[i] = -(220f + rng.nextFloat() * 80f) * density;
                    sSprite[i] = rng.nextInt(sprites.length);
                    sColor[i] = palette[sSprite[i]];
                    sLife[i] = 1f;
                }
                continue;
            }
            float prevX = sx[i], prevY = sy[i];
            sx[i] += svx[i] * dt;
            sy[i] += svy[i] * dt;
            svy[i] += 95f * density * dt;
            linePaint.setColor(0xFFFFE599);
            linePaint.setStrokeWidth(2f * density);
            linePaint.setAlpha(Math.round(190 * gain));
            c.drawLine(sx[i], sy[i], prevX, prevY + 12 * density, linePaint);
            drawSprite(c, sprites[0], sx[i], sy[i], 10 * density, Math.round(235 * gain));

            if (sy[i] <= sTargetY[i] || svy[i] >= -20f * density) {
                burstFirework(sx[i], sy[i], sSprite[i], sColor[i]);
                sLife[i] = -(0.65f + rng.nextFloat() * 1.15f);
            }
        }

        // 2. Bursting sparks with gravity + drag + twinkle fade
        float gravity = 82f * density;
        float drag = (float) Math.pow(0.26, dt);
        for (int i = 0; i < MAX_P; i++) {
            if (pLife[i] <= 0f) continue;
            float prevX = px[i], prevY = py[i];
            vx[i] *= drag;
            vy[i] = vy[i] * drag + gravity * dt;
            px[i] += vx[i] * dt;
            py[i] += vy[i] * dt;
            pLife[i] -= dt;
            if (pLife[i] <= 0f) continue;

            float ratio = pLife[i] / pMaxLife[i];
            float twinkle = ratio < 0.35f
                    ? (0.35f + 0.65f * Math.abs((float) Math.sin(elapsedSec * 28f + pPhase[i])))
                    : 1f;
            float alpha = Math.max(0f, Math.min(1f, ratio * 1.25f * twinkle)) * gain;

            linePaint.setColor(pColor[i]);
            linePaint.setStrokeWidth((1.1f + 1.0f * ratio) * density);
            linePaint.setAlpha(Math.round(180 * alpha));
            c.drawLine(px[i], py[i], prevX - vx[i] * 0.055f, prevY - vy[i] * 0.055f, linePaint);

            drawSprite(c, sprites[pSprite[i]], px[i], py[i],
                    pSize[i] * (0.45f + 0.65f * ratio), Math.round(245 * alpha));
        }
    }

    private void burstFirework(float bx, float by, int spriteIdx, int color) {
        boolean willow = rng.nextBoolean();
        int count = 34;
        int spawned = 0;
        for (int i = 0; i < MAX_P && spawned < count; i++) {
            if (pLife[i] > 0f) continue;
            float angle = (float) (2.0 * Math.PI * spawned / count + (rng.nextFloat() - 0.5f) * 0.16);
            float speed = ((willow ? 70f : 95f) + rng.nextFloat() * 75f) * density;
            px[i] = bx;
            py[i] = by;
            vx[i] = (float) Math.cos(angle) * speed;
            vy[i] = (float) Math.sin(angle) * speed;
            pMaxLife[i] = (willow ? 1.25f : 0.95f) + rng.nextFloat() * 0.45f;
            pLife[i] = pMaxLife[i];
            pSize[i] = (6.5f + rng.nextFloat() * 5.5f) * density;
            pPhase[i] = rng.nextFloat() * 6.283f;
            pSprite[i] = (spawned % 5 == 0) ? 0 : spriteIdx; // subtle golden core mix
            pColor[i] = (spawned % 5 == 0) ? 0xFFFFE599 : color;
            spawned++;
        }
    }

    private void drawSprite(Canvas c, Bitmap sprite, float cx, float cy, float size, int alpha) {
        if (sprite == null || alpha <= 2) return;
        float half = size * 0.5f;
        dst.set(cx - half, cy - half, cx + half, cy + half);
        paint.setAlpha(Math.min(255, alpha));
        c.drawBitmap(sprite, null, dst, paint);
    }
}
