package com.minime.ime;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Color;

/** Small offline palette; all appearance choices survive IME recreation. */
public final class KeyboardTheme {
    public int background = 0xFFF2F5FA;
    public int accent = 0xFF3263BC;
    public boolean glass;
    public boolean night;
    private int dayBackground = background, dayAccent = accent;

    public static KeyboardTheme load(Context context) {
        SharedPreferences p = context.getSharedPreferences("minime", Context.MODE_PRIVATE);
        KeyboardTheme t = new KeyboardTheme();
        t.background = p.getInt("theme_background", t.background);
        t.accent = p.getInt("theme_accent", t.accent);
        t.glass = p.getBoolean("theme_glass", false);
        t.night = p.getBoolean("theme_night", false);
        t.dayBackground = p.getInt("theme_day_background", 0xFFF2F5FA);
        t.dayAccent = p.getInt("theme_day_accent", 0xFF3263BC);
        return t;
    }
    public void save(Context context) {
        context.getSharedPreferences("minime", Context.MODE_PRIVATE).edit()
                .putInt("theme_background", background).putInt("theme_accent", accent)
                .putBoolean("theme_glass", glass).putBoolean("theme_night", night)
                .putInt("theme_day_background", dayBackground).putInt("theme_day_accent", dayAccent).apply();
    }
    public void setNight(boolean enabled) {
        if (enabled == night) return;
        if (enabled) {
            dayBackground = background; dayAccent = accent;
            background = 0xFF101D25; accent = 0xFF79EBC8;
        } else { background = dayBackground; accent = dayAccent; }
        night = enabled;
    }
    public int text() { return luminance(background) > 150 ? 0xFF17232E : night ? 0xFFDDEEE8 : 0xFFF2F5F8; }
    public int surface() { return luminance(background) > 150 ? Color.WHITE : blend(background, text(), .12f); }
    public int muted() { return blend(background, text(), .65f); }
    public int accentText() { return luminance(accent) > 150 ? Color.BLACK : Color.WHITE; }
    /** High-contrast accent suitable for dark dynamic backdrops even under light appearance. */
    public int accentOnDark() { return luminance(accent) >= 155 ? accent : blend(accent, Color.WHITE, .46f); }
    private static double luminance(int c) {
        return Color.red(c) * .299 + Color.green(c) * .587 + Color.blue(c) * .114;
    }
    public static int blend(int a, int b, float amount) {
        return Color.rgb((int)(Color.red(a)*(1-amount)+Color.red(b)*amount),
                (int)(Color.green(a)*(1-amount)+Color.green(b)*amount),
                (int)(Color.blue(a)*(1-amount)+Color.blue(b)*amount));
    }
}
