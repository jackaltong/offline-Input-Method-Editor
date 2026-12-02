import csv
import json
import pathlib
import tempfile
import unittest
import merge_reference as merge
import update_dict


class ReferenceMergeTests(unittest.TestCase):
    def test_duplicate_wubi_rows_count_once_and_scores_are_ignored(self):
        with tempfile.TemporaryDirectory() as folder:
            path = pathlib.Path(folder) / "source.csv"
            merge.write_csv(path, ["词条", "输入编码", "原始分值"],
                            [["打字", "rp", 99999], ["打字", "rpb", 0], ["新词", "ua", 65000]])
            counts = merge.read_reference(path)
            self.assertEqual(dict(counts), {"打字": 2, "新词": 1})
            baseline = [("打字", "dazi", 355)]
            combined, added, audit = merge.merge_rows(
                baseline, counts, lambda word: (["xin", "ci"], "fixture"), {}, merge.syllables())
            self.assertEqual(added[0][:3], ("新词", "xinci", 8))
            self.assertIn(baseline[0], combined)
            self.assertEqual([r[2] for r in audit], ["已存在", "新增"])
            again, additions, _ = merge.merge_rows(
                combined, counts, lambda _: self.fail("existing words must not be reannotated"), {}, set())
            self.assertEqual(again, combined)
            self.assertFalse(additions)

    def test_corpus_estimate_and_existing_readings_are_preserved(self):
        baseline = [("重行", "chongxing", 16), ("重行", "zhonghang", 8)]
        combined, added, _ = merge.merge_rows(
            baseline, {"重行": 3, "字": 1}, lambda _: (["zi"], "fixture"),
            {"字": 0.00000355, "重行": 0.9}, merge.syllables())
        self.assertEqual(added[0][2], 355)
        self.assertEqual([r for r in combined if r[0] == "重行"], baseline)

    def test_unreadable_or_unsupported_items_are_audited_not_guessed(self):
        readings = {"字": [""], "超长词": ["zhuang"] * 3, "嗯": ["ng"], "䶮": ["yan"], "凉": ["liang"]}
        _, added, audit = merge.merge_rows(
            [], {w: 1 for w in ["", "A词", "字", "嗯", "䶮", "凉"]},
            lambda word: (readings[word], "fixture"), {}, merge.syllables())
        self.assertEqual({r[0] for r in added}, {"䶮", "凉"})
        self.assertEqual(sum(r[2] == "未导入" for r in audit), 4)

    def test_delivered_supplement_matches_manifest_and_dictionary(self):
        folder = pathlib.Path(__file__).parent / "lexicon"
        manifest = json.loads((folder / "user-reference.json").read_text())
        source = folder / "user-reference.tsv"
        self.assertEqual(merge.sha(source), manifest["output_sha256"])
        rows = [line.split("\t") for line in source.read_text().splitlines() if line and not line.startswith("#")]
        self.assertEqual(len(rows), manifest["added_unique_words"])
        self.assertEqual(len({r[0] for r in rows}), len(rows))
        self.assertEqual(manifest["input_records"],
                         manifest["input_unique_words"] + manifest["input_duplicate_records"])
        self.assertEqual(manifest["input_unique_words"], manifest["already_present_words"]
                         + manifest["added_unique_words"] + manifest["skipped_words"])
        self.assertEqual(manifest["added_unique_words"],
                         manifest["added_single_characters"] + manifest["added_multi_character_words"])
        dictionary = merge.ROOT / "app/src/main/assets/dict.bin"
        actual = update_dict.read(dictionary)
        self.assertGreaterEqual(len(actual), manifest["after_reading_records"])
        self.assertEqual(update_dict.merge(actual), actual)
        records = {(w, k): f for w, k, f in actual}
        for word, key, weight, *_ in rows:
            self.assertIn((word, key), records)
            # Later corpus/editorial calibration may raise the imported weight;
            # the import itself must never lower it.
            self.assertGreaterEqual(records[word, key], int(weight))


if __name__ == "__main__":
    unittest.main()
