"""opensplit.py: the kiosk's open split, Vitro's build split, the compile state and profile.sh's table (no device)."""
import os
import sys
import unittest

sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
import opensplit as S  # noqa: E402
import perflib as P  # noqa: E402
import perfrun as R  # noqa: E402
import report as REP  # noqa: E402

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
# Android 9 (android-9.0.0_r61 PackageDexOptimizer.dumpDexoptState): same [status=…] [reason=…] shape as Android 10.
ANDROID_9 = f"""Dexopt state:
  [{PKG}]
    path: /data/app/{PKG}-<hash>/base.apk
      arm64: [status=speed-profile] [reason=bg-dexopt]
"""
# Android 8.1 (android-8.1.0_r81 PackageDexOptimizer.dumpDexoptState + OatFileAssistant::GetStatusDump):
# wrapped across two lines by IndentingPrintWriter, between two other packages.
ANDROID_81_WRAPPED = f"""Dexopt state:
  [com.example.other]
    path: /data/app/com.example.other-<hash>/base.apk
      arm64: /data/app/com.example.other-<hash>/oat/arm64/base.odex[status=kOatUpToDate,
      compilation_filter=quicken]
  [{PKG}]
    path: /data/app/{PKG}-<hash>/base.apk
      arm64: /data/app/{PKG}-<hash>/oat/arm64/base.odex[status=kOatUpToDate,
      compilation_filter=speed-profile]
      used by other apps: [com.example.helper]
      known secondary dex files:
        /data/user/0/{PKG}/files/extra.dex
          class loader context: =UnsupportedClassLoaderContext=
  [com.example.third]
    path: /data/app/com.example.third-<hash>/base.apk
      arm64: invalid[]
"""
# Android 8.0 (android-8.0.0_r51 PackageDexOptimizer.dumpDexoptState + OatFileAssistant::GetStatusDump).
ANDROID_80 = f"""Dexopt state:
  [{PKG}]
    Instruction Set: arm64
      path: /data/app/{PKG}-<hash>/base.apk
      status: /data/app/{PKG}-<hash>/oat/arm64/base.odex[status=kOatUpToDate,
      compilation_filter=speed-profile]
"""
# Android 7.1 (android-7.1.2_r36 DexFile_getDexFileStatus): space before '[' and compilation_filter first.
ANDROID_71 = f"""Dexopt state:
  [{PKG}]
    Instruction Set: arm
      path: /data/app/{PKG}-<hash>/base.apk
      status: /data/app/{PKG}-<hash>/oat/arm/base.odex [compilation_filter=speed-profile, status=kOatUpToDate]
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


class Graphics(unittest.TestCase):
    def test_only_complete_samples_survive_and_the_app_knows_its_own_display(self):
        entry = {}
        sample = dict(waits=[0] * 5, max_wait_ms=0, best_streak_ms=0, buffer_age=True)
        S.attach_wait(sample, entry)
        S.attach_wait(dict(sample, elapsed_ms=0, waits=[1]), entry)
        self.assertEqual(entry, {})
        for n in range(70):
            S.attach_wait(dict(sample, elapsed_ms=n, extra="discard"), entry)
        runs = S.wait_details([{"run": 2, "warmup": entry, "fallback": {"heavy-hls": entry}}])
        series = runs[0]["views"]["heavy-hls"]
        self.assertEqual(len(series), 64)
        self.assertEqual(series[-1], dict(sample, elapsed_ms=69))
        md = S.wait_markdown({"detail": {"vitro_waits": runs},
                              "frame": {"device": {"graphics": {"buffer_age": False}}}})
        self.assertIn("buffer age yes, swap with damage unknown", md[0])

    def test_only_the_renderer_and_advertised_extensions(self):
        dump = ("GLES: Vendor, GC NanoUltra, OpenGL ES 3.0\n"
                "EGL_KHR_image EGL_EXT_buffer_age EGL_KHR_swap_buffers_with_damage\n"
                "Layer name is private")
        self.assertEqual(S.graphics(dump), {"gpu": "GC NanoUltra", "buffer_age": True, "swap_damage": True})
        self.assertEqual(S.graphics("GLES: Vendor, Adreno (TM) 306, OpenGL ES 3.0"), {"gpu": "Adreno (TM) 306"})
        self.assertEqual(S.graphics("Permission denied"), {})
        self.assertEqual(S.graphics("EGL_BAD_DISPLAY"), {})
        self.assertFalse(S.graphics("EGL_KHR_image EGL_KHR_gl_colorspace")["buffer_age"])


class Compile(unittest.TestCase):
    def test_the_kiosks_block_only(self):
        self.assertEqual(S.parse_dexopt(ANDROID_10, PKG), [{"isa": "arm", "status": "speed-profile", "reason": "bg-dexopt"}])

    def test_android_14s_shape(self):
        self.assertEqual(S.parse_dexopt(ANDROID_14, PKG), [{"isa": "arm64", "status": "verify", "reason": "install"}])

    def test_android_9_matches_android_10_shape(self):
        self.assertEqual(S.parse_dexopt(ANDROID_9, PKG), [{"isa": "arm64", "status": "speed-profile", "reason": "bg-dexopt"}])

    def test_android_81_wrapped_and_multiple_packages(self):
        self.assertEqual(S.parse_dexopt(ANDROID_81_WRAPPED, PKG),
                         [{"isa": "arm64", "status": "speed-profile", "reason": None}])
        self.assertEqual(S.parse_dexopt(ANDROID_81_WRAPPED, "com.example.other"),
                         [{"isa": "arm64", "status": "quicken", "reason": None}])
        self.assertEqual(S.parse_dexopt(ANDROID_81_WRAPPED, "com.example.third"),
                         [{"isa": "arm64", "status": "run-from-apk", "reason": None}])

    def test_android_80_instruction_set_and_wrapped_status(self):
        self.assertEqual(S.parse_dexopt(ANDROID_80, PKG),
                         [{"isa": "arm64", "status": "speed-profile", "reason": None}])

    def test_android_8_vdex_only_invalid_and_out_of_date_are_not_compiled(self):
        cases = [
            ("vdex-only",
             f"/data/app/{PKG}-<hash>/oat/arm64/base.odex[status=kOatBootImageOutOfDate, vdex-only]",
             "vdex-only"),
            ("invalid", "invalid[]", "run-from-apk"),
            ("dex-out-of-date",
             f"/data/app/{PKG}-<hash>/oat/arm64/base.odex[status=kOatDexOutOfDate, compilation_filter=speed-profile]",
             "kOatDexOutOfDate"),
            ("boot-image-out-of-date",
             f"/data/app/{PKG}-<hash>/oat/arm64/base.odex[status=kOatBootImageOutOfDate,\n      compilation_filter=speed-profile]",
             "kOatBootImageOutOfDate"),
            ("relocation-out-of-date",
             f"/data/app/{PKG}-<hash>/oat/arm64/base.odex[status=kOatRelocationOutOfDate, compilation_filter=speed-profile]",
             "kOatRelocationOutOfDate"),
        ]
        for label, status_str, expected in cases:
            with self.subTest(label=label):
                dump = f"Dexopt state:\n  [{PKG}]\n    path: /data/app/{PKG}-<hash>/base.apk\n      arm64: {status_str}\n"
                parsed = S.parse_dexopt(dump, PKG)
                self.assertEqual(parsed, [{"isa": "arm64", "status": expected, "reason": None}])
                c = S.compile_state(parsed, "arm64-v8a")
                self.assertFalse(c["compiled"])
                self.assertNotIn("None", c["warning"])

    def test_android_8_two_entries_oat_and_odex_follow_art_source(self):
        oat = f"/data/dalvik-cache/arm64/data@app@{PKG}-<hash>@base.apk@classes.dex"
        odex = f"/data/app/{PKG}-<hash>/oat/arm64/base.odex"
        def dump(oat_s, odex_s, wrap=False):
            sep = "\n      " if wrap else " "
            return f"Dexopt state:\n  [{PKG}]\n    path: /data/app/{PKG}-<hash>/base.apk\n      arm64: {oat}[{oat_s}]{sep}{odex}[{odex_s}]\n"

        # Oat is not usable (kOatDexOutOfDate / kOatBootImageOutOfDate) -> both GetBestInfo branches pick up-to-date odex.
        self.assertEqual(S.parse_dexopt(dump("status=kOatDexOutOfDate, compilation_filter=verify",
                                             "status=kOatUpToDate,\n      compilation_filter=speed-profile", wrap=True), PKG),
                         [{"isa": "arm64", "status": "speed-profile", "reason": None}])
        self.assertEqual(S.parse_dexopt(dump("status=kOatBootImageOutOfDate, vdex-only",
                                             "status=kOatUpToDate, compilation_filter=speed-profile"), PKG),
                         [{"isa": "arm64", "status": "speed-profile", "reason": None}])
        # Neither oat nor odex is usable -> ART gets no executable oat in either branch -> run-from-apk (not compiled).
        self.assertEqual(S.parse_dexopt(dump("status=kOatDexOutOfDate, compilation_filter=speed-profile",
                                             "status=kOatBootImageOutOfDate, compilation_filter=speed-profile"), PKG),
                         [{"isa": "arm64", "status": "run-from-apk", "reason": None}])
        # Both usable and agree on effective filter -> settled.
        self.assertEqual(S.parse_dexopt(dump("status=kOatUpToDate, compilation_filter=speed-profile",
                                             "status=kOatUpToDate, compilation_filter=speed-profile"), PKG),
                         [{"isa": "arm64", "status": "speed-profile", "reason": None}])
        # Oat is usable, odex differs -> dex_parent_writable_ decides which ART uses, not in dump -> unknown (None).
        for oat_s, odex_s in (
            ("status=kOatUpToDate, compilation_filter=speed-profile", "status=kOatUpToDate, compilation_filter=verify"),
            ("status=kOatUpToDate, compilation_filter=speed-profile", "status=kOatDexOutOfDate, compilation_filter=speed-profile"),
            ("status=kOatRelocationOutOfDate, compilation_filter=speed-profile", "status=kOatUpToDate, compilation_filter=speed-profile"),
        ):
            with self.subTest(oat=oat_s, odex=odex_s):
                self.assertIsNone(S.parse_dexopt(dump(oat_s, odex_s), PKG))

    def test_android_8_exception_and_android_7_stay_unknown(self):
        exc = f"Dexopt state:\n  [{PKG}]\n    path: /data/app/{PKG}-<hash>/base.apk\n      arm64: [Exception]: fail\n"
        self.assertIsNone(S.parse_dexopt(exc, PKG))
        self.assertIsNone(S.parse_dexopt(ANDROID_71, PKG))

    def test_missing_reason_never_prints_none(self):
        uncomp = S.compile_state([{"isa": "arm64", "status": "quicken", "reason": None}], "arm64-v8a")
        self.assertFalse(uncomp["compiled"])
        self.assertNotIn("None", uncomp["warning"])
        self.assertNotIn("reason", uncomp["warning"])
        self.assertIn("(arm64: status quicken)", uncomp["warning"])
        self.assertNotIn("None", S.compile_line(uncomp))
        self.assertEqual(S.compile_line(uncomp), "Graded as installed (--no-compile): quicken (arm64, arm64-v8a).")

        comp = S.compile_state([{"isa": "arm64", "status": "speed-profile", "reason": None}], "arm64-v8a",
                               before=[{"isa": "arm64", "status": "quicken", "reason": None}],
                               clarity_compiled=True, profile_installer_result=1, compile_said="Success",
                               odex_bytes=12_000_000)
        self.assertTrue(comp["compiled"])
        line = S.compile_line(comp)
        self.assertNotIn("None", line)
        self.assertEqual(line, "Graded compiled: speed-profile (arm64, arm64-v8a, compiled code 12.0 MB). "
                               "Clarity compiled the app before the runs, as an update does, from quicken.")

        dev = {"model": "Test Panel", "android": "8.1", "app": {"version_name": "0.5.0"}, "compile": comp}
        tbl = S.table({"view": "heavy", "engine": "web", "page": None, "error": "x"}, dev)
        self.assertNotIn("None", tbl)
        self.assertIn("Compiled: speed-profile, arm64, arm64-v8a; Clarity compiled it, from quicken", tbl)

        # report.grade_part provisional reason when uncompiled without reason.
        _, grade, _, _ = REP.grade_part({"frame": "test", "touch": True, "compile": uncomp}, None, None, None,
                                        lambda _: None, lambda *_: None)
        joined = " ".join(grade.get("provisional_reasons") or [])
        self.assertIn("(arm64: status quicken)", joined)
        self.assertNotIn("None", joined)
        self.assertNotIn("reason", joined)

        # perfrun.cmd_compile --if-needed when already compiled on Android 8 (reason=None) never prints "None".
        import contextlib, io, json, tempfile, types
        with tempfile.TemporaryDirectory() as td:
            with open(os.path.join(td, "device.json"), "w") as f:
                json.dump({"api": 27, "compile": comp}, f)
            class FakeDev8:
                package = PKG
                def sh(self, cmd, timeout=60):
                    return ANDROID_81_WRAPPED if cmd == "dumpsys package dexopt" else "primaryCpuAbi=arm64-v8a\n"
            buf = io.StringIO()
            with contextlib.redirect_stderr(buf):
                R.cmd_compile(FakeDev8(), types.SimpleNamespace(out=td, if_needed=True))
            self.assertIn("the app is compiled already (speed-profile)", buf.getvalue())
            self.assertNotIn("None", buf.getvalue())

    def test_odex_bytes_falls_back_to_explicit_isas_in_one_adb_call(self):
        class FakeDev:
            package = PKG
            def __init__(self, answers):
                self.answers = answers
                self.calls = []
            def sh(self, cmd, timeout=60):
                self.calls.append(cmd)
                return self.answers(cmd)

        base = f"/data/app/{PKG}-<hash>"
        # Glob succeeds -> no fallback probe needed.
        d1 = FakeDev(lambda c: f"package:{base}/base.apk\n" if c.startswith("pm path") else "123456\n")
        self.assertEqual(R.odex_bytes(d1), 123456)
        self.assertEqual(len(d1.calls), 2)

        # Glob fails on 0711 oat/ -> ONE probe call with arm64, arm, x86_64, x86.
        def on_0711(c):
            if c.startswith("pm path"):
                return f"package:{base}/base.apk\n"
            if "/oat/*/" in c:
                return ""
            return "987654\n"
        d2 = FakeDev(on_0711)
        self.assertEqual(R.odex_bytes(d2), 987654)
        self.assertEqual(len(d2.calls), 3)
        probe = d2.calls[2]
        for isa in ("arm64", "arm", "x86_64", "x86"):
            self.assertIn(f"{base}/oat/{isa}/base.odex", probe)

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
        # Listed, but not in a form Clarity reads (e.g. Android 7): unknown.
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

    def test_an_unknown_state_before_the_compile_stays_unknown(self):
        c = S.compile_state([{"isa": "arm64", "status": "speed-profile", "reason": None}], "arm64-v8a", before=None,
                            clarity_compiled=True, profile_installer_result=1, compile_said="Success")
        self.assertEqual(c["before"], [])
        self.assertEqual(S.compile_line(c), "Graded compiled: speed-profile (arm64, arm64-v8a). Clarity compiled "
                                            "the app before the runs, as an update does.")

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
