"""opensplit.py: the kiosk's open split, Vitro's build split, the compile state and profile.sh's table (no device)."""
import os
import sys
import unittest

sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
import opensplit as S  # noqa: E402
import perflib as P  # noqa: E402

PKG = "sh.edm.s1kiosk"

# `dumpsys package dexopt` as Android 10 prints it (the S1), the kiosk between two other packages.
ANDROID_10 = f"""Dexopt state:
  [com.android.other]
    path: /data/app/com.android.other-1/base.apk
      arm: [status=verify] [reason=install]
  [{PKG}]
    path: /data/app/{PKG}-Ab12==/base.apk
      arm: [status=speed-profile] [reason=bg-dexopt]
  [com.android.third]
    path: /data/app/com.android.third-1/base.apk
      arm: [status=run-from-apk] [reason=unknown]
"""
# As Android 14's ART service prints it: a location line under each ISA, and the primary ABI marked.
ANDROID_14 = f"""Dexopt state:
  [{PKG}]
    path: /data/app/~~x/{PKG}-y/base.apk
      arm64: [status=verify] [reason=install] [primary-abi]
        [location is /data/app/~~x/{PKG}-y/oat/arm64/base.odex]
"""

FRAME = ('12.5  4242  4243 I Glassworks.Frames: GWPERF {"t":"frame","view":"heavy","at_ms":1000.0,"total":180.5,'
         '"unknown_delay":40.0,"input_handling":0.0,"animation":1.0,"layout_measure":110.5,"draw":20.0,"sync":4.0,'
         '"command_issue":4.0,"swap_buffers":1.0}')
WINDOW = ('13.5  4242  4243 I Glassworks.Frames: GWPERF {"t":"frames","view":"heavy","from_ms":800.0,"to_ms":2100.0,'
          '"ms":1300.0,"ended":"settled","frames":31,"slow":1,"sum":{"unknown_delay":80.0,"input_handling":0.0,'
          '"animation":2.0,"layout_measure":132.5,"draw":40.0,"sync":8.0,"command_issue":8.0,"swap_buffers":2.0,'
          '"total":272.5},"main":{"busy_ms":610.0,"in_frames_ms":190.0,"between_ms":420.0,"longest_between_ms":310.0,'
          '"long_between":2}}')
BUILD = {"t": "vitro-build", "tier": "heavy", "first_pass_ms": 230.1, "chunks": 14, "chunk_make_ms": 980.2,
         "chunk_place_ms": 120.3, "measure": {"passes": 22, "ms": 310.0}, "layout": {"passes": 22, "ms": 90.0},
         "cards": {"tile": {"ms": 120.0, "n": 20}, "entities": {"ms": 420.0, "n": 12}}, "build_done": True}

SIMPLEPERF = """Cmdline: /system/bin/simpleperf record -p 4242 -f 2000 --duration 15
Arch: arm
Event: cpu-clock (type 1, config 0)
Samples: 30000
Event count: 15000000000

Overhead  Tid   Symbol                                                  Shared Object
21.50%    4242  art::interpreter::ExecuteSwitchImplCpp<false, false>(art::interpreter::SwitchImplContext*)  /apex/com.android.runtime/lib/libart.so
9.25%     4242  android.text.StaticLayout.generate                      /system/framework/arm/boot-framework.oat
3.00%     4242  [kernel.kallsyms]                                       [kernel.kallsyms]
"""


class Compile(unittest.TestCase):
    def test_the_kiosks_block_only(self):
        self.assertEqual(S.parse_dexopt(ANDROID_10, PKG), [{"isa": "arm", "status": "speed-profile", "reason": "bg-dexopt"}])

    def test_android_14s_shape(self):
        self.assertEqual(S.parse_dexopt(ANDROID_14, PKG), [{"isa": "arm64", "status": "verify", "reason": "install"}])

    def test_a_compiled_app_has_no_warning(self):
        c = S.compile_state(S.parse_dexopt(ANDROID_10, PKG), "armeabi-v7a")
        self.assertTrue(c["compiled"])
        self.assertIsNone(c["warning"])
        self.assertEqual(c["primary_cpu_abi"], "armeabi-v7a")

    def test_verify_or_run_from_apk_is_flagged(self):
        for status, reason in (("verify", "install"), ("speed-profile", "run-from-apk"), ("run-from-apk", "unknown")):
            with self.subTest(status=status, reason=reason):
                c = S.compile_state([{"isa": "arm", "status": status, "reason": reason}], "null")
                self.assertFalse(c["compiled"])
                self.assertIn(f"status {status}, reason {reason}", c["warning"])
                self.assertIsNone(c["primary_cpu_abi"])

    def test_android_that_doesnt_say(self):
        c = S.compile_state(S.parse_dexopt("", PKG), None)
        self.assertIsNone(c["compiled"])
        self.assertIsNone(c["warning"])
        self.assertIn("Android didn't say", S.compile_line(c))

    def test_a_form_it_doesnt_read_is_unknown(self):
        # Listed, but not in the `isa: [status=…] [reason=…]` form (Android 7 and 8 print theirs otherwise): unknown.
        text = f"Dexopt state:\n  [{PKG}]\n    Instruction Set: arm\n      path: /data/app/{PKG}-1/base.apk\n"
        self.assertIsNone(S.parse_dexopt(text, PKG))
        c = S.compile_state(S.parse_dexopt(text, PKG), "armeabi-v7a")
        self.assertIsNone(c["compiled"])
        self.assertIn("in a form Clarity doesn't read", c["warning"])
        self.assertEqual(c["dexopt"], [])

    def test_a_profile_not_written_is_noted(self):
        c = S.compile_state([{"isa": "arm", "status": "speed-profile", "reason": "cmdline"}], None, clarity_compiled=True,
                            profile_installer_result=-1, compile_said="Success", odex_bytes=564000)
        self.assertTrue(c["compiled"])
        self.assertIn("ProfileInstaller answered -1", c["notes"][0])
        self.assertIn("compiled code 0.6 MB", S.compile_line(c))
        self.assertIn("Note: ProfileInstaller answered -1", S.compile_line(c))

    def test_clarity_compiled_it(self):
        before = [{"isa": "arm", "status": "verify", "reason": "install"}]
        c = S.compile_state([{"isa": "arm", "status": "speed-profile", "reason": "cmdline"}], "armeabi-v7a",
                            before=before, clarity_compiled=True, profile_installer_result=1, compile_said="Success")
        self.assertEqual((c["before"], c["clarity_compiled"], c["compile_said"], c["compiled"]), (before, True, "Success", True))
        self.assertEqual(S.compile_line(c), "Graded compiled: speed-profile (cmdline, arm, armeabi-v7a). Clarity compiled "
                                            "the app before the runs, as an update does, from verify (install).")

    def test_a_compile_that_didnt_take_says_so(self):
        c = S.compile_state([{"isa": "arm", "status": "verify", "reason": "install"}], None, clarity_compiled=True,
                            compile_said="Failure: dex2oat failed")
        self.assertFalse(c["compiled"])
        self.assertIn("Clarity's compile didn't take (Failure: dex2oat failed)", c["warning"])

    def test_as_installed(self):
        c = S.compile_state(S.parse_dexopt(ANDROID_14, PKG), "arm64-v8a")
        self.assertIn("Run without --no-compile", c["warning"])
        self.assertEqual(S.compile_line(c), "Graded as installed (--no-compile): verify (install, arm64, arm64-v8a).")
        self.assertIsNone(S.compile_line(None))                     # a run from before it was recorded


class NativeLines(unittest.TestCase):
    def test_frame_and_window_lines_into_a_view(self):
        entry = {}
        for line in (FRAME, WINDOW):
            S.attach_native(P.gwperf_payload(P.parse_logcat_line(line)["msg"]), entry)
        fs = entry["frame_split"]
        self.assertEqual(fs["slow"][0]["total"], 180.5)
        self.assertNotIn("view", fs["slow"][0])
        self.assertEqual(fs["window"]["main"]["between_ms"], 420.0)

    def test_slow_frames_are_capped(self):
        entry = {}
        for k in range(S.MAX_FRAMES + 5):
            S.attach_native({"t": "frame", "view": "heavy", "total": 60.0 + k}, entry)
        self.assertEqual(len(entry["frame_split"]["slow"]), S.MAX_FRAMES)
        self.assertEqual(entry["frame_split"]["dropped"], 5)

    def test_medians_across_runs(self):
        a, b = {}, {"vitro_build": BUILD}
        S.attach_native(P.gwperf_payload(P.parse_logcat_line(WINDOW)["msg"]), a)
        S.attach_native(P.gwperf_payload(P.parse_logcat_line(WINDOW)["msg"]), b)
        b["frame_split"]["window"] = dict(b["frame_split"]["window"], ms=1500.0)
        s = S.open_split([{"tiers": {"heavy": a}}, {"tiers": {"heavy": b, "light": {}}}])
        self.assertEqual(list(s), ["heavy"])                        # light has no split: left out
        h = s["heavy"]
        self.assertEqual(h["window_ms"], 1400.0)
        self.assertEqual(h["between_frames_ms"], 420.0)
        self.assertEqual(h["phases_ms"]["layout_measure"], 132.5)
        self.assertEqual(list(h["vitro"]["cards_ms"]), ["entities", "tile"])   # biggest first
        md = "\n".join(S.split_markdown(s))
        self.assertIn("| heavy | 1400 ms | 31 (1) | layout and measure 132 ms", md)
        self.assertIn("first pass 230 ms, 14 chunks: make 980 ms, place 120 ms", md)

    def test_nothing_without_a_split(self):
        self.assertIsNone(S.open_split([{"tiers": {"heavy": {"page": {}}}}]))
        self.assertEqual(S.split_markdown(None), [])


class Simpleperf(unittest.TestCase):
    def test_rows(self):
        rows = S.parse_simpleperf(SIMPLEPERF)
        self.assertEqual(len(rows), 3)
        self.assertEqual(rows[0]["pct"], 21.5)
        self.assertEqual(rows[0]["tid"], 4242)
        self.assertEqual(rows[0]["symbol"], "art::interpreter::ExecuteSwitchImplCpp<false, false>(art::interpreter::SwitchImplContext*)")
        self.assertEqual(rows[0]["dso"], "/apex/com.android.runtime/lib/libart.so")
        self.assertEqual(S.parse_simpleperf(SIMPLEPERF, top=1), rows[:1])

    def test_threads(self):
        self.assertEqual(S.threads("4242 s1kiosk\n4250 RenderThread\nnoise\n"), {4242: "s1kiosk", 4250: "RenderThread"})


class Table(unittest.TestCase):
    def profile(self):
        out = {"view": "heavy", "engine": "vitro", "error": None,
               "page": {"nav_ms": 100.0, "usable": {"rendered_tick_ms": 1100.0, "interactive_ms": 2400.0,
                                                    "blocking_ms": 848.0, "long_frames": 12}},
               "vitro_build": BUILD, "simpleperf": {"main thread": S.parse_simpleperf(SIMPLEPERF)}}
        for line in (FRAME, WINDOW):
            S.attach_native(P.gwperf_payload(P.parse_logcat_line(line)["msg"]), out)
        return out

    def test_one_screen(self):
        dev = {"model": "Test Panel", "android": "10", "app": {"version_name": "0.4.3"},
               "compile": S.compile_state(S.parse_dexopt(ANDROID_10, PKG), "armeabi-v7a")}
        t = S.table(self.profile(), dev)
        self.assertLessEqual(len(t.splitlines()), 40)
        self.assertIn("Compiled: speed-profile (bg-dexopt), arm, armeabi-v7a", t)
        self.assertIn("Open: drawn 1000 ms, usable 2300 ms, blocking 848 ms (12 long frames)", t)
        self.assertIn("main thread between frames 420 ms (longest 310 ms, 2 over 50 ms)", t)
        self.assertIn("by card: entities 420 ms (12), tile 120 ms (20)", t)
        self.assertIn("21.5%", t)
        self.assertNotIn("NOT COMPILED", t)

    def test_an_uncompiled_app_says_so(self):
        dev = {"model": "Test Panel", "android": "10", "app": {},
               "compile": S.compile_state([{"isa": "arm", "status": "verify", "reason": "install"}], None)}
        self.assertIn("NOT COMPILED", S.table(self.profile(), dev))

    def test_no_split_says_why(self):
        self.assertIn("no frame split", S.table({"view": "light", "engine": "web", "page": None, "error": "x"}))


if __name__ == "__main__":
    unittest.main()
