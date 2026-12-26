#!/usr/bin/env python3
"""tools/release/update_check.py without a device: what its comparison lets pass and what it doesn't, and that it runs on
nothing but an emulator."""
import contextlib
import copy
import io
import os
import subprocess
import sys
import tempfile
import unittest

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, os.path.dirname(HERE))
import update_check as U  # noqa: E402

STORED = {"kiosk|zoom": ("float", "1.25"), "kiosk|vitro_starts": ("int", "2"), "auth|refresh_token": ("string", "a-secret"),
          "setup|dashboard_answered": ("boolean", "true")}
ENTITY = {"key": 7, "type": "SwitchInfo", "name": "Assist", "options": None, "off by default": False, "state": {"state": True}}
SEEN = {"device": {"name": "tablet-a1b2c3", "friendly_name": "Tablet", "mac_address": "02:00:00:a1:b2:c3", "model": "T", "manufacturer": "M"},
        "entities": {"voice": ENTITY, "app_memory": dict(ENTITY, type="SensorInfo", state={"state": 120.0})}}


class Comparison(unittest.TestCase):
    def compare(self, change=lambda stored, seen: None):
        """What counts against an update that did [change], and all that was printed."""
        stored, seen = copy.deepcopy(STORED), copy.deepcopy(SEEN)
        change(stored, seen)
        out = io.StringIO()
        with contextlib.redirect_stdout(out):
            bad = U.compare("After", (STORED, SEEN), (stored, seen))
        return bad, out.getvalue()

    def test_the_same_and_what_every_start_writes(self):
        def starts(stored, seen):
            stored["kiosk|vitro_starts"] = ("int", "3")
            seen["entities"]["app_memory"]["state"] = {"state": 141.0}
        for change in (lambda a, b: None, starts):
            bad, said = self.compare(change)
            self.assertEqual(bad, [])
            self.assertIn("4 of 4 stored values", said)

    def test_what_is_new_is_said_and_no_failure(self):
        def more(stored, seen):
            stored["kiosk|timer_sound"] = ("boolean", "true")
            seen["entities"]["timer_sound"] = ENTITY
        bad, said = self.compare(more)
        self.assertEqual(bad, [])
        self.assertIn("kiosk|timer_sound = true", said)
        self.assertIn("entity timer_sound, ON by default", said)

    def test_each_loss_counts(self):
        def gone(stored, seen): del stored["auth|refresh_token"]
        def other(stored, seen): stored["kiosk|zoom"] = ("float", "0.0")
        def retyped(stored, seen): stored["kiosk|zoom"] = ("string", "1.25")
        def renamed(stored, seen): seen["device"]["name"] = "frame-a1b2c3"
        def no_entity(stored, seen): del seen["entities"]["voice"]
        def another_key(stored, seen): seen["entities"]["voice"]["key"] = 8
        def switched(stored, seen): seen["entities"]["voice"]["state"] = {"state": False}
        for change, says in ((gone, "GONE"), (other, "CHANGED"), (retyped, "CHANGED"), (renamed, "device name"), (no_entity, "entity voice"),
                             (another_key, "entity voice, key"), (switched, "entity voice, state")):
            with self.subTest(change.__name__):
                bad, _ = self.compare(change)
                self.assertEqual(len(bad), 1, bad)
                self.assertIn(says, bad[0])

    def test_no_secret_is_printed(self):
        bad, said = self.compare(lambda stored, seen: stored.update({"auth|refresh_token": ("string", "another-secret")}))
        self.assertEqual(len(bad), 1)
        self.assertNotIn("secret", "".join(bad) + said)


class OnTheScreen(unittest.TestCase):
    def test_a_view_counts_only_while_it_is_visible(self):
        dump = "    View Hierarchy:\n      android.widget.FrameLayout{9a1 V.E...... ........ 0,0-800,1280}\n        dev.x.photos.PhotoView{1f2e3d %s.E...... ........ 0,0-800,1280}\n"
        self.assertTrue(U.visible(".photos.PhotoView", dump % "V"))
        self.assertFalse(U.visible(".photos.PhotoView", dump % "G"))
        self.assertFalse(U.visible(".photos.PhotoView", "    View Hierarchy:\n"))


class OnlyAnEmulator(unittest.TestCase):
    def test_a_panel_is_refused_before_anything_is_done_to_it(self):
        """By its serial, and by its properties when something else calls itself an emulator."""
        with tempfile.TemporaryDirectory() as tmp:
            adb, log = os.path.join(tmp, "adb"), os.path.join(tmp, "log")
            with open(adb, "w") as f:
                f.write(f'#!/bin/sh\necho "$@" >> "{log}"\n')
            os.chmod(adb, 0o755)
            for serial, asked in (("0123456789", 0), ("", 0), ("192.0.2.7:5555", 0), ("emulator-5554", 2)):
                with self.subTest(serial):
                    open(log, "w").close()
                    p = subprocess.run([sys.executable, U.__file__, "--old", "a.apk", "--new", "b.apk", "--out", tmp],
                                       env=dict(os.environ, ADB=adb, ANDROID_SERIAL=serial), capture_output=True, text=True, timeout=60)
                    self.assertNotEqual(p.returncode, 0)
                    self.assertIn("only runs on an emulator", p.stderr)
                    with open(log) as f:
                        ran = f.read().splitlines()
                    self.assertEqual(len(ran), asked)
                    self.assertTrue(all("shell getprop" in r for r in ran), ran)


if __name__ == "__main__":
    unittest.main()
