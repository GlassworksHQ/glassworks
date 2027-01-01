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
from unittest import mock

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

    def select(self, options, state="Off", was=("Off", "Clock")):
        """What counts, and what's printed, when a select that had [was] with Off chosen has [options] and [state] now."""
        def side(o, v): return STORED, {"device": SEEN["device"], "entities": {"sleep": dict(ENTITY, type="SelectInfo", options=list(o), state={"state": v})}}
        out = io.StringIO()
        with contextlib.redirect_stdout(out):
            bad = U.compare("After", side(was, "Off"), side(options, state))
        return bad, out.getvalue()

    def test_an_option_added_to_a_select_is_said_and_no_failure(self):
        for options in (("Off", "Clock", "Dim"), ("Off", "Dim", "Clock")):
            with self.subTest(options):
                bad, said = self.select(options)
                self.assertEqual(bad, [])
                self.assertIn("new      option Dim of entity sleep", said)

    def test_any_other_change_of_a_select_counts(self):
        for what, options, state, says in (("removed", ("Off",), "Off", ["options"]), ("renamed", ("Off", "Dim"), "Off", ["options"]),
                                           ("reordered", ("Clock", "Off"), "Off", ["options"]), ("none left", (), "Off", ["options"]),
                                           ("another chosen", ("Off", "Clock"), "Clock", ["state"]),
                                           ("added and chosen", ("Off", "Clock", "Dim"), "Dim", ["options", "state"])):
            with self.subTest(what):
                bad, said = self.select(options, state)
                self.assertEqual(len(bad), len(says), bad)
                for w, line in zip(says, bad):
                    self.assertIn(f"CHANGED  entity sleep, {w}", line)
                self.assertNotIn("new      option", said)

    def test_no_secret_is_printed(self):
        bad, said = self.compare(lambda stored, seen: stored.update({"auth|refresh_token": ("string", "another-secret")}))
        self.assertEqual(len(bad), 1)
        self.assertNotIn("secret", "".join(bad) + said)


class OwnStops(unittest.TestCase):
    """The shards' count of failed starts: the script's own force-stops move it where the app can't ask why it ended."""
    def compare(self, a, b, own_stops=True, key="glassworks_shard_sentinel|strikes"):
        side = lambda v: (STORED | ({} if v is None else {key: v}), None)  # noqa: E731
        with contextlib.redirect_stdout(io.StringIO()):
            return U.compare("After", side(a), side(b), own_stops)

    def test_one_start_counted_or_cleared_is_the_scripts_doing(self):
        self.assertEqual(self.compare(("int", "0"), ("int", "1")), [])
        self.assertEqual(self.compare(("int", "1"), ("int", "0")), [])

    def test_it_counts_where_the_app_can_ask_why_it_ended(self):
        self.assertEqual(len(self.compare(("int", "0"), ("int", "1"), own_stops=False)), 1)

    def test_any_other_change_of_it_counts(self):
        for a, b in ((("int", "0"), ("int", "2")), (("int", "1"), None), (("int", "0"), ("string", "1"))):
            with self.subTest(f"{a} {b}"):
                self.assertEqual(len(self.compare(a, b)), 1)

    def test_no_other_value_gets_that(self):
        for key in ("glassworks_shard_sentinel|paused", "glassworks_shard_sentinel|off.photos", "kiosk|vitro_crash_strikes", "kiosk|strikes"):
            with self.subTest(key):
                self.assertEqual(len(self.compare(("int", "0"), ("int", "1"), key=key)), 1)


class Setup(unittest.TestCase):
    """What the script taps, screen by screen: the words are from runs on emulators."""
    BEHIND = [("Living room", 100, 90), ("Kitchen light 0", 100, 200)]

    def tap(self, *words, engine="vitro", picked=False):
        got = U.next_tap([w if isinstance(w, tuple) else (w, 300, 10 * i) for i, w in enumerate(words)], engine, picked)
        return got and got[0]

    def test_the_welcome_before_the_login_page_under_it(self):
        self.assertEqual(self.tap("Made-up login", "Log in", "Welcome to Glassworks", "Get started"), "Get started")
        self.assertEqual(self.tap("Log in", "Back", "Scan to sign in", "Sign in on this panel instead"), "Sign in on this panel instead")
        self.assertEqual(self.tap("Made-up login", "Log in"), "Log in")

    def test_a_sentence_that_starts_with_open_is_no_button(self):
        step = ("Add it in Home Assistant", "Open Home Assistant on your phone or computer, then:", "Settings", "Do this later", "More")
        self.assertEqual(self.tap(*step), "Do this later")
        self.assertEqual(self.tap(step[0], step[1]), None)
        self.assertEqual(self.tap("Open Home Assistant", "Back"), "Open")  # a dashboard may have that name

    def test_the_engine_is_picked_once_and_is_the_one_asked_for(self):
        ask = (*self.BEHIND, "Familiar", "Faster", "Continue")
        self.assertEqual(self.tap(*ask), "Faster")
        self.assertEqual(self.tap(*ask, engine="web"), "Familiar")
        self.assertEqual(self.tap(*ask, picked=True), "Continue")
        self.assertEqual(self.tap(*ask, engine="web", picked=True), "Continue")

    def test_the_last_screen_opens_the_dashboard_by_its_name(self):
        self.assertEqual(self.tap(*self.BEHIND, "Open Clarity", picked=True), "Open")

    def test_the_row_that_makes_it_the_home_app_is_left_alone(self):
        self.assertEqual(self.tap(*self.BEHIND, "Make it feel built in", "Open by itself", "Turn on", "Continue", "More"), "Continue")
        self.assertEqual(self.tap("Open by itself, Starts with your dashboard, also after a power cut., Turn on", "Continue", picked=True), "Continue")
        self.assertIsNone(self.tap("Open by itself, Starts with your dashboard, also after a power cut., Turn on", picked=True))

    def test_nothing_on_the_dashboard(self):
        self.assertIsNone(self.tap(*self.BEHIND, "Opening hours", picked=True))

    def test_the_older_setup_right_of_its_list(self):
        steps = [("Panes", 80, 100), ("Dashboard", 80, 200), ("Continue", 90, 300)]
        self.assertIsNone(self.tap(*steps))
        self.assertEqual(U.next_tap([*steps, ("Continue", 700, 500)], "vitro", False), ("Continue", 700, 500))


class OnTheScreen(unittest.TestCase):
    def test_a_view_counts_only_while_it_is_visible(self):
        dump = "    View Hierarchy:\n      android.widget.FrameLayout{9a1 V.E...... ........ 0,0-800,1280}\n        dev.x.photos.PhotoView{1f2e3d %s.E...... ........ 0,0-800,1280}\n"
        self.assertTrue(U.visible(".photos.PhotoView", dump % "V"))
        self.assertFalse(U.visible(".photos.PhotoView", dump % "G"))
        self.assertFalse(U.visible(".photos.PhotoView", "    View Hierarchy:\n"))

    def test_the_screensaver_has_time_to_draw_before_its_picture(self):
        """Android lists a view as visible from the moment it's added: a picture right then can still show the dashboard."""
        did = []

        class Emu:
            def shows(self, view): return did.append("looked") or did.count("looked") > 2
            def shot(self, name): did.append(name)
        with mock.patch.object(U.time, "sleep", lambda s: did.append(s)), contextlib.redirect_stdout(io.StringIO()):
            self.assertEqual(U.screensaver(Emu(), ".photos.PhotoView"), [])
        self.assertEqual(did[-1], "4-screensaver")
        self.assertGreaterEqual(did[-2] if isinstance(did[-2], (int, float)) else 0, 3, did)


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


class Seeds(unittest.TestCase):
    """What's written into the old version, in the app's own file format."""
    class Emu:
        package = "p"

        def __init__(self, files): self.files, self.pushed = files, None

        def sh(self, cmd, **k):
            if cmd.endswith("ls shared_prefs"):
                return "\n".join(self.files)
            name = cmd.split("> shared_prefs/")[1].split("'")[0]
            self.files[name] = self.pushed
            return ""

        def adb(self, *a, binary=False, **k):
            if a[0] == "push":
                with open(a[1], "rb") as f:
                    self.pushed = f.read()
                return ""
            return self.files[a[-1].split("/")[-1]]

    def test_an_app_file_keeps_the_rest(self):
        emu = self.Emu({"kiosk.xml": b'<map><float name="zoom" value="1.0" /><string name="url">x</string></map>'})
        U.write_settings(emu, {"zoom": 1.25, "wake_word": "hey_mycroft"})
        root = U.ET.fromstring(emu.files["kiosk.xml"])
        self.assertEqual({e.get("name"): (e.tag, e.get("value") or e.text) for e in root},
                         {"url": ("string", "x"), "zoom": ("float", "1.25"), "wake_word": ("string", "hey_mycroft")})

    def test_a_file_the_app_has_not_made_yet(self):
        emu = self.Emu({"kiosk.xml": b"<map />"})
        U.write_settings(emu, U.ENERGY, "vitro_energy")
        self.assertEqual({e.get("name"): e.text for e in U.ET.fromstring(emu.files["vitro_energy.xml"])}, U.ENERGY)
        self.assertEqual(emu.files["kiosk.xml"], b"<map />")

    def test_the_made_up_sign_in_names_itself(self):
        got = U.json.loads(U.signed_in(b'{"access_token": "clarity-access", "expires_in": 5}'))
        head, body, _ = got["access_token"].split(".")
        self.assertEqual(U.json.loads(U.base64.urlsafe_b64decode(body + "=" * (-len(body) % 4))), {"iss": "update-check"})
        self.assertEqual((U.base64.urlsafe_b64decode(head + "="), got["expires_in"]), (b"{}", 5))

    def test_a_held_answer_waits_and_the_next_one_does_not(self):
        given = []
        with tempfile.TemporaryDirectory() as d:
            flag = os.path.join(d, "hold")
            handler = U.held(lambda c, m: given.append(m), flag, wait=lambda s: U.time.sleep(.01))
            open(flag, "w").close()
            handler(None, 1)
            U.time.sleep(.05)
            self.assertEqual(given, [])
            os.unlink(flag)
            for t in U.threading.enumerate():
                if t is not U.threading.current_thread():
                    t.join(2)
            handler(None, 2)
            self.assertEqual(given, [1, 2])
            with open(f"{flag}.log") as f:
                self.assertEqual(f.read().split(), ["held", "given"])

    def test_the_stored_dashboard(self):
        with contextlib.redirect_stdout(io.StringIO()):
            self.assertEqual(U.from_storage(True, ["held"], True), [])
            self.assertEqual(U.from_storage(False, ["held"], False), [])
            self.assertIn("MISSING", U.from_storage(False, ["held"], True)[0])
            self.assertIn("UNKNOWN", U.from_storage(True, [], True)[0])
            self.assertIn("UNKNOWN", U.from_storage(True, ["held", "given"], True)[0])

    def test_what_has_to_be_there_before_the_update(self):
        old, web, vitro = U.seeded("vitro", False), U.seeded("web", True), U.seeded("vitro", True)
        self.assertIn("kiosk|wake_word", old)
        self.assertFalse([k for k in old if "energy" in k or "sound_url" in k])
        self.assertIn("kiosk|wake_sound_url", web)
        self.assertNotIn("ha_page_storage|copy", web)
        self.assertIn("ha_page_storage|copy", vitro)
        self.assertEqual(len([k for k in vitro if k.startswith("vitro_energy|")]), 3)


if __name__ == "__main__":
    unittest.main()
