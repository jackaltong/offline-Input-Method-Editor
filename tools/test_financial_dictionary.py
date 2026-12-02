#!/usr/bin/env python3
"""Validate the maintained finance data and repeatable import rules."""
from pathlib import Path
import unittest
import update_dict as d

ROOT = Path(__file__).resolve().parents[1]


class FinancialDictionaryTest(unittest.TestCase):
    def test_reviewed_schema_and_readings(self):
        rows = list(d.financial_rows())
        self.assertEqual(388, len(rows))
        self.assertEqual(10, len({row[0] for row in rows}))
        readings = {w: k for _, w, k, _ in rows}
        expected = {
            "重置成本": "chongzhichengben", "缩量回调": "suolianghuitiao",
            "行业指数": "hangyezhishu", "行权价": "xingquanjia",
            "重仓股": "zhongcanggu", "并购重组": "binggouchongzu",
            "会计政策": "kuaijizhengce", "转股溢价率": "zhuanguyijialv",
            "市销率": "shixiaolv", "折价率": "zhejialv",
        }
        for word, key in expected.items():
            self.assertEqual(key, readings[word], word)

    def test_import_preserves_existing_weights_and_is_idempotent(self):
        before = {
            ("市盈率", "shiyinglv"): 93, ("量比", "liangbi"): 8,
            ("连板", "lianban"): 8, ("重置成本", "zhongzhichengben"): 3,
            ("你好", "nihao"): 1234,
        }
        result = d.apply_financial(dict(before), {"市净率": 10})
        self.assertEqual(93, result["市盈率", "shiyinglv"])
        self.assertEqual(1234, result["你好", "nihao"])
        self.assertEqual(10, result["市净率", "shijinglv"])
        self.assertEqual(32, result["市现率", "shixianlv"])
        self.assertEqual(32, result["量比", "liangbi"])
        self.assertEqual(32, result["连板", "lianban"])
        self.assertEqual(64, result["票息", "piaoxi"])
        self.assertNotIn(("重置成本", "zhongzhichengben"), result)
        self.assertIn(("重置成本", "chongzhichengben"), result)
        self.assertEqual(result, d.apply_financial(dict(result), {"市净率": 10}))

    def test_shipped_binary_contains_reviewed_pairs_and_rebuilds_identically(self):
        rows = d.read(ROOT / "app/src/main/assets/dict.bin")
        records = {(w, k): f for w, k, f in rows}
        for _, word, key, _ in d.financial_rows():
            self.assertIn((word, key), records)
        self.assertNotIn(("重置成本", "zhongzhichengben"), records)
        self.assertEqual(rows, d.merge(rows))


if __name__ == "__main__":
    unittest.main()
