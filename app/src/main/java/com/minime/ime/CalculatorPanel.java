package com.minime.ime;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * In-keyboard calculator panel launched from the number keyboard's left-rail "算" logo.
 *
 * Features:
 *   - Default Simple mode (4x5 keypad) with instant toggle to Scientific mode (+2 compact rows & DEG/RAD);
 *   - Live expression preview + one-tap "上屏" to commit the calculated result into the editor;
 *   - Return button defaults to the Number keyboard on short tap, and opens an in-panel
 *     keyboard selector (数字键盘 / 中文九键 / 中文26键 / 英文键盘) on long press;
 *   - Shares global dynamic skin translucency via ImePanels palette helpers.
 */
final class CalculatorPanel {

    private static final long DELETE_INITIAL_DELAY_MS = 380L;
    private static final long DELETE_REPEAT_MS = 60L;

    interface Actions {
        void commitResult(String value);
        void returnNumbers();
        void returnNineKey();
        void returnQwerty();
        void returnEnglish();
        void hideKeyboard();
    }

    static View create(Context c, KeyboardTheme theme, Actions actions) {
        final CalculatorEngine engine = new CalculatorEngine();
        final boolean dyn = ImePanels.isDynamicSkin(c);
        final int fg = ImePanels.panelText(c, theme);
        final int muted = ImePanels.panelMuted(c, theme);
        final int accent = ImePanels.panelAccent(c, theme);
        final int accentText = dyn ? 0xFF0B101D : theme.accentText();
        final int surface = ImePanels.panelSurface(c, theme);
        final int border = ImePanels.panelBorder(c, theme);
        final int inset = dyn ? 0x990D1424
                : KeyboardTheme.blend(theme.background, surface, theme.night ? 0.45f : 0.65f);
        final int opSurface = dyn ? 0xCC1E2942
                : KeyboardTheme.blend(surface, accent, theme.night ? 0.16f : 0.10f);
        final int sciSurface = dyn ? 0xB8182238
                : KeyboardTheme.blend(surface, fg, theme.night ? 0.08f : 0.05f);

        FrameLayout frame = new FrameLayout(c);
        frame.setBackgroundColor(dyn ? Color.TRANSPARENT : theme.background);

        LinearLayout root = new LinearLayout(c);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(c, 6), dp(c, 4), dp(c, 6), dp(c, 5));
        frame.addView(root, new FrameLayout.LayoutParams(-1, -1));

        // ------------------------------------------------------------------
        // 1. Header bar: [‹ 返回 ▾]  [简单 | 科学] [DEG]     [上屏] [↓]
        // ------------------------------------------------------------------
        LinearLayout header = new LinearLayout(c);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams hLp = new LinearLayout.LayoutParams(-1, dp(c, 36));
        hLp.bottomMargin = dp(c, 4);
        root.addView(header, hLp);

        // Return button: short tap -> Numbers; long press -> chooser overlay
        TextView backBtn = makePillButton(c, "‹ 返回 ▾", fg, surface, border, 8, 12.5f, true);
        backBtn.setPadding(dp(c, 8), 0, dp(c, 8), 0);
        backBtn.setContentDescription("返回数字键盘，长按可切换九键、26键或英文");
        LinearLayout.LayoutParams backLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(c, 34));
        backLp.rightMargin = dp(c, 5);
        header.addView(backBtn, backLp);

        // Simple / Scientific segmented pill
        LinearLayout modeGroup = new LinearLayout(c);
        modeGroup.setOrientation(LinearLayout.HORIZONTAL);
        modeGroup.setPadding(dp(c, 2), dp(c, 2), dp(c, 2), dp(c, 2));
        modeGroup.setBackground(makeRoundedDrawable(inset, border, dp(c, 8), dp(c, 1)));
        LinearLayout.LayoutParams modeLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(c, 34));
        modeLp.rightMargin = dp(c, 4);
        header.addView(modeGroup, modeLp);

        TextView simpleTab = new TextView(c);
        simpleTab.setText("简单");
        simpleTab.setTextSize(12f);
        simpleTab.setGravity(Gravity.CENTER);
        simpleTab.setPadding(dp(c, 9), 0, dp(c, 9), 0);
        modeGroup.addView(simpleTab, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT));

        TextView sciTab = new TextView(c);
        sciTab.setText("科学");
        sciTab.setTextSize(12f);
        sciTab.setGravity(Gravity.CENTER);
        sciTab.setPadding(dp(c, 9), 0, dp(c, 9), 0);
        modeGroup.addView(sciTab, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // DEG/RAD angle unit button (visible only in Scientific mode)
        TextView degBtn = makePillButton(c, "DEG", accent, inset, border, 8, 11f, true);
        degBtn.setPadding(dp(c, 7), 0, dp(c, 7), 0);
        degBtn.setVisibility(View.GONE);
        LinearLayout.LayoutParams degLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(c, 34));
        header.addView(degBtn, degLp);

        View spacer = new View(c);
        header.addView(spacer, new LinearLayout.LayoutParams(0, 1, 1f));

        // Commit calculated value into editor
        TextView commitBtn = makePillButton(c, "上屏", accentText, accent, accent, 8, 12.5f, true);
        commitBtn.setPadding(dp(c, 11), 0, dp(c, 11), 0);
        commitBtn.setContentDescription("将计算结果输入到文本框");
        LinearLayout.LayoutParams commitLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(c, 34));
        commitLp.rightMargin = dp(c, 4);
        header.addView(commitBtn, commitLp);

        // Hide keyboard button
        TextView hideBtn = makePillButton(c, "↓", fg, surface, border, 8, 18f, false);
        hideBtn.setContentDescription("隐藏键盘");
        header.addView(hideBtn, new LinearLayout.LayoutParams(dp(c, 36), dp(c, 34)));

        // ------------------------------------------------------------------
        // 2. Display card: top expression line + bottom bold result line
        // ------------------------------------------------------------------
        LinearLayout display = new LinearLayout(c);
        display.setOrientation(LinearLayout.VERTICAL);
        display.setGravity(Gravity.CENTER_VERTICAL);
        display.setPadding(dp(c, 10), dp(c, 4), dp(c, 10), dp(c, 4));
        display.setBackground(makeRoundedDrawable(inset, border, dp(c, 10), dp(c, 1)));
        LinearLayout.LayoutParams dispLp = new LinearLayout.LayoutParams(-1, dp(c, 48));
        dispLp.bottomMargin = dp(c, 5);
        root.addView(display, dispLp);

        TextView exprView = new TextView(c);
        exprView.setTextColor(muted);
        exprView.setTextSize(11.5f);
        exprView.setSingleLine(true);
        exprView.setEllipsize(TextUtils.TruncateAt.START);
        exprView.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        display.addView(exprView, new LinearLayout.LayoutParams(-1, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView resultView = new TextView(c);
        resultView.setTextColor(fg);
        resultView.setTextSize(19.5f);
        resultView.setTypeface(null, Typeface.BOLD);
        resultView.setSingleLine(true);
        resultView.setEllipsize(TextUtils.TruncateAt.START);
        resultView.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        display.addView(resultView, new LinearLayout.LayoutParams(-1, ViewGroup.LayoutParams.WRAP_CONTENT));

        // ------------------------------------------------------------------
        // 3. Keypad container (fills exact remaining IME height cleanly)
        // ------------------------------------------------------------------
        LinearLayout keypad = new LinearLayout(c);
        keypad.setOrientation(LinearLayout.VERTICAL);
        root.addView(keypad, new LinearLayout.LayoutParams(-1, 0, 1f));

        // 3a. Scientific extension rows (2 compact rows x 6 keys, hidden in default Simple mode)
        LinearLayout sciBlock = new LinearLayout(c);
        sciBlock.setOrientation(LinearLayout.VERTICAL);
        sciBlock.setVisibility(View.GONE);
        LinearLayout.LayoutParams sciBlockLp = new LinearLayout.LayoutParams(-1, 0, 1.65f);
        sciBlockLp.bottomMargin = dp(c, 3);
        keypad.addView(sciBlock, sciBlockLp);

        // 3b. Standard 4x5 Simple keypad
        LinearLayout basicBlock = new LinearLayout(c);
        basicBlock.setOrientation(LinearLayout.VERTICAL);
        keypad.addView(basicBlock, new LinearLayout.LayoutParams(-1, 0, 5f));

        final Runnable refresh = new Runnable() {
            @Override
            public void run() {
                String ex = engine.expression();
                if (ex.isEmpty()) {
                    exprView.setText("长按左上「返回」可切换九键 / 26键 / 英文");
                } else {
                    exprView.setText(ex);
                }
                String err = engine.error();
                if (err != null) {
                    resultView.setText(err);
                    resultView.setTextColor(0xFFFF7A59);
                } else {
                    String val = engine.displayValue();
                    boolean live = engine.isLivePreview();
                    resultView.setText(live ? ("= " + val) : val);
                    resultView.setTextColor(live ? accent : fg);
                }
            }
        };

        final Runnable syncModeUi = new Runnable() {
            @Override
            public void run() {
                boolean sci = engine.isScientific();
                sciBlock.setVisibility(sci ? View.VISIBLE : View.GONE);
                degBtn.setVisibility(sci ? View.VISIBLE : View.GONE);
                degBtn.setText(engine.isDegreeMode() ? "DEG" : "RAD");

                simpleTab.setTextColor(!sci ? accentText : muted);
                simpleTab.setTypeface(null, !sci ? Typeface.BOLD : Typeface.NORMAL);
                simpleTab.setBackground(!sci
                        ? makeRoundedDrawable(accent, Color.TRANSPARENT, dp(c, 6), 0) : null);

                sciTab.setTextColor(sci ? accentText : muted);
                sciTab.setTypeface(null, sci ? Typeface.BOLD : Typeface.NORMAL);
                sciTab.setBackground(sci
                        ? makeRoundedDrawable(accent, Color.TRANSPARENT, dp(c, 6), 0) : null);
                refresh.run();
            }
        };

        // Populate Scientific rows
        String[][] sciRows = {
                {"sin", "cos", "tan", "ln", "log", "√"},
                {"(", ")", "x²", "xʸ", "π", "e"}
        };
        for (int r = 0; r < sciRows.length; r++) {
            LinearLayout row = new LinearLayout(c);
            row.setOrientation(LinearLayout.HORIZONTAL);
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(-1, 0, 1f);
            if (r > 0) rlp.topMargin = dp(c, 3);
            sciBlock.addView(row, rlp);
            for (int col = 0; col < sciRows[r].length; col++) {
                final String key = sciRows[r][col];
                TextView btn = makeKeyButton(c, key, fg, sciSurface, border, 12.5f, false);
                LinearLayout.LayoutParams klp = new LinearLayout.LayoutParams(0, -1, 1f);
                if (col > 0) klp.leftMargin = dp(c, 3);
                btn.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        tapFeedback(v);
                        if ("sin".equals(key) || "cos".equals(key) || "tan".equals(key)
                                || "ln".equals(key) || "log".equals(key) || "√".equals(key)) {
                            engine.appendFunction(key);
                        } else if ("(".equals(key) || ")".equals(key)) {
                            engine.appendParen(key.charAt(0));
                        } else if ("x²".equals(key)) {
                            engine.appendSquare();
                        } else if ("xʸ".equals(key)) {
                            engine.appendOperator('^');
                        } else if ("π".equals(key) || "e".equals(key)) {
                            engine.appendConstant(key.charAt(0));
                        }
                        refresh.run();
                    }
                });
                row.addView(btn, klp);
            }
        }

        // Populate Standard 4x5 Simple keypad
        String[][] basicRows = {
                {"C", "⌫", "%", "÷"},
                {"7", "8", "9", "×"},
                {"4", "5", "6", "-"},
                {"1", "2", "3", "+"},
                {"±", "0", ".", "="}
        };
        for (int r = 0; r < basicRows.length; r++) {
            LinearLayout row = new LinearLayout(c);
            row.setOrientation(LinearLayout.HORIZONTAL);
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(-1, 0, 1f);
            if (r > 0) rlp.topMargin = dp(c, 4);
            basicBlock.addView(row, rlp);

            for (int col = 0; col < basicRows[r].length; col++) {
                final String key = basicRows[r][col];
                boolean isEquals = "=".equals(key);
                boolean isOp = "÷".equals(key) || "×".equals(key) || "-".equals(key)
                        || "+".equals(key) || "%".equals(key) || "C".equals(key) || "⌫".equals(key);
                int kText = isEquals ? accentText : (isOp ? accent : fg);
                int kBg = isEquals ? accent : (isOp ? opSurface : surface);
                int kBorder = isEquals ? accent : border;
                float kSize = isEquals ? 20f : (isOp ? 17f : 17.5f);

                TextView btn = makeKeyButton(c, key, kText, kBg, kBorder, kSize, isEquals || isOp);
                LinearLayout.LayoutParams klp = new LinearLayout.LayoutParams(0, -1, 1f);
                if (col > 0) klp.leftMargin = dp(c, 4);

                if ("⌫".equals(key)) {
                    attachRepeatDelete(btn, new Runnable() {
                        @Override
                        public void run() {
                            engine.backspace();
                            refresh.run();
                        }
                    });
                } else {
                    btn.setOnClickListener(new View.OnClickListener() {
                        @Override
                        public void onClick(View v) {
                            tapFeedback(v);
                            if ("C".equals(key)) {
                                engine.clear();
                            } else if ("=".equals(key)) {
                                engine.evaluate();
                            } else if ("%".equals(key)) {
                                engine.appendPercent();
                            } else if ("±".equals(key)) {
                                engine.toggleSign();
                            } else if (".".equals(key)) {
                                engine.appendDot();
                            } else if ("+".equals(key) || "-".equals(key) || "×".equals(key) || "÷".equals(key)) {
                                engine.appendOperator(key.charAt(0));
                            } else if (key.length() == 1 && key.charAt(0) >= '0' && key.charAt(0) <= '9') {
                                engine.appendDigit(key.charAt(0));
                            }
                            refresh.run();
                        }
                    });
                }
                row.addView(btn, klp);
            }
        }

        // ------------------------------------------------------------------
        // 4. In-panel Return Keyboard Chooser Overlay (opened by long-pressing "‹ 返回 ▾")
        // ------------------------------------------------------------------
        final FrameLayout returnOverlay = new FrameLayout(c);
        returnOverlay.setVisibility(View.GONE);
        returnOverlay.setClickable(true);
        returnOverlay.setBackgroundColor(0x88080C14);
        returnOverlay.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                returnOverlay.setVisibility(View.GONE);
            }
        });

        LinearLayout menuCard = new LinearLayout(c);
        menuCard.setOrientation(LinearLayout.VERTICAL);
        menuCard.setPadding(dp(c, 10), dp(c, 10), dp(c, 10), dp(c, 10));
        int menuBg = dyn ? 0xF0151E30 : (theme.night ? 0xFF1A2530 : 0xFFFFFFFF);
        menuCard.setBackground(makeRoundedDrawable(menuBg, accent, dp(c, 12), dp(c, 1.2f)));
        menuCard.setClickable(true);

        TextView menuTitle = new TextView(c);
        menuTitle.setText("选择返回的键盘");
        menuTitle.setTextColor(muted);
        menuTitle.setTextSize(11.5f);
        menuTitle.setTypeface(null, Typeface.BOLD);
        menuTitle.setPadding(dp(c, 6), dp(c, 2), dp(c, 6), dp(c, 6));
        menuCard.addView(menuTitle);

        String[] optLabels = {"数字键盘（默认）", "中文九键", "中文 26 键", "英文键盘"};
        Runnable[] optActions = {
                actions::returnNumbers,
                actions::returnNineKey,
                actions::returnQwerty,
                actions::returnEnglish
        };
        for (int i = 0; i < optLabels.length; i++) {
            final Runnable act = optActions[i];
            final boolean isDefault = (i == 0);
            TextView item = makePillButton(c, optLabels[i],
                    isDefault ? accent : fg,
                    isDefault ? opSurface : surface,
                    isDefault ? accent : border,
                    9, 13.5f, isDefault);
            item.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
            item.setPadding(dp(c, 12), 0, dp(c, 12), 0);
            LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(-1, dp(c, 40));
            if (i > 0) ilp.topMargin = dp(c, 5);
            item.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    tapFeedback(v);
                    returnOverlay.setVisibility(View.GONE);
                    act.run();
                }
            });
            menuCard.addView(item, ilp);
        }

        FrameLayout.LayoutParams menuLp = new FrameLayout.LayoutParams(
                dp(c, 186), ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.START);
        menuLp.leftMargin = dp(c, 8);
        menuLp.topMargin = dp(c, 42);
        returnOverlay.addView(menuCard, menuLp);
        frame.addView(returnOverlay, new FrameLayout.LayoutParams(-1, -1));

        // ------------------------------------------------------------------
        // 5. Wire header interactions
        // ------------------------------------------------------------------
        backBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                tapFeedback(v);
                actions.returnNumbers();
            }
        });
        backBtn.setOnLongClickListener(new View.OnLongClickListener() {
            @Override
            public boolean onLongClick(View v) {
                v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
                returnOverlay.setVisibility(View.VISIBLE);
                return true;
            }
        });

        simpleTab.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (!engine.isScientific()) return;
                tapFeedback(v);
                engine.setScientific(false);
                syncModeUi.run();
            }
        });
        sciTab.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (engine.isScientific()) return;
                tapFeedback(v);
                engine.setScientific(true);
                syncModeUi.run();
            }
        });
        degBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                tapFeedback(v);
                engine.toggleDegreeMode();
                syncModeUi.run();
            }
        });
        commitBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                tapFeedback(v);
                String val = engine.commitValue();
                if (val != null && !val.isEmpty()) {
                    actions.commitResult(val);
                }
            }
        });
        hideBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                tapFeedback(v);
                actions.hideKeyboard();
            }
        });

        syncModeUi.run();
        return frame;
    }

    private static TextView makeKeyButton(Context c, String label, int textColor,
                                          int fillColor, int borderColor,
                                          float textSp, boolean bold) {
        TextView tv = new TextView(c);
        tv.setText(label);
        tv.setTextColor(textColor);
        tv.setTextSize(textSp);
        tv.setTypeface(null, bold ? Typeface.BOLD : Typeface.NORMAL);
        tv.setGravity(Gravity.CENTER);
        tv.setClickable(true);
        tv.setFocusable(false);
        tv.setBackground(makePressableDrawable(fillColor, borderColor, dp(c, 8)));
        return tv;
    }

    private static TextView makePillButton(Context c, String label, int textColor,
                                           int fillColor, int borderColor,
                                           int radiusDp, float textSp, boolean bold) {
        TextView tv = new TextView(c);
        tv.setText(label);
        tv.setTextColor(textColor);
        tv.setTextSize(textSp);
        tv.setSingleLine(true);
        tv.setTypeface(null, bold ? Typeface.BOLD : Typeface.NORMAL);
        tv.setGravity(Gravity.CENTER);
        tv.setClickable(true);
        tv.setFocusable(false);
        tv.setBackground(makePressableDrawable(fillColor, borderColor, dp(c, radiusDp)));
        return tv;
    }

    private static GradientDrawable makeRoundedDrawable(int fillColor, int borderColor,
                                                        int radiusPx, int strokePx) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fillColor);
        d.setCornerRadius(radiusPx);
        if (strokePx > 0 && borderColor != Color.TRANSPARENT) {
            d.setStroke(strokePx, borderColor);
        }
        return d;
    }

    private static StateListDrawable makePressableDrawable(int fillColor, int borderColor, int radiusPx) {
        GradientDrawable pressed = new GradientDrawable();
        int alpha = (fillColor >>> 24);
        int darkened = KeyboardTheme.blend(fillColor | 0xFF000000, Color.WHITE, 0.16f);
        pressed.setColor((alpha << 24) | (darkened & 0x00FFFFFF));
        pressed.setCornerRadius(radiusPx);
        if (borderColor != Color.TRANSPARENT) {
            pressed.setStroke(1, borderColor);
        }

        GradientDrawable normal = new GradientDrawable();
        normal.setColor(fillColor);
        normal.setCornerRadius(radiusPx);
        if (borderColor != Color.TRANSPARENT) {
            normal.setStroke(1, borderColor);
        }

        StateListDrawable sld = new StateListDrawable();
        sld.addState(new int[]{android.R.attr.state_pressed}, pressed);
        sld.addState(new int[]{}, normal);
        return sld;
    }

    private static void attachRepeatDelete(View delBtn, Runnable onDelete) {
        final Handler handler = new Handler(Looper.getMainLooper());
        final Runnable repeat = new Runnable() {
            @Override
            public void run() {
                onDelete.run();
                handler.postDelayed(this, DELETE_REPEAT_MS);
            }
        };
        delBtn.setOnTouchListener(new View.OnTouchListener() {
            @Override
            public boolean onTouch(View v, MotionEvent event) {
                int action = event.getActionMasked();
                if (action == MotionEvent.ACTION_DOWN) {
                    v.setPressed(true);
                    tapFeedback(v);
                    onDelete.run();
                    handler.removeCallbacks(repeat);
                    handler.postDelayed(repeat, DELETE_INITIAL_DELAY_MS);
                    return true;
                } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                    v.setPressed(false);
                    handler.removeCallbacks(repeat);
                    return true;
                }
                return false;
            }
        });
        delBtn.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override public void onViewAttachedToWindow(View v) {}
            @Override public void onViewDetachedFromWindow(View v) { handler.removeCallbacks(repeat); }
        });
    }

    private static void tapFeedback(View v) {
        v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP,
                HapticFeedbackConstants.FLAG_IGNORE_GLOBAL_SETTING);
    }

    private static int dp(Context c, float v) {
        return Math.round(v * c.getResources().getDisplayMetrics().density);
    }

    private CalculatorPanel() {}
}
