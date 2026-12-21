"""The standalone debug readers should reproduce the ink gate without rounding columns early."""

import runpy
import unittest
from pathlib import Path
from types import SimpleNamespace

reader = runpy.run_path(str(Path(__file__).resolve().parents[1] / "debug" / "run_weight.py"))


class RunWeightTest(unittest.TestCase):
    def test_close_shades_and_unrelated_hues_match_ink_weight_test(self):
        gold = (246, 202, 117)
        purple, violet = (58, 39, 102), (45, 30, 85)
        green = (16, 77, 16)
        for pixels, expected in [
            ([purple] * 40 + [violet] * 30 + [(51, 34, 89)] * 20 + [gold] * 10, (51, 34, 92)),
            ([purple] * 40 + [green] * 30 + [violet] * 30, (51, 34, 93)),
            ([purple] * 40 + [green] * 35 + [violet] * 25, (51, 34, 93)),
            ([violet] * 40 + [green] * 35 + [purple] * 25, (51, 34, 93)),
            ([purple] * 45 + [green] * 40 + [gold] * 15, purple),
        ]:
            for order in (pixels, pixels[::-1]):
                self.assertEqual(reader["background"](order, gold), expected)

    def test_fractional_edges_have_the_same_weight_in_both_debug_views(self):
        row = [0, 64, 255, 255, 128, 0]
        image = SimpleNamespace(width=6, height=3, getpixel=lambda xy: (row[xy[0]] if xy[1] == 1 else 0,) * 3)
        args = (image, (0, 0, 6, 3), (255, 255, 255))
        summary = reader["profile"](*args)
        mass, first, last, _, weight = reader["profile"](*args, details=True)
        self.assertEqual((first, last, summary["width"]), (1, 4, 4))
        self.assertAlmostEqual(mass, 2 + 192 / 255)
        self.assertAlmostEqual(weight, 1.0)
        self.assertEqual(summary["weight"], weight)
