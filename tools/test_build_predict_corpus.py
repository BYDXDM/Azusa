#!/usr/bin/env python3
# -*- coding: utf-8 -*-
import os
import sys
import unittest

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))

import build_predict_corpus as bpc  # noqa: E402


class BuildPredictCorpusTest(unittest.TestCase):
    def test_split_avoids_bound_suffix_single_char(self):
        words = {
            "工作室": (10000, "gong zuo shi"),
            "工作": (50000, "gong zuo"),
            "室": (90000, "shi"),
            "内容": (30000, "nei rong"),
        }
        # 直接提供「工作内容」词组切分词表
        words["工作内容"] = (40000, "gong zuo nei rong")
        l, r = bpc.choose_split("工作内容", words)
        self.assertEqual((l, r), ("工作", "内容"))
        self.assertIsNone(bpc.choose_split("工作室", words))

    def test_split_prefers_word_boundary_over_single_chars(self):
        words = {
            "我们今天": (5000, "wo men jin tian"),
            "我们": (90000, "wo men"),
            "今天": (80000, "jin tian"),
            "我": (100000, "wo"),
            "们": (50000, "men"),
        }
        l, r = bpc.choose_split("我们今天", words)
        self.assertEqual((l, r), ("我们", "今天"))

    def test_build_pairs_top_cap_dedup_and_format(self):
        words = {
            "今天早上": (9000, "jin tian zao shang"),
            "今天下午": (8000, "jin tian xia wu"),
            "今天晚上": (7000, "jin tian wan shang"),
            "今天天气": (6000, "jin tian tian qi"),
            "今天": (50000, "jin tian"),
            "早上": (20000, "zao shang"),
            "下午": (20000, "xia wu"),
            "晚上": (20000, "wan shang"),
            "天气": (20000, "tian qi"),
        }
        pairs = bpc.build_pairs(words, min_phrase_weight=1, max_per_head=2, use_curated=False)
        text = bpc.render_text(pairs)
        lines = [l for l in text.splitlines() if l and not l.startswith("#")]
        jt = [l.split("\t") for l in lines if l.split("\t")[0] == "今天"]
        self.assertLessEqual(len(jt), 2)
        self.assertEqual(len(jt[0]), 4)
        self.assertTrue(all(c[0] != "$" for c in [l.split("\t") for l in lines]))

    def test_curated_everyday_heads_present_and_deterministic(self):
        words = {}
        p1 = bpc.render_text(bpc.build_pairs(words, use_curated=True))
        p2 = bpc.render_text(bpc.build_pairs(words, use_curated=True))
        self.assertEqual(p1, p2)
        rows = [l.split("\t") for l in p1.splitlines() if l and not l.startswith("#")]
        self.assertTrue(all(c[0] != "$" for c in rows))
        for k in ("今天", "我们", "明天", "下班"):
            self.assertTrue(any(c[0] == k for c in rows), k)


if __name__ == "__main__":
    unittest.main()
