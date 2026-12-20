#!/usr/bin/env python3
"""Verify clean-room assets, full bundled licenses, zero keystores, and doc consistency."""
import json
import pathlib
import unittest

ROOT = pathlib.Path(__file__).resolve().parents[1]


class CleanLanguageSupplementsTest(unittest.TestCase):
    def test_unlicensed_and_sensitive_files_removed(self):
        forbidden = [
            "tools/minime.keystore",
            "tools/lexicon/user-reference.tsv",
            "tools/lexicon/user-reference.json",
            "tools/lexicon/pinyin-reference.tsv",
            "tools/lexicon/pinyin-reference.json",
            "tools/lexicon/cn-corpus-ranking.tsv",
            "tools/lexicon/cn-corpus-ranking.json",
            "tools/lexicon/reference-readings.tsv",
            "tools/lexicon/language-supplements.json",
            "tools/lexicon/stocks",
            "tools/merge_reference.py",
            "tools/merge_pinyin_reference.py",
            "tools/calibrate_cn_corpus.py",
            "tools/build_stock_lexicon.py",
            "tools/diagnose_ime_binding.py",
            "同花顺输入法排查.md",
        ]
        for rel in forbidden:
            self.assertFalse((ROOT / rel).exists(), f"Forbidden file still present: {rel}")

        # Ensure zero keystore files exist anywhere under repo root
        keystores = list(ROOT.rglob("*.keystore")) + list(ROOT.rglob("*.jks"))
        self.assertEqual([], keystores, f"Keystore files found in repo: {keystores}")

    def test_gitignore_and_build_script_security(self):
        gi = (ROOT / ".gitignore").read_text(encoding="utf-8")
        self.assertIn("*.keystore", gi)
        self.assertIn("*.jks", gi)

        build_sh = (ROOT / "tools/build_apk.sh").read_text(encoding="utf-8")
        self.assertNotIn("minime123", build_sh)
        self.assertNotIn("minime.keystore", build_sh)

    def test_licenses_notice_and_readme_consistency(self):
        m = json.loads((ROOT / "tools/lexicon/clean-language-supplements.json").read_text(encoding="utf-8"))
        self.assertGreaterEqual(m["english_total_words"], 35000)
        self.assertGreaterEqual(m["mixed_total_words"], 100)
        stocks_lines = [
            l for l in (ROOT / "app/src/main/assets/stocks.tsv").read_text(encoding="utf-8").splitlines()
            if l.strip() and not l.startswith("#")
        ]
        self.assertEqual(0, len(stocks_lines), "stocks.tsv must be an empty clean-room stub")

        # Full license texts must be bundled in tools/lexicon/licenses/
        cc_path = ROOT / "tools/lexicon/licenses/CC-BY-SA-4.0.txt"
        cc_by_path = ROOT / "tools/lexicon/licenses/CC-BY-4.0.txt"
        odc_path = ROOT / "tools/lexicon/licenses/ODC-BY-1.0.txt"
        sw_path = ROOT / "tools/lexicon/licenses/Skywork-Community-License.pdf"
        prov_path = ROOT / "tools/lexicon/licenses/corpus_provenance.json"
        self.assertTrue(cc_path.exists() and cc_path.stat().st_size > 15000)
        self.assertTrue(cc_by_path.exists() and cc_by_path.stat().st_size > 15000)
        self.assertTrue(odc_path.exists() and odc_path.stat().st_size > 15000)
        self.assertTrue(sw_path.exists() and sw_path.stat().st_size > 50000)
        self.assertTrue(prov_path.exists() and prov_path.stat().st_size > 10000)
        self.assertIn("Attribution-ShareAlike 4.0 International", cc_path.read_text(encoding="utf-8"))
        self.assertIn("Attribution 4.0 International", cc_by_path.read_text(encoding="utf-8"))
        self.assertIn("Open Data Commons Attribution License", odc_path.read_text(encoding="utf-8"))
        self.assertFalse(list((ROOT / "tools/lexicon/licenses").glob("inputx-bigrams-*")),
                         "Obsolete inputx-bigrams license files should be removed")

        # NOTICE checks: copyright, CC BY-SA modification clause, Zero-SA bigram, no password leak
        notice = (ROOT / "NOTICE").read_text(encoding="utf-8")
        self.assertIn("tonghuatuo, jiayuan", notice)
        self.assertIn("CC-BY-SA-4.0.txt", notice)
        self.assertIn("ODC-BY-1.0.txt", notice)
        self.assertIn("CC-BY-4.0.txt", notice)
        self.assertIn("corpus_provenance.json", notice)
        self.assertIn("Skywork-Community-License.pdf", notice)
        self.assertIn("No additional legal terms or technological measures", notice)
        self.assertNotIn("minime123", notice)
        self.assertNotIn("minime.keystore", notice)

        # README checks: up-to-date and no stale 1.24.0 / 890,498 / 同花顺 claims
        readme = (ROOT / "README.md").read_text(encoding="utf-8")
        self.assertIn("MiniIME 1.59.0", readme)
        self.assertTrue((ROOT / "app/src/main/assets/poslm.bin").exists())
        self.assertTrue((ROOT / "app/src/main/java/com/minime/ime/PosLm.java").exists())
        self.assertIn("作者立场声明", readme)
        self.assertIn("自用高频词辅助提醒", readme)
        # Permanent anti-pollution guardrails in dict & hotword scripts (v1.54.0)
        ud_src = (ROOT / "tools/update_dict.py").read_text(encoding="utf-8")
        self.assertIn("if word in freqs:", ud_src)
        self.assertIn("SENSITIVE_CAP_WORDS", ud_src)
        self.assertIn("SPAM_BLACKLIST_PREFIXES", ud_src)
        mh_src = (ROOT / "tools/mine_hotwords.py").read_text(encoding="utf-8")
        self.assertIn("包养", mh_src)
        self.assertIn("妓女", mh_src)
        self.assertIn("大肉棒", mh_src)
        # Verify Frame-0 breathing-light animation, Paste Hub key, keep-screen-on, English direct-commit,
        # 1.43.0 26-key overhaul invariants, and 1.44.x remote-control & animated switch invariants
        kv_src = (ROOT / "app/src/main/java/com/minime/ime/KeyboardView.java").read_text(encoding="utf-8")
        self.assertIn("boolean isPulsedCell = pulseActive && frequentCandidates.contains", kv_src)
        self.assertIn("computeHintPulseAlpha", kv_src)
        self.assertIn("KEY_PASTE_HUB", kv_src)
        self.assertIn("onPasteHub", kv_src)
        self.assertIn("editClearRect", kv_src)
        self.assertIn("drawKeyPreview", kv_src)
        self.assertNotIn("if (!nineKey) return false;", kv_src)
        ime_src = (ROOT / "app/src/main/java/com/minime/ime/ImeService.java").read_text(encoding="utf-8")
        self.assertIn("FLAG_KEEP_SCREEN_ON", ime_src)
        self.assertIn("showPasteHubFeedback", ime_src)
        self.assertIn("extractEnglishPrefix", ime_src)
        self.assertIn("buildFullSyllables", ime_src)
        self.assertIn("inlineEnglishForChinese", ime_src)
        self.assertIn("CursorPadView", ime_src)
        self.assertIn("performEditUndo", ime_src)
        self.assertIn("KEY_SELECT_ON_MOVE", ime_src)
        self.assertIn("|‹ 首", ime_src)
        self.assertIn("尾 ›|", ime_src)
        self.assertIn("ImePanels.dp(this, 164)", ime_src)
        self.assertIn('"最近记录"', ime_src)
        self.assertNotIn("↵ 换行", ime_src)
        self.assertNotIn("重做", ime_src)
        self.assertNotIn('ImePanels.wrap(this, "文本编辑"', ime_src)
        self.assertNotIn("if ((!nineKey || !chinese) && ic != null)", ime_src)
        self.assertNotIn("ic.setComposingText(composingShown, 1);", ime_src)
        panels_src = (ROOT / "app/src/main/java/com/minime/ime/ImePanels.java").read_text(encoding="utf-8")
        self.assertIn("光标移动时选字", panels_src)
        self.assertIn('prefs.getBoolean("select_on_move", false)', panels_src)
        self.assertIn("AnimatedSwitchView", panels_src)
        self.assertIn("showFeatureInfoOverlay", panels_src)
        self.assertIn("当前状态：已开启", panels_src)
        self.assertIn("当前状态：已关闭", panels_src)
        self.assertIn("isDynamicSkin", panels_src)
        self.assertIn("panelSkinBackdrop", ime_src)
        self.assertIn("Syllables.sidebarReadings(raw, sequentialIndex < 0)", ime_src)
        self.assertIn("Syllables.isInitial(reading)", ime_src)
        self.assertTrue((ROOT / "app/src/main/java/com/minime/ime/DynamicSkinBackdropView.java").exists())
        emoji_src = (ROOT / "app/src/main/java/com/minime/ime/EmojiPanel.java").read_text(encoding="utf-8")
        self.assertIn("attachRepeatDelete", emoji_src)
        self.assertIn("DELETE_INITIAL_DELAY_MS", emoji_src)
        self.assertIn("DELETE_REPEAT_MS", emoji_src)
        self.assertIn("DynamicSkinRenderer.isEnabled", emoji_src)
        self.assertTrue((ROOT / "app/proguard-rules.pro").exists())
        build_src = (ROOT / "tools/build_apk.sh").read_text(encoding="utf-8")
        self.assertIn("com.android.tools.r8.R8", build_src)
        self.assertIn("-fvisibility=hidden", build_src)
        self.assertIn("MINIIME_CERT_BYTES", build_src)
        jni_src = (ROOT / "app/src/main/jni/minime_lm.c").read_text(encoding="utf-8")
        self.assertIn("JNI_OnLoad", jni_src)
        self.assertIn("RegisterNatives", jni_src)
        self.assertNotIn("Java_com_minime_ime_", jni_src)
        self.assertIn("nativeMencOpen", jni_src)
        self.assertIn("nativeMencDecryptChunk", jni_src)
        self.assertIn("nativeMencClose", jni_src)
        self.assertNotIn("nativeAssembleMk", jni_src)
        self.assertNotIn("nativeUnmaskAsset", jni_src)
        self.assertIn("MencPacker", build_src)
        self.assertIn("MAPPING_ARCHIVE", build_src)
        self.assertTrue((ROOT / "app/src/main/jni/menc_seal.h").exists())
        self.assertTrue((ROOT / "app/src/main/java/com/minime/ime/AssetCodec.java").exists())
        self.assertTrue((ROOT / "app/src/main/java/com/minime/ime/BuildFlags.java").exists())
        self.assertTrue((ROOT / "app/src/main/java/com/minime/ime/ProtectedAssetStore.java").exists())
        self.assertFalse((ROOT / "app/src/main/java/com/minime/ime/SignatureBinding.java").exists())
        self.assertTrue((ROOT / "app/src/main/java/com/minime/ime/AppStrings.java").exists())
        self.assertTrue((ROOT / "tools/MencPacker.java").exists())
        self.assertFalse((ROOT / "tools/lock_assets.py").exists())
        self.assertTrue((ROOT / "app/src/main/java/com/minime/ime/EnglishAutoCap.java").exists())
        self.assertIn("英文句首自动大写", panels_src)
        self.assertIn('prefs.getBoolean("english_auto_cap", true)', panels_src)
        self.assertIn("updateAutoShift", ime_src)
        self.assertIn("setAutoShift", kv_src)
        self.assertNotIn("空格左右滑动移动光标；开启选择后用箭头扩选", ime_src)
        self.assertIn("CC0 1.0 Universal", notice)
        self.assertIn("505,979", readme)
        self.assertNotIn("MiniIME 1.24.0", readme)
        self.assertNotIn("890,498", readme)
        self.assertNotIn("同花顺", readme)

        # v1.46.1 SetupActivity 4-tab intro cards, magnetic trust bar, Hermès orange, live skin preview & clean text links
        setup_src = (ROOT / "app/src/main/java/com/minime/ime/SetupActivity.java").read_text(encoding="utf-8")
        intro_src = (ROOT / "app/src/main/java/com/minime/ime/IntroFeatureCards.java").read_text(encoding="utf-8")
        self.assertIn("自用高频词辅助提醒", intro_src)
        self.assertNotIn("零耗电", setup_src)
        self.assertNotIn("零耗电", intro_src)
        self.assertNotIn("按键预览气泡", setup_src)
        self.assertNotIn("lue/nue", setup_src)
        self.assertIn("NUMBER_CALC_TOKEN", kv_src)
        self.assertIn("onCalculator", kv_src)
        self.assertIn("onCalculator", ime_src)
        self.assertIn("shouldRestoreOnBackspace", ime_src)
        self.assertIn("formatReeditLabel", ime_src)
        self.assertNotIn("恢复误选拼音", ime_src)
        self.assertTrue((ROOT / "app/src/main/java/com/minime/ime/CalculatorEngine.java").exists())
        self.assertTrue((ROOT / "app/src/main/java/com/minime/ime/CalculatorPanel.java").exists())
        calc_panel = (ROOT / "app/src/main/java/com/minime/ime/CalculatorPanel.java").read_text(encoding="utf-8")
        self.assertIn("选择返回的键盘", calc_panel)
        self.assertIn("数字键盘（默认）", calc_panel)
        self.assertIn("中文九键", calc_panel)
        self.assertIn("中文 26 键", calc_panel)
        self.assertIn("英文键盘", calc_panel)
        self.assertIn("HERMES_ORANGE_LIGHT", setup_src)
        self.assertIn("FEATURE_NO_TITLE", setup_src)
        self.assertNotIn("brandRule", setup_src)
        self.assertIn("SkinDemoPreviewView", setup_src)
        self.assertIn("buildCleanLinksRow", setup_src)
        self.assertIn("showPrivacyDialog", setup_src)
        self.assertIn("applyCardInertState", setup_src)
        self.assertIn("isReducedMotion", setup_src)
        self.assertIn("IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS", setup_src)
        self.assertIn("KEYCODE_DPAD_LEFT", setup_src)
        self.assertIn("KEYCODE_DPAD_RIGHT", setup_src)
        self.assertIn("announceForAccessibility", setup_src)
        panels_src = (ROOT / "app/src/main/java/com/minime/ime/ImePanels.java").read_text(encoding="utf-8")
        self.assertIn("自用高频词辅助提醒", panels_src)
        self.assertIn("唤起时屏幕常亮", panels_src)
        self.assertIn("26键拼音", panels_src)
        self.assertIn("九键拼音", panels_src)
        self.assertIn("单手模式", panels_src)
        self.assertIn("OneHandedStageView", panels_src)
        self.assertTrue((ROOT / "app/src/main/java/com/minime/ime/OneHandedLayout.java").exists())
        self.assertTrue((ROOT / "app/src/main/java/com/minime/ime/OneHandedStageView.java").exists())
        self.assertIn("drawOneHandedRail", kv_src)
        self.assertIn("onOneHandedSwitchHand", kv_src)
        self.assertIn("onOneHandedExit", kv_src)
        self.assertIn("KEY_ONE_HANDED", ime_src)
        self.assertNotIn("零耗电", panels_src)
        self.assertTrue((ROOT / "app/src/main/assets/next_phrases.tsv").exists())
        self.assertTrue((ROOT / "tools/lexicon/next-phrases-v1-cc0.tsv").exists())
        for skin in ("christmas_gold.jpg", "christmas_pink.jpg"):
            sp = ROOT / "app/src/main/assets/skins" / skin
            self.assertTrue(sp.exists() and sp.stat().st_size > 40000, f"Missing skin asset: {skin}")
        dsr = (ROOT / "app/src/main/java/com/minime/ime/DynamicSkinRenderer.java").read_text(encoding="utf-8")
        self.assertIn("圣诞树（金色）", dsr)
        self.assertIn("圣诞树（原色）", dsr)
        self.assertIn("圣诞树（粉色）", dsr)
        self.assertNotIn("发光圣诞树", dsr)


if __name__ == "__main__":
    unittest.main()
