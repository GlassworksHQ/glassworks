"""The standalone debug readers should reproduce the ink gate without rounding columns early."""

import runpy
import unittest
import zlib
from itertools import product
from pathlib import Path
from types import SimpleNamespace

reader = runpy.run_path(str(Path(__file__).resolve().parents[1] / "debug" / "run_weight.py"))


class RunWeightTest(unittest.TestCase):
    @staticmethod
    def crop(pixels, ink):
        image = SimpleNamespace(width=50, height=20, getpixel=lambda xy: pixels[xy[1] * 50 + xy[0]])
        return image, (0, 0, 50, 20), ink

    @staticmethod
    def ratio(a, b):
        left, right = reader["paired"](a, b)
        return right["weight"] / left["weight"]

    @staticmethod
    def rows(name):
        """An unfiltered 8-bit RGB PNG of the Kotlin test's, without Pillow, as rows of pixels."""
        data = (Path(__file__).resolve().parents[3] / "engines/engine-vitro/src/test/resources/dev/glassworks/engine/vitro/parity" / name).read_bytes()
        width = int.from_bytes(data[16:20], "big")
        at, packed = 8, b""
        while at < len(data):
            size = int.from_bytes(data[at:at+4], "big")
            if data[at+4:at+8] == b"IDAT":
                packed += data[at+8:at+8+size]
            at += size + 12
        raw, step = zlib.decompress(packed), 1 + 3 * width
        return [[tuple(raw[y+1+3*x:y+4+3*x]) for x in range(width)] for y in range(0, len(raw), step)]

    def test_the_same_pixels_over_a_gradient_weigh_the_same(self):
        # Run 50898182920, b630b, w150 (#3458): "E v e ni" over artwork, the text boxes a row apart over the same pixels,
        # none more than two levels off. One paper sample sat at the reader's own cut and counted on one side only.
        web, vitro, ink = self.rows("dusk-web.png"), self.rows("dusk-vitro.png"), (155, 155, 155)
        height = len(web) - 1

        def side(rows, top):
            return SimpleNamespace(width=17, height=len(rows), getpixel=lambda xy: rows[xy[1]][xy[0]]), (0, top, 17, height), ink

        self.assertEqual(self.ratio(side(web, 0), side(vitro, 1)), 1.)
        self.assertEqual(self.ratio(side(vitro, 1), side(web, 0)), 1.)
        # A stroke a pixel wider on the same gradient is still heavier.
        nearest = lambda *pixels: min(pixels, key=lambda p: reader["dist"](p, ink))
        heavier = [[nearest(row[x], row[max(0, x-1)]) for x in range(17)] for row in vitro]
        self.assertGreater(self.ratio(side(web, 0), side(heavier, 1)), 1.06)
        # Nor does one pixel a shade off let the rest pass as the same picture: both are read as they are.
        off = [list(row) for row in vitro]
        off[2][2] = tuple(v + 3 for v in off[2][2])
        self.assertGreater(abs(self.ratio(side(web, 0), side(off, 1)) - 1), .06)

    def test_the_soft_foot_of_a_letter_is_no_paper(self):
        # "Lamp" over a soft shadow (#5554), as in InkWeightTest: three nearly equal pixels under the "L" read 111 %.
        web, vitro, ink = self.rows("lamp-web.png"), self.rows("lamp-vitro.png"), (255,) * 3

        def side(rows):
            return SimpleNamespace(width=53, height=26, getpixel=lambda xy: rows[xy[1]][xy[0]]), (0, 0, 53, 26), ink

        self.assertAlmostEqual(self.ratio(side(web), side(vitro)), 1., delta=.01)
        wider = [[max(row[x], row[max(0, x-1)]) for x in range(53)] for row in vitro]
        self.assertGreater(self.ratio(side(web), side(wider)), 1.06)
        for y in (17, 18, 19):
            for x in range(20):
                moved = [list(row) for row in vitro]
                moved[y][x] = tuple(v - 1 if v > 127 else v + 1 for v in moved[y][x])
                self.assertAlmostEqual(self.ratio(side(web), side(moved)), 1., delta=.01, msg=(x, y))

    def test_side_panels_and_adjacent_red_patch(self):
        ink = (33,) * 3
        for band in (10, 15, 20, 26, 30, 35):
            for both in (False, True):
                def field(swap, extra, red=False):
                    def pixel(xy):
                        x, y = xy
                        paper = 210 if (x >= 50-band) != swap else 250
                        if 2 <= y <= 17:
                            if red and x in (7, 8):
                                return 200, 30, 30
                            if both or x < 10:
                                if 4 <= x % 10 <= 4+extra:
                                    return ink
                                if x % 10 in (3, 5+extra):
                                    return ((paper+33)//2,)*3
                        return (paper,)*3
                    return SimpleNamespace(width=50, height=20, getpixel=pixel), (0, 0, 50, 20), ink

                def ratio(extra, red=False):
                    a, b = reader["paired"](field(False, 0), field(True, extra, red))
                    return b["weight"] / a["weight"]

                self.assertAlmostEqual(ratio(0), 1, delta=.01, msg=band)
                self.assertAlmostEqual(ratio(0, True), 1, delta=.01, msg=band)
                if both:
                    self.assertGreaterEqual(ratio(1), 1.06, band)

    def test_vertical_gradients_and_narrow_panels(self):
        for inset in (1, 2):
            self.check_panel(inset)

    def check_panel(self, inset):
        def field(left, width, slope, extra):
            def pixel(xy):
                x, y = xy
                bg = (28,)*3
                if left <= x < left + width:
                    bg = (20, 80, 80 + slope*y) if slope else (96,)*3
                if y < inset or y >= 20-inset or x >= 40:
                    return bg
                if 4 <= x % 10 <= 4+extra:
                    return (255,)*3
                if x % 10 in (3, 5+extra):
                    return tuple((c*55 + 255*45 + 50)//100 for c in bg)
                return bg
            return SimpleNamespace(width=50, height=20, getpixel=pixel), (0, 0, 50, 20), (255,)*3

        for width, slope in [(8, 4), (3, 1)] + [(w, s) for w in (1, 2) for s in (0, 1, 4)]:
            with self.subTest(width=width, slope=slope, inset=inset):
                base = field(50-width, width, slope, 0)
                for left in range(6):
                    a, b = reader["paired"](base, field(left, width, slope, 0))
                    self.assertEqual((a["paper"], b["paper"]), ("local", "local"))
                    self.assertAlmostEqual(b["weight"]/a["weight"], 1, delta=.01)
                    self.assertGreater(self.ratio(base, field(left, width, slope, 1)), 1.06)

    def test_horizontal_gradients_under_white_and_dark_stems(self):
        def field(ink, reverse, extra):
            def pixel(x, y):
                ramp = 2 * (49 - x if reverse else x)
                bg = (20, 80, 40 + ramp) if ink == 255 else (90 + ramp,) * 3
                if y < 2 or y > 17 or x >= 40:
                    return bg
                if 4 <= x % 10 <= 4 + extra:
                    return (ink,) * 3
                if x % 10 in (3, 5 + extra):
                    return tuple((c * 55 + ink * 45 + 50) // 100 for c in bg)
                return bg
            return self.crop([pixel(x, y) for y in range(20) for x in range(50)], (ink,) * 3)

        for ink in (255, 33):
            with self.subTest(ink=ink):
                base = field(ink, False, 0)
                for extra in (0, 1):
                    pair = reader["paired"](base, field(ink, True, extra))
                    self.assertIsNotNone(pair)
                    a, b = pair
                    self.assertEqual((a["paper"], b["paper"]), ("local", "local"))
                    self.assertEqual((a["width"], b["width"]), (33, 33 + extra))
                    if extra:
                        self.assertGreater(b["weight"] / a["weight"], 1.06)
                    else:
                        self.assertAlmostEqual(b["weight"] / a["weight"], 1, delta=.01)

    def test_interior_panel_cannot_hide_heavier_stems(self):
        def field(edge, x0=0, y0=0, width=0, height=12, level=96, joined=False, limit=40):
            def shade(x, y):
                if joined and x == x0 - 1 and y == y0 - 1:
                    return 255
                if x0 <= x < x0 + width and y0 <= y < y0 + height:
                    return level
                if y < 2 or y > 17 or x >= limit:
                    return 28
                if x % 10 == 4:
                    return 255
                if x % 10 in (3, 5):
                    return (28 * (100 - edge) + 255 * edge + 50) // 100
                return 28
            return self.crop([(shade(x, y),) * 3 for y in range(20) for x in range(50)], (255,) * 3)

        plain, heavier = field(45), field(51)
        ratio = self.ratio(plain, heavier)
        self.assertGreater(ratio, 1.06)
        for x, width, level in ((10, 2, 130), (10, 3, 135), (6, 3, 135), (0, 2, 130), (36, 3, 135)):
            with self.subTest(x=x, width=width, level=level):
                marked = field(45, x, 4, width, 2, level)
                for a, b in ((plain, marked), (marked, plain)):
                    left, right = reader["paired"](a, b, details=True)
                    self.assertAlmostEqual(2 * width * (level - 28) / 227, abs(right[0] - left[0]))
        for rect in [(10, 4, 2, 2, 130), (10, 4, 3, 2, 135), (6, 4, 3, 2, 135),
                     (10, 4, 1), (10, 4, 2), (10, 0, 2), (10, 8, 2), (6, 4, 2), (11, 4, 2),
                     (6, 4, 1), (12, 4, 1), (10, 4, 3, 2), (9, 4, 4, 2), (10, 10, 2, 1), (6, 2, 2, 16), (11, 2, 2, 16),
                     (10, 4, 2, 2), (6, 0, 2, 2), (11, 18, 2, 2), (0, 4, 1), (47, 4, 1), (48, 4, 1), (49, 4, 1)]:
            with self.subTest(rect=rect):
                panel = field(45, *rect)
                self.assertAlmostEqual(ratio, self.ratio(panel, heavier))
                self.assertAlmostEqual(1 / ratio, self.ratio(heavier, panel))
                self.assertLess(self.ratio(panel, field(38)), 0.94)
                self.assertLess(self.ratio(panel, field(45, 13, 2, 3, 16, 28)), 0.94)
        self.assertGreater(self.ratio(field(45, 10, 4, 4, 2), heavier), 1.06)
        for level in (96, 130, 141):
            self.assertGreater(self.ratio(plain, field(45, 10, 4, 1, 12, level)), 1)
        self.assertLess(self.ratio(field(45, 10, 4, 1, 12, 130, limit=20), field(45, limit=20)), 0.94)
        for x in (6, 11):
            self.assertGreater(self.ratio(plain, field(45, x, 2, 2, 16)), 1.06)
        self.assertGreater(self.ratio(plain, field(45, 7, 4, 2, joined=True)), 1.06)
        for shade in range(130, 142):
            with self.subTest(shade=shade):
                split = field(45, 10, 4, 2, 12, shade)
                self.assertGreater(self.ratio(plain, split), 1.06)

    def test_clipped_stroke_with_core_outside_box(self):
        pixels = [(28,) * 3] * 1000
        for y in range(2, 18):
            pixels[y * 50 + 3] = pixels[y * 50 + 35] = (255,) * 3
        for y in range(3):
            pixels[y * 50 + 48] = (72,) * 3
        image, _, color = self.crop(pixels, (255,) * 3)
        box = (0, 0, 49, 20)
        self.assertEqual(33, reader["profile"](image, box, color)["width"])
        for y in range(3):
            pixels[y * 50 + 49] = color
        self.assertEqual(46, reader["profile"](image, box, color)["width"])

    def test_clipped_fringe_continues_to_a_core_beyond_the_first_outside_pixel(self):
        pixels = [(28,) * 3] * 1000
        for y in range(2, 18):
            pixels[y * 50 + 3] = pixels[y * 50 + 35] = (255,) * 3
        for y in range(3):
            pixels[y * 50 + 47:y * 50 + 50] = [(72,) * 3, (72,) * 3, (255,) * 3]
        image, _, color = self.crop(pixels, (255,) * 3)
        self.assertEqual(45, reader["profile"](image, (0, 0, 48, 20), color)["width"])

    def test_vertical_fringe_can_reach_a_core_outside_the_crop_without_counting_it(self):
        for top, extra, width in product((True, False), (0, 2), (1, 2)):
            with self.subTest(top=top, extra=extra, width=width):
                height = 21 + extra
                pixels = [(28,) * 3] * (50 * height)

                def row(y):
                    return (y if top else height - 1 - y) * 50

                for y in range(3 + extra, 19 + extra):
                    pixels[row(y) + 4] = pixels[row(y) + 14] = (255,) * 3
                for y in range(1, 4 + extra):
                    pixels[row(y) + 30:row(y) + 30 + width] = [(96,) * 3] * width
                image = SimpleNamespace(width=50, height=height, getpixel=lambda xy: pixels[xy[1] * 50 + xy[0]])
                box = (0, 1 + extra if top else 0, 50, 20)
                self.assertEqual(11, reader["profile"](image, box, (255,) * 3)["width"])
                pixels[row(0) + 30 + width - 1] = (255,) * 3
                mass, first, last, _, _ = reader["profile"](image, box, (255,) * 3, details=True)
                self.assertEqual(26 + width, last - first + 1)
                self.assertAlmostEqual(32 + 3 * width * (96 - 28) / 227, mass)

    def test_missing_dot_above_one_of_four_stems_still_fails_weight(self):
        def letters(missing):
            pixels = [(28,) * 3] * 1000
            for x in (4, 14, 24, 34):
                for y in range(8, 12):
                    pixels[y * 50 + x] = (255,) * 3
                if not missing or x != 14:
                    for y in (4, 5):
                        pixels[y * 50 + x:y * 50 + x + 2] = [(110,) * 3] * 2
            return self.crop(pixels, (255,) * 3)

        self.assertLess(self.ratio(letters(False), letters(True)), .94)

    def test_a_missing_horizontal_hairline_between_stems(self):
        def bars(marked):
            def shade(x, y):
                if marked and y == 10 and 7 <= x < 12:
                    return 130
                return 255 if 6 <= y <= 13 and x in (4, 14) else 28
            return self.crop([(shade(x, y),) * 3 for y in range(20) for x in range(50)], (255,) * 3)

        self.assertLess(self.ratio(bars(True), bars(False)), .94)
        self.assertGreater(self.ratio(bars(False), bars(True)), 1.06)

    def test_swapping_crops_preserves_the_reading_and_reverses_the_weight_change(self):
        def field(edge, marked=False):
            def shade(x, y):
                if x >= 40 or not 2 <= y <= 17:
                    return 28
                if marked and x in (10, 20, 30):
                    return 94
                return {3: edge, 4: 255, 5: edge}.get(x % 10, 28)
            return self.crop([(shade(x, y),) * 3 for y in range(20) for x in range(50)], (255,) * 3)

        web, thin, marked = field(123), field(110), field(110, True)
        self.assertAlmostEqual(.941035, self.ratio(web, thin), places=6)
        forward, reverse = self.ratio(web, marked), self.ratio(marked, web)
        self.assertAlmostEqual(1.060169, forward, places=6)
        self.assertLess(reverse, 1)
        self.assertAlmostEqual(1, forward * reverse)

    def test_three_horizontal_bars_between_four_stems_still_count(self):
        def field(marked):
            def shade(x, y):
                if marked and y == 10 and any(i <= x < i + 7 for i in (6, 16, 26)):
                    return 130
                if x >= 40 or not 2 <= y <= 17:
                    return 28
                return {3: 130, 4: 255, 5: 130}.get(x % 10, 28)
            return self.crop([(shade(x, y),) * 3 for y in range(20) for x in range(50)], (255,) * 3)

        self.assertGreater(self.ratio(field(False), field(True)), 1.06)
        self.assertLess(self.ratio(field(True), field(False)), .94)

    def test_two_row_bar_at_fringe_contrast(self):
        def bar(level):
            def shade(x, y):
                if 6 <= x <= 12 and 9 <= y <= 10:
                    return level
                if x >= 20 or not 2 <= y <= 17:
                    return 28
                return {3: 130, 4: 255, 5: 130}.get(x % 10, 28)
            return self.crop([(shade(x, y),) * 3 for y in range(20) for x in range(50)], (255,) * 3)

        plain, faint, bright = bar(28), bar(130), bar(131)
        for a, b, mass in ((plain, faint, 14 * 102 / 227), (faint, bright, 14 / 227)):
            with self.subTest(mass=mass):
                for left, right in ((a, b), (b, a)):
                    x, y = reader["paired"](left, right, details=True)
                    self.assertAlmostEqual(mass, abs(y[0] - x[0]))
                    change = abs(y[-1] / x[-1] - 1)
                    if a is plain:
                        self.assertGreater(change, .06)
                    else:
                        self.assertLess(change, .001)

    def test_crossbar_thick_enough_to_look_like_paper(self):
        def field(left, right, height, level):
            def shade(x, y):
                if left <= x <= right and 9 <= y < 9 + height:
                    return level
                if x >= 20 or not 2 <= y <= 17:
                    return 28
                return {3: 130, 4: 255, 5: 130}.get(x % 10, 28)
            return self.crop([(shade(x, y),) * 3 for y in range(20) for x in range(50)], (255,) * 3)

        plain = field(6, 12, 0, 28)
        for height, level in product((3, 4), (130, 135, 142)):
            with self.subTest(height=height, level=level):
                marked = field(6, 12, height, level)
                a, b = reader["paired"](plain, marked, details=True)
                self.assertEqual((3, 15), a[1:3])
                self.assertEqual(a[1:3], b[1:3])
                self.assertAlmostEqual(7 * height * (level - 28) / 227, b[0] - a[0])
                self.assertAlmostEqual(b[0] / a[0], b[-1] / a[-1])
                self.assertLess(a[-1] / b[-1], .94)
                self.assertEqual((b, a), reader["paired"](marked, plain, details=True))
        for left, right, level in ((7, 11, 130), (6, 11, 130), (7, 12, 130), (6, 12, 96)):
            with self.subTest(left=left, right=right, level=level):
                patch = field(left, right, 3, level)
                self.assertAlmostEqual(1, self.ratio(plain, patch))
                self.assertAlmostEqual(1, self.ratio(patch, plain))

    def test_longer_bar_keeps_the_ink_it_shares_with_a_shorter_one(self):
        def bar(left, right, dy, level):
            def shade(x, y):
                if left <= x <= right and 9 <= y - dy <= 10:
                    return level
                if x >= 20 or not 2 <= y <= 17:
                    return 28
                return {3: 130, 4: 255, 5: 130}.get(x % 10, 28)
            return self.crop([(shade(x, y),) * 3 for y in range(20) for x in range(50)], (255,) * 3)

        for level, lo, hi in ((130, 6, 12), (135, 7, 11)):
            full = bar(lo, hi, 0, level)
            for cut, dy in product((1, 2), range(-2, 3)):
                for left, right in ((lo + cut, hi), (lo, hi - cut)):
                    short = bar(left, right, dy, level)
                    with self.subTest(level=level, dy=dy, left=left, right=right):
                        a, b = reader["paired"](short, full, details=True)
                        self.assertAlmostEqual(2 * cut * (level - 28) / 227, b[0] - a[0])
                        self.assertLess(b[-1] / a[-1], 1.06)
                        self.assertEqual((b, a), reader["paired"](full, short, details=True))

    def test_hairline_clipped_by_stem_band_loses_only_the_clipped_rows(self):
        def crop(count, top, level):
            def shade(x, y):
                if not 2 <= y <= 17 or x >= count * 10:
                    return 28
                if x == 10 and top <= y < top + 12:
                    return level
                return {3: 130, 4: 255, 5: 130}.get(x % 10, 28)
            return self.crop([(shade(x, y),) * 3 for y in range(20) for x in range(50)], (255,) * 3)

        for count, top in product(range(2, 5), range(2, 7)):
            original = crop(count, top, 141)
            for dy, level in product(range(-3, 4), (141, 142)):
                with self.subTest(count=count, top=top, dy=dy, level=level):
                    shifted = crop(count, top + dy, level)
                    visible = min(18, top + dy + 12) - max(2, top + dy)
                    a, b = reader["paired"](original, shifted, details=True)
                    self.assertAlmostEqual((visible * (level - 28) - 12 * (141 - 28)) / 227, b[0] - a[0])
                    self.assertLess(abs(b[-1] / a[-1] - 1), .06)
                    self.assertEqual((b, a), reader["paired"](shifted, original, details=True))

    def test_matching_hairlines_can_straddle_half_contrast(self):
        def field(stems, shade, edge=130, panel=False, dx=0, dy=0, bars=2):
            def pixel(x, y):
                if not 2 <= y <= 17 or x >= stems * 10:
                    return 28
                if 4 <= y - dy <= 15 and x - dx in range(10, (bars + 1) * 10, 10):
                    return shade
                if panel and x == 30 and 4 <= y <= 15:
                    return 96
                return {3: edge, 4: 255, 5: edge}.get(x % 10, 28)
            return self.crop([(pixel(x, y),) * 3 for y in range(20) for x in range(50)], (255,) * 3)

        for count in (2, 3, 4):
            bars = 2 if count == 4 else 1
            faint = field(count, 141, bars=bars)
            for dx, dy, shade in product(range(-2, 3), range(-2, 3), (141, 142)):
                bright = field(count, shade, dx=dx, dy=dy, bars=bars)
                for a, b in ((faint, bright), (bright, faint)):
                    with self.subTest(count=count, dx=dx, dy=dy, shade=shade, reversed=a is bright):
                        x, y = reader["paired"](a, b, details=True)
                        self.assertLess(abs(y[-1] / x[-1] - 1), 0.001)
                        self.assertAlmostEqual(12 * bars * (shade - 141) / 227, abs(y[0] - x[0]))
        self.assertAlmostEqual(1.0208, self.ratio(field(4, 130, bars=1), field(4, 180, bars=1)), delta=.0001)

        # Shared hairlines should not prevent removing an unrelated one-sided fill.
        heavier = field(4, 142, edge=146)
        ratio = self.ratio(field(4, 141), heavier)
        self.assertGreater(ratio, 1.06)
        self.assertAlmostEqual(ratio, self.ratio(field(4, 141, panel=True), heavier))

    def test_uniform_gray_fringe_at_the_crop_boundary(self):
        def pixel(pos):
            x, y = pos
            if not 2 <= y <= 17:
                return (28,) * 3
            if x in (2, 34, 50):
                return (255,) * 3
            return ((130 if x in (48, 49) else 28),) * 3

        image = SimpleNamespace(width=51, height=20, getpixel=pixel)
        profile = reader["profile"](image, (0, 0, 49, 20), (255,) * 3)
        self.assertEqual(47, profile["width"])
        self.assertAlmostEqual(32 + 16 * 102 / 227, profile["mass"], places=2)

    def test_separate_crossbars_and_a_narrow_panel(self):
        pixels = [(28,)*3] * 1000
        for y in (3, 5, 7, 9, 12):
            pixels[y*50+5:y*50+11] = [(126,)*3] * 6
        self.assertFalse(reader["textured"](pixels, 50, (225,)*3))
        for y in range(20):
            pixels[y*50+20:y*50+23] = [(48,)*3] * 3
        self.assertTrue(reader["textured"](pixels, 50, (225,)*3))

    def test_gradient_through_a_stroke(self):
        pale, blue, ink = (242, 244, 249), (22, 187, 242), (225,)*3
        amount = reader["gradient"](pale, blue, ink)
        for x in range(11):
            for alpha in (0, .35, .75, 1):
                pixel = tuple(round(alpha*c + (1-alpha)*(a+(b-a)*x/10)) for a, b, c in zip(pale, blue, ink))
                self.assertAlmostEqual(alpha, amount(pixel), delta=.03)
        self.assertIsNone(amount((200, 30, 30)))
        self.assertIsNone(reader["gradient"]((250,)*3, (210,)*3, (33,)*3))

    def test_empty_and_ink_dominated_crops(self):
        gold = (246, 202, 117)
        image = SimpleNamespace(width=50, height=20, getpixel=lambda xy: gold if xy[0] < 38 else (58, 39, 102))
        crop = image, (0, 0, 50, 20), gold
        result = reader["paired"](crop, crop)
        self.assertEqual((result[0]["paper"], result[0]["width"], result[0]["weight"]), ("local", 38, 20.0))
        self.assertIsNone(reader["profile"](image, (50, 0, 1, 1), gold))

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
                return self.crop(pixels, ink)

            base = field(False, 0)
            contrast = max(abs(c-b) for c, b in zip(ink, colors[0]))
            self.assertAlmostEqual(self.ratio(base, field(True, 0)), 1, delta=max(.01, 1/contrast), msg=trial)
            self.assertGreaterEqual(self.ratio(base, field(True, 1)), 1.06, trial)

    def test_extra_shade_or_distinct_edges_do_not_hide_a_heavier_stroke(self):
        paper, ink = (250,) * 3, (33,) * 3

        def weight(tints, edge, thicker):
            field = iter(tints + [paper] * (506 - len(tints)) + [(74, 144, 217)] * 302)
            stroke = (edge, ink, ink if thicker else edge)
            return self.crop([stroke[x % 10 - 3] if 2 <= y <= 17 and x < 40 and 3 <= x % 10 <= 5
                                else next(field) for y in range(20) for x in range(50)], ink)

        for shade in (136, 238, 232, 224):
            edge = (shade,) * 3
            base = weight([], edge, False)
            for tints in ([(255, 217, 212)]*96 + [(232,)*3], [(232, 224, 224)]*80 + [(255, 217, 212)]*40,
                          [(208,)*3]*204, [(212, 232, 255)]*156):
                self.assertAlmostEqual(self.ratio(base, weight(tints, edge, False)), 1, delta=.025)
                self.assertGreaterEqual(self.ratio(base, weight(tints, edge, True)), 1.06)


    def test_plain_fallback_and_translucent_hairlines_are_symmetric(self):
        seed = 2203

        def pick(n):
            nonlocal seed
            seed = (1664525 * seed + 1013904223) & 0xffffffff
            return (seed >> 8) % n

        def crop(values):
            image = SimpleNamespace(width=50, height=20, getpixel=lambda xy: (values[xy[1]*50+xy[0]],)*3)
            return image, (0, 0, 50, 20), (255,)*3

        paired = reader["paired"]
        for _ in range(256):
            bg = 10 + pick(120)
            core = bg + 40 + pick(70)

            def field(extra, band=False):
                return crop([core if 2 <= y <= 17 and 4 <= x % 10 <= 4+extra
                             else bg + (20 if band and y >= 12 else 0)
                             for y in range(20) for x in range(50)])

            plain, art = field(0), field(0, True)
            thin, thick = paired(plain, field(1))
            self.assertGreaterEqual(thick["weight"] / thin["weight"], 1.06)
            a, b = paired(plain, art)
            self.assertEqual((b, a), paired(art, plain))
            self.assertAlmostEqual(a["weight"] / b["weight"], 1., delta=.01)
            weak = crop([bg + pick(4) for _ in range(1000)])
            self.assertIsNone(paired(weak, art))
            self.assertIsNone(paired(art, weak))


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

    def test_crossbar_restoration_never_lowers_valid_local_coverage(self):
        # #3466 review: local paper 28 beside stems (core 39, fringe 33) under a crop whose modal background is 31.
        pixels = [(31,) * 3] * (50 * 20)
        for y in range(2, 7):
            for x in range(20):
                pixels[y * 50 + x] = (28,) * 3
            for x in (4, 14):
                pixels[y * 50 + x] = (39,) * 3
            for x in (3, 5, 13, 15):
                pixels[y * 50 + x] = (33,) * 3
        for y in range(3, 6):
            for x in range(6, 13):
                pixels[y * 50 + x] = (34 if x % 2 == 0 else 37,) * 3
        for y in range(15, 20):
            for x in range(40, 50):
                pixels[y * 50 + x] = (90,) * 3
        profile = reader["profile"](*self.crop(pixels, (39,) * 3))
        self.assertEqual("local", profile["paper"])
        self.assertEqual(13, profile["width"])
        # Local paper 28 gives mass 33.0 over effective width 11 + 2 * (5 / 11) = 131 / 11 -> weight 2.770992 (not 2.577608 from paper 30).
        self.assertAlmostEqual(33.0 / (13 - 2 + 2 * (5 / 11)), profile["weight"], places=6)
