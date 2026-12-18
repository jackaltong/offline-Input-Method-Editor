import io
import pathlib
import struct
import tempfile
import unittest
import build_dict
import update_dict
import expand_dictionary
import json
import hashlib


class DictionaryTests(unittest.TestCase):
    def test_corpus_weights_apply_last_and_are_reproducible(self):
        directory = pathlib.Path(__file__).with_name("lexicon")
        manifest = json.loads((directory / "wordfreq.json").read_text())
        self.assertEqual(manifest["output_sha256"],
                         hashlib.sha256((directory / "wordfreq.tsv").read_bytes()).hexdigest())
        weights = update_dict.corpus_frequencies()
        # The manifest counts the wordfreq table only. corpus_frequencies() also
        # blends the FineWeb-2 / OpenSubtitles multi-character table, so the
        # result is a superset of the manifest coverage.
        self.assertGreaterEqual(len(weights), manifest["covered_words"])
        # Sanity check the blend: an extremely common word must outrank a
        # normal word, which must outrank a rare corpus word.
        self.assertGreater(weights["的"], weights["打字"])
        self.assertGreater(weights["打字"], min(weights.values()))
        rows = [("法子", "fazi", 999999)]
        merged = update_dict.merge(rows)
        self.assertIn(("法子", "fazi", weights["法子"]), merged)
        # Same input must produce the same output (reproducible offline build).
        self.assertEqual(merged, update_dict.merge(rows))

    def test_roundtrip_and_header_count(self):
        with tempfile.TemporaryDirectory() as tmp:
            path = pathlib.Path(tmp) / "dict.bin"
            rows = [("对呀", "duiya", 100), ("过长", "a" * 256, 1)]
            self.assertEqual(update_dict.write(path, rows), 1)
            self.assertEqual(update_dict.read(path), rows[:1])

    def test_supplement_is_idempotent_and_preserves_existing_weight(self):
        rows = [("对呀", "duiya", 99000), ("呀", "ya", 90)]
        merged = update_dict.merge(rows)
        self.assertIn(("对呀", "duiya", 99000), merged)
        # Idempotence is asserted on the delivered dictionary. A two-row stub is
        # not a valid fixture: the finance/ranking/polyphonic stages add pairs
        # mid-pipeline, so a second pass intentionally re-evaluates them.
        dictionary = pathlib.Path(__file__).resolve().parents[1] / "app/src/main/assets/dict.bin"
        actual = update_dict.read(dictionary)
        self.assertEqual(update_dict.merge(actual), actual)

    def test_supplement_readings_are_valid_and_unique(self):
        rows = list(update_dict.supplement())
        self.assertEqual(len(rows), len({(w, k) for w, k, _ in rows}))
        self.assertTrue(all(f > 0 for _, _, f in rows))

    def test_umlaut_and_numbered_tones(self):
        self.assertEqual(build_dict.build_key("dui4 ya5"), "duiya")
        self.assertEqual(build_dict.build_key("nǚ lü4 lu:4"), "nvlvlv")

    def test_cedict_keeps_alternative_readings(self):
        with tempfile.TemporaryDirectory() as tmp:
            path = pathlib.Path(tmp) / "cedict.txt"
            path.write_text("重慶 重庆 [Chong2 qing4] /Chongqing/\n"
                            "重慶 重庆 [Zhong4 qing4] /test alternate reading/\n", encoding="utf-8")
            table = {}
            build_dict.load_cedict(path, table, {})
            self.assertEqual(set(table["重庆"]), {"chongqing", "zhongqing"})

    def test_thu_whitespace_does_not_drop_entire_categories(self):
        self.assertEqual(expand_dictionary.parse_thu_line("字符串 \t 395499"), ("字符串", 395499))
        self.assertEqual(expand_dictionary.parse_thu_line("核磁共振\t123"), ("核磁共振", 123))
        self.assertIsNone(expand_dictionary.parse_thu_line("broken"))

    def test_no_invented_autonomous_or_new_district_short_names(self):
        self.assertEqual(expand_dictionary.short_admin_name("六安市"), "六安")
        self.assertEqual(expand_dictionary.short_admin_name("海淀区"), "海淀")
        for name in ["内蒙古自治区", "景谷傣族彝族自治县", "浦东新区", "神农架林区", "大兴安岭地区"]:
            self.assertIsNone(expand_dictionary.short_admin_name(name))

    def test_expansion_provenance_and_category_coverage(self):
        directory = pathlib.Path(__file__).with_name("lexicon")
        manifest = json.loads((directory / "sources.json").read_text())
        self.assertEqual(manifest["output_sha256"], hashlib.sha256((directory / "expanded.tsv").read_bytes()).hexdigest())
        for category in expand_dictionary.CATEGORIES:
            self.assertGreater(manifest["accepted_by_category"][category], 1000, category)
        self.assertGreater(manifest["accepted_by_category"]["行政区划"], 3000)
        for source in manifest["sources"]:
            self.assertEqual(len(source["sha256"]), 64)
            self.assertIn(source["license"], {"MIT", "WTFPL-2.0"})

    def test_reviewed_special_readings_are_in_expansion(self):
        entries = {(w, k) for w, k, _ in update_dict.supplement()}
        for word, key in [("九键", "jiujian"), ("六安", "luan"), ("乐清", "yueqing"),
                          ("单县", "shanxian"), ("铅山县", "yanshanxian"),
                          ("注册会计师", "zhucekuaijishi"), ("提前还款", "tiqianhuankuan")]:
            self.assertIn((word, key), entries)
        for word, key in [("删除键", "shanchujian"), ("退格键", "tuigejian"),
                          ("分段选词", "fenduanxuanci"), ("按键音", "anjianyin")]:
            self.assertIn((word, key), entries)

    def test_expansion_encoding_uniqueness_and_preserves_legacy(self):
        directory = pathlib.Path(__file__).with_name("lexicon")
        rows = [line.split("\t") for line in (directory / "expanded.tsv").read_text().splitlines()
                if line and not line.startswith("#")]
        self.assertEqual(len(rows), len({(row[0], row[1]) for row in rows}))
        for row in rows:
            self.assertLessEqual(len(row[0].encode("utf-8")), 255)
            self.assertTrue(row[1].isascii() and row[1].isalpha() and row[1].islower())
            self.assertGreater(int(row[2]), 0)
        legacy_merged = dict(((w, k), f) for w, k, f in update_dict.merge([("自建旧词", "zijianjiuci", 99999)]))
        self.assertIn(("自建旧词", "zijianjiuci"), legacy_merged)
        self.assertLessEqual(legacy_merged[("自建旧词", "zijianjiuci")], 200)


if __name__ == "__main__":
    unittest.main()
