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
        self.assertIn("MiniIME 1.44.1", readme)
        self.assertIn("自用高频词辅助提醒", readme)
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
        self.assertNotIn("空格左右滑动移动光标；开启选择后用箭头扩选", ime_src)
        self.assertIn("CC0 1.0 Universal", notice)
        self.assertIn("505,568", readme)
        self.assertNotIn("MiniIME 1.24.0", readme)
        self.assertNotIn("890,498", readme)
        self.assertNotIn("同花顺", readme)

        # v1.40.2 UI & asset checks
        setup_src = (ROOT / "app/src/main/java/com/minime/ime/SetupActivity.java").read_text(encoding="utf-8")
        self.assertIn("自用高频词辅助提醒", setup_src)
        self.assertNotIn("零耗电", setup_src)
        panels_src = (ROOT / "app/src/main/java/com/minime/ime/ImePanels.java").read_text(encoding="utf-8")
        self.assertIn("自用高频词辅助提醒", panels_src)
        self.assertIn("唤起时屏幕常亮", panels_src)
        self.assertNotIn("零耗电", panels_src)
        self.assertTrue((ROOT / "app/src/main/assets/next_phrases.tsv").exists())
        self.assertTrue((ROOT / "tools/lexicon/next-phrases-v1-cc0.tsv").exists())
        for skin in ("christmas_gold.jpg", "christmas_classic.jpg", "christmas_pink.jpg"):
            sp = ROOT / "app/src/main/assets/skins" / skin
            self.assertTrue(sp.exists() and sp.stat().st_size > 40000, f"Missing skin asset: {skin}")
        dsr = (ROOT / "app/src/main/java/com/minime/ime/DynamicSkinRenderer.java").read_text(encoding="utf-8")
        self.assertIn("圣诞树（金色）", dsr)
        self.assertIn("圣诞树（原色）", dsr)
        self.assertIn("圣诞树（粉色）", dsr)
        self.assertNotIn("发光圣诞树", dsr)


if __name__ == "__main__":
    unittest.main()
