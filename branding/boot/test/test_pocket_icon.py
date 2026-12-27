"""Glassworks Pocket's icon (branding/boot/pocket_icon.py). Standard library only:
python3 -m unittest discover -s branding/boot/test"""
import os
import re
import struct
import sys
import unittest

sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
import app_icon  # noqa: E402
import pocket_icon  # noqa: E402

POCKET = "@mipmap/ic_launcher_pocket"


class PocketIconTest(unittest.TestCase):
    def test_the_vectors_are_the_generators_output(self):
        for rel, text in pocket_icon.outputs().items():
            with open(os.path.join(app_icon.RES, rel), encoding="utf-8") as f:
                self.assertEqual(f.read(), text, f"{rel}: run python3 branding/boot/pocket_icon.py")

    def test_only_pocket_has_it(self):
        with open(os.path.join(os.path.dirname(app_icon.RES), "AndroidManifest.xml"), encoding="utf-8") as f:
            tags = re.findall(r"<([a-z-]+)\s([^<>]*)>", f.read())
        icons = {(tag, name): icon for tag, text in tags for icon in re.findall(r'android:icon="([^"]*)"', text)
                 for name in (re.findall(r'android:name="([^"]*)"', text) if tag != "application" else [""])}
        self.assertEqual({
            ("application", ""): "@mipmap/ic_launcher",
            ("activity", "dev.glassworks.pocket.PocketActivity"): POCKET,
            ("activity-alias", "dev.glassworks.generic.Pocket"): POCKET,
        }, icons)

    def test_a_png_at_every_density(self):
        for density, px in app_icon.PNGS.items():
            with open(os.path.join(app_icon.LEGACY_RES, f"mipmap-{density}", "ic_launcher_pocket.png"), "rb") as f:
                head = f.read(24)
            self.assertEqual((b"\x89PNG", (px, px)), (head[:4], struct.unpack(">II", head[16:24])), density)
            self.assertFalse(
                os.path.exists(os.path.join(app_icon.RES, f"mipmap-{density}", "ic_launcher_pocket.png")),
                f"mipmap-{density}/ic_launcher_pocket.png belongs in src/legacy/res, not src/main/res",
            )

    def test_it_stays_inside_what_android_shows(self):
        x, y, w, h, _ = pocket_icon.PLATE
        corners = [(x, y), (x + w, y), (30, 108), (90, 108)]
        reach = max(((a - 60) ** 2 + (b - 60) ** 2) ** 0.5 for a, b in corners) + pocket_icon.EDGE_WIDTH / 2
        self.assertLess(reach * pocket_icon.ICON_SCALE, 33.0, "the 66 dp every launcher's mask keeps")
        self.assertLess(reach * pocket_icon.SPLASH_UNIT_DP, 96.0, "the splash's circle of 192 dp")


if __name__ == "__main__":
    unittest.main()
