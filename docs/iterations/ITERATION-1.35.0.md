# MiniIME 1.35.0 Iteration Notes

Version: `1.35.0` (`versionCode = 48`)

## One-Tap Clipboard Quick-Paste Bar Across All Layouts

- **Behavior**:
  - After copying text in any app, the **first time** MiniIME opens (or immediately if copied while the keyboard is already open), the idle top toolbar displays a clean pill card with a minimalist clipboard icon, single-line ellipsized text preview, and a right-side `×` dismiss button — matching modern mainstream IME UX.
  - **Layout-independent**: Works identically across **9-key Chinese, 26-key Chinese, English, Numbers, and Symbols** whenever the user is not actively composing.
  - **One-shot per copy**: Tracks the latest clipboard clip signature (`timestamp:length:hash`, persisted in `clipboard_history` prefs) so the same copied item is only offered **once** after copying and never pops up repeatedly on subsequent keyboard opens.
  - **Zero interference & privacy-safe**:
    - Tapping the preview card pastes the full text in one tap and restores the normal toolbar (`⚙ 设置 / ▣ 剪贴板 / ▦ 键盘 / ☺ 表情`).
    - Tapping `×` or starting to type any key (`insertChar`, `onBackspace`, `onSpace`, `onEnter`) immediately dismisses the bar.
    - Respects Android `EXTRA_IS_SENSITIVE` (e.g., Vault passwords / password managers): masks the on-screen preview as `"已复制敏感内容 · 点击一键粘贴"` to prevent shoulder-surfing while preserving one-tap paste convenience.
  - **Zero-GC drawing**: Pre-allocated `clipTextPaint`, `clipIconPaint`, and `clipIconRect` in `KeyboardView.java` keep dynamic-skin 30 fps redraws allocation-free.

## Verification

- All **15** test suites in `tools/test_engine.sh` pass.
- Built, 16 KB page-aligned (`zipalign -P 16`), verified, and signed `MiniIME-1.35.0.apk`.
