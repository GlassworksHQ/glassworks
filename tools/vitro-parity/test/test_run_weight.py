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

    def test_sparse_tint_cannot_outvote_the_light_background(self):
        for tint in [(232, 224, 224), (255, 217, 212)]:
            pixels = [(250,) * 3] * 496 + [tint] * 10 + [(74, 144, 217)] * 302 + [(33,) * 3] * 192
            background = reader["background"](pixels, (33,) * 3)
            self.assertTrue(all(abs(channel - 250) <= 2 for channel in background), background)

    def test_tint_area_preserves_stems_but_not_one_extra_pixel(self):
        # Mirror InkWeightTest, including the accent becoming the largest single bucket.
        def weight(count, thicker):
            field = iter([tint] * count + [paper] * (506 - count) + [accent] * 302)
            stem = (tint if faint else edge, ink, ink if thicker else edge)
            pixels = [stem[x % 10 - 3] if 2 <= y <= 17 and 3 <= x <= 35 and 3 <= x % 10 <= 5
                      else next(field) for y in range(20) for x in range(50)]
            image = SimpleNamespace(width=50, height=20, getpixel=lambda xy: pixels[xy[1] * 50 + xy[0]])
            return reader["profile"](image, (0, 0, 50, 20), ink)["weight"]

        for paper, accent, ink, edge, tints in [
            ((250,) * 3, (74, 144, 217), (33,) * 3, (136,) * 3, [(232, 224, 224), (255, 217, 212), (232,) * 3]),
            ((58, 39, 102), (16, 77, 16), (246, 202, 117), (151, 118, 105), [(45, 30, 85), (76, 58, 114), (72, 53, 115)]),
        ]:
            for tint in tints:
                for faint in (False, True):
                    with self.subTest(tint=tint, faint=faint):
                        base = weight(0, False)
                        for count in range(253):
                            self.assertAlmostEqual(weight(count, False) / base, 1.0, delta=0.03, msg=count)
                            self.assertGreater(weight(count, True) / base, 1.06, msg=count)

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
