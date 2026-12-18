package com.minime.ime;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import java.io.InputStream;
import java.util.Random;

/**
 * High-efficiency procedural dynamic keyboard skin renderer.
 *
 * Architecture:
 *   1. Offscreen cached backdrop bitmap (gradients + high-res curated Christmas tree
 *      artworks) rebuilt ONLY when skin ID or keyboard bounds change.
 *   2. Pre-baked soft radial glow, 4-point starburst glint, and sakura-petal sprites
 *      (avoiding expensive per-frame BlurMaskFilter / Shader allocations).
 *   3. Zero-GC flat primitive particle pools updated at ~30 fps, paused automatically
 *      whenever the keyboard is hidden, covered by an overlay panel, or detached.
 */
final class DynamicSkinRenderer {

    static final String PREF_KEY = "dynamic_skin";
    static final String SKIN_NONE = "none";
    static final String SKIN_METEOR = "meteor";
    static final String SKIN_CHRISTMAS_GOLD = "christmas_gold";
    static final String SKIN_CHRISTMAS_CLASSIC = "christmas_classic";
    static final String SKIN_CHRISTMAS_PINK = "christmas_pink";
    static final String SKIN_SPARKS = "sparks";
    static final String SKIN_SAKURA = "sakura";
    static final String SKIN_FIREWORKS = "fireworks";
    private static final String LEGACY_SKIN_CHRISTMAS = "christmas";

    static final String[] SKIN_IDS = {
            SKIN_NONE, SKIN_METEOR,
            SKIN_CHRISTMAS_GOLD, SKIN_CHRISTMAS_CLASSIC, SKIN_CHRISTMAS_PINK,
            SKIN_SPARKS, SKIN_SAKURA, SKIN_FIREWORKS
    };
    static final String[] SKIN_LABELS = {
            "关闭动态皮肤", "✦ 流星夜空",
            "🎄 圣诞树（金色）", "🎄 圣诞树（原色）", "🎄 圣诞树（粉色）",
            "✨ 火树银花", "🌸 樱花飘落", "🎆 新年烟花"
    };

    static boolean isHiddenUnlocked(Context c, String skinId) {
        if (c == null || !SkinRedeemStore.isHiddenSkin(skinId)) return false;
        String csv = c.getSharedPreferences("minime", 0)
                .getString(SkinRedeemStore.PREF_UNLOCKED_SKINS, "");
        return SkinRedeemStore.parseUnlocked(csv).contains(skinId);
    }

    /**
     * Redeems a hidden/premium skin code and persists the unlock locally.
     * Returns the resolved skin ID if valid (whether newly or previously unlocked), or null if invalid.
     */
    static String redeemSkinCode(Context c, String rawCode) {
        String skinId = SkinRedeemStore.resolveSkinId(rawCode);
        if (skinId == null || c == null) return null;
        android.content.SharedPreferences prefs = c.getSharedPreferences("minime", 0);
        String oldCsv = prefs.getString(SkinRedeemStore.PREF_UNLOCKED_SKINS, "");
        String newCsv = SkinRedeemStore.unlockInCsv(oldCsv, skinId);
        if (!newCsv.equals(oldCsv)) {
            prefs.edit().putString(SkinRedeemStore.PREF_UNLOCKED_SKINS, newCsv).apply();
        }
        return skinId;
    }

    static String[] availableSkinIds(Context c) {
        java.util.List<String> ids = new java.util.ArrayList<String>(SKIN_IDS.length + 2);
        for (String id : SKIN_IDS) ids.add(id);
        if (c != null) {
            String csv = c.getSharedPreferences("minime", 0)
                    .getString(SkinRedeemStore.PREF_UNLOCKED_SKINS, "");
            java.util.Set<String> unlocked = SkinRedeemStore.parseUnlocked(csv);
            for (String hiddenId : SkinRedeemStore.allHiddenSkinIds()) {
                if (unlocked.contains(hiddenId)) ids.add(hiddenId);
            }
        }
        return ids.toArray(new String[0]);
    }

    static String[] availableSkinLabels(Context c) {
        java.util.List<String> labels = new java.util.ArrayList<String>(SKIN_LABELS.length + 2);
        for (String lb : SKIN_LABELS) labels.add(lb);
        if (c != null) {
            String csv = c.getSharedPreferences("minime", 0)
                    .getString(SkinRedeemStore.PREF_UNLOCKED_SKINS, "");
            java.util.Set<String> unlocked = SkinRedeemStore.parseUnlocked(csv);
            for (String hiddenId : SkinRedeemStore.allHiddenSkinIds()) {
                if (unlocked.contains(hiddenId)) {
                    String label = SkinRedeemStore.labelFor(hiddenId);
                    if (label != null) labels.add(label);
                }
            }
        }
        return labels.toArray(new String[0]);
    }

    static String currentId(Context c) {
        String id = c.getSharedPreferences("minime", 0).getString(PREF_KEY, SKIN_NONE);
        if (LEGACY_SKIN_CHRISTMAS.equals(id)) return SKIN_CHRISTMAS_CLASSIC;
        for (String known : SKIN_IDS) if (known.equals(id)) return id;
        if (isHiddenUnlocked(c, id)) return id;
        return SKIN_NONE;
    }

    static boolean isChristmasSkin(String id) {
        return SKIN_CHRISTMAS_GOLD.equals(id)
                || SKIN_CHRISTMAS_PINK.equals(id);
    }

    static void saveId(Context c, String id) {
        c.getSharedPreferences("minime", 0).edit().putString(PREF_KEY, id == null ? SKIN_NONE : id).apply();
    }

    static boolean isEnabled(String id) {
        return id != null && !SKIN_NONE.equals(id);
    }

    private final Context appContext;
    private final float density;
    private final Random rng = new Random();
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final Paint linePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF dst = new RectF();
    private final Matrix matrix = new Matrix();

    private String skinId = SKIN_NONE;
    private int width, height;
    private float artLeft, artTop, artW, artH;
    private long lastTickMs;

    // Cached offscreen backdrop & pre-baked sprites
    private Bitmap backdrop;
    private Bitmap[] sprites;
    private ChristmasTree3DRenderer christmasTree3D;
    private ScenicHiddenSkinRenderer scenicHidden;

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

    DynamicSkinRenderer(Context context, float density) {
        this.appContext = context == null ? null : context.getApplicationContext();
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
        if (christmasTree3D != null) christmasTree3D.release();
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
        } else if (SKIN_CHRISTMAS_CLASSIC.equals(skinId)) {
            if (christmasTree3D != null) christmasTree3D.stepAndDraw(canvas, dt, elapsedSec, effectGain);
        } else if (isChristmasSkin(skinId)) {
            stepAndDrawChristmas(canvas, dt, effectGain);
        } else if (SKIN_SPARKS.equals(skinId)) {
            stepAndDrawSparks(canvas, dt, effectGain);
        } else if (SKIN_SAKURA.equals(skinId)) {
            stepAndDrawSakura(canvas, dt, effectGain);
        } else if (SKIN_FIREWORKS.equals(skinId)) {
            stepAndDrawFireworks(canvas, dt, effectGain);
        } else if (SkinRedeemStore.isScenicHiddenSkin(skinId)) {
            if (scenicHidden != null) scenicHidden.stepAndDraw(canvas, skinId, dt, elapsedSec, effectGain);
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
        } else if (SKIN_CHRISTMAS_CLASSIC.equals(skinId)) {
            if (christmasTree3D == null) christmasTree3D = new ChristmasTree3DRenderer(density);
            christmasTree3D.drawStaticBackdrop(bc, width, height);
            sprites = null;
        } else if (isChristmasSkin(skinId)) {
            drawChristmasArtBackdrop(bc);
            if (SKIN_CHRISTMAS_GOLD.equals(skinId)) {
                sprites = new Bitmap[]{
                        makeGlowSprite(44, 0xFFFFFBE6, 0xCCFFD97A, 0x00FFB300),     // topper aura
                        makeStarburstSprite(36, 0xFFFFFFFF, 0xEEFFE49A, 0x00FFB820), // diamond gold glint
                        makeStarburstSprite(28, 0xFFFFF8E1, 0xDDFFD266, 0x00FF9E00), // warm gold sparkle
                        makeGlowSprite(22, 0xFFFFFCEB, 0xBBFFE082, 0x00FFA000)       // stardust dot
                };
            } else if (SKIN_CHRISTMAS_PINK.equals(skinId)) {
                sprites = new Bitmap[]{
                        makeGlowSprite(44, 0xFFFFF0F6, 0xCCFF9EC4, 0x00FF5C9E),     // rose heart aura
                        makeStarburstSprite(36, 0xFFFFFFFF, 0xEEFFC4DC, 0x00FF7EB6), // diamond rose glint
                        makeStarburstSprite(28, 0xFFFFF0F5, 0xDDFFA6C9, 0x00FF6BA8), // blush sparkle
                        makeGlowSprite(22, 0xFFFFF5F9, 0xBBFFB8D6, 0x00FF80B5)       // rose stardust dot
                };
            } else {
                sprites = new Bitmap[]{
                        makeGlowSprite(44, 0xFFFFF9DC, 0xCCFFD666, 0x00FFAA00),     // star aura
                        makeStarburstSprite(36, 0xFFFFFFFF, 0xEEFFE28A, 0x00FFB000), // warm gold glint
                        makeStarburstSprite(28, 0xFFFFE6EA, 0xCCFF667C, 0x00D90429), // ruby glint
                        makeGlowSprite(22, 0xFFE8FFF4, 0xBB8FF5C8, 0x001B9956)       // emerald/gold dust
                };
            }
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
        } else if (SkinRedeemStore.isScenicHiddenSkin(skinId)) {
            if (scenicHidden == null) scenicHidden = new ScenicHiddenSkinRenderer(density);
            scenicHidden.drawStaticBackdrop(bc, skinId, width, height);
            sprites = null;
        }
    }

    private void drawChristmasArtBackdrop(Canvas c) {
        c.drawColor(0xFF020306);
        artLeft = 0f;
        artTop = 0f;
        artW = width;
        artH = height;
        if (appContext == null) return;
        String asset = SKIN_CHRISTMAS_PINK.equals(skinId) ? AppStrings.SKIN_PINK : AppStrings.SKIN_GOLD;
        Bitmap art = null;
        try (InputStream in = AssetCodec.open(appContext, asset)) {
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inPreferredConfig = Bitmap.Config.ARGB_8888;
            art = BitmapFactory.decodeStream(in, null, opts);
        } catch (Exception ignored) {
        }
        if (art == null) return;
        try {
            int bw = art.getWidth(), bh = art.getHeight();
            if (bw <= 0 || bh <= 0) return;
            // FIT_CENTER preserves the entire star/heart topper, tree, Santa hat, gifts,
            // and floor ring on every portrait/landscape ratio; seamless pitch-black edges
            // blend invisibly into the #020306 canvas.
            float scale = Math.min(width / (float) bw, height / (float) bh);
            artW = bw * scale;
            artH = bh * scale;
            artLeft = (width - artW) * 0.5f;
            artTop = (height - artH) * 0.5f;
            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
            c.drawBitmap(art, null, new RectF(artLeft, artTop, artLeft + artW, artTop + artH), p);
        } finally {
            art.recycle();
        }
    }

    private static Bitmap makeStarburstSprite(int size, int core, int mid, int outer) {
        Bitmap bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(bmp);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        float r = size * 0.5f;
        p.setShader(new RadialGradient(r, r, r * 0.72f,
                new int[]{core, mid, outer}, new float[]{0f, 0.32f, 1f}, Shader.TileMode.CLAMP));
        c.drawCircle(r, r, r * 0.72f, p);
        p.setShader(null);
        Path star = new Path();
        float arm = r * 0.94f, waist = r * 0.13f;
        star.moveTo(r, r - arm);
        star.lineTo(r + waist, r - waist);
        star.lineTo(r + arm, r);
        star.lineTo(r + waist, r + waist);
        star.lineTo(r, r + arm);
        star.lineTo(r - waist, r + waist);
        star.lineTo(r - arm, r);
        star.lineTo(r - waist, r - waist);
        star.close();
        p.setColor(core);
        c.drawPath(star, p);
        return bmp;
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
        } else if (isChristmasSkin(skinId)) {
            // 36 twinkling diamond starburst sparkles placed inside the artwork's pine-tree cone
            // + 28 gently rising stardust micro-sparkles drifting up from the glowing floor ring
            float cx = artLeft + artW * 0.50f;
            float coneTop = artTop + artH * 0.20f;
            float coneH = artH * 0.62f;
            float coneHalfW = artW * 0.20f;
            int sparkles = 36;
            for (int i = 0; i < sparkles; i++) {
                float u = (float) Math.sqrt(rng.nextFloat()); // denser toward wider lower boughs
                float spread = (rng.nextFloat() * 2f - 1f) * coneHalfW * (0.14f + 0.88f * u);
                px[i] = cx + spread;
                py[i] = coneTop + u * coneH;
                pSize[i] = (6.5f + rng.nextFloat() * 8.5f) * density;
                pPhase[i] = rng.nextFloat() * 6.283f;
                pVrot[i] = 1.6f + rng.nextFloat() * 2.4f;
                pSprite[i] = (i % 3 == 0) ? 1 : 2;
                pColor[i] = 1; // kind=1 tree twinkle
            }
            int dust = 28;
            activeCount = sparkles + dust;
            for (int i = sparkles; i < activeCount; i++) {
                spawnChristmasDust(i, true);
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
        } else if (SKIN_CHRISTMAS_CLASSIC.equals(skinId)) {
            activeCount = 0;
            if (christmasTree3D != null) christmasTree3D.initSnow2D();
        } else if (SkinRedeemStore.isScenicHiddenSkin(skinId)) {
            activeCount = 0;
            if (scenicHidden != null) scenicHidden.initParticles();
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

    private void spawnChristmasDust(int i, boolean randomAge) {
        float cx = artLeft + artW * 0.50f;
        float ringY = artTop + artH * 0.85f;
        float ringRx = artW * 0.34f;
        float angle = rng.nextFloat() * 6.283f;
        px[i] = cx + (float) Math.cos(angle) * ringRx * (0.45f + 0.55f * rng.nextFloat());
        py[i] = ringY + (float) Math.sin(angle) * artH * 0.055f;
        vx[i] = (rng.nextFloat() - 0.5f) * 9f * density;
        vy[i] = -(10f + rng.nextFloat() * 18f) * density;
        pMaxLife[i] = 2.0f + rng.nextFloat() * 2.6f;
        pLife[i] = randomAge ? rng.nextFloat() * pMaxLife[i] : pMaxLife[i];
        pSize[i] = (3.2f + rng.nextFloat() * 4.2f) * density;
        pPhase[i] = rng.nextFloat() * 6.283f;
        pVrot[i] = 2.0f + rng.nextFloat() * 2.2f;
        pSprite[i] = 3;
        pColor[i] = 0; // kind=0 floating stardust
        if (randomAge) {
            float age = pMaxLife[i] - pLife[i];
            px[i] += vx[i] * age;
            py[i] += vy[i] * age;
        }
    }

    private void stepAndDrawChristmas(Canvas c, float dt, float gain) {
        // Soft breathing halo on the star / heart topper
        float apexPulse = 0.55f + 0.45f * (float) Math.sin(elapsedSec * 2.2f);
        float topperY = artTop + artH * (SKIN_CHRISTMAS_PINK.equals(skinId) ? 0.145f : 0.125f);
        drawSprite(c, sprites[0], artLeft + artW * 0.50f, topperY,
                (26f + 10f * apexPulse) * density, Math.round(165 * apexPulse * gain));

        for (int i = 0; i < activeCount; i++) {
            if (pColor[i] == 1) {
                // Crisp twinkling diamond starburst glints on the pine needles & light ribbons
                float s = 0.5f + 0.5f * (float) Math.sin(elapsedSec * pVrot[i] + pPhase[i]);
                float pulse = s * s * s; // sharp sparkle peak, quiet between flashes
                if (pulse > 0.06f) {
                    drawSprite(c, sprites[pSprite[i]], px[i], py[i],
                            pSize[i] * (0.55f + 0.70f * pulse), Math.round(235 * pulse * gain));
                }
            } else {
                // Gently rising luminous stardust from the glowing floor ring
                pLife[i] -= dt;
                if (pLife[i] <= 0f || py[i] < artTop) {
                    spawnChristmasDust(i, false);
                    continue;
                }
                px[i] += (vx[i] + (float) Math.sin(elapsedSec * pVrot[i] + pPhase[i]) * 7f * density) * dt;
                py[i] += vy[i] * dt;
                float prog = 1f - pLife[i] / pMaxLife[i];
                float fade = prog < 0.2f ? (prog / 0.2f) : (pLife[i] / (pMaxLife[i] * 0.8f));
                float tw = 0.55f + 0.45f * (float) Math.sin(elapsedSec * 4.5f + pPhase[i]);
                int a = Math.round(210 * Math.max(0f, Math.min(1f, fade)) * tw * gain);
                drawSprite(c, sprites[3], px[i], py[i], pSize[i] * (0.75f + 0.35f * tw), a);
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
