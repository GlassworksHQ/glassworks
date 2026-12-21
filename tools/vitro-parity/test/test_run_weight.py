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

    @staticmethod
    def weight(pixels, ink):
        image = SimpleNamespace(width=50, height=20, getpixel=lambda xy: pixels[xy[1] * 50 + xy[0]])
        return reader["profile"](image, (0, 0, 50, 20), ink)["weight"]

    def test_stems_over_random_artwork(self):
        # Same fields, including thin stems and separately blended edges, as InkWeightTest.
        seed = 3326

        def pick(n):
            nonlocal seed
            seed = (1664525 * seed + 1013904223) & 0xffffffff
            return (seed >> 8) % n

        palettes = [[tuple(bytes.fromhex(c)) for c in row.split()] for row in (
            "fafafa 212121 4a90d9 ffd9d4 e8e0e0 d4e8ff d0d0d0",
            "808080 101010 4a90d9 707070 909090 929288 696969",
            "3a2766 f6ca75 104d10 32225a 4c3a72 483573 574878",
            "fafafa c8c8c8 4a90d9 f0f0f0 f5f5f5 eeeeee fffaff",
            "3a2766 6a5a90 104d10 32225a 382964 44306a 432e67",
        )]
        for trial in range(2048):
            colors = palettes[pick(len(palettes))]
            ink = colors[1]
            shades = [colors[3 + pick(4)] for _ in range(1 + pick(4))]
            band = 10 + pick(8)
            rows = [colors[2] if y >= band else shades[pick(len(shades))] for y in range(20)]
            stem, alpha = 1 + pick(2), 25 + pick(39)

            def field(change, extra):
                pixels = []
                for y in range(20):
                    paper = rows[y] if change or y >= band else colors[0]
                    row = [paper] * 50
                    if 2 <= y <= 17:
                        def blend(a):
                            return tuple((c*a + b*(100-a) + 50)//100 for c, b in zip(ink, paper))
                        stroke = [blend(alpha)] + [ink] * (stem + extra) + [blend(89 - alpha)]
                        for x in range(3, 40, 10):
                            row[x:x+len(stroke)] = stroke
                    pixels.extend(row)
                return self.weight(pixels, ink)

            base = field(False, 0)
            self.assertAlmostEqual(field(True, 0) / base, 1, delta=.03, msg=trial)
            self.assertGreaterEqual(field(True, 1) / base, 1.06, trial)

    def test_extra_shade_or_distinct_edges_do_not_hide_a_heavier_stroke(self):
        paper, ink = (250,) * 3, (33,) * 3

        def weight(tints, edge, thicker):
            field = iter(tints + [paper] * (506 - len(tints)) + [(74, 144, 217)] * 302)
            stroke = (edge, ink, ink if thicker else edge)
            return self.weight([stroke[x % 10 - 3] if 2 <= y <= 17 and x < 40 and 3 <= x % 10 <= 5
                                else next(field) for y in range(20) for x in range(50)], ink)

        for shade in (136, 238, 232, 224):
            edge = (shade,) * 3
            base = weight([], edge, False)
            for tints in ([(255, 217, 212)]*96 + [(232,)*3], [(232, 224, 224)]*80 + [(255, 217, 212)]*40,
                          [(208,)*3]*204, [(212, 232, 255)]*156):
                self.assertAlmostEqual(weight(tints, edge, False) / base, 1, delta=.03)
                self.assertGreaterEqual(weight(tints, edge, True) / base, 1.06)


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
