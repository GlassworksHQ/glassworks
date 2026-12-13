"""The Rockchip splash (branding/boot/formats.py, splash "rockchip-rsce"): an 8-bit RLE8 BMP of the
portrait panel, for U-Boot's logo.bmp and logo_kernel.bmp. Needs Pillow, numpy and pyoxipng (README,
Rebuild), so it is skipped where they aren't installed, like CI's standard-library step:
python3 -m unittest discover -s branding/boot/test"""
import importlib.util
import io
import os
import struct
import sys
import unittest

sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
from target import Target  # noqa: E402

HAVE = all(importlib.util.find_spec(m) for m in ("numpy", "PIL", "oxipng"))


def decode_rle8(data, width, height):
    """Rows (top-down) of palette indices from an RLE8 stream, written from the BMP spec's RLE8
    rules, independent of formats.py and Pillow. Bottom-up: the first row in the file is the last."""
    rows, row, i = [], [], 0
    while i < len(data):
        n, v = data[i], data[i + 1]
        i += 2
        if n:
            row += [v] * n
        elif v == 0:
            rows.append(row + [0] * (width - len(row)))
            row = []
        elif v == 1:
            break
        elif v == 2:
            raise AssertionError("delta run")
        else:
            row += list(data[i:i + v])
            i += v + (v & 1)
    assert len(rows) == height, (len(rows), height)
    return rows[::-1]


@unittest.skipUnless(HAVE, "needs Pillow, numpy and pyoxipng")
class RockchipSplashTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        global np, Image, formats
        import numpy as np
        from PIL import Image, ImageDraw
        import formats
        cls.target = Target("Test Panel", 640, 400, splash="rockchip-rsce")
        img = Image.new("RGB", cls.target.screen, formats.BG)
        d = ImageDraw.Draw(img)
        d.rectangle((100, 80, 300, 200), fill=(61, 62, 66))
        d.ellipse((350, 100, 500, 300), fill=(200, 210, 220))
        d.line((0, 399, 639, 0), fill=(17, 18, 22), width=3)
        cls.landscape = img
        cls.bmp = formats.rockchip_bmp(cls.target, img)

    def test_upright_indexed_bmp(self):
        target = Target("Portrait", 750, 1334, splash="rockchip-rsce-rgb8")
        img = Image.new("RGB", target.screen, (10, 20, 30))
        img.putpixel((0, 1333), (250, 240, 230))
        bmp = formats.rockchip_bmp(target, img)
        self.assertEqual(len(bmp), 1004248)
        self.assertEqual(struct.unpack_from("<iiHHII", bmp, 18), (750, 1334, 1, 8, 0, 1003170))
        self.assertEqual(bmp[1078], 1)
        self.assertEqual(bmp[1828:1830], bytes(2))
        self.assertEqual(Image.open(io.BytesIO(bmp)).convert("RGB").tobytes(), img.tobytes())
        self.assertEqual(formats.check_rockchip_bmp(target, bmp, img), [])
        self.assertTrue(formats.check_rockchip_bmp(target, bmp[:-1], img))

    def test_header_matches_the_stock_layout(self):
        b = self.bmp
        self.assertEqual(b[:2], b"BM")
        size, pixels = struct.unpack_from("<I", b, 2)[0], struct.unpack_from("<I", b, 10)[0]
        hs, w, h, planes, bpp, comp, isz, xp, yp, used, imp = struct.unpack_from("<IiiHHIIiiII", b, 14)
        self.assertEqual((size, pixels, hs), (len(b), 1078, 40))
        # turned to the portrait panel; positive height = bottom-up, as stock
        self.assertEqual((w, h, planes, bpp, comp), (400, 640, 1, 8, 1))
        self.assertEqual((isz, xp, yp, used, imp), (len(b) - 1078, 2835, 2835, 256, 256))

    def test_rle_is_the_stock_subset(self):
        ops = formats.rle8_ops(self.bmp[1078:], 400)
        self.assertEqual((ops["other"], ops["eol"], ops["eob"], ops["trailing"]), (0, 640, 1, 0))

    def test_decodes_to_the_picture_turned_clockwise(self):
        rows = decode_rle8(self.bmp[1078:], 400, 640)
        pal = [tuple(self.bmp[54 + 4 * i:54 + 4 * i + 3][::-1]) for i in range(256)]
        ours = np.array([[pal[i] for i in r] for r in rows], np.uint8)
        want = np.asarray(self.landscape.transpose(Image.Transpose.ROTATE_270))
        self.assertTrue(np.array_equal(ours, want))
        # and Pillow agrees, turned back
        land = Image.open(io.BytesIO(self.bmp)).convert("RGB").transpose(Image.Transpose.ROTATE_90)
        self.assertTrue(np.array_equal(np.asarray(land), np.asarray(self.landscape)))

    def test_background_is_index_0(self):
        self.assertEqual(tuple(self.bmp[54:57][::-1]), formats.BG)

    def test_long_rows_split_into_runs_of_255(self):
        self.assertEqual(formats.rle8([np.zeros(600, np.uint8)]), bytes((255, 0, 255, 0, 90, 0, 0, 0, 0, 1)))

    def test_the_check_passes_a_good_splash_and_catches_bad_ones(self):
        self.assertEqual(formats.check_rockchip_bmp(self.target, self.bmp, self.landscape), [])
        flipped = self.bmp[:22] + struct.pack("<i", -640) + self.bmp[26:]
        self.assertTrue(formats.check_rockchip_bmp(self.target, flipped, self.landscape))
        absolute = bytearray(self.bmp)
        absolute[1078:1080] = b"\0\3"   # an absolute run, which the stock file never uses
        self.assertTrue(formats.check_rockchip_bmp(self.target, bytes(absolute), self.landscape))
        other = self.landscape.copy()
        other.putpixel((5, 5), (255, 0, 0))
        self.assertTrue(formats.check_rockchip_bmp(self.target, self.bmp, other))

    def test_more_than_256_colours_are_quantized(self):
        a = np.zeros((400, 640, 3), np.uint8)
        a[..., 0] = np.arange(640)[None, :] % 256
        a[..., 1] = np.arange(400)[:, None] % 256
        img = Image.fromarray(a)
        bmp = formats.rockchip_bmp(self.target, img)
        self.assertEqual(formats.check_rockchip_bmp(self.target, bmp, img), [])


if __name__ == "__main__":
    unittest.main()
