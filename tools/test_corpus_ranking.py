import hashlib
import json
from pathlib import Path
import unittest
import update_dict


class CorpusRankingTests(unittest.TestCase):
    def test_sources_and_rule_table_match_manifest(self):
        manifest = json.loads(update_dict.RANKING_REFERENCE.with_suffix(".json").read_text())
        self.assertEqual(hashlib.sha256(update_dict.RANKING_REFERENCE.read_bytes()).hexdigest(),
                         manifest["output_sha256"])
        self.assertEqual(len(manifest["revision"]), 40)
        self.assertEqual(len(manifest["source_sha256"]), 2)
        self.assertTrue(all("现代" in name for name in manifest["source_sha256"]))

    def test_every_ranking_pair_exists_and_conversation_readings_are_explicit(self):
        root = Path(__file__).resolve().parents[1]
        entries = {(w, k): f for w, k, f in update_dict.read(root / "app/src/main/assets/dict.bin")}
        for source in [update_dict.RANKING_REFERENCE, update_dict.CONVERSATION_REFERENCE]:
            keys = [tuple(line.split("\t")[:3]) for line in source.read_text().splitlines()
                    if line and not line.startswith("#")]
            self.assertEqual(len(keys), len(set(keys)))
        for word, key, operation, weight in update_dict.ranking_rules():
            self.assertIn((word, key), entries)
            self.assertTrue(key.isascii() and key.isalpha() and key.islower())
            if operation == "floor":
                self.assertGreaterEqual(entries[word, key], weight)
            else:
                self.assertLessEqual(entries[word, key], weight)
        self.assertEqual(entries["快来", "kuailai"], 1200)
        self.assertLess(entries["会", "kuai"], entries["会", "hui"] / 10)

    def test_rules_do_not_create_entries_or_reduce_whole_polyphonic_words(self):
        original = {("会", "hui"): 301995, ("会", "kuai"): 301995,
                    ("会计", "kuaiji"): 2188, ("银行", "yinhang"): 21878,
                    ("快来", "kuailai"): 5, ("自建词", "zijianci"): 123}
        merged = update_dict.apply_ranking(dict(original))
        self.assertEqual(set(merged), set(original))
        self.assertEqual(merged["会计", "kuaiji"], 2188)
        self.assertEqual(merged["银行", "yinhang"], 21878)
        self.assertEqual(merged, update_dict.apply_ranking(dict(merged)))

    def test_full_dictionary_merge_is_reproducible(self):
        root = Path(__file__).resolve().parents[1]
        rows = update_dict.read(root / "app/src/main/assets/dict.bin")
        self.assertEqual(rows, update_dict.merge(rows))


if __name__ == "__main__":
    unittest.main()
