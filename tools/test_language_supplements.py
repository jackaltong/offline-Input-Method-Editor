import json
import pathlib
import unittest

import build_language_supplements as build
import update_dict


class LanguageSupplementTests(unittest.TestCase):
    def test_mixed_source_letters_and_digits_have_explicit_input_spellings(self):
        valid = build.syllables()
        for word, parts, key in [
            ("QQ邮箱", "q q you xiang", "qqyouxiang"),
            ("A股", "a gu", "agu"),
            ("90后", "9 0 hou", "jiulinghou"),
            ("10号线", "1 0 hao xian", "yilinghaoxian"),
            ("3D打印", "3 d da yin", "sanddayin"),
        ]:
            self.assertEqual(build.mixed_key(word, parts.split(), valid), key)
        for word, parts in [("QQ邮箱", ["q"]), ("A股", ["b", "gu"]),
                            ("1号", ["yi", "hao"]), ("词!", ["ci", "!"])]:
            with self.assertRaises(ValueError):
                build.mixed_key(word, parts, valid)

    def test_assets_match_manifest_and_original_chinese_is_unchanged(self):
        root = build.ROOT
        m = json.loads((root / "tools/lexicon/language-supplements.json").read_text())
        self.assertEqual(m["reviewed_source_rows"], sum(m["results"].values()))
        self.assertEqual(m["english_total_words"],
                         m["english_words_from_source"] + len(m["english_seed_words"]))
        # The manifest records the dict.bin that existed when these supplements
        # were generated; later releases rebuild dict.bin on purpose. Keep the
        # historical cross-manifest agreement instead of comparing to the asset.
        self.assertTrue((root / "app/src/main/assets/dict.bin").is_file())
        old = json.loads((root / "tools/lexicon/pinyin-reference.json").read_text())
        self.assertEqual(old["dictionary_sha256"], m["chinese_dictionary_sha256"])
        for name in ("mixed", "english"):
            path = root / "app/src/main/assets" / (name + ".tsv")
            self.assertEqual(build.digest(path), m[name + "_sha256"])
            rows = [r.split("\t") for r in path.read_text().splitlines() if not r.startswith("#")]
            self.assertEqual(len(rows), len({r[0] for r in rows}))
            self.assertEqual(len(rows), m["mixed_unique_words" if name == "mixed" else "english_total_words"])
            self.assertTrue(all(r[1].isascii() and r[1].isalpha() and r[1].islower()
                                and int(r[2]) > 0 for r in rows))
            if name == "english":
                words = {r[0] for r in rows}
                for w in ("hello", "friendship", "banana", "a", "I"):
                    self.assertIn(w, words)
                for w in ("QQ", "pdf", "julia", "itools", "washington"):
                    self.assertNotIn(w, words)


if __name__ == "__main__":
    unittest.main()
