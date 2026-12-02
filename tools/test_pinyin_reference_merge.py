import json
import pathlib
import tempfile
import unittest

import merge_pinyin_reference as merge
import update_dict


def source(rows):
    return [(n + 2, {"词条": w, "拼音序列": p, "拼音无分隔": "".join(p.split()),
                     "字数": str(len(w)), "记录序号": str(n), "原始分值": "999999999"})
            for n, (w, p) in enumerate(rows)]


class PinyinReferenceTests(unittest.TestCase):
    def test_normalization_dedup_and_distinct_word_counts(self):
        baseline = [("略", "lve", 100), ("重行", "zhonghang", 99)]
        rows = source([("略", "lue"), ("略", "lve"), ("新词", "xin ci"),
                       ("新词", "xin ci"), ("重行", "chong xing")])
        combined, added, audit, stats = merge.merge_rows(baseline, rows, {"新词": .00000355}, merge.syllables())
        self.assertEqual(stats["added_unique_words"], 1)
        self.assertEqual(stats["added_readings_for_existing_words"], 1)
        self.assertEqual(stats["record_results"]["源内重复"], 2)
        self.assertIn(("新词", "xinci", 355), combined)
        self.assertIn(("重行", "chongxing", 8), combined)
        self.assertTrue(set(baseline).issubset(set(combined)))
        again, more, _, stats2 = merge.merge_rows(combined, rows, {}, merge.syllables())
        self.assertEqual(again, combined)
        self.assertFalse(more)
        self.assertEqual(stats2["added_unique_words"], 0)

    def test_two_readings_of_one_new_word_count_as_one_word(self):
        combined, added, _, stats = merge.merge_rows([], source([("重行", "chong xing"),
                                                                ("重行", "zhong hang")]), {}, merge.syllables())
        self.assertEqual(stats["added_unique_words"], 1)
        self.assertEqual(stats["added_readings_for_new_words"], 2)
        self.assertEqual([f for _, _, f in combined], [8, 8])

    def test_invalid_rows_audited_and_source_scores_ignored(self):
        rows = source([("QQ", "q q"), ("略", "wrong"), ("词", "ci yu"), ("新", "xin")])
        _, added, audit, stats = merge.merge_rows([], rows, {}, merge.syllables())
        self.assertEqual(stats["skipped_records"], 3)
        self.assertEqual(added[0][:3], ("新", "xin", 8))
        self.assertTrue(all(r[-1] for r in audit[:3]))

    def test_alternative_reading_does_not_gain_whole_word_frequency(self):
        combined, _, _, _ = merge.merge_rows([("重", "zhong", 2)],
                                             source([("重", "chong")]), {"重": .9}, merge.syllables())
        self.assertEqual(combined, [("重", "chong", 2), ("重", "zhong", 2)])

    def test_csv_schema_validation(self):
        with tempfile.TemporaryDirectory() as folder:
            p = pathlib.Path(folder) / "bad.csv"
            p.write_text("词条,拼音\n词,ci\n")
            with self.assertRaises(ValueError):
                list(merge.read_reference(p))

    def test_delivered_counts_weights_and_idempotence(self):
        folder = merge.ROOT / "tools/lexicon"
        manifest = json.loads((folder / "pinyin-reference.json").read_text())
        supplement = folder / "pinyin-reference.tsv"
        self.assertEqual(merge.sha(supplement), manifest["output_sha256"])
        actual = update_dict.read(merge.ROOT / "app/src/main/assets/dict.bin")
        self.assertEqual(len(actual), manifest["after_reading_records"])
        self.assertEqual(len({w for w, _, _ in actual}), manifest["after_unique_words"])
        self.assertEqual(merge.sha(merge.ROOT / "app/src/main/assets/dict.bin"), manifest["dictionary_sha256"])
        self.assertEqual(update_dict.merge(actual), actual)
        records = {(w, k): f for w, k, f in actual}
        rows = [r.split("\t") for r in supplement.read_text().splitlines() if r and not r.startswith("#")]
        self.assertEqual(len(rows), len({(r[0], r[1]) for r in rows}))
        self.assertEqual(len(rows), manifest["added_reading_records"])
        for w, k, f, *_ in rows:
            self.assertEqual(records[w, k], int(f))
        added_pairs = {(r[0], r[1]) for r in rows}
        baseline = [r for r in actual if (r[0], r[1]) not in added_pairs]
        with tempfile.TemporaryDirectory() as folder:
            p = pathlib.Path(folder) / "baseline.bin"
            update_dict.write(p, baseline)
            self.assertEqual(merge.sha(p), manifest["baseline_sha256"])
        self.assertEqual(manifest["input_records"], sum(manifest["record_results"].values()))
        self.assertEqual(manifest["after_unique_words"],
                         manifest["before_unique_words"] + manifest["added_unique_words"])
        self.assertEqual(manifest["added_unique_words"],
                         manifest["added_single_characters"] + manifest["added_multi_character_words"])
        for syllable in ["tei", "kei", "fiao", "lve", "nve"]:
            self.assertIn(syllable, merge.syllables())


if __name__ == "__main__":
    unittest.main()
