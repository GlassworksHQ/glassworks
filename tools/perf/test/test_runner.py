"""run.sh and perfrun.py end to end against test/fake_adb.py (no device)."""
import contextlib
import base64
import json
import os
import re
import shlex
import signal
import shutil
import socket
import subprocess
import sys
import tempfile
import time
import unittest
import zipfile
from unittest import mock

HERE = os.path.dirname(os.path.abspath(__file__))
RUN = os.path.join(os.path.dirname(HERE), "run.sh")
STUB_FRONTEND = os.path.join(HERE, "stub_frontend")       # the runner tests never fetch HA's frontend
STUB_CAMERA = tempfile.mkdtemp(prefix="clarity-camera-")  # nor make camera segments (no ffmpeg needed)
os.environ.setdefault("GW_PERF_CAMERA", STUB_CAMERA)
os.environ.setdefault("GW_PERF_FRONTEND", STUB_FRONTEND)
# The runs against the fake panel go at this speed (clock.py; #268): 0.2 waits a fifth of the real
# seconds. GW_PERF_TIME_SCALE=1 runs them in real time. Set per run, never in this process's environ,
# which the other test modules share.
TIME_SCALE = os.environ.get("GW_PERF_TIME_SCALE", "0.2")
# The ports of run.sh's fake (each run takes one and the one after it, the relay's) come from one
# block: PORT_BASE + 76 to + 100. parallel.py gives each of its workers a block of its own, so runs
# that go at the same time never share a port. One process's tests run one at a time, as before.
PORT_BASE = int(os.environ.get("GW_PERF_TEST_PORT_BASE", "18000"))


def port(n):
    return str(PORT_BASE + n)


sys.path.insert(0, os.path.dirname(HERE))
import dashboards  # noqa: E402
import fakeha  # noqa: E402
import perfrun  # noqa: E402
import opensplit as S  # noqa: E402
import report  # noqa: E402
import perflib as P  # noqa: E402
import summary  # noqa: E402
import grade  # noqa: E402
import threading  # noqa: E402


class FakeHA:
    """A fake Home Assistant on its own port, for perfrun runs without run.sh: perfrun sends it the
    views to open, and fake_adb takes them from it, as the harness does."""

    def __enter__(self):
        self.srv = fakeha.serve(0)
        self.url = f"http://127.0.0.1:{self.srv.server_address[1]}"
        threading.Thread(target=self.srv.serve_forever, kwargs={"poll_interval": 0.05}, daemon=True).start()
        return self

    def __exit__(self, *exc):
        self.srv.shutdown()
        self.srv.server_close()


HA = None          # one fake Home Assistant for the perfrun runs that don't bring their own


def setUpModule():
    global HA
    HA = FakeHA().__enter__()


def tearDownModule():
    HA.__exit__()


def fake_adb(tmp):
    # Thousands of short-lived commands. Import the fake to reuse its bytecode and skip site packages.
    adb = os.path.join(tmp, "adb")
    with open(adb, "w") as f:
        f.write(f'#!/bin/sh\nPYTHONPATH={shlex.quote(HERE)} exec {shlex.quote(sys.executable)} -S -m fake_adb "$@"\n')
    os.chmod(adb, 0o755)
    return adb


class Runner(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.tmp = tempfile.mkdtemp()
        state = os.path.join(cls.tmp, "state")
        os.makedirs(state)
        adb = fake_adb(cls.tmp)
        env = dict(os.environ, ADB=adb, FAKE_ADB_STATE=state, GW_PERF_IDLE_SETTLE="0", GW_PERF_IDLE_WINDOW="2",
                   GW_PERF_COLD_SETTLE="0", GW_PERF_RUN_GAP="0", GW_PERF_BETWEEN_QUIET="0.5", GW_PERF_FRONTEND=STUB_FRONTEND,
                   GW_PERF_SWITCH_SETTLE="0", FAKE_HA_URL=f"http://127.0.0.1:{port(89)}", GW_PERF_CAMERA=STUB_CAMERA,
                   GW_PERF_FAKE_PYTHON=sys.executable, GW_PERF_TIME_SCALE=TIME_SCALE,
                   GW_PERF_PING=os.path.join(HERE, "fake_ping.py"), GW_PERF_GATEWAY="192.0.2.1")
        env.pop("ANDROID_SERIAL", None)
        cls.state = state
        cls.out = os.path.join(cls.tmp, "out")
        cls.proc = subprocess.run([RUN, "--frame", "test-frame", "--runs", "1", "--out", cls.out, "--port", port(89), "--taps", "2"],
                                  env=env, capture_output=True, text=True, timeout=300)
        with open(os.path.join(state, "commands.log")) as f:
            cls.commands = f.read().splitlines()
        cls.rep = None
        if cls.proc.returncode == 0:
            with open(os.path.join(cls.out, "report.json")) as f:
                cls.rep = json.load(f)

    def test_run_succeeds(self):
        self.assertEqual(self.proc.returncode, 0, self.proc.stderr[-3000:])

    def test_the_test_computers_network_is_in_the_report(self):
        """#649: netcheck.py before the graded part; the fake S1 on USB with a quiet fake link: recorded, not provisional."""
        n = self.rep["test_network"]
        self.assertEqual((n["quiet"], n["adb_over_network"], n["gateway"]["received"]), (True, False, 40))
        self.assertIsNone(n["limited"])
        with open(os.path.join(self.out, "netcheck.json")) as f:
            self.assertNotIn("192.0.2", f.read())
        self.assertIn("this computer's network", self.proc.stderr)

    def test_by_default_the_fake_goes_through_adb_reverse_as_before(self):
        """--ha-transport adb, the default: the two reverse ports, removed on exit; every page on the device's 127.0.0.1;
        no ha_transport.json, and nothing in the report or the network check about the LAN."""
        self.assertEqual([c for c in self.commands if c.startswith("reverse")],
                         [f"reverse tcp:{port(89)} tcp:{port(89)}", f"reverse tcp:{port(90)} tcp:{port(90)}",
                          f"reverse --remove tcp:{port(89)}", f"reverse --remove tcp:{port(90)}"])
        urls = [u for c in self.commands for u in re.findall(r"http://[^/' ]+", c)]
        self.assertTrue(urls)
        self.assertEqual(set(urls), {f"http://127.0.0.1:{port(89)}"})
        self.assertFalse(os.path.exists(os.path.join(self.out, "ha_transport.json")))
        self.assertNotIn("ha_transport", self.rep)
        self.assertNotIn("ha_over_lan", self.rep["test_network"])
        with open(os.path.join(self.out, "report.md")) as f:
            self.assertNotIn("Home Assistant over the LAN", f.read())

    def test_report_has_every_part(self):
        r = self.rep
        self.assertEqual(r["schema"], "glassworks.perf/4")
        self.assertEqual(r["frame"]["device"]["head"], "standard")
        self.assertEqual(r["frame"]["device"]["model"], "Test Panel")
        self.assertEqual(r["test_home"], dashboards.TEST_HOME)
        self.assertEqual(r["frame"]["app"]["geckoview"], "159.0")
        g = r["grade"]
        self.assertEqual(g["grade"], "A+")                          # the fake panel holds 60 fps everywhere
        self.assertFalse(g["provisional"], g["missing"])
        self.assertTrue(g["headline"].startswith("test-frame: Clarity A+, premium."),
                        g["headline"])
        self.assertEqual(g["viewport"]["state"], "ok")
        ref = r["graded"]["reference"]
        self.assertEqual(ref["errors"], [])
        self.assertEqual(set(ref["tiers"]), {"light", "typical-nocam", "typical", "heavy"})
        self.assertEqual(ref["engine_uris"], ["about:blank"])
        self.assertEqual(ref["own_page_states"], ["reference"])        # the kiosk came back to the fake HA
        self.assertGreater(ref["start_ms"]["median"], 0)                  # restart: process start to usable
        self.assertEqual(ref["restart_to"], "usable")
        self.assertEqual(ref["engine_ready_ms"]["n"], 1)                  # kept as detail
        self.assertEqual(ref["orders"], [["light", "typical-nocam", "typical", "heavy"]])
        # After the restart page and each page, the HLS copies included (#202).
        self.assertEqual(ref["per_run"][0]["between"], ["still"] * 6)
        for t in ("light", "typical-nocam", "typical", "heavy"):
            s = ref["tiers"][t]
            self.assertIsNotNone(s["load_ms"], t)
            self.assertIsNotNone(s["inp_ms"], t)
            self.assertEqual(s["scroll_sources"], ["surfaceflinger"], t)
            self.assertEqual(s["sf_valid"], [True], t)
            self.assertEqual(s["scrolled_px"]["median"], 1400, t)   # two swipes of 700 px
            self.assertEqual(s["updates_level"], "premium", t)           # changes on screen within a frame or two
            self.assertEqual(s["swipes_during_updates"], [2], t)
        self.assertEqual(g["start"]["value"], ref["start_ms"]["median"])
        self.assertEqual(r["real_use"]["android_ttid_ms"]["median"], 1714)
        self.assertEqual(r["real_use"]["settle_how"], ["quiet-gap"])
        self.assertEqual(r["real_use"]["memory"]["idle"]["app_pss_kb"]["median"], 570000)
        self.assertEqual(r["real_use"]["idle"]["samples"], 1)        # the reference dashboard's samples aren't real use
        self.assertEqual({p["id"] for p in r["real_use"]["panes"]}, {"radio"})

    def test_the_camera_videos_path_was_asked_and_recorded(self):
        """Protocol 7 (#202, option B): run.sh asked the panel (UDP, then TCP; this fake panel reaches
        nothing), fell back to adb, and the report says so beside the cameras."""
        with open(os.path.join(self.state, "lan_checks.json")) as f:
            self.assertEqual(json.load(f), ["udp", "tcp"])
        t = self.rep["webrtc_transport"]
        self.assertEqual((t["transport"], t["chosen_by"]), ("adb", "auto"))
        self.assertTrue(t["limited"])
        with open(os.path.join(self.out, "report.md")) as f:
            self.assertIn("Camera video through the test's adb link (USB)", f.read())

    def test_the_hls_copies_come_after_the_graded_views(self):
        """#202: run.sh opens the camera pages' HLS copies after each run's graded views, without
        swipes; they're detail beside the graded WebRTC cameras and never in the grade."""
        with open(os.path.join(self.state, "opened.json")) as f:
            self.assertEqual(json.load(f), ["light", "typical-nocam", "typical", "heavy", "typical-hls", "heavy-hls"])
        with open(os.path.join(self.out, "refstart-1.json")) as f:
            c = json.load(f)
        self.assertEqual(sorted(c["fallback"]), ["heavy-hls", "typical-hls"])
        self.assertEqual(c["fallback"]["heavy-hls"]["swipes"], [])
        # Clarity v3 (#211): the more-info dialogs on the graded views only; the copies are asked for none.
        self.assertNotIn("dialogs", c["fallback"]["heavy-hls"])
        self.assertEqual([len(c["tiers"][t]["dialogs"]) for t in c["order"]], [3, 3, 3, 3])
        with open(os.path.join(self.state, "views.json")) as f:
            asked = {v["view"]: v.get("dialogs") for v in json.load(f)}
        self.assertEqual(asked, {"light": None, "typical-nocam": None, "typical": None, "heavy": None,
                                 "typical-hls": "0", "heavy-hls": "0"})
        # Each gesture's time on this computer's clock and how long `input` took (#202, smoke 5).
        sent = c["gestures_sent"]
        self.assertEqual({g[2] for g in sent}, {"tap", "swipe"})
        self.assertTrue(all(isinstance(g[1], float) and g[3] >= 0 for g in sent))
        self.assertEqual(sum(1 for g in sent if g[0] == "heavy" and g[2] == "tap"), 2)
        # On fakeha.jsonl's clock: each gesture comes after its view's open there, and before the next.
        with open(os.path.join(self.out, "fakeha.jsonl")) as f:
            opens = [(e["t"], e["open"]["view"]) for e in map(json.loads, f) if (e.get("open") or {}).get("view")]
        for g in sent:
            i = max(k for k, (t, v) in enumerate(opens) if v == g[0])
            self.assertGreater(g[1], opens[i][0], g)
            self.assertLess(g[1], opens[i + 1][0] if i + 1 < len(opens) else float("inf"), g)
        self.assertEqual(c["order"], ["light", "typical-nocam", "typical", "heavy"])
        ref = self.rep["graded"]["reference"]
        for t in ("typical", "heavy"):
            self.assertEqual({r["path"] for r in ref["tiers"][t]["camera_runs"]}, {"web_rtc"}, t)
            fb = ref["tiers"][t]["camera_fallback"]
            self.assertEqual((fb["path"], [r["view"] for r in fb["runs"]]), ("hls", [f"{t}-hls"]), t)
        # The decoders: over HLS the hardware one per stream; over WebRTC none logged (software).
        self.assertEqual(ref["tiers"]["heavy"]["camera_fallback"]["runs"][0]["media"],
                         {"codecs": ["OMX.allwinner.video.decoder.avc"] * 4, "flushes": 2, "eos": 1})
        self.assertEqual(ref["tiers"]["typical"]["camera_fallback"]["runs"][0]["media"]["codecs"],
                         ["OMX.allwinner.video.decoder.avc"])
        self.assertIsNone(ref["tiers"]["heavy"]["camera_runs"][0]["media"])

    def test_ram_on_the_reference_dashboards(self):
        """#68: RAM per process at idle on the typical reference dashboard after the graded run, and the
        peak from the samples between the graded pages (one after each)."""
        ram = self.rep["ram"]
        self.assertEqual(ram["reference_idle"]["samples"], 1)
        self.assertEqual(ram["reference_idle"]["app_pss_kb"]["median"], 570000)
        self.assertEqual(set(ram["reference_idle"]["by_role_pss_kb"]), {"main", "gpu", "tab"})
        self.assertEqual(ram["graded_peak"]["samples"], 4)
        self.assertEqual(ram["graded_peak"]["app_pss_kb"], 570000)
        self.assertEqual(ram["graded_peak"]["app_rss_hwm_kb"], 900000)      # VmHWM of the three processes
        with open(os.path.join(self.out, "refstart-1.json")) as f:
            self.assertEqual([m["after"] for m in json.load(f)["memory"]], ["light", "typical-nocam", "typical", "heavy"])
        self.assertTrue(ram["budget"]["ok"])
        self.assertEqual((ram["panes"], ram["panes_not_switched"]), ([], []))       # test-frame has no panes
        with open(os.path.join(self.out, "report.md")) as f:
            self.assertIn("## RAM on the reference dashboards", f.read())
        with open(os.path.join(self.tmp, "state", "opened_still.json")) as f:
            self.assertEqual(json.load(f), [f"http://127.0.0.1:{port(89)}/clarity-ref/typical"])

    def test_it_changes_no_setting_and_shows_the_reference_dashboard_for_its_hold(self):
        """Protocol 4: the kiosk shows the fake HA's start view as its test dashboard for the graded part
        (with the hold, checked in its log), and goes back to its own after (with -W, checked). Its saved
        dashboard is never touched: since #496 a new HA address asks a panel to sign in again."""
        shell = [c[len("shell "):] for c in self.commands if c.startswith("shell ")]
        self.assertEqual([c for c in shell if "--es url" in c], [])
        dashes = [re.search(r"--es test_dashboard '([^']*)'", c).group(1) for c in shell if "--es test_dashboard" in c]
        self.assertEqual(dashes, [f"http://127.0.0.1:{port(89)}/clarity-ref/start", ""])
        self.assertIn("am start -W -n sh.edm.s1kiosk/.MainActivity --ez test_hold true --ei test_hold_s 1800 --es test_dashboard "
                      f"'http://127.0.0.1:{port(89)}/clarity-ref/start'", shell)
        self.assertIn("am start -W -n sh.edm.s1kiosk/.MainActivity --es test_dashboard ''", shell)
        self.assertFalse(os.path.exists(os.path.join(self.state, "saved_url.json")))
        i_set = next(i for i, c in enumerate(self.commands) if "--es test_dashboard" in c)
        i_back = max(i for i, c in enumerate(self.commands) if "--es test_dashboard" in c)
        graded = [i for i, c in enumerate(self.commands) if c.startswith("view ")]
        self.assertLess(i_set, graded[0])
        self.assertGreater(i_back, graded[-1])

    def test_it_changes_no_other_setting(self):
        shell = [c[len("shell "):] for c in self.commands if c.startswith("shell ")]
        inputs = sorted({c for c in shell if c.startswith("input ")})
        # Taps on the toggle and swipes where the page asked, with its coordinates: nothing else.
        self.assertEqual(inputs, ["input keyevent KEYCODE_WAKEUP", "input swipe 482 612 482 108 300", "input tap 720 360"])
        self.assertEqual(sum(1 for c in shell if c == "input tap 720 360"), 12)    # 2 on each page and HLS copy (#202)
        self.assertEqual(sum(1 for c in shell if c.startswith("input swipe ")), 8)            # 2 on each page; none on a copy
        forbidden = re.compile(r"(^|[;&|]\s*)(settings|svc|cmd|setprop|am broadcast|pm (?!path\b))|--ez (?!test_hold )")   # no pane is switched without --pane-ram
        # The compile an update does (run.sh's default): these two commands, once each, and nothing else of the kind.
        compile_ = ["am broadcast -a androidx.profileinstaller.action.INSTALL_PROFILE -n sh.edm.s1kiosk/"
                    "androidx.profileinstaller.ProfileInstallReceiver", "cmd package compile -m speed-profile -f sh.edm.s1kiosk"]
        resolve_home = "cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.HOME"
        self.assertEqual([c for c in shell if forbidden.search(c)], compile_ + [resolve_home, resolve_home])
        extras = {m for c in shell for m in re.findall(r"--e\w \w+", c)}
        self.assertEqual(extras, {"--es open", "--es test_dashboard", "--ez test_hold", "--ei test_hold_s"})
        opens = [re.search(r"--es open '([^']+)'", c).group(1) for c in shell if "--es open" in c]
        # The SurfaceFlinger check's page (#643), the animation test page and the idle sample's page load; the
        # graded views don't: they open inside the loaded frontend, by navigation, on the runner's command to the fake HA.
        self.assertEqual(len(opens), 3)
        self.assertEqual(opens[0], f"http://127.0.0.1:{port(89)}/clarity/page/sfcheck.html")
        self.assertTrue(opens[1].startswith(f"http://127.0.0.1:{port(89)}/clarity/page/index.html?"), opens[1])
        self.assertEqual(opens[2], f"http://127.0.0.1:{port(89)}/clarity-ref/typical")       # the idle sample's page, no nonce
        views = [c.split()[1:4:2] for c in self.commands if c.startswith("view ")]
        self.assertEqual(views, [["light", "taps=2"], ["typical-nocam", "taps=2"], ["typical", "taps=2"], ["heavy", "taps=2"],
                                 ["typical-hls", "taps=2"], ["heavy-hls", "taps=2"]])

    def test_no_gesture_without_the_current_pages_request(self):
        """The fake rejects any tap or swipe that no current *-ready line asked for."""
        with open(os.path.join(self.tmp, "state", "unasked.json")) if os.path.exists(
                os.path.join(self.tmp, "state", "unasked.json")) else open(os.devnull) as f:
            self.assertEqual(json.loads(f.read() or "[]"), [])

    def test_swipes_come_only_after_the_pages_own_request(self):
        """Each swipe follows a swipe-ready from the page being measured: the commands log has no swipe
        before the first reference page opened."""
        first_open = next(i for i, c in enumerate(self.commands) if c.startswith("view "))
        first_swipe = next(i for i, c in enumerate(self.commands) if c.startswith("shell input swipe"))
        self.assertGreater(first_swipe, first_open)

    def test_the_reference_dashboards_open_only_once_the_session_is_up(self):
        """The first view opens only after the restart (the restart page said it was usable)."""
        i_blank = next(i for i, c in enumerate(self.commands) if c.startswith("view "))
        stops = [i for i, c in enumerate(self.commands) if c.startswith("shell am force-stop")]
        self.assertGreater(i_blank, stops[0])

    def test_launch_without_a_system_relaunch_uses_am_start(self):
        self.assertEqual(self.rep["real_use"]["launch"], ["am-start"])

    def test_the_dashboard_comes_back_last(self):
        starts = [c for c in self.commands if c.startswith("shell am start") and "test_hold" not in c]
        self.assertTrue(starts[-1].startswith("shell am start -W"), starts[-3:])

    def test_the_test_hold_comes_first_and_ends_last(self):
        """#240: the kiosk's test hold keeps the screen on, set before anything else reaches the kiosk
        and ended by the exit trap. No wake intent."""
        am = [c for c in self.commands if c.startswith("shell am ")]
        hold = "--ez test_hold true --ei test_hold_s 1800"
        self.assertTrue(am[0].startswith("shell am start -W") and am[0].endswith(hold), am[:2])
        self.assertTrue(am[-1].endswith("--ez test_hold false"), am[-2:])
        self.assertEqual([c for c in self.commands if "--es screen" in c], [])
        # Again after each restart (before each part and view): the restart ended the last one.
        stops = [i for i, c in enumerate(self.commands) if c.startswith("shell am force-stop")]
        for i in stops:
            self.assertTrue(any(c.endswith(hold) for c in self.commands[i + 1:]), self.commands[i])

    def test_the_open_split_is_detail(self):
        """The kiosk's frame split names its view, not the page's nonce: each view keeps its own, and the report shows
        their medians as detail. The grade doesn't read it (A+ above, as before)."""
        with open(os.path.join(self.out, "refstart-1.json")) as f:
            raw = json.load(f)
        for t in ("light", "typical-nocam", "typical", "heavy"):
            fs = raw["tiers"][t]["frame_split"]
            self.assertEqual([f["total"] for f in fs["slow"]], [180.5, 92.0], t)
            self.assertEqual(fs["window"]["sum"]["layout_measure"], 132.5, t)
            self.assertNotIn("main", fs["window"], t)                    # profile.sh's only: absent, not zeros
            self.assertNotIn("late", fs, t)
        split = self.rep["detail"]["open_split"]
        self.assertEqual(split["heavy"]["phases_ms"]["layout_measure"], 132.5)
        self.assertNotIn("between_frames_ms", split["heavy"])
        self.assertNotIn("vitro", split["heavy"])                       # the web engine: no Vitro build
        # The test dashboard a graded run shows doesn't ask the app for the main thread's log.
        self.assertFalse([c for c in self.commands if "clarity_main_thread" in c])
        with open(os.path.join(self.out, "report.md")) as f:
            self.assertIn("## Detail: where each view's open went (not graded)", f.read())

    def test_the_app_is_compiled_first_as_an_update_does(self):
        """Clarity grades the app as users' updates leave it: ProfileInstaller's broadcast, then cmd package compile, as
        adb's shell, before the first graded run; device.json has the state before and after."""
        k = lambda s: next(i for i, c in enumerate(self.commands) if s in c)  # noqa: E731
        self.assertLess(k("shell am broadcast -a androidx.profileinstaller.action.INSTALL_PROFILE -n sh.edm.s1kiosk/"
                          "androidx.profileinstaller.ProfileInstallReceiver"), k("shell cmd package compile -m speed-profile -f sh.edm.s1kiosk"))
        self.assertLess(k("shell cmd package compile"), k("shell am force-stop"))
        # No root: only compile's probe for it (perfrun.root_shell), which this fake's shell answers as no root.
        self.assertFalse([c for c in self.commands if (c.startswith("shell su") or " su -c" in c) and "id -u" not in c])
        c = self.rep["frame"]["device"]["compile"]
        self.assertEqual(c["before"], [{"isa": "arm", "status": "speed-profile", "reason": "bg-dexopt"}])
        self.assertEqual(c["dexopt"], [{"isa": "arm", "status": "speed-profile", "reason": "cmdline"}])
        self.assertTrue(c["clarity_compiled"])
        self.assertEqual(c["profile_installer_result"], 1)
        self.assertEqual(c["primary_cpu_abi"], "armeabi-v7a")
        self.assertEqual((c["odex_bytes_before"], c["odex_bytes"]), (54000000, 54000000))
        self.assertTrue(c["compiled"])
        self.assertNotIn("WARNING", self.proc.stderr)
        with open(os.path.join(self.out, "report.md")) as f:
            self.assertIn("Graded compiled: speed-profile (cmdline, arm, armeabi-v7a, compiled code 54.0 MB). Clarity compiled the app before "
                          "the runs, as an update does, from speed-profile (bg-dexopt).", f.read())


class CompileFails(unittest.TestCase):
    """A compile that doesn't take leaves the app as a test install left it, measured slower than it is: the run goes
    on, and the grade is provisional with that as the reason, said in report.md and on stderr."""

    @classmethod
    def setUpClass(cls):
        cls.tmp = tempfile.mkdtemp()
        env, state = fake_env(cls.tmp, FAKE_HA_URL=f"http://127.0.0.1:{port(93)}", GW_PERF_COLD_SETTLE="0",
                              GW_PERF_RUN_GAP="0", GW_PERF_BETWEEN_QUIET="0.5", FAKE_UNCOMPILED="1",
                              FAKE_COMPILE_FAILS="1")
        cls.out = os.path.join(cls.tmp, "out")
        cls.proc = subprocess.run([RUN, "--frame", "test-frame", "--runs", "1", "--out", cls.out, "--port", port(93),
                                   "--taps", "2", "--skip-synthetic", "--skip-real-use"], env=env, capture_output=True,
                                  text=True, timeout=300)
        with open(os.path.join(cls.out, "report.json")) as f:
            cls.rep = json.load(f)

    def test_the_grade_is_provisional_for_it(self):
        self.assertEqual(self.proc.returncode, 0, self.proc.stderr[-3000:])
        g = self.rep["grade"]
        self.assertTrue(g["provisional"])
        self.assertIn("the app wasn't compiled when graded (arm: status run-from-apk, reason unknown): Clarity's compile "
                      "didn't take", g["provisional_reasons"])
        c = self.rep["frame"]["device"]["compile"]
        self.assertTrue(c["clarity_compiled"])
        self.assertFalse(c["compiled"])
        self.assertEqual(c["compile_said"], "Failure: dex2oat failed")
        self.assertIn("WARNING: the app wasn't compiled when measured", self.proc.stderr)
        with open(os.path.join(self.out, "report.md")) as f:
            md = f.read()
        self.assertIn("Graded compiled: run-from-apk (unknown, arm, armeabi-v7a, compiled code 0.5 MB)", md)
        self.assertIn("**Warning: the app wasn't compiled when measured", md)


class CompileGoesWrong(unittest.TestCase):
    """A compile that hangs doesn't stop the run: it's given up on, recorded, and the grade goes provisional. A
    ProfileInstaller that didn't write the profile is said, since speed-profile then compiles little."""

    def compile(self, **env_extra):
        tmp = tempfile.mkdtemp()
        env, state = fake_env(tmp, FAKE_UNCOMPILED="1", **env_extra)
        self.state = state
        perfrun_ = os.path.join(os.path.dirname(HERE), "perfrun.py")
        for cmd in ("device", "compile"):
            p = subprocess.run([sys.executable, perfrun_, cmd, "--out", tmp, "--frame", "test-frame"], env=env,
                               capture_output=True, text=True, timeout=60)
            self.assertEqual(p.returncode, 0, p.stderr)
        with open(os.path.join(tmp, "device.json")) as f:
            return p, json.load(f)["compile"]

    def test_a_hung_compile_is_given_up_on(self):
        p, c = self.compile(FAKE_COMPILE_SLOW="5", GW_PERF_COMPILE_TIMEOUT_S="1")
        self.assertEqual(c["compile_said"], "timed out")
        self.assertFalse(c["compiled"])
        self.assertIn("Clarity's compile didn't take (timed out)", c["warning"])
        g = report.grade_part({"frame": "x", "compile": c}, [], 0, None, lambda r: None, lambda r, t: None)[1]
        self.assertTrue(any("wasn't compiled when graded" in r for r in g.get("provisional_reasons", [])))

    def commands(self):
        with open(os.path.join(self.state, "commands.log")) as f:
            return f.read().splitlines()

    def test_with_root_profman_writes_the_profile(self):
        p, c = self.compile(FAKE_ROOT="1")
        self.assertEqual((c["profile_by"], c["profman_said"]), ("profman", "profman exit 0"))
        pm = next(x for x in self.commands() if "--copy-and-update-profile-key" in x)
        apk = "/data/app/sh.edm.s1kiosk-1/base.apk"
        for part in ("--reference-profile-file=/data/misc/profiles/ref/sh.edm.s1kiosk/primary.prof",
                     f"--apk={apk}", f"--dex-location={apk}", "/apex/com.android.runtime/bin/profman"):
            self.assertIn(part, pm)
        self.assertTrue(pm.rstrip().endswith("rm -f /data/local/tmp/gw-clarity-baseline.prof"), pm)
        self.assertIn("shell cmd package compile -m speed-profile -f --check-prof false sh.edm.s1kiosk", self.commands())
        self.assertIsNone(c["profile_installer_result"])                  # no broadcast
        self.assertTrue(c["compiled"])
        self.assertNotIn("notes", c)                                       # no "ProfileInstaller answered None"
        self.assertIn("profman exit 0", p.stderr)
        self.assertIn("its baseline profile written by profman as root, as an update's broadcast should leave it", S.compile_line(c))

    def test_a_profman_that_fails_falls_back_to_the_broadcast(self):
        p, c = self.compile(FAKE_ROOT="1", FAKE_PROFMAN_FAILS="1")
        self.assertNotIn("profile_by", c)
        self.assertEqual((c["profman_said"], c["profile_installer_result"]), ("profman exit 1", 1))
        self.assertTrue(c["compiled"])
        self.assertIn("profman didn't write the profile (profman exit 1)", p.stderr)
        self.assertIn("shell cmd package compile -m speed-profile -f sh.edm.s1kiosk", self.commands())   # no --check-prof
        self.assertNotIn("by profman", S.compile_line(c))

    def test_a_hung_profman_falls_back_and_the_run_goes_on(self):
        p, c = self.compile(FAKE_ROOT="1", FAKE_ROOT_SLOW="3", GW_PERF_ROOT_STEP_TIMEOUT_S="1")
        self.assertEqual((c["profman_said"], c["profile_installer_result"]), ("timed out", 1))
        self.assertTrue(c["compiled"])
        self.assertIn("shell rm -f /data/local/tmp/gw-clarity-baseline.prof", self.commands())     # removed after the hang

    def test_an_apk_without_a_baseline_profile_is_said(self):
        p, c = self.compile(FAKE_ROOT="1", FAKE_NO_BASELINE="1")
        self.assertEqual(c["profman_said"], "no baseline profile in the APK (unzip exit 11)")
        self.assertNotIn("profile_by", c)

    def test_without_adb_root_no_su_is_tried(self):
        p, c = self.compile()
        self.assertFalse([x for x in self.commands() if " su " in f" {x} " or "profman" in x])
        self.assertNotIn("profman_said", c)

    def test_profman_only_on_android_10_and_11(self):
        p, c = self.compile(FAKE_ROOT="1", FAKE_SDK="33")
        self.assertNotIn("profman_said", c)
        self.assertFalse([x for x in self.commands() if "profman" in x])

    def test_a_profile_not_written_is_said(self):
        p, c = self.compile(FAKE_PROFILE_RESULT="0")
        self.assertTrue(c["compiled"])
        self.assertEqual(c["profile_installer_result"], 0)
        self.assertIn("ProfileInstaller answered 0", p.stderr)
        self.assertEqual((c["odex_bytes_before"], c["odex_bytes"]), (498000, 54000000))


class LateSplit(unittest.TestCase):
    """A window that ran on past its view's usable can end after the next view opened: it goes to its own view, marked
    late, never to the view open then and never dropped."""

    def test_it_goes_to_its_own_view(self):
        tmp = tempfile.mkdtemp()
        p, c = refstart(tmp, FAKE_LATE_SPLIT="1")
        self.assertEqual(p.returncode, 0, p.stderr[-1500:])
        order = c["order"]
        for t in order[:-1]:                     # the last view's summary would come after the run
            fs = c["tiers"][t]["frame_split"]
            self.assertTrue(fs.get("late"), t)
            self.assertEqual(fs["window"]["sum"]["total"], 272.5, t)
        self.assertNotIn("window", c["tiers"][order[-1]]["frame_split"])


class NoCompile(unittest.TestCase):
    """--no-compile grades the app as installed: nothing compiled, and an uncompiled one is said at once."""

    def test_device_says_so_at_once(self):
        tmp = tempfile.mkdtemp()
        env, state = fake_env(tmp, FAKE_UNCOMPILED="1")
        p = subprocess.run([sys.executable, os.path.join(os.path.dirname(HERE), "perfrun.py"), "device", "--out", tmp,
                            "--frame", "test-frame", "--no-compile"], env=env, capture_output=True, text=True, timeout=60)
        self.assertEqual(p.returncode, 0, p.stderr)
        self.assertIn("WARNING: the app wasn't compiled when measured (arm: status run-from-apk, reason unknown)", p.stderr)
        self.assertIn("Run without --no-compile", p.stderr)
        with open(os.path.join(tmp, "device.json")) as f:
            dev = json.load(f)
        self.assertFalse(dev["compile"]["compiled"])
        self.assertFalse(dev["compile"]["clarity_compiled"])
        md = report.markdown({"frame": {"name": "x", "device": dev, "app": dev["app"]}, "grade": {"headline": "h"},
                              "notes": {}, "graded": {"reference": None}, "detail": {"synthetic": None},
                              "real_use": None})
        self.assertIn("Graded as installed (--no-compile): run-from-apk (unknown, arm, armeabi-v7a, compiled code 0.5 MB).", md)

    def test_without_the_flag_device_waits_for_the_compile(self):
        tmp = tempfile.mkdtemp()
        env, _ = fake_env(tmp, FAKE_UNCOMPILED="1")
        p = subprocess.run([sys.executable, os.path.join(os.path.dirname(HERE), "perfrun.py"), "device", "--out", tmp,
                            "--frame", "test-frame"], env=env, capture_output=True, text=True, timeout=60)
        self.assertEqual(p.returncode, 0, p.stderr)
        self.assertNotIn("WARNING", p.stderr)

    def test_android_6_isnt_compiled(self):
        tmp = tempfile.mkdtemp()
        env, state = fake_env(tmp, FAKE_ANDROID6="1", FAKE_SDK="23")
        perfrun = os.path.join(os.path.dirname(HERE), "perfrun.py")
        for cmd in ("device", "compile"):
            p = subprocess.run([sys.executable, perfrun, cmd, "--out", tmp, "--frame", "test-frame"], env=env,
                               capture_output=True, text=True, timeout=60)
            self.assertEqual(p.returncode, 0, p.stderr)
        self.assertIn("no compile on API 23", p.stderr)
        with open(os.path.join(state, "commands.log")) as f:
            self.assertNotIn("cmd package compile", f.read())


class SlowLogDump(unittest.TestCase):
    """On an S1 whose log buffer was full, one whole `logcat -d` took 12.7 s (2026-12-04), and the test dashboard's 15 s
    check read the kiosk's answer too late: twice a run failed. The checks read only the log's last lines."""

    def test_the_checks_never_dump_the_whole_buffer(self):
        tmp = tempfile.mkdtemp()
        env, state = fake_env(tmp, FAKE_LOGCAT_DUMP_S="30")
        perfrun_ = os.path.join(os.path.dirname(HERE), "perfrun.py")
        t0 = time.monotonic()
        for args in (["hold"], ["engine"], ["testdash", "--url", "http://127.0.0.1:8089/clarity-ref/start"],
                     ["panes", "--set", "sendspin_enabled=true", "--settle", "0", "--tries", "1"]):
            p = subprocess.run([sys.executable, perfrun_, *args, "--out", tmp, "--frame", "test-frame"], env=env,
                               capture_output=True, text=True, timeout=120)
            self.assertEqual(p.returncode, 0, f"{args}: {p.stderr[-800:]}")
        self.assertLess(time.monotonic() - t0, 60)
        self.assertFalse(os.path.exists(os.path.join(state, "full_dumps.json")), "a whole-buffer dump")


class WebRtcEnvironment(unittest.TestCase):
    def test_failed_venv_names_the_package_for_this_python(self):
        import webrtcenv

        failure = subprocess.CalledProcessError(1, "venv")
        with tempfile.TemporaryDirectory() as cache, mock.patch.object(webrtcenv, "CACHE", cache), \
                mock.patch.object(subprocess, "run", side_effect=failure):
            with self.assertRaises(SystemExit) as error:
                webrtcenv.python()
        self.assertIn(f"python{sys.version_info.major}.{sys.version_info.minor}-venv", str(error.exception))


class FramePackages(unittest.TestCase):
    """Each frame's app package, from its frame data (run.sh and profile.sh take it when --package isn't given)."""

    def test_missing_package_names_both_generic_options(self):
        tmp = tempfile.mkdtemp()
        env, _ = fake_env(tmp)
        p = subprocess.run([RUN, "--frame", "test-frame", "--package", "missing.app", "--out", os.path.join(tmp, "out")],
                           env=env, capture_output=True, text=True, timeout=30)
        self.assertEqual(p.returncode, 1, p.stderr)
        self.assertIn("--package dev.glassworks.generic_android --activity dev.glassworks.MainActivity", p.stderr)

    def test_each_frame(self):
        frames = os.path.join(os.path.dirname(os.path.dirname(HERE)), "..", "frames")
        self.assertEqual(P.frame_packages(frames, "shelly-wall-display-xl"), ["dev.glassworks.shelly_xl"])
        self.assertEqual(P.frame_packages(frames, "lululemon-mirror"), ["dev.glassworks.generic_android.legacy"])
        self.assertEqual(P.frame_packages(frames, "google-pixel-tablet"), ["dev.glassworks.generic_android"])
        self.assertEqual(P.frame_packages(frames, "generic-android"),
                         ["dev.glassworks.generic_android", "dev.glassworks.generic_android.legacy"])
        self.assertEqual(P.frame_packages(frames, "aqara-s1-plus"), [])          # sh.edm.s1kiosk, run.sh's default
        self.assertEqual(P.frame_packages(frames, "test-frame"), [])
        self.assertEqual(P.frame_packages(frames, "../etc"), [])


class Profile(unittest.TestCase):
    """profile.sh: one view opened once from a restart to the start view, no taps, swipes or dialogs; the split read
    and the table printed; everything it set put back."""

    @classmethod
    def setUpClass(cls):
        cls.tmp = tempfile.mkdtemp()
        env, cls.state = fake_env(cls.tmp, FAKE_HA_URL=f"http://127.0.0.1:{port(95)}", GW_PERF_PROFILE_QUIET_S="0.5")
        cls.out = os.path.join(cls.tmp, "out")
        cls.proc = subprocess.run([os.path.join(os.path.dirname(HERE), "profile.sh"), "--view", "heavy", "--frame",
                                   "test-frame", "--out", cls.out, "--port", port(95)], env=env, capture_output=True,
                                  text=True, timeout=180)
        with open(os.path.join(cls.state, "commands.log")) as f:
            cls.commands = f.read().splitlines()

    def test_it_succeeds_with_one_screen(self):
        self.assertEqual(self.proc.returncode, 0, self.proc.stderr[-3000:])
        self.assertIn("Clarity profile: heavy on web (Test Panel, Android 10, app 1.3.0)", self.proc.stdout)
        self.assertIn("Compiled: speed-profile (bg-dexopt), arm, armeabi-v7a; as installed", self.proc.stdout)
        self.assertIn("main thread between frames 420 ms", self.proc.stdout)
        self.assertLessEqual(len(self.proc.stdout.splitlines()), 40)

    def test_one_view_once_with_nothing_else(self):
        views = [c for c in self.commands if c.startswith("view ")]
        self.assertEqual(len(views), 1, views)
        self.assertTrue(views[0].startswith("view heavy ") and views[0].endswith("taps=0"), views)
        self.assertFalse([c for c in self.commands if c.startswith(("shell input tap", "shell input swipe"))])
        with open(os.path.join(self.out, "profile.json")) as f:
            prof = json.load(f)
        self.assertIsNone(prof["error"])
        self.assertEqual(prof["page"]["tier"], "heavy")
        self.assertEqual(prof["frame_split"]["window"]["frames"], 31)

    def test_everything_goes_back(self):
        self.assertIn("reverse --remove tcp:" + port(95), self.commands)
        i = max(k for k, c in enumerate(self.commands) if "test_dashboard ''" in c)
        self.assertLess(i, max(k for k, c in enumerate(self.commands) if "--ez test_hold false" in c))
        self.assertFalse([c for c in self.commands if "kill-server" in c or "start-server" in c])

    def test_an_app_compiled_already_isnt_compiled_again(self):
        self.assertFalse([c for c in self.commands if "cmd package compile" in c or "am broadcast" in c])

    def test_it_asks_for_the_main_threads_time_and_checks_the_port_first(self):
        dash = [c for c in self.commands if "--es test_dashboard 'http" in c]
        self.assertTrue(dash and all("/clarity-ref/start?clarity_main_thread=1'" in c for c in dash), dash)
        first = next(i for i, c in enumerate(self.commands) if c.startswith("shell am "))
        self.assertTrue(self.commands[first].endswith("--ez test_hold true --ei test_hold_s 1800"), self.commands[first])
        self.assertIn("Clarity profile:", self.proc.stdout)


class ProfileOnAHeldPanel(unittest.TestCase):
    """A test hold another run had on stays on: profile.sh ends only the hold it started."""

    def test_the_hold_it_found_stays(self):
        tmp = tempfile.mkdtemp()
        env, state = fake_env(tmp, FAKE_HA_URL=f"http://127.0.0.1:{port(95)}", GW_PERF_PROFILE_QUIET_S="0.5")
        with open(os.path.join(state, "test_hold.json"), "w") as f:
            json.dump(1e12, f)                                            # held, by another run
        p = subprocess.run([os.path.join(os.path.dirname(HERE), "profile.sh"), "--view", "light", "--out",
                            os.path.join(tmp, "out"), "--port", port(95)], env=env, capture_output=True, text=True,
                           timeout=180)
        self.assertEqual(p.returncode, 0, p.stderr[-3000:])
        self.assertIn("a test hold was on already", p.stderr)
        with open(os.path.join(state, "commands.log")) as f:
            self.assertNotIn("--ez test_hold false", f.read())

    def test_a_port_in_use_stops_it_before_the_device(self):
        tmp = tempfile.mkdtemp()
        env, state = fake_env(tmp)
        with FakeHA() as ha:
            busy = ha.url.rsplit(":", 1)[1]
            p = subprocess.run([os.path.join(os.path.dirname(HERE), "profile.sh"), "--view", "light", "--out",
                                os.path.join(tmp, "out"), "--port", busy], env=env, capture_output=True, text=True,
                               timeout=120)
        self.assertEqual(p.returncode, 2, p.stderr)
        self.assertIn("already in use", p.stderr)
        with open(os.path.join(state, "commands.log")) as f:
            self.assertNotIn("shell am ", f.read())



def profile_sh(tmp, *extra, **env_extra):
    env, state = fake_env(tmp, FAKE_HA_URL=f"http://127.0.0.1:{port(95)}", GW_PERF_PROFILE_QUIET_S="0.5", **env_extra)
    out = os.path.join(tmp, "out")
    p = subprocess.run([os.path.join(os.path.dirname(HERE), "profile.sh"), "--view", "light", "--out", out, "--port",
                        port(95), *extra], env=env, capture_output=True, text=True, timeout=180)
    with open(os.path.join(state, "commands.log")) as f:
        return p, out, f.read().splitlines()


class ProfileCompile(unittest.TestCase):
    """profile.sh on an app a test install left uncompiled: compiled as an update does (ProfileInstaller's broadcast,
    then cmd package compile), before the restart the view opens from, with the state before and after recorded.
    --no-compile measures it as installed, and says so."""

    def test_compact_profile_serves_the_layout_recorded_in_device_json(self):
        tmp = tempfile.mkdtemp()
        p, out, _ = profile_sh(tmp, "--no-compile", FAKE_SQUARE="1")
        self.assertEqual(p.returncode, 0, p.stderr[-2000:])
        with open(os.path.join(out, "device.json")) as f:
            self.assertEqual(json.load(f)["head"], "compact")
        with open(os.path.join(tmp, "state", "served_head.json")) as f:
            self.assertEqual(json.load(f)["sensorTiles"], 0)

    def test_compiled_before_the_view(self):
        p, out, commands = profile_sh(tempfile.mkdtemp(), FAKE_UNCOMPILED="1")
        self.assertEqual(p.returncode, 0, p.stderr[-3000:])
        k = lambda s: next(i for i, c in enumerate(commands) if s in c)  # noqa: E731
        self.assertLess(k("am broadcast -a androidx.profileinstaller.action.INSTALL_PROFILE -n sh.edm.s1kiosk/"
                          "androidx.profileinstaller.ProfileInstallReceiver"), k("cmd package compile -m speed-profile -f"))
        self.assertLess(k("cmd package compile"), k("am force-stop"))
        with open(os.path.join(out, "device.json")) as f:
            c = json.load(f)["compile"]
        self.assertEqual(c["before"][0]["status"], "run-from-apk")
        self.assertEqual(c["dexopt"][0], {"isa": "arm", "status": "speed-profile", "reason": "cmdline"})
        self.assertTrue(c["compiled"])
        self.assertIn("Clarity compiled it, from run-from-apk (unknown)", p.stdout)
        # profile.json keeps the state the table prints, in device.json's shape.
        with open(os.path.join(out, "profile.json")) as f:
            pc = json.load(f)["compile"]
        self.assertEqual(pc, c)
        self.assertEqual(pc["before"], [{"isa": "arm", "status": "run-from-apk", "reason": "unknown"}])
        self.assertEqual(pc["dexopt"], [{"isa": "arm", "status": "speed-profile", "reason": "cmdline"}])
        self.assertTrue(pc["clarity_compiled"])
        self.assertEqual(pc["profile_installer_result"], 1)
        self.assertEqual((pc["odex_bytes_before"], pc["odex_bytes"]), (498000, 54000000))
        self.assertNotIn("NOT COMPILED", p.stdout)

    def test_no_compile_measures_it_as_installed(self):
        p, out, commands = profile_sh(tempfile.mkdtemp(), "--no-compile", FAKE_UNCOMPILED="1")
        self.assertEqual(p.returncode, 0, p.stderr[-3000:])
        self.assertFalse([c for c in commands if "cmd package compile" in c or "am broadcast" in c])
        self.assertIn("WARNING: the app wasn't compiled when measured", p.stderr)
        self.assertIn("NOT COMPILED", p.stdout)
        with open(os.path.join(out, "profile.json")) as f:
            pc = json.load(f)["compile"]
        self.assertFalse(pc["clarity_compiled"])
        self.assertFalse(pc["compiled"])
        self.assertEqual(pc["before"], pc["dexopt"])
        self.assertEqual(pc["odex_bytes"], 498000)


def fake_env(tmp, **extra):
    state = os.path.join(tmp, "state")
    os.makedirs(state, exist_ok=True)
    adb = fake_adb(tmp)
    extra.setdefault("FAKE_HA_URL", HA.url if HA else "")
    env = dict(os.environ, ADB=adb, FAKE_ADB_STATE=state, GW_PERF_IDLE_SETTLE="0", GW_PERF_IDLE_WINDOW="1",
               GW_PERF_FRONTEND=STUB_FRONTEND, GW_PERF_CAMERA=STUB_CAMERA, GW_PERF_SWITCH_SETTLE="0", GW_PERF_PANES_SAVE_S="0",
               GW_PERF_FAKE_PYTHON=sys.executable, GW_PERF_TIME_SCALE=TIME_SCALE,
               GW_PERF_PING=os.path.join(HERE, "fake_ping.py"), GW_PERF_GATEWAY="192.0.2.1")
    env.update(extra)
    env.pop("ANDROID_SERIAL", None)
    return env, state


class RealTime(unittest.TestCase):
    """#268: the time scale is for these tests only. A real run keeps real seconds, and a scaled
    clock is refused on any device that isn't the fake, before anything else on it is touched."""
    PERF = os.path.dirname(HERE)

    def env(self, scale):
        tmp = tempfile.mkdtemp()
        env, state = fake_env(tmp, FAKE_REAL_DEVICE="1")
        env.pop("GW_PERF_TIME_SCALE")
        if scale is not None:
            env["GW_PERF_TIME_SCALE"] = scale
        return tmp, env, os.path.join(state, "commands.log")

    def test_without_the_setting_the_clock_is_real(self):
        tmp, env, log = self.env(None)
        code = "import clock, time; print(clock.SCALE, clock.real(90), abs(clock.now() - time.time()) < 0.5)"
        p = subprocess.run([sys.executable, "-c", code], cwd=self.PERF, env=env, capture_output=True, text=True, timeout=30)
        self.assertEqual(p.stdout.split(), ["1.0", "90.0", "True"], p.stderr)
        p = subprocess.run([sys.executable, os.path.join(self.PERF, "perfrun.py"), "device", "--out", tmp],
                           env=env, capture_output=True, text=True, timeout=60)
        self.assertEqual(p.returncode, 0, p.stderr[-800:])
        # run.sh's first check, too: at scale 1 it passes without a word to the device.
        p = subprocess.run([sys.executable, os.path.join(self.PERF, "clock.py"), "--check"], env=env,
                           capture_output=True, text=True, timeout=30)
        self.assertEqual(p.returncode, 0, p.stderr)
        with open(log) as f:
            self.assertNotIn("gw.perf.fake_device", f.read())          # a real run doesn't even ask

    def test_a_scaled_clock_is_refused_on_a_real_device(self):
        runs = {"perfrun": [sys.executable, os.path.join(self.PERF, "perfrun.py"), "refstart", "--url", HA.url, "--out"],
                "run.sh": [RUN, "--frame", "test-frame", "--port", port(79), "--out"],
                "lanprobe": [sys.executable, os.path.join(self.PERF, "lanprobe.py"), "--port", port(78), "--out"]}
        for name, cmd in runs.items():
            with self.subTest(name):
                tmp, env, log = self.env("0.2")
                out = os.path.join(tmp, "out")
                os.makedirs(out)
                p = subprocess.run(cmd + [out], env=env, capture_output=True, text=True, timeout=60)
                self.assertNotEqual(p.returncode, 0)
                self.assertIn("GW_PERF_TIME_SCALE=0.2 is for the off-device tests only", p.stderr)
                # Every adb command it ran, not only the shell ones (#274's verifier): reads, and
                # the question only the fake answers. No exit trap, reverse, intent or setting yet.
                with open(log) as f:
                    ran = f.read().splitlines()
                self.assertIn("shell getprop gw.perf.fake_device", ran)
                self.assertEqual([c for c in ran if c not in
                                  ("get-state", "shell pm path sh.edm.s1kiosk", "shell getprop gw.perf.fake_device")], [])
                self.assertEqual(os.listdir(out), [])

    def test_a_scale_out_of_range_is_refused(self):
        for bad in ("0", "-1", "2", "fast"):
            with self.subTest(bad):
                tmp, env, log = self.env(bad)
                p = subprocess.run([sys.executable, os.path.join(self.PERF, "perfrun.py"), "device", "--out", tmp],
                                   env=env, capture_output=True, text=True, timeout=60)
                self.assertNotEqual(p.returncode, 0)
                self.assertIn("give a number above 0 and at most 1", p.stderr)
                self.assertFalse(os.path.exists(log))


class StopsPartway(unittest.TestCase):
    """The graded part changes the kiosk's dashboard; a run that stops partway still puts it back
    (run.sh's exit trap), so the panel is left as it was found."""

    def test_a_restore_the_kiosk_refuses_fails_the_run_and_says_how_to_fix_it(self):
        """F3: am exits 0 even when the intent wasn't taken. The runner reads its answer, tries again
        on exit, and exits 3 with the command to send, instead of assuming the panel is back (the hold's
        end, at exit, ends the test dashboard too)."""
        tmp = tempfile.mkdtemp()
        env, state = fake_env(tmp, FAKE_RESTORE_FAILS="1", GW_PERF_COLD_SETTLE="0", GW_PERF_RUN_GAP="0",
                              GW_PERF_BETWEEN_QUIET="0.3", FAKE_HA_URL=f"http://127.0.0.1:{port(97)}")
        p = subprocess.run([RUN, "--frame", "test-frame", "--runs", "1", "--out", os.path.join(tmp, "out"), "--port", port(97),
                            "--taps", "0", "--skip-synthetic", "--skip-real-use"],
                           env=env, capture_output=True, text=True, timeout=300)
        self.assertEqual(p.returncode, 3, p.stderr[-2000:])
        self.assertIn("COULD NOT end the test dashboard", p.stderr)
        self.assertIn("send it yourself: adb shell am start -n sh.edm.s1kiosk/.MainActivity --es test_dashboard \"''\"", p.stderr)
        with open(os.path.join(state, "restore_refused.json")) as f:
            self.assertEqual(json.load(f), 3)            # after the graded part, then twice on exit
        with open(os.path.join(state, "commands.log")) as f:
            after = f.read().split("--es test_dashboard ''", 1)[1]
        self.assertNotIn("am force-stop", after)          # no restart onto the fake, which is going away

    def test_the_dashboard_goes_back(self):
        tmp = tempfile.mkdtemp()
        env, state = fake_env(tmp, FAKE_IDLE_FAILS="1", GW_PERF_COLD_SETTLE="0", GW_PERF_RUN_GAP="0",
                              GW_PERF_BETWEEN_QUIET="0.3", FAKE_HA_URL=f"http://127.0.0.1:{port(95)}")
        p = subprocess.run([RUN, "--frame", "test-frame", "--runs", "2", "--out", os.path.join(tmp, "out"), "--port", port(95),
                            "--taps", "0", "--skip-synthetic", "--skip-real-use"],
                           env=env, capture_output=True, text=True, timeout=300)
        self.assertNotEqual(p.returncode, 0)                       # the idle sample after graded run 1 failed
        self.assertTrue(os.path.exists(os.path.join(tmp, "out", "refstart-1.json")))
        self.assertFalse(os.path.exists(os.path.join(tmp, "out", "refstart-2.json")))
        with open(os.path.join(state, "test_dashes_set.json")) as f:
            self.assertEqual(json.load(f), [f"http://127.0.0.1:{port(95)}/clarity-ref/start", ""])
        self.assertIn("back to the kiosk's own dashboard", p.stderr)


class HomeRelaunch(unittest.TestCase):
    """The S1's kiosk is the home app: force-stop and the system starts it again at once."""

    def test_home_alias_must_resume_in_the_home_task_before_stopping(self):
        dev = mock.Mock(package="dev.kiosk")
        normal = """Stack #1:
          * TaskRecord{abc #42 A=dev.kiosk U=0}
          mResumedActivity: ActivityRecord{abc u0 dev.kiosk/.MainActivity t42}
        Stack #0:
          * TaskRecord{xyz #7 A=dev.kiosk U=0}"""
        home = normal.replace("t42}", "t7}")
        dev.sh.side_effect = ["dev.kiosk/.Launcher", "", "", normal, home]
        with mock.patch.object(perfrun.C, "sleep"):
            perfrun.prepare_home(dev)
        self.assertEqual([call.args[0] for call in dev.sh.call_args_list[1:]], [
            "input keyevent KEYCODE_WAKEUP", "input keyevent KEYCODE_HOME",
            "dumpsys activity activities", "dumpsys activity activities"])

    def test_a_different_home_app_is_left_alone(self):
        dev = mock.Mock(package="dev.kiosk")
        dev.sh.return_value = "dev.kiosk.other/.Launcher"
        perfrun.prepare_home(dev)
        dev.sh.assert_called_once()

    def test_unconfirmed_home_stops_before_force_stop(self):
        dev = mock.Mock(package="dev.kiosk")
        dev.sh.side_effect = ["dev.kiosk/.Launcher", "", "", "no resumed activity"]
        with mock.patch.object(perfrun.C, "now", side_effect=[0, 6]), self.assertRaisesRegex(SystemExit, "isn't in front"):
            perfrun.prepare_home(dev)

    def test_refused_home_leaves_a_regradable_failed_round(self):
        import test_report
        b = test_report.Build()
        b.setUp()
        self.addCleanup(shutil.rmtree, b.dir)
        b.write("plan.json", {"runs": 3, "checked_swipes": True})
        os.remove(os.path.join(b.dir, "refstart-2.json"))
        proc, record = refstart(b.dir, run=2, FAKE_HOME_ABSENT="1")
        self.assertNotEqual(proc.returncode, 0)
        self.assertEqual(record["run"], 2)
        self.assertIn("isn't in front after Home", record["error"])
        with open(os.path.join(b.dir, "state", "commands.log")) as f:
            self.assertNotIn("force-stop", f.read())
        again = subprocess.run([sys.executable, os.path.join(HERE, "..", "regrade.py"), b.dir, "--dry-run"],
                               capture_output=True, text=True, timeout=30)
        self.assertEqual(again.returncode, 0, again.stderr)
        self.assertIn("2 of 3 required rounds", again.stdout)

    def test_normal_task_excludes_only_the_cold_start(self):
        with tempfile.TemporaryDirectory() as tmp:
            p, c = refstart(tmp, FAKE_NORMAL_TASK="1")
            self.assertEqual(p.returncode, 0, p.stderr[-2000:])
            self.assertIn("cold start not graded", p.stderr)
            with open(os.path.join(tmp, "state", "commands.log")) as f:
                commands = f.read()
            self.assertEqual(commands.count("input keyevent KEYCODE_HOME"), 1)
            self.assertLess(commands.index("input keyevent KEYCODE_HOME"), commands.index("am force-stop"))
            run = report.reference_run(c)
            self.assertIsNone(run["start_ms"])
            self.assertGreater(run["ungraded_start_ms"], 0)
            self.assertIn("outside the home task", run["start_error"])
            ref = report.reference_summary([run])
            self.assertEqual(ref["graded_runs"], 1)
            self.assertFalse(ref["start_ms"])
            self.assertEqual(sorted(ref["tiers"]), ["heavy", "light", "typical", "typical-nocam"])

    def test_modern_home_task_uses_its_type(self):
        tasks = """RootTask #16: type=home
            * Task{abc #55 type=home A=dev.kiosk}
            topResumedActivity=ActivityRecord{abc u0 dev.kiosk/.Launcher t55}"""
        self.assertTrue(perfrun.resumed_home(tasks, "dev.kiosk"))
        self.assertFalse(perfrun.resumed_home(tasks.replace("type=home", "type=standard"), "dev.kiosk"))

    def test_a_process_alone_does_not_relaunch_the_kiosk(self):
        for mode, launch in (("service", "am-start"), ("finished", "am-start"), ("service-then-home", "relaunched-by-system")):
            with self.subTest(mode=mode), tempfile.TemporaryDirectory() as tmp:
                env, state = fake_env(tmp, FAKE_HOME_RELAUNCH=mode)
                p = subprocess.run([sys.executable, os.path.join(os.path.dirname(HERE), "perfrun.py"), "coldstart",
                                    "--out", tmp, "--run", "1", "--settle", "3", "--timeout", "15"],
                                   env=env, capture_output=True, text=True, timeout=30)
                self.assertEqual(p.returncode, 0, p.stderr[-2000:])
                with open(os.path.join(tmp, "coldstart-1.json")) as f:
                    c = json.load(f)
                self.assertEqual(c["launch"], launch)
                self.assertIsNotNone(c["page_stop_mono"])
                with open(os.path.join(state, "commands.log")) as f:
                    self.assertEqual(f.read().count("am start -W"), int(launch == "am-start"))

    def test_the_system_relaunch_is_the_cold_start(self):
        tmp = tempfile.mkdtemp()
        env, state = fake_env(tmp, FAKE_HOME_RELAUNCH="1")
        p = subprocess.run([sys.executable, os.path.join(os.path.dirname(HERE), "perfrun.py"), "coldstart",
                            "--out", tmp, "--run", "1", "--settle", "3"], env=env, capture_output=True, text=True, timeout=120)
        self.assertEqual(p.returncode, 0, p.stderr[-2000:])
        with open(os.path.join(tmp, "coldstart-1.json")) as f:
            c = json.load(f)
        self.assertEqual(c["launch"], "relaunched-by-system")
        self.assertEqual(c["ttid_ms"], 1714)
        self.assertIsNotNone(c["page_stop_mono"])
        with open(os.path.join(state, "commands.log")) as f:
            self.assertNotIn("am start -W", f.read())

    def test_graded_run_on_a_home_app_kiosk(self):
        tmp = tempfile.mkdtemp()
        env, state = fake_env(tmp, FAKE_HOME_RELAUNCH="1")
        p = subprocess.run([sys.executable, os.path.join(os.path.dirname(HERE), "perfrun.py"), "refstart",
                            "--out", tmp, "--run", "1", "--settle", "3", "--url", HA.url,
                            "--taps", "0"], env=env, capture_output=True, text=True, timeout=120)
        self.assertEqual(p.returncode, 0, p.stderr[-2000:])
        with open(os.path.join(tmp, "refstart-1.json")) as f:
            c = json.load(f)
        self.assertEqual(c["launch"], "relaunched-by-system")
        self.assertEqual(c["own_page_state"], "finished-still")
        self.assertEqual(sorted(c["tiers"]), ["heavy", "light", "typical", "typical-nocam"])
        self.assertTrue(all("step" in e and "page" in e for e in c["tiers"].values()))
        self.assertGreater(c["engine_mono"], c["proc_mono"])


class DeviceOwner(unittest.TestCase):
    """The Shelly Wall Display XL (Android 11, 2026-12-03): the app is the Device Owner, a protected package, so Android
    ignores `am force-stop`. The runner then has the app restart itself (`--ez restart true`: a new process) and times
    that restart as any other, from the new process's start; the run's file says how the app was restarted."""

    def commands(self, tmp):
        with open(os.path.join(tmp, "state", "commands.log")) as f:
            return f.read()

    def test_an_ignored_force_stop_restarts_the_app_with_its_own_restart(self):
        tmp = tempfile.mkdtemp()
        p, c = refstart(tmp, FAKE_DEVICE_OWNER="1")
        self.assertEqual(p.returncode, 0, p.stderr[-2000:])
        self.assertIn("Android ignored the force-stop", p.stderr)
        self.assertEqual((c["launch"], c["stop_via"], c["force_stop_ignored"]), ("app-restart", "app-restart", "logcat"))
        self.assertIsNone(c["am_total_ms"])
        # The stop mark is the restart intent's line, before the new process the app's alarm starts.
        self.assertIsNotNone(c["stop_mono"])
        self.assertLess(c["stop_mono"], c["proc_mono"])
        self.assertGreater(c["engine_mono"], c["proc_mono"])
        self.assertEqual(c["restart_page"]["tier"], "start")
        self.assertEqual(sorted(c["tiers"]), ["heavy", "light", "typical", "typical-nocam"])
        self.assertTrue(all("step" in e and "page" in e for e in c["tiers"].values()))
        with open(os.path.join(tmp, "state", "app_restarts.json")) as f:
            self.assertEqual(json.load(f), 1)                                  # once, after the ignored stop
        log = self.commands(tmp)
        self.assertLess(log.index("am force-stop sh.edm.s1kiosk"), log.index("--ez restart true"))
        self.assertNotIn("ps -A -o PID,NAME", log.split("--ez restart true")[0])  # the log line said it: no ps
        # Graded as any restart: from the new process's start to the start view usable.
        r = report.reference_run(c)
        self.assertIsNone(r.get("start_error"), r.get("start_error"))
        self.assertGreater(r["start_ms"], 0)
        self.assertEqual(r["launch"], "app-restart")

    def test_a_silently_ignored_force_stop_is_found_by_the_process_the_app_kept(self):
        tmp = tempfile.mkdtemp()
        p, c = refstart(tmp, FAKE_DEVICE_OWNER="silent", GW_PERF_FORCE_STOP_GRACE_S="1")
        self.assertEqual(p.returncode, 0, p.stderr[-2000:])
        self.assertEqual((c["launch"], c["force_stop_ignored"]), ("app-restart", "pid"))
        self.assertLess(c["stop_mono"], c["proc_mono"])
        log = self.commands(tmp).split("--ez restart true")[0]
        self.assertIn("ps -A -o PID,NAME", log)

    def test_a_late_start_line_for_the_running_process_is_not_the_restarts(self):
        """The process the pid check found running isn't the restart's, even when its own start line comes late
        (a relaunch after a stop whose lines were lost): the restart's new process, after the app's 0.6 s alarm, is."""
        tmp = tempfile.mkdtemp()
        p, c = refstart(tmp, FAKE_DEVICE_OWNER="silent", FAKE_LATE_START_LINE="1", GW_PERF_FORCE_STOP_GRACE_S="1")
        self.assertEqual(p.returncode, 0, p.stderr[-2000:])
        self.assertEqual((c["launch"], c["force_stop_ignored"]), ("app-restart", "pid"))
        self.assertGreaterEqual(c["proc_mono"] - c["stop_mono"], 0.5)

    def test_one_missing_process_retries_the_apps_restart_and_times_the_new_process(self):
        tmp = tempfile.mkdtemp()
        p, c = refstart(tmp, FAKE_DEVICE_OWNER="silent", FAKE_RESTART_NO_PROC="once",
                        GW_PERF_FORCE_STOP_GRACE_S="1", GW_PERF_APP_RESTART_WAIT_S="3")
        self.assertEqual(p.returncode, 0, p.stderr[-2000:])
        self.assertTrue(c["app_restart_retried"])
        self.assertEqual(self.commands(tmp).count("--ez restart true"), 2)
        self.assertEqual(self.commands(tmp).count("am force-stop"), 1)
        self.assertLess(c["proc_mono"] - c["stop_mono"], 3)
        self.assertGreater(report.reference_run(c)["start_ms"], 0)

    def test_a_restart_that_starts_no_new_process_fails_the_run(self):
        """Not a cold start: the run fails instead of timing the old process."""
        tmp = tempfile.mkdtemp()
        p, c = refstart(tmp, FAKE_DEVICE_OWNER="1", FAKE_RESTART_NO_PROC="1", GW_PERF_APP_RESTART_WAIT_S="3")
        self.assertNotEqual(p.returncode, 0)
        self.assertIn("no new process", c["error"])
        self.assertEqual(self.commands(tmp).count("--ez restart true"), 2)
        self.assertIsNone(c["proc_mono"])
        self.assertEqual(c["tiers"], {})

    def test_real_use_cold_start_on_a_device_owner(self):
        tmp = tempfile.mkdtemp()
        env, state = fake_env(tmp, FAKE_DEVICE_OWNER="1")
        p = subprocess.run([sys.executable, os.path.join(os.path.dirname(HERE), "perfrun.py"), "coldstart",
                            "--out", tmp, "--run", "1", "--settle", "3"], env=env, capture_output=True, text=True, timeout=120)
        self.assertEqual(p.returncode, 0, p.stderr[-2000:])
        with open(os.path.join(tmp, "coldstart-1.json")) as f:
            c = json.load(f)
        self.assertEqual((c["launch"], c["stop_via"]), ("app-restart", "app-restart"))
        self.assertIsNotNone(c["page_stop_mono"])
        self.assertIsNotNone(report.coldstart_run(c)["stop_to_dashboard_ms"])
        self.assertNotIn("am start -W", self.commands(tmp))    # the app's own restart started it, nothing else

    def test_run_sh_grades_a_device_owner_and_restores_it_the_same_way(self):
        """The whole run on the Device Owner, with an idle sample that fails: the graded run restarts the app with its own
        restart, and the exit trap's restore of the dashboard does too (its force-stop left the app on the same pid)."""
        tmp = tempfile.mkdtemp()
        env, state = fake_env(tmp, FAKE_DEVICE_OWNER="1", FAKE_IDLE_FAILS="1", GW_PERF_COLD_SETTLE="0", GW_PERF_RUN_GAP="0",
                              GW_PERF_BETWEEN_QUIET="0.3", FAKE_HA_URL=f"http://127.0.0.1:{port(95)}")
        p = subprocess.run([RUN, "--frame", "test-frame", "--runs", "1", "--out", os.path.join(tmp, "out"), "--port", port(95),
                            "--taps", "0", "--skip-synthetic", "--skip-real-use"],
                           env=env, capture_output=True, text=True, timeout=300)
        self.assertNotEqual(p.returncode, 0)                       # the idle sample after graded run 1 failed
        with open(os.path.join(tmp, "out", "refstart-1.json")) as f:
            c = json.load(f)
        self.assertIsNone(c["error"], c["error"])
        self.assertEqual(c["launch"], "app-restart")
        self.assertIn("restoring the dashboard", p.stderr)
        self.assertIn("Android ignored the force-stop (the app is protected): restarting it with its own restart", p.stderr)
        restore = self.commands(tmp).rsplit("am force-stop", 1)[1]
        self.assertIn("pidof sh.edm.s1kiosk", restore)
        self.assertIn("am start -n sh.edm.s1kiosk/.MainActivity --ez restart true", restore)


def refstart(tmp, run=1, taps=0, **env_extra):
    with FakeHA() as ha:
        # As run.sh leaves it for the graded part: the kiosk points at the reference dashboard's start view.
        env_extra.setdefault("FAKE_SAVED_URL", ha.url + "/clarity-ref/start")
        env, state = fake_env(tmp, GW_PERF_COLD_SETTLE="0", FAKE_HA_URL=ha.url, **env_extra)
        p = subprocess.run([sys.executable, os.path.join(os.path.dirname(HERE), "perfrun.py"), "refstart",
                            "--out", tmp, "--run", str(run), "--settle", "0", "--url", ha.url,
                            "--taps", str(taps), "--timeout", "90", "--between-quiet", "0.3"], env=env, capture_output=True, text=True, timeout=150)
    with open(os.path.join(tmp, f"refstart-{run}.json")) as f:
        return p, json.load(f)


def unasked(tmp):
    p = os.path.join(tmp, "state", "unasked.json")
    if not os.path.exists(p):
        return []
    with open(p) as f:
        return json.load(f)


class CpuClock(unittest.TestCase):
    """#244: the runner samples every core's clock while a view is open (read-only sysfs cats)."""

    def test_each_view_has_its_clock(self):
        tmp = tempfile.mkdtemp()
        # Real time so the 0.3 s interval is longer than a fake adb call, letting samples land inside
        # each view and (if the stop rule regresses) during the 1.5 s tail after the last view's done.
        p, c = refstart(tmp, GW_PERF_CPU_CLOCK_S="0.3", GW_PERF_TIME_SCALE="1")
        self.assertEqual(p.returncode, 0, p.stderr[-1500:])
        self.assertEqual(c["cpu_max_khz"], {"0": 1608000, "1": 1608000, "2": 1608000, "3": 1608000})
        views = {v for v, _, _ in c["cpu_khz"]}
        self.assertLessEqual(views, {"light", "typical-nocam", "typical", "heavy"})
        self.assertTrue(views, c.get("cpu_khz"))
        self.assertTrue(all(k == {"0": 1200000, "1": 1200000, "2": 1200000, "3": 1200000} for _, _, k in c["cpu_khz"]))
        self.assertEqual(c["cpu_clock_s"], 0.3)
        self.assertNotIn("thread_errors", c)                   # the sampler starts after the run's state exists
        # Only while a view is open, not after its done line: the runner then waits 1.5 s more before it
        # stops (break_after), and the old rule went on sampling the last view through it. Compare with
        # done_at (+ 0.1 s for cpu_khz's 0.1 s rounding) instead of a fixed margin after the last swipe.
        for view in views:
            done_at = c["tiers"][view]["done_at"]
            self.assertLessEqual(max(t for v, t, _ in c["cpu_khz"] if v == view), done_at + 0.1)
        last = c["order"][-1]
        self.assertIn(last, views)
        with open(os.path.join(tmp, "state", "..", "state", "commands.log")) as f:
            log = f.read()
        self.assertIn("cpufreq/scaling_cur_freq", log)
        self.assertNotRegex(log, r"echo .*> */sys|setprop|cpufreq/scaling_(max|min|setspeed)")   # reads only


class CpuNumbers(unittest.TestCase):
    """CodeRabbit on #250: the shell lists cpu10 before cpu2; each reading keeps its CPU's number."""

    def test_numbers_from_the_paths(self):
        class Dev:
            def sh(self, cmd, timeout=60):
                assert "scaling_cur_freq" in cmd and "cat" in cmd
                return "".join(f"/sys/devices/system/cpu/cpu{i}/cpufreq/scaling_cur_freq {k}\n"
                               for i, k in ((0, 1200000), (1, 1200000), (10, 1608000), (2, 1008000)))
        self.assertEqual(perfrun.cpu_khz(Dev(), "scaling_cur_freq"), {"0": 1200000, "1": 1200000, "2": 1008000, "10": 1608000})
        self.assertEqual(list(perfrun.cpu_khz(Dev(), "scaling_cur_freq")), ["0", "1", "2", "10"])


class Threads(unittest.TestCase):
    """s1rtc5: a local named like the runner's stream-stop helper made it a bool, and its thread died
    on every view (TypeError: 'bool' object is not callable) while the runs went on. Any exception in
    a runner thread now fails the run, and a graded run raises none."""

    def test_a_graded_run_raises_nothing_in_any_thread(self):
        tmp = tempfile.mkdtemp()
        p, c = refstart(tmp, taps=2)
        self.assertEqual(p.returncode, 0, p.stderr[-1500:])
        self.assertNotIn("Exception in thread", p.stderr)
        self.assertNotIn("thread_errors", c)
        self.assertIsNone(c["error"])

    def test_a_thread_that_raises_is_recorded(self):
        old = threading.excepthook
        try:
            errors = perfrun.watch_threads()
            th = threading.Thread(target=lambda: True(), name="still")
            with open(os.devnull, "w") as quiet, contextlib.redirect_stderr(quiet):
                th.start()
                th.join()
        finally:
            threading.excepthook = old
        self.assertEqual(errors, ["still: TypeError: 'bool' object is not callable"])


class FakeMatchesThePanel(unittest.TestCase):
    """smoke7 failed on the panel while CI was green: the fake logged shorter lines than the page
    does. The fake must log the reference page's lines in the shapes the S1 logged them
    (test/page-lines.json), and as long."""

    def test_every_line_has_the_panels_keys(self):
        with open(os.path.join(HERE, "page-lines.json")) as f:
            want = json.load(f)["shapes"]
        tmp = tempfile.mkdtemp()
        # #410: heavy's dialogs held past its own wait, so the fake logs a settle line too.
        p, _ = refstart(tmp, taps=2, FAKE_SWIPES="1", FAKE_SETTLE_VIA="heavy")
        self.assertEqual(p.returncode, 0, p.stderr[-1500:])
        got = {}
        with open(os.path.join(tmp, "state", "page-lines.jsonl")) as f:
            for l in f:
                d = json.loads(l)
                got.setdefault(d["shape"], set()).add(tuple(d["keys"]))
        self.assertEqual(sorted(got), sorted(want))
        for shape, keys in want.items():
            with self.subTest(shape):
                self.assertEqual(got[shape], {tuple(keys)})


class FakeStateIsAtomic(unittest.TestCase):
    """#251's CI flake: a fake adb process read a state file another was writing (truncated, not yet
    written) and got nothing; the fake screen then slept. Writes are now atomic."""

    def test_a_reader_never_sees_a_half_written_file(self):
        tmp = tempfile.mkdtemp()
        env = dict(os.environ, FAKE_ADB_STATE=tmp)
        code = ("import sys, time; sys.path.insert(0, %r); import fake_adb as F\n"
                "if sys.argv[1] == 'w':\n"
                "    for i in range(3000): F.save('awake_at.json', time.time())\n"
                "else:\n"
                "    F.save('awake_at.json', time.time()); bad = 0\n"
                "    for i in range(3000): bad += F.state('awake_at.json') is None\n"
                "    print(bad)\n") % HERE
        w = subprocess.Popen([sys.executable, "-c", code, "w"], env=env)
        r = subprocess.run([sys.executable, "-c", code, "r"], env=env, capture_output=True, text=True, timeout=120)
        w.wait(timeout=120)
        self.assertEqual(r.stdout.strip(), "0", r.stderr[-800:])


class FakeSplitsLikeThePage(unittest.TestCase):
    """The fake's page_lines must give exactly what the page's consoleLines (stats.js) gives."""

    def test_the_fake_and_the_page_split_alike(self):
        node = shutil.which("node")
        if not node:
            if os.environ.get("CI"):
                raise AssertionError("node is needed")
            raise unittest.SkipTest("node isn't installed (CI has it)")
        sys.path.insert(0, HERE)
        os.environ.setdefault("FAKE_ADB_STATE", tempfile.mkdtemp())
        import fake_adb as F
        texts = ['{"t":"done"}', json.dumps({"x": list(range(500))}, separators=(",", ":")),
                 json.dumps({"names": ["Küche %d 🌡 Wohnzimmer" % i for i in range(200)]}, ensure_ascii=False),
                 "a" * 899 + " " + "b" * 1200]
        js = ("const S=require(process.argv[1]);const ts=JSON.parse(require('fs').readFileSync(0,'utf8'));"
              "process.stdout.write(JSON.stringify(ts.map((t)=>S.consoleLines('GWPERF','k:1',t))))")
        out = subprocess.run([node, "-e", js, os.path.join(os.path.dirname(HERE), "page", "stats.js")],
                             input=json.dumps(texts), capture_output=True, text=True, timeout=30)
        page = json.loads(out.stdout)
        for text, want in zip(texts, page):
            with self.subTest(text[:20]):
                self.assertEqual(F.page_lines("k:1", text), want)
                self.assertTrue(all(len(l.encode()) <= 1023 for l in want))

    def test_the_fakes_protocol_is_the_pages(self):
        sys.path.insert(0, HERE)
        os.environ.setdefault("FAKE_ADB_STATE", tempfile.mkdtemp())
        import fake_adb as F
        with open(os.path.join(os.path.dirname(HERE), "page", "tiers.json")) as f:
            self.assertEqual(json.load(f)["PROTOCOL"], F.PROTOCOL)
        # Equal today also when the fake writes the number itself; it must read it from the pages.
        with open(os.path.join(HERE, "fake_adb.py")) as f:
            self.assertEqual(re.findall(r"PROTOCOL\s*=\s*\d|[\"']protocol[\"']\s*:\s*\d", f.read()), [])


class SurfaceFlingerNames(unittest.TestCase):
    """The Pixel Tablet's Android 17 run (2026-11-19): SurfaceFlinger listed every layer as
    `RequestedLayerState{…}`, the SurfaceView's after the view's hash; the runner named none, and open, restart and live updates were n/a on
    every view. The runner reads that listing, and says so when it can't read one."""

    def build(self, tmp):
        with open(os.path.join(tmp, "device.json"), "w") as f:
            json.dump({"frame": "f", "mem_total_kb": 1, "display": {"density": "240"}, "app": {"package": "sh.edm.s1kiosk"}}, f)
        return report.build(tmp)

    def test_android_15_and_later_layers_give_frames(self):
        tmp = tempfile.mkdtemp()
        p, c = refstart(tmp, FAKE_SF_WRAPPED="1")
        self.assertEqual(p.returncode, 0, p.stderr[-1500:])
        self.assertNotIn("SurfaceView this runner can read", p.stderr)
        self.assertTrue(c["presents_mono_ms"])
        with open(os.path.join(tmp, "state", "commands.log")) as f:
            latency = {c for c in f.read().splitlines() if "--latency" in c}
        # By the whole name, the view's hash and #<id> included (the fake, as API 37, answers no other); the
        # BLAST child (the frames) and its parent (none) are both asked, and the newest frame wins.
        self.assertTrue(any("--latency 'f5fea55 SurfaceView[sh.edm.s1kiosk/sh.edm.s1kiosk.MainActivity](BLAST)#163'" in c
                            for c in latency), latency)
        run = self.build(tmp)["graded"]["reference"]["per_run"][0]
        self.assertIsNone(run["start_error"])
        self.assertGreater(run["start_ms"], 0)
        for t, r in run["tiers"].items():
            self.assertIsNotNone(r.get("load_ms"), (t, r.get("load_error")))
            self.assertIsNotNone(r.get("latency"), (t, r.get("updates_error")))
            self.assertIs(r["sf_valid"], True, t)               # scrolling from frames on screen, not rAF only

    def test_fake_page_clock_stays_tied_to_surfaceflinger_across_wall_clock_steps(self):
        # #5438: page_clock() used to read time.time() separately from now() (monotonic), while page_log converted
        # epoch_ms back with the process's cached wall_minus_mono(). A host wall-clock step or a pause between
        # now() and clk() shifted the page timeline past SurfaceFlinger's 500 ms window.
        sys.path.insert(0, HERE)
        os.environ.setdefault("FAKE_ADB_STATE", tempfile.mkdtemp())
        import clock as C
        import fake_adb as F
        real_time = time.time
        step = [0.0]
        F.WALL_MINUS_MONO.clear()
        try:
            with mock.patch.object(C.time, "time", side_effect=lambda: real_time() + step[0]):
                clk, tie = F.page_clock()
                step[0] = 0.5  # host wall clock steps +0.5 s (+2.5 s scaled at TIME_SCALE=0.2)
                a = F.now()
                origin = clk(a) - 5000
                ref = dict({"t": "refdash"}, **tie(origin))
                ref["mono"] = round(ref["epoch_ms"] / 1000 - F.wall_minus_mono(), 3)
                m0 = F.now()
                t0 = clk(m0) - origin
                pres_ms = [round((m0 + k * 0.016666666) * 1000, 3) for k in range(30)]
                step_obj = {
                    "t0": round(t0, 1),
                    "from": "sent",
                    "changes": [[round(10.0 * k, 1), round(10.0 * k + 0.4, 1), 0, 0, round(10.0 * k + 0.6, 1)]
                                for k in range(1, 49)],
                    "sf": {
                        "period_ms": 16.667,
                        "window_ms": [m0 * 1000, (m0 + 0.5) * 1000],
                        "oldest_ms": (m0 - 1.0) * 1000,
                        "presents_ms": pres_ms,
                    },
                }
                lat, err = report.change_to_screen(step_obj, ref)
                self.assertIsNone(err)
                self.assertIsNotNone(lat)
        finally:
            F.WALL_MINUS_MONO.clear()

    def test_vitro_on_android_15_and_later_reads_its_vri_layer(self):
        # The Pixel Tablet's Android 17 (2026-11-26): Vitro's frames are on `VRI-<pkg>/<activity>#n`, not on the window's
        # container `<hash> <pkg>/<activity>#n`. The runner took only the container, and the grade came out E (open,
        # restart and live updates not measured on every page).
        tmp = tempfile.mkdtemp()
        p, c = refstart(tmp, FAKE_SF_WRAPPED="1", FAKE_VITRO="true", GW_PERF_ENGINE="vitro")
        self.assertEqual(p.returncode, 0, p.stderr[-1500:])
        self.assertTrue(c["presents_mono_ms"])
        with open(os.path.join(tmp, "state", "commands.log")) as f:
            latency = {c for c in f.read().splitlines() if "--latency" in c}
        self.assertTrue(any("--latency 'VRI-sh.edm.s1kiosk/sh.edm.s1kiosk.MainActivity#158'" in c for c in latency), latency)
        self.assertFalse(any("SurfaceView" in c for c in latency), latency)    # never GeckoView's, on Vitro
        run = self.build(tmp)["graded"]["reference"]["per_run"][0]
        self.assertIsNone(run["start_error"])
        # Every graded view is there (Sourcery on #949: an empty `tiers` would pass the checks below), each measured.
        with open(os.path.join(os.path.dirname(HERE), "page", "tiers.json")) as f:
            self.assertEqual(sorted(run["tiers"]), sorted(json.load(f)["ORDER"]))
        for t, r in run["tiers"].items():
            self.assertIsNotNone(r.get("load_ms"), (t, r.get("load_error")))
            self.assertIs(r["sf_valid"], True, t)

    def test_vitro_on_android_15_and_later_checks_its_fallbacks_surfaceview(self):
        # Greptile on #949: sfcheck's page is a web page, which Vitro shows in its GeckoView fallback, so the check reads
        # the SurfaceView's BLAST layer (`<hash> SurfaceView[…](BLAST)#n`), not the VRI layer Vitro's own frames are on.
        # With Vitro on, the Android 17 fake answered only the VRI layer, and the check read no frames.
        p, out = sfcheck(tempfile.mkdtemp(), FAKE_SF_WRAPPED="1", FAKE_VITRO="true", GW_PERF_ENGINE="vitro")
        self.assertEqual(p.returncode, 0, p.stderr[-800:])
        self.assertIsNone(out["why"])
        self.assertGreater(out["frames"], 0)
        self.assertGreaterEqual(out["reach_ms"], P.SF_ONE_READ_MS)

    def test_a_listing_it_cant_read_is_said_once(self):
        tmp = tempfile.mkdtemp()
        p, c = refstart(tmp, FAKE_SF_UNNAMED="1")
        self.assertEqual(p.returncode, 0, p.stderr[-1500:])
        self.assertEqual(p.stderr.count("SurfaceView this runner can read"), 1, p.stderr[-1500:])
        self.assertIn("SomeNewLayer<sh.edm.s1kiosk/", p.stderr)
        self.assertEqual(c["presents_mono_ms"], [])


def latency_reads_inside_windows(state):
    """The `--latency` reads the runner sent while a page's window was open (the fake marks each window)."""
    with open(os.path.join(state, "commands.log")) as f:
        lines = f.read().splitlines()
    inside, n = False, 0
    for l in lines:
        if l.startswith("window open"):
            inside = True
        elif l.startswith("window closed"):
            inside = False
        elif inside and "--latency" in l:
            n += 1
    return n


def sfcheck(tmp, *extra, **env_extra):
    env, state = fake_env(tmp, **env_extra)
    p = subprocess.run([sys.executable, os.path.join(os.path.dirname(HERE), "perfrun.py"), "sfcheck", "--out", tmp,
                        "--url", "http://127.0.0.1:1/clarity/page/sfcheck.html", *extra], env=env, capture_output=True, text=True, timeout=120)
    with open(os.path.join(tmp, "sfcheck.json")) as f:
        return p, json.load(f)


class SurfaceFlingerHistory(unittest.TestCase):
    """#643: the Pixel Tablet's Android 17 keeps about 59 frames (0.98 s) in `--latency`, shorter than a swipe's
    window; the S1 keeps 127 (2.1 s), enough. Where one read can't cover a window, the runner reads during it."""

    def build(self, tmp):
        with open(os.path.join(tmp, "device.json"), "w") as f:
            json.dump({"frame": "f", "mem_total_kb": 1, "display": {"density": "240"}, "app": {"package": "sh.edm.s1kiosk"}}, f)
        return report.build(tmp)["graded"]["reference"]["per_run"][0]

    def test_one_read_window_record_is_the_old_one(self):
        """The S1 path's record, from SfReads with no polling, is what one read gave (test_report's one_read_record)."""
        import test_report

        class Dev:
            sf_name = "SurfaceView - p/p.A#0"

            def sf(self):
                return 16.666, [int(t * 1e6) for t in range(10_000, 12_100, 16)]

        rec = perfrun.SfReads(Dev(), 0).window(10.5, 11.6)
        self.assertEqual(json.dumps(rec), json.dumps(test_report.one_read_record(*Dev().sf(), 10.5, 11.6)))

    def test_a_short_history_is_read_during_each_window(self):
        # 28 frames (0.47 s) against the fake's 0.5 s windows, in real time (the frames and the reads are): one read,
        # after the step line and a --list, reaches back too little; reads every 0.05 s join up.
        runs = {}
        for poll in ("0", "0.05"):
            tmp = tempfile.mkdtemp()
            p, c = refstart(tmp, FAKE_SF_HISTORY="28", GW_PERF_TIME_SCALE="1", GW_PERF_SF_POLL=poll)
            self.assertEqual(p.returncode, 0, p.stderr[-1500:])
            runs[poll] = (c, self.build(tmp), latency_reads_inside_windows(os.path.join(tmp, "state")))
        c, run, inside = runs["0"]
        self.assertEqual([r["sf_valid"] for r in run["tiers"].values()], [False] * 4)    # the tablet's run 3
        c, run, inside = runs["0.05"]
        self.assertGreater(inside, 8)
        self.assertEqual([r["sf_valid"] for r in run["tiers"].values()], [True] * 4)
        self.assertIsNone(run["start_error"])
        for t, e in c["tiers"].items():
            self.assertTrue(all(sw["sf"]["reads"] >= 3 for sw in e["swipes"]), t)
            self.assertLess(e["step"]["sf"]["oldest_ms"], e["step"]["sf"]["window_ms"][0], t)  # the updates window too

    def test_the_check_reads_the_s1_once(self):
        p, out = sfcheck(tempfile.mkdtemp())
        self.assertEqual(p.returncode, 0, p.stderr[-800:])
        self.assertEqual(p.stdout.strip(), "0")
        self.assertEqual(out["poll_s"], 0)
        # It stops once the frames are enough for one read (at most the S1's 127), full or not.
        self.assertLessEqual(out["frames"], 127)
        self.assertGreaterEqual(out["reach_ms"], P.SF_ONE_READ_MS)

    def test_the_check_reads_a_short_history_during_each_window(self):
        # 100 frames (1.67 s): under the one-read bar, as the Pixel Tablet's 59 are (test_report has its numbers);
        # room for a fake read slowed by a busy test machine (a Python start each).
        p, out = sfcheck(tempfile.mkdtemp(), FAKE_SF_HISTORY="100", GW_PERF_TIME_SCALE="1")
        self.assertEqual(p.returncode, 0, p.stderr[-800:])
        self.assertEqual((out["frames"], out["full"]), (100, True))
        self.assertAlmostEqual(out["reach_ms"], 1666.7, delta=0.1)       # 100 frames, a refresh apart
        self.assertEqual(out["poll_s"], P.SF_POLL_MAX_S)
        self.assertGreater(out["list_ms"], 0)                           # the listing reads were timed too (CodeRabbit on #648)
        self.assertLessEqual(max(out["read_ms"], out["list_ms"]), out["reach_ms"] / 2)
        self.assertEqual(float(p.stdout.strip()), out["poll_s"])
        self.assertIn("a read every 0.3 s", p.stderr)

    def test_blank_check_page_explains_a_successful_reverse_can_still_fail(self):
        p, out = sfcheck(tempfile.mkdtemp(), "--timeout", "5", FAKE_SF_BLANK="1")
        self.assertEqual(p.returncode, 2)
        self.assertIn("even if adb reverse succeeded", out["why"])
        self.assertIn("--ha-transport lan", p.stderr)

    def test_the_check_fails_fast(self):
        p, out = sfcheck(tempfile.mkdtemp(), FAKE_SF_HISTORY="3", GW_PERF_TIME_SCALE="1")
        self.assertEqual(p.returncode, 2)
        self.assertIsNone(out["poll_s"])
        self.assertIn("reads can't come often enough", out["why"])
        p, out = sfcheck(tempfile.mkdtemp(), FAKE_SF_UNNAMED="1")
        self.assertEqual(p.returncode, 2)
        self.assertIn("lists no SurfaceView of sh.edm.s1kiosk", out["why"])

    def test_a_slow_listing_fails_the_check(self):
        """CodeRabbit on #648: every third read at the poll rhythm lists the layers first; a listing slower than half
        the history would leave gaps however quick the layer's own read is, so the check times it and stops."""
        p, out = sfcheck(tempfile.mkdtemp(), FAKE_SF_HISTORY="100", FAKE_SF_SLOW_LIST="1.0", GW_PERF_TIME_SCALE="1")
        self.assertEqual(p.returncode, 2, p.stderr[-800:])
        self.assertGreater(out["list_ms"], 1000)
        self.assertLess(out["read_ms"], out["reach_ms"] / 2)
        self.assertIn("reads can't come often enough", out["why"])

    def test_a_lockdown_reads_once(self):
        p, out = sfcheck(tempfile.mkdtemp(), FAKE_LOCKDOWN="1")
        self.assertEqual(p.returncode, 0, p.stderr[-800:])
        self.assertEqual(out["poll_s"], 0)
        self.assertIn("lockdown", out["why"])


class SurfaceFlingerCheckInRunSh(unittest.TestCase):
    """#643: run.sh runs the check before the test page and the graded part, and stops there when it fails."""

    def run_sh(self, *extra, **env_extra):
        tmp = tempfile.mkdtemp()
        env, state = fake_env(tmp, FAKE_HA_URL=f"http://127.0.0.1:{port(76)}", GW_PERF_COLD_SETTLE="0", GW_PERF_RUN_GAP="0",
                              **env_extra)
        out = os.path.join(tmp, "out")
        p = subprocess.run([RUN, "--frame", "aqara-s1-plus", "--runs", "1", "--out", out, "--port", port(76), "--quick", *extra],
                           env=env, capture_output=True, text=True, timeout=300)
        return p, out, state

    def assert_dashboard_restored(self, state):
        with open(os.path.join(state, "commands.log")) as f:
            commands = f.read().splitlines()
        opened = next(i for i, cmd in enumerate(commands) if "/sfcheck.html" in cmd)
        am = [cmd for cmd in commands[opened + 1:] if cmd.startswith("shell am ")]
        self.assertEqual(am[:2], ["shell am force-stop sh.edm.s1kiosk",
                                  "shell am start -n sh.edm.s1kiosk/.MainActivity"])
        self.assertTrue(am[-1].endswith("--ez test_hold false"))

    def test_check_only(self):
        p, out, state = self.run_sh("--sf-check-only")
        self.assertEqual(p.returncode, 0, p.stderr[-2000:])
        with open(os.path.join(out, "sfcheck.json")) as f:
            self.assertEqual(json.load(f)["poll_s"], 0)
        with open(os.path.join(out, "netcheck.json")) as f:                 # the network check too (#649)
            self.assertIs(json.load(f)["quiet"], True)
        self.assertEqual([f for f in os.listdir(out) if f.startswith(("synthetic-", "refstart-", "idle-"))], [])
        self.assertIn("checks done (--sf-check-only)", p.stderr)
        with open(os.path.join(state, "commands.log")) as f:
            log = f.read()
        self.assertNotIn("lanprobe", log)
        self.assertNotIn("nc ", log)                                     # no LAN probe for the check alone
        self.assert_dashboard_restored(state)

    def test_check_only_failure_restores_the_dashboard(self):
        p, _, state = self.run_sh("--sf-check-only", FAKE_SF_UNNAMED="1")
        self.assertEqual(p.returncode, 2, p.stderr[-2000:])
        self.assertIn("SurfaceFlinger check failed", p.stderr)
        self.assert_dashboard_restored(state)

    @unittest.skipUnless(hasattr(os, "killpg"), "Ctrl-C to a POSIX process group")
    def test_interrupted_display_check_restores_the_dashboard_in_a_full_run(self):
        tmp = tempfile.mkdtemp()
        env, state = fake_env(tmp, FAKE_SF_BLANK="1", FAKE_HA_URL=f"http://127.0.0.1:{port(76)}")
        cmd = [RUN, "--frame", "test-frame", "--out", os.path.join(tmp, "out"), "--port", port(76)]
        with subprocess.Popen(cmd, env=env, stdout=subprocess.DEVNULL, stderr=subprocess.PIPE,
                              text=True, start_new_session=True) as proc:
            try:
                # The check page has opened and the fake has begun answering display reads.
                deadline = time.monotonic() + 60
                log = os.path.join(state, "commands.log")
                while time.monotonic() < deadline and proc.poll() is None:
                    if os.path.exists(log):
                        with open(log) as f:
                            _, opened, remaining = f.read().partition("/sfcheck.html")
                        if opened and "dumpsys SurfaceFlinger" in remaining:
                            break
                    time.sleep(0.05)
                else:
                    self.fail("the display check did not start")
                os.killpg(proc.pid, signal.SIGINT)
                _, err = proc.communicate(timeout=45)
                self.assertNotEqual(proc.returncode, 0, err[-1200:])
            finally:
                if proc.poll() is None:
                    os.killpg(proc.pid, signal.SIGKILL)
        self.assert_dashboard_restored(state)

    def test_documented_vitro_check_uses_the_fallback(self):
        with open(os.path.join(HERE, "../../../docs/perf.md")) as f:
            example = next((line for line in f if line.startswith("tools/perf/run.sh ") and
                            "--engine vitro" in line and "--sf-check-only" in line), None)
        self.assertIsNotNone(example, "Missing Vitro display check example")
        p, out, state = self.run_sh(*shlex.split(example)[1:], FAKE_SF_WRAPPED="1", FAKE_VITRO="true")
        self.assertEqual(p.returncode, 0, p.stderr[-2000:])
        with open(os.path.join(out, "device.json")) as f:
            self.assertEqual(json.load(f)["engine"], "vitro")
        self.assertIn("checks done (--sf-check-only)", p.stderr)
        self.assert_dashboard_restored(state)

    def test_unreadable_last_cpu_zone_keeps_the_other_readings(self):
        p, out, _ = self.run_sh("--sf-check-only", FAKE_THERMAL="partial")
        self.assertEqual(p.returncode, 0, p.stderr[-2000:])
        self.assertIn("CPU 42 °C", p.stderr)
        self.assertEqual(report.read_thermal(os.path.join(out, "thermal.tsv")),
                         [{"phase": "start", "zones": {"cpu0": 42.0, "gpu": 55.0}}])

    def test_no_readable_cpu_temperature_skips_the_cooldown(self):
        p, _, _ = self.run_sh("--sf-check-only", FAKE_THERMAL="unavailable")
        self.assertEqual(p.returncode, 0, p.stderr[-2000:])
        self.assertIn("CPU temperature unavailable", p.stderr)

    def test_adb_failure_while_waiting_to_cool_stops_the_run(self):
        p, _, _ = self.run_sh("--sf-check-only", FAKE_THERMAL="disconnect")
        self.assertNotEqual(p.returncode, 0)
        self.assertIn("device offline", p.stderr)
        self.assertNotIn("checks done", p.stderr)

    def test_a_short_history_stops_the_run_before_it_starts(self):
        p, out, state = self.run_sh(FAKE_SF_HISTORY="3", GW_PERF_TIME_SCALE="1")
        self.assertEqual(p.returncode, 2, p.stderr[-2000:])
        self.assertIn("the SurfaceFlinger check failed, before the run", p.stderr)
        self.assert_dashboard_restored(state)
        self.assertEqual([f for f in os.listdir(out) if f.startswith(("synthetic-", "refstart-"))], [])

    def test_a_set_way(self):
        # --sf-check-only is the check: a set way would skip it (CodeRabbit on #648).
        p, out, _ = self.run_sh("--sf-check-only", "--sf-poll", "0.2")
        self.assertEqual(p.returncode, 2)
        self.assertIn("--sf-check-only runs the check", p.stderr)
        p, out, _ = self.run_sh("--sf-check-only", "--idle-only", "x")        # CodeRabbit on #648: no check would run
        self.assertEqual(p.returncode, 2)
        self.assertIn("--sf-check-only and --idle-only can't be combined", p.stderr)
        self.assertFalse(os.path.exists(out))                                  # refused before anything ran
        p, _, _ = self.run_sh("--sf-poll", "often")
        self.assertEqual(p.returncode, 2)
        self.assertIn("--sf-poll is auto, 0 or seconds", p.stderr)

    def test_an_idle_only_sample_takes_the_set_way(self):
        """CodeRabbit on #648: --idle-only leaves before the check; it reads at --sf-poll's rhythm, the known layer
        alone between full listings (sf_poll_read), or once every 1.5 s without it."""
        counts = {}
        for poll in ("0", "0.1"):
            p, out, state = self.run_sh("--idle-only", "x", "--sf-poll", poll, GW_PERF_IDLE_WINDOW="3", GW_PERF_TIME_SCALE="1")
            self.assertEqual(p.returncode, 0, p.stderr[-2000:])
            with open(os.path.join(state, "commands.log")) as f:
                sf = [l for l in f.read().splitlines() if "dumpsys SurfaceFlinger" in l]
            counts[poll] = (sum("--list" in l for l in sf), sum("--latency" in l for l in sf))
        self.assertEqual(counts["0"][0], counts["0"][1])                 # each read a listing and its layer
        self.assertGreater(counts["0.1"][1], counts["0.1"][0])           # the layer alone between listings
        self.assertGreater(counts["0.1"][1], 2 * counts["0"][1])


class LongLines(unittest.TestCase):
    """The S1 keeps 1023 bytes of a page's console line (smoke7, 2026-11-12). Pages split longer
    lines into parts (stats.js consoleLines) and the runner joins them (perflib.PageLines)."""

    def test_smoke7_unsplit_lines_are_cut_and_said_not_a_failed_run(self):
        """The page lines as d60ec95 logged them: the updates steps are cut at 1023 bytes. The run
        isn't failed: scroll, taps and loads stand, and the report says what didn't parse."""
        tmp = tempfile.mkdtemp()
        p, c = refstart(tmp, FAKE_NO_SPLIT="1")
        self.assertEqual(p.returncode, 0, p.stderr[-1500:])
        self.assertIsNone(c["error"])
        self.assertEqual(c["missing_steps"], ["light", "typical-nocam", "typical", "heavy"])
        # Each page's updates step, and the camera lines: since protocol 6 (#202) even typical's one
        # stream carries its WebRTC receiver's counts, so it is longer than a logcat line too.
        self.assertEqual(c["bad_page_lines"], 6)
        self.assertNotIn("camera", c["tiers"]["heavy"])
        self.assertNotIn("camera", c["tiers"]["typical"])
        with open(os.path.join(tmp, "device.json"), "w") as f:
            json.dump({"frame": "f", "mem_total_kb": 1, "display": {"density": "240"}, "app": {"package": "sh.edm.s1kiosk"}}, f)
        rep = report.build(tmp)
        self.assertIn("6 page line(s) didn't parse or never arrived whole (cut off in logcat?)", rep["grade"]["provisional_reasons"])
        t = rep["graded"]["reference"]["tiers"]["light"]
        self.assertIsNotNone(t["scroll"])
        self.assertEqual(t["updates_errors"], ["the page's updates step never arrived"])
        self.assertNotIn("protocol ;", rep["grade"]["headline"])

    def test_a_line_whose_parts_never_all_arrive_is_counted_at_done(self):
        """Verifier ce144dd0: a part left pending was dropped silently. At the page's done it counts."""
        tmp = tempfile.mkdtemp()
        p, c = refstart(tmp, FAKE_DROP_LAST_PART="1")
        self.assertEqual(p.returncode, 0, p.stderr[-1500:])
        self.assertEqual(c["missing_steps"], ["light", "typical-nocam", "typical", "heavy"])
        self.assertEqual(c["bad_page_lines"], 4)                         # each page's
        self.assertEqual([e["lost_lines"] for e in c["tiers"].values()], [1, 1, 1, 1])

    def test_a_sheet_opened_by_a_swipe_is_recorded_apart_from_timed_dialogs(self):
        with tempfile.TemporaryDirectory() as tmp:
            p, c = refstart(tmp, FAKE_SWIPE_SHEET="1")
            self.assertEqual(p.returncode, 0, p.stderr[-1500:])
            self.assertEqual(report.invalid_swipe(c, []), "light: invalid swipe (unexpected dialog)")
            light = c["tiers"]["light"]
            self.assertEqual([(x["n"], x["closed"], x["clean"]) for x in light["swipe_sheets"]], [(1, 1, True)])
            self.assertEqual(len(light["swipes"]), 2)
            self.assertNotIn("dialogs", light)

    def test_a_lost_scroll_step_is_counted_and_makes_it_provisional(self):
        """A swipe answered with no scroll step back would leave 5 of 6 swipes pooled, unremarked."""
        tmp = tempfile.mkdtemp()
        p, c = refstart(tmp, FAKE_DROP_SCROLL_STEP="1")
        self.assertEqual(p.returncode, 0, p.stderr[-1500:])
        self.assertEqual([e["lost_scroll_steps"] for e in c["tiers"].values()], [1, 1, 1, 1])
        self.assertEqual(c["bad_page_lines"], 0)                         # nothing cut: the line never came
        with open(os.path.join(tmp, "device.json"), "w") as f:
            json.dump({"frame": "f", "mem_total_kb": 1, "display": {"density": "240"}, "app": {"package": "sh.edm.s1kiosk"}}, f)
        g = report.build(tmp)["grade"]
        self.assertIn("4 swipe(s) answered with no scroll step back", g["provisional_reasons"])

    def test_optional_tap_details_do_not_cost_a_graded_input(self):
        p, c = refstart(tempfile.mkdtemp(), taps=2, FAKE_TAP_DETAILS="1")
        self.assertEqual(p.returncode, 0, p.stderr[-1500:])
        self.assertEqual(c["bad_page_lines"], 0)
        for tier, entry in c["tiers"].items():
            self.assertEqual(entry["lost_lines"], 0)
            self.assertEqual(entry["input"]["inp_ms"], 48)
            self.assertEqual(report.tier_run(tier, entry, [])["inp_ms"], 48)
        # A reader that understands only the original page records never waits for optional chunks.
        old = P.PageLines()
        self.assertIsNone(old.feed('GWTAPS+ n:1 0/2 {"t":"by_tap",'))
        self.assertEqual(old.close("n"), 0)
        self.assertNotIn("by_tap", c["tiers"]["heavy"])
        self.assertEqual(c["tiers"]["light"]["by_tap"], [{"n": 1, "ms": 48}, {"n": 2, "ms": 16}])

    def test_updates_step_without_measure_is_kept_counted_and_named(self):
        """NSPanel #4861 R2 heavy: single-line `measure` dropped in logcat while `step` arrived whole.
        perfrun keeps the step, counts the lost measure line, and report names it instead of dropping
        `step` with bad_page_lines=0 or misreporting a pre-live-check page."""
        tmp = tempfile.mkdtemp()
        p, c = refstart(tmp, taps=2, FAKE_DROP_UPDATES_MEASURE="heavy")
        self.assertEqual(p.returncode, 0, p.stderr[-1500:])
        self.assertEqual(c["missing_steps"], [])
        self.assertEqual(c["bad_page_lines"], 1)
        heavy = c["tiers"]["heavy"]
        self.assertNotIn("measure", heavy)
        self.assertIn("step", heavy)
        self.assertEqual(len(heavy["step"]["changes"]), 48)
        self.assertTrue(heavy["missing_measure"])
        self.assertEqual(heavy["lost_lines"], 1)
        for other in ("light", "typical-nocam", "typical"):
            self.assertEqual(c["tiers"][other]["lost_lines"], 0)
            self.assertNotIn("missing_measure", c["tiers"][other])
        with open(os.path.join(tmp, "device.json"), "w") as f:
            json.dump({"frame": "f", "mem_total_kb": 1, "display": {"density": "240"}, "app": {"package": "sh.edm.s1kiosk"}}, f)
        rep = report.build(tmp)
        self.assertIn("1 page line(s) didn't parse or never arrived whole (cut off in logcat?)",
                      rep["grade"]["provisional_reasons"])
        ht = rep["graded"]["reference"]["tiers"]["heavy"]
        self.assertIsNotNone(ht["scroll"])
        reason = "the updates measure line never arrived, so the tap toggle's visibility was not checked"
        self.assertEqual(ht["updates_errors"], [reason])
        self.assertEqual(report.tier_run("heavy", heavy, [])["inp_ms"], 48)
        self.assertIn(reason, report.markdown(rep))

    def test_page_lines_joins_parts_and_counts_what_doesnt_parse(self):
        pl = perfrun.P.PageLines()
        self.assertEqual(pl.feed('x GWPERF {"t":"done"}'), {"t": "done"})
        self.assertIsNone(pl.feed('GWPERF+ ab:1 0/2 {"t":"st'))
        self.assertIsNone(pl.feed("an unrelated line in between"))
        self.assertEqual(pl.feed('GWPERF+ ab:1 1/2 ep","n":1}'), {"t": "step", "n": 1})
        self.assertIsNone(pl.feed('GWPERF {"t":"step","changes":[[1,2'))     # cut off
        self.assertIsNone(pl.feed("GWPERF+ nonsense"))
        self.assertEqual(pl.bad, 2)
        self.assertIsNone(pl.feed('GWPERF+ cd:9 0/3 {"t":'))               # page cd's line, never finished
        self.assertIsNone(pl.feed('GWPERF+ ef:2 0/2 {"t":'))               # another page's
        self.assertEqual((pl.close("cd"), pl.bad), (1, 3))
        self.assertEqual(sorted(pl.parts), ["ef:2"])

    def test_the_pages_splitter_and_the_runners_joiner_agree(self):
        """stats.js (run in node) splits; perflib joins. Every part fits the panel's 1023 bytes."""
        node = shutil.which("node")
        if not node:
            if os.environ.get("CI"):
                raise AssertionError("node is needed")
            raise unittest.SkipTest("node isn't installed (CI has it)")
        text = json.dumps({"t": "step", "names": ["Entity %d sensor" % i for i in range(120)], "x": list(range(200))},
                          separators=(",", ":"))
        js = ("const S=require(process.argv[1]);const t=require('fs').readFileSync(0,'utf8');"
              "process.stdout.write(JSON.stringify(S.consoleLines('GWPERF','n0:7',t)))")
        out = subprocess.run([node, "-e", js, os.path.join(os.path.dirname(HERE), "page", "stats.js")],
                             input=text, capture_output=True, text=True, timeout=30)
        lines = json.loads(out.stdout)
        self.assertGreater(len(lines), 2)
        self.assertTrue(all(len(l.encode()) <= 1023 for l in lines), [len(l) for l in lines])
        self.assertTrue(all(l == l.strip() for l in lines))                  # logcat may trim
        pl = perfrun.P.PageLines()
        got = [pl.feed("I Isolated Web Content: " + l) for l in lines]
        self.assertEqual(got[-1], json.loads(text))
        self.assertEqual(pl.bad, 0)


class NonceGate(unittest.TestCase):
    """Only the current page's nonce may make the runner tap or swipe."""

    def test_input_ends_the_tap_batch_but_not_the_swipes(self):
        p, c = refstart(tempfile.mkdtemp(), taps=5, FAKE_EARLY_INPUT="1")
        self.assertEqual(p.returncode, 0, p.stderr[-1500:])
        for tier in c["order"]:
            self.assertEqual([g[2] for g in c["gestures_sent"] if g[0] == tier], ["tap", "swipe", "swipe"])

    def test_a_stale_request_from_the_last_page_is_ignored(self):
        tmp = tempfile.mkdtemp()
        p, c = refstart(tmp, FAKE_STALE_READY="1")
        self.assertEqual(p.returncode, 0, p.stderr[-1500:])
        self.assertEqual(unasked(tmp), [])
        with open(os.path.join(tmp, "state", "swipes.json")) as f:
            self.assertEqual(json.load(f), 8)                 # 2 on each graded page, none on the warm-up
        self.assertIsNone(c["error"])


class Gestures(unittest.TestCase):
    """Page-given coordinates are checked before anything reaches `adb shell`."""
    SIZE = (1440, 720)

    def test_good_requests(self):
        self.assertEqual(perfrun.gesture({"t": "input-ready", "x": 720, "y": 360, "taps": 10}, self.SIZE), ("input tap 720 360", 10))
        self.assertEqual(perfrun.gesture({"t": "swipe-ready", "checked": True, "x": 720, "y1": 612, "y2": 108, "ms": 300}, self.SIZE),
                         ("input swipe 720 612 720 108 300", 1))

    def test_old_harness_without_a_checked_start_cannot_request_a_swipe(self):
        for checked in (None, False, "true"):
            request = {"t": "swipe-ready", "x": 720, "y1": 612, "y2": 108, "ms": 300, "checked": checked}
            self.assertIsNone(perfrun.gesture(request, self.SIZE)[0])

    def test_bad_requests_are_refused_not_raised(self):
        bad = [{"t": "swipe-ready", "x": 720, "y1": 612, "y2": 108},                     # no ms (a KeyError before)
               {"t": "swipe-ready", "x": "720; reboot", "y1": 612, "y2": 108, "ms": 300},
               {"t": "swipe-ready", "x": 720.5, "y1": 612, "y2": 108, "ms": 300},
               {"t": "swipe-ready", "x": True, "y1": 612, "y2": 108, "ms": 300},
               {"t": "swipe-ready", "x": 720, "y1": 612, "y2": 720, "ms": 300},           # one past the bottom
               {"t": "swipe-ready", "x": 720, "y1": 612, "y2": 108, "ms": 10},
               {"t": "swipe-ready", "x": 720, "y1": 612, "y2": 108, "ms": 60000},
               {"t": "input-ready", "x": -1, "y": 360, "taps": 10},
               {"t": "input-ready", "x": 720, "y": 360, "taps": 0},
               {"t": "input-ready", "x": 720, "y": 360, "taps": 10_000}]
        for pl in bad:
            cmd, why = perfrun.gesture(pl, self.SIZE)
            self.assertIsNone(cmd, pl)
            self.assertIsInstance(why, str)
        self.assertEqual(perfrun.gesture({"t": "input-ready", "x": 1, "y": 1, "taps": 1}, None), (None, "the screen size is unknown"))

    def test_unchecked_swipe_stops_the_round_before_injection(self):
        tmp = tempfile.mkdtemp()
        legacy = {"t": "swipe-ready", "n": 0, "x": 720, "y1": 612, "y2": 108, "ms": 300}
        proc, run = refstart(tmp, FAKE_BAD_SWIPE=json.dumps(legacy))
        self.assertNotEqual(proc.returncode, 0)
        self.assertIn("invalid swipe", run["error"])
        with open(os.path.join(tmp, "state", "commands.log")) as f:
            self.assertNotIn("input swipe", f.read())

    def test_a_bad_swipe_line_is_an_error_on_that_page_and_nothing_is_sent(self):
        tmp = tempfile.mkdtemp()
        p, c = refstart(tmp, FAKE_SWIPES="1", FAKE_SWIPE_WAIT="1",
                        FAKE_BAD_SWIPE=json.dumps({"t": "swipe-ready", "n": 0, "x": "720; reboot", "y1": 612, "y2": 108}))
        self.assertEqual(p.returncode, 0, p.stderr[-1500:])
        self.assertTrue(c["tiers"]["light"]["error"].startswith("bad swipe-ready line: a swipe at '720; reboot'"))
        with open(os.path.join(tmp, "state", "commands.log")) as f:
            log = f.read()
        self.assertNotIn("reboot", log)
        self.assertNotIn("input swipe", log)


class SwipesBeforeAndroid10(unittest.TestCase):
    """GeckoView ignores `input swipe`'s moves before Android 10: each has a down time of its own."""

    def run_on(self, sdk, **env):
        tmp = tempfile.mkdtemp()
        p, c = refstart(tmp, FAKE_SDK=sdk, FAKE_SWIPES="1", **env)
        with open(os.path.join(tmp, "state", "commands.log")) as f:
            return p, c, f.read().splitlines()

    def test_the_browser_gets_swipes_with_one_down_time(self):
        p, c, log = self.run_on("27")
        self.assertEqual(p.returncode, 0, p.stderr[-1500:])
        sent = [x for x in log if " Swipe " in x]
        self.assertEqual(sent[0], f"shell CLASSPATH={perfrun.SWIPE_DEX} app_process /system/bin Swipe 482 612 482 108 300")
        self.assertEqual([e["lost_scroll_steps"] for e in c["tiers"].values()], [0] * 4)
        self.assertEqual([g[2] for g in c["gestures_sent"]], ["swipe"] * 4)
        self.assertFalse([x for x in log if x.startswith("shell input swipe")])
        copied = [x for x in log if f"> {perfrun.SWIPE_DEX}" in x]
        self.assertEqual(len(copied), 1)
        with open(os.path.join(os.path.dirname(HERE), "swipe", "swipe.dex"), "rb") as f:
            self.assertEqual(base64.b64decode(copied[0].split()[2]), f.read())
        self.assertGreater(log.index(f"shell rm -f {perfrun.SWIPE_DEX}"), log.index(sent[-1]))

    def test_android_10_and_vitro_keep_androids_own(self):
        for api, engine in ((29, "web"), (30, "web"), (37, "web"), (27, "vitro")):
            with self.subTest(api=api, engine=engine), tempfile.TemporaryDirectory() as out:
                with open(os.path.join(out, "device.json"), "w") as f:
                    json.dump({"api": api}, f)
                dev = mock.Mock(engine=engine, adb=["false"])
                self.assertIsNone(perfrun.steady_swipe(dev, out))
                dev.sh.assert_not_called()             # not one command more than before

    def test_a_program_that_cant_be_copied_stops_the_run(self):
        tmp = tempfile.mkdtemp()
        with FakeHA() as ha:
            env, _ = fake_env(tmp, FAKE_HA_URL=ha.url, FAKE_SDK="27", FAKE_COPY_FAILS="1")
            p = subprocess.run([sys.executable, os.path.join(os.path.dirname(HERE), "perfrun.py"), "refstart", "--out", tmp, "--run", "1",
                                "--url", ha.url], env=env, capture_output=True, text=True, timeout=60)
        self.assertNotEqual(p.returncode, 0)
        self.assertIn("No space left on device", p.stderr)


class OwnPageWait(unittest.TestCase):
    """The A fix's time rule, pinned directly: 2 s after the own page stopped, with no new load."""

    def test_the_tap_cap_holds_whatever_taps_asks(self):
        """--taps 100 doesn't let a page ask for 100 taps."""
        self.assertEqual(perfrun.tap_cap(100), perfrun.MAX_TAPS)
        self.assertEqual((perfrun.tap_cap(10), perfrun.tap_cap(0)), (10, perfrun.MAX_TAPS))
        req = {"t": "input-ready", "x": 720, "y": 360, "taps": 100}
        self.assertIsNone(perfrun.gesture(req, (1440, 720), max_taps=perfrun.tap_cap(100))[0])

    def test_two_seconds_after_the_stop(self):
        self.assertFalse(perfrun.own_page_finished(None, 0.0, 100.0))
        self.assertFalse(perfrun.own_page_finished(26.0, 100.0, 101.99))
        self.assertTrue(perfrun.own_page_finished(26.0, 100.0, 102.0))
        self.assertEqual(perfrun.OWN_PAGE_QUIET_S, 2.0)


class Order(unittest.TestCase):
    """smoke5: light always came first, right after the kiosk's own dashboard was torn down, and read
    worse than heavy. A warm-up page takes that, and the order turns each run."""

    def opened(self, tmp):
        with open(os.path.join(tmp, "state", "opened.json")) as f:
            return json.load(f)

    def test_run_2_starts_one_page_in_after_the_restart_page(self):
        """Protocol 4: the kiosk's own page after the restart (the light reference dashboard, not
        graded as light) is the warm-up; then the order turns."""
        tmp = tempfile.mkdtemp()
        p, c = refstart(tmp, run=2)
        self.assertEqual(p.returncode, 0, p.stderr[-1500:])
        self.assertEqual(c["order"], ["typical-nocam", "typical", "heavy", "light"])
        self.assertEqual(self.opened(tmp), ["typical-nocam", "typical", "heavy", "light"])
        self.assertIsNotNone(c["restart_page"])
        self.assertEqual(len(c["between"]), 4)

    def test_run_3(self):
        tmp = tempfile.mkdtemp()
        p, c = refstart(tmp, run=3)
        self.assertEqual(p.returncode, 0, p.stderr[-1500:])
        self.assertEqual(self.opened(tmp), ["typical", "heavy", "light", "typical-nocam"])


class Restart(unittest.TestCase):
    """Protocol 4: restart = process start to the kiosk's own page (the reference dashboard run.sh
    pointed it at) being usable on screen."""

    def build(self, tmp):
        with open(os.path.join(tmp, "device.json"), "w") as f:
            json.dump({"frame": "f", "mem_total_kb": 1, "display": {"density": "240"}, "app": {"package": "sh.edm.s1kiosk"}}, f)
        return report.build(tmp)

    def test_previous_document_cannot_start_the_views(self):
        # NSPanel Pro 120: old readiness and done preceded the new blank page in all
        # three orders. In round two they even preceded the app process.
        for run, lead in enumerate((13.237, 10.006, 11.229), 1):
            with self.subTest(run=run), tempfile.TemporaryDirectory() as tmp:
                p, c = refstart(tmp, run=run, FAKE_STALE_READY=str(lead))
                self.assertEqual(p.returncode, 0, p.stderr[-1500:])
                self.assertGreater(c["restart_page"]["mono"], c["engine_mono"])
                self.assertNotIn("restart_done_missing", c)
                self.assertEqual(c["own_page_state"], "reference")
                # Its line doesn't stand in for the force-stop's (#5710), which is still to come: the restart is timed.
                self.assertNotIn("start_excluded", c)
                self.assertIsNotNone(c["stop_mono"])

    def test_previous_document_cannot_open_the_views_when_the_force_stop_line_is_lost(self):
        """Without the stop's line the start view's own line ends the restart (#5710): only this restart's may. The old
        page's would open the views RESTART_DONE_WAIT_S later, over a restart that takes longer."""
        with tempfile.TemporaryDirectory() as tmp:
            p, c = refstart(tmp, FAKE_STALE_READY="13.237", FAKE_LOST_STOP="stop", FAKE_RESTART_SLOW="14")
            self.assertEqual(p.returncode, 0, p.stderr[-1500:])
            self.assertEqual(c["start_excluded"], "no force-stop marker in logcat")
            self.assertNotIn("restart_done_missing", c)
            self.assertNotEqual(c["restart_page"]["restart"], "deadbeefdeadbeef")

    def test_the_views_wait_for_the_restart_page_not_its_load_event(self):
        """HA's load event comes seconds before the start view is usable (on the S1, 10 s restarts).
        A page that has finished loading mustn't open the views: the restart's usable line would then
        arrive while a view is current and be dropped (CodeRabbit on 0c620b0)."""
        tmp = tempfile.mkdtemp()
        p, c = refstart(tmp, FAKE_RESTART_SLOW="3")
        self.assertEqual(p.returncode, 0, p.stderr[-1500:])
        self.assertIsNotNone(c.get("restart_page"))
        self.assertEqual(c["own_page_state"], "reference")
        self.assertIsNone(self.build(tmp)["graded"]["reference"]["per_run"][0]["start_error"])

    def test_lost_force_stop_keeps_the_views_without_timing_the_restart(self):
        for lost in ("stop", "and-proc"):
            with self.subTest(lost=lost):
                # The slow dashboard comes after the check for a process that survived the stop.
                p, c = refstart(tempfile.mkdtemp(), taps=2, FAKE_LOST_STOP=lost, FAKE_RESTART_SLOW="8")
                self.assertEqual(p.returncode, 0, p.stderr[-1500:])
                self.assertNotIn("force_stop_ignored", c)
                self.assertIsNone(c["stop_mono"])
                self.assertIsNone(c["proc_mono"])
                self.assertEqual(c["restart_page"]["tier"], "start")
                self.assertFalse(c.get("restart_done_missing"))
                run = report.reference_run(c)
                self.assertIsNone(run["start_ms"])
                self.assertEqual(run["start_error"], "no force-stop marker in logcat")
                self.assertEqual(sorted(run["tiers"]), ["heavy", "light", "typical", "typical-nocam"])
                for entry in run["tiers"].values():
                    self.assertEqual(entry["inp_ms"], 48)

    def test_a_lost_restart_done_line_doesnt_stall_the_run(self):
        """F8: only the restart page's `done` line is lost. The usable line is there, so the views
        open after RESTART_DONE_WAIT_S instead of waiting out the run, and the restart still counts."""
        tmp = tempfile.mkdtemp()
        p, c = refstart(tmp, FAKE_NO_RESTART_DONE="1")
        self.assertEqual(p.returncode, 0, p.stderr[-1500:])
        self.assertTrue(c["restart_done_missing"])
        self.assertEqual(sorted(c["tiers"]), ["heavy", "light", "typical", "typical-nocam"])
        self.assertIsNone(self.build(tmp)["graded"]["reference"]["per_run"][0]["start_error"])

    def run_short(self, timeout, fallback="", held_s=None, **env):
        with FakeHA() as ha:
            tmp = tempfile.mkdtemp()
            env.setdefault("FAKE_SAVED_URL", ha.url + "/clarity-ref/start")
            e, state = fake_env(tmp, GW_PERF_COLD_SETTLE="0", FAKE_HA_URL=ha.url, **env)
            if held_s:
                # The test hold run.sh sets before the graded part, on the fake's (scaled) clock.
                with open(os.path.join(state, "test_hold.json"), "w") as f:
                    json.dump(time.time() / float(e["GW_PERF_TIME_SCALE"]) + held_s, f)
            p = subprocess.run([sys.executable, os.path.join(os.path.dirname(HERE), "perfrun.py"), "refstart", "--out", tmp,
                                "--run", "1", "--settle", "0", "--url", ha.url, "--taps", "0", "--timeout", str(timeout),
                                "--between-quiet", "0.3", "--fallback", fallback], env=e, capture_output=True, text=True,
                               timeout=timeout + 60)
            with open(os.path.join(tmp, "refstart-1.json")) as f:
                c = json.load(f)
            self.last_out = tmp
            with open(os.path.join(state, "commands.log")) as f:
                return p, c, f.read().splitlines()

    def test_a_screen_that_goes_off_fails_the_run(self):
        """smoke10: the kiosk's 20 s night timeout turned the screen off while views opened; nothing timed
        then is the panel's, so the run isn't graded."""
        p, c, _ = self.run_short(90, FAKE_SCREEN_OFF="typical")
        self.assertNotEqual(p.returncode, 0)
        self.assertIn("the screen went off during the graded run", c["error"])
        self.assertEqual(c["screen_off"][0]["during"], "typical")

    def test_a_view_that_never_finishes_fails_the_run(self):
        """smoke10's heavy: usable, then nothing (the screen was off) until the run's limit."""
        p, c, _ = self.run_short(60, FAKE_HANG="heavy")
        self.assertNotEqual(p.returncode, 0)
        self.assertEqual(c["error"], "heavy didn't finish within 60 s")

    def test_fallback_missing_measure_is_local_to_the_view(self):
        p, c, _ = self.run_short(90, fallback="heavy-hls", FAKE_DROP_UPDATES_MEASURE="heavy-hls")
        self.assertEqual(p.returncode, 0, p.stderr[-1500:])
        view = c["fallback"]["heavy-hls"]
        self.assertTrue(view["missing_measure"])
        self.assertEqual(view["lost_lines"], 1)
        self.assertEqual(c["bad_page_lines"], 0)
        self.assertTrue(all(e["lost_lines"] == 0 for e in c["tiers"].values()))

    def test_a_fallback_view_that_never_finishes_fails_only_itself(self):
        """#202: the HLS copies come after the graded views; one that hangs (or a screen that goes off
        during it) leaves the graded run standing, and says why."""
        p, c, _ = self.run_short(90, fallback="typical-hls,heavy-hls", FAKE_HANG="heavy-hls", FAKE_SCREEN_OFF="heavy-hls")
        self.assertEqual(p.returncode, 0, p.stderr[-1500:])
        self.assertIsNone(c["error"])
        self.assertEqual(c["fallback_error"], "heavy-hls didn't finish within 90 s")
        self.assertTrue(c["fallback"]["typical-hls"]["done"])
        self.assertEqual(sorted(c["tiers"]), ["heavy", "light", "typical", "typical-nocam"])
        self.assertTrue(all(e.get("done") for e in c["tiers"].values()))
        self.assertEqual(c["fallback"]["heavy-hls"]["error"], "the screen went off during this view")

    def test_a_screen_off_in_a_graded_view_stays_the_runs_error_when_a_copy_follows(self):
        """CodeRabbit on #205: the copies after it must not take a graded view's screen-off away.

        The deadline isn't what this checks, so it is far from the run: all six views must finish. At
        90 s the run (about 43 s on an idle machine) failed on a busy CI runner, where the runner's real
        CPU time counts five times on the scaled clock, and heavy-hls was cut off at 88 s (#799's CI, run 47540872414)."""
        p, c, _ = self.run_short(600, fallback="typical-hls,heavy-hls", FAKE_SCREEN_OFF="typical")
        self.assertNotEqual(p.returncode, 0)
        self.assertIn("the screen went off during the graded run", c["error"])
        self.assertEqual(c["screen_off"][0]["during"], "typical")
        # The copies did run after the screen-off, and finished: the case this test is about.
        self.assertTrue(c["fallback"]["typical-hls"]["done"])
        self.assertTrue(c["fallback"]["heavy-hls"]["done"])
        self.assertNotIn("fallback_error", c)

    def test_a_view_that_cant_finish_times_out_and_the_run_is_still_graded(self):
        """#202, smoke 7: heavy went live and never finished; the run used to wait 900 s and be dropped.
        Now the view times out at the deadline, the test hold keeps the screen on while nothing touches
        it (the fake's sleeps 4 s after the last touch), what heavy measured stands, and what it didn't
        fails: measured, not missing, so the grade isn't provisional for it."""
        p, c, _ = self.run_short(90, FAKE_HANG_LIVE="heavy", GW_PERF_STAGE_IDLE_S="12", FAKE_SCREEN_SLEEP_S="4",
                                 GW_PERF_RESTART_WAKE_S="1")
        self.assertEqual(p.returncode, 0, p.stderr[-1500:])
        self.assertIsNone(c["error"])
        self.assertEqual(c["timed_out"], ["heavy"])
        self.assertGreaterEqual(c["tiers"]["heavy"]["timed_out_s"], 12)     # usable, then nothing for 12 s
        self.assertEqual(c["tiers"]["heavy"]["timed_out_after"], "warmup")
        self.assertNotIn("screen_off", c)
        self.assertNotIn("recoveries", c)                     # heavy was run 1's last view: nothing to carry on to
        rep = self.build(self.last_out)
        ref = rep["graded"]["reference"]
        self.assertEqual((ref["graded_runs"], ref["timed_out"]), (1, [[1, "heavy"]]))
        heavy = ref["tiers"]["heavy"]
        self.assertIsNotNone(heavy["load_ms"])                                  # what heavy measured stands
        self.assertEqual((heavy["timed_out_runs"], heavy["timed_out_tasks"]), (1, ["camera", "dialog", "scroll", "tap", "updates"]))
        self.assertIn("| the view didn't get to them, slow |", report.markdown(rep))   # Clarity v3: its dialogs fail
        self.assertNotIn("heavy.scroll", rep["grade"]["missing"])               # what it didn't fails, measured
        self.assertEqual(rep["grade"]["bands"]["heavy"]["scroll"], "slow")
        self.assertFalse(any("deadline" in r for r in rep["grade"]["provisional_reasons"]), rep["grade"]["provisional_reasons"])
        self.assertIn("heavy in run 1 (camera, dialog, scroll, tap, updates)", report.markdown(rep))   # named in the detail

    def test_after_a_view_times_out_the_kiosk_restarts_and_the_run_carries_on(self):
        """#202, s1rtc3: heavy timed out in every run, and in runs 2 and 3 the views after it were never
        opened, so the summary was refused. Now the runner restarts the kiosk and opens the rest: the
        view that can't finish fails its own tasks and nothing else."""
        p, c, log = self.run_short(90, fallback="typical-hls", FAKE_HANG_LIVE="typical", GW_PERF_STAGE_IDLE_S="8",
                                   GW_PERF_RECOVER_LAUNCH_S="1")
        self.assertEqual(p.returncode, 0, p.stderr[-1500:])
        self.assertIsNone(c["error"])
        self.assertEqual(c["timed_out"], ["typical"])
        self.assertEqual(len(c["recoveries"]), 1)
        self.assertEqual(c["holds"], sum(1 for x in log if x.startswith("view ")))   # one before each view
        self.assertEqual((c["recoveries"][0]["after"], c["recoveries"][0]["launch"]), ("typical", "am-start"))
        self.assertTrue(c["tiers"]["heavy"].get("done"))                       # opened after the restart
        self.assertTrue(c["fallback"]["typical-hls"].get("done"))
        # The order: typical's open, the stop, the relaunch, then heavy's open.
        order = [x for x in log if x.startswith(("view ", "shell am force-stop", "shell am start -W -n"))]
        i = next(k for k, x in enumerate(order) if x.startswith("view typical "))
        self.assertTrue(order[i + 1].startswith("shell am force-stop"), order)
        self.assertTrue(order[i + 2].startswith("shell am start -W -n"), order)
        self.assertTrue(order[i + 3].startswith("view heavy"), order)
        # The run's restart is the first one's, not the recovery's.
        self.assertEqual(c["restart_page"]["tier"], "start")
        self.assertLess(c["restart_page"]["mono"], c["tiers"]["light"]["page"]["mono"])
        rep = self.build(self.last_out)
        g = rep["grade"]
        self.assertNotIn("typical.scroll", g["missing"])
        self.assertEqual([t for t in ("light", "typical", "heavy") if g["bands"][t]["scroll"] is None], [])
        self.assertEqual(g["bands"]["typical"]["scroll"], "slow")
        self.assertNotEqual(g["bands"]["heavy"]["scroll"], "slow")          # heavy measured as any run's
        self.assertFalse(any("deadline" in r for r in g["provisional_reasons"]), g["provisional_reasons"])
        # The summary: typical's timed-out run is in it as failing, and nothing reads as not measured.
        out = summary.summarise(rep, allow_provisional=True)
        self.assertEqual(out["pages"]["typical"]["timed_out_runs"], 1)
        self.assertEqual(out["pages"]["typical"]["camera"]["runs"][0]["timed_out"], True)
        self.assertEqual(out["pages"]["heavy"]["timed_out_runs"], 0)
        # (This short run sends no taps, so light's and heavy's tap aren't measured; typical's fails.)
        self.assertEqual([m for m in grade.grade_summary(out).get("missing") or [] if m.startswith("typical.")], [])

    def test_the_screen_stays_on_through_a_slow_restart(self):
        """s1rtc7 run 2: the screen went off 20.4 s after the force-stop, before the kiosk's first
        frame (the S1's 20 s night timeout), and the restart then waited 280 s. Here the fake's
        screen sleeps 4 s after the last wake or touch, through a 9 s restart: the wake key from the
        stop on keeps it on, and the test hold after it (#240)."""
        # The fake's screen sleeps 4 s after the last wake or touch, and every nudge comes each second:
        # a 4x margin for a slow CI runner's adb stand-ins. The restart (9 s) outlasts the sleep twice.
        nudged = dict(FAKE_SCREEN_SLEEP_S="4", FAKE_RESTART_SLOW="9", GW_PERF_RESTART_WAKE_S="1")
        p, c, _ = self.run_short(90, **nudged)
        self.assertEqual(p.returncode, 0, p.stderr[-1500:])
        self.assertIsNone(c["error"])
        self.assertNotIn("screen_off", c)
        self.assertGreaterEqual(c["restart_wakes"], 6)                 # 9 s at one a second, and the relaunch's
        # Without the restart's nudges the same fake screen goes off in the restart, as on the S1.
        p, c, _ = self.run_short(90, **dict(nudged, GW_PERF_RESTART_WAKE_S="1000"))
        self.assertEqual(c["screen_off"][0]["during"], "the restart", c.get("screen_off"))
        self.assertIn("first the restart", c["error"])
        # Without the hold (a kiosk before #240) it goes off in the views, which this run doesn't touch.
        p, c, _ = self.run_short(90, **dict(nudged, FAKE_NO_TEST_HOLD="1"))
        self.assertNotIn("the restart", {x["during"] for x in c.get("screen_off", [])}, c.get("screen_off"))
        self.assertIn("the screen went off during the graded run", c["error"])

    def test_a_hold_from_before_the_restart_keeps_the_screen_on_through_it(self):
        """The S1's night run (2026-11-16): in each graded restart the new process's own 20 s idle
        timer turned the screen off before the runner sent the hold again, and the wake key doesn't
        reset that timer. The hold run.sh set now outlives the restart."""
        night = dict(FAKE_SCREEN_SLEEP_S="100", FAKE_KIOSK_IDLE_S="4", FAKE_RESTART_SLOW="9", GW_PERF_RESTART_WAKE_S="1")
        p, c, _ = self.run_short(90, held_s=1800, **night)
        self.assertEqual(p.returncode, 0, p.stderr[-1500:])
        self.assertNotIn("screen_off", c)
        # A hold that died with the process, as in that run: the screen goes off in the restart.
        p, c, _ = self.run_short(90, held_s=1800, **dict(night, FAKE_HOLD_DIES="1"))
        self.assertEqual(c["screen_off"][0]["during"], "the restart", c.get("screen_off"))

    def test_a_slow_view_that_keeps_going_isnt_cut_off(self):
        """Protocol 8 (#202, s1rtc4): heavy was usable after 43 s and still working at 300 s, before its
        swipes. The usable deadline covers only a view that never became usable; one that keeps
        saying what it does runs every task."""
        # In real time, as CpuClock: the 1.2 s stages against the 5 s stage deadline are the margin,
        # and on the compressed clock a busy CPU's delay counts five times (CI, 8 at a time, #268).
        p, c, _ = self.run_short(90, FAKE_STAGE_DELAY="1.2", FAKE_STAGE_VIEW="heavy", GW_PERF_VIEW_DEADLINE_S="4",
                                 GW_PERF_STAGE_IDLE_S="5", GW_PERF_TIME_SCALE="1")
        self.assertEqual(p.returncode, 0, p.stderr[-1500:])
        self.assertIsNone(c["error"])
        self.assertNotIn("timed_out", c)
        self.assertTrue(c["tiers"]["heavy"]["done"])
        self.assertGreater(len(c["tiers"]["heavy"]["swipes"]), 0)

    def test_a_view_that_never_becomes_usable_times_out_at_the_deadline(self):
        p, c, _ = self.run_short(90, FAKE_NEVER_USABLE="typical", GW_PERF_VIEW_DEADLINE_S="5", GW_PERF_STAGE_IDLE_S="60",
                                 GW_PERF_RECOVER_LAUNCH_S="1")
        self.assertEqual(p.returncode, 0, p.stderr[-1500:])
        self.assertEqual(c["timed_out"], ["typical"])
        self.assertEqual(c["tiers"]["typical"]["timed_out_after"], "usable")
        self.assertTrue(c["tiers"]["heavy"]["done"])
        rep = self.build(self.last_out)
        self.assertEqual(rep["graded"]["reference"]["tiers"]["typical"]["timed_out_tasks"], ["blocking", "camera", "dialog", "open", "scroll", "tap", "updates"])

    def test_vitro_waits_survive_timeout_without_becoming_a_page_or_moving_the_deadline(self):
        p, c, _ = self.run_short(90, FAKE_VITRO="true", GW_PERF_ENGINE="vitro", FAKE_NEVER_FREE="typical",
                                 GW_PERF_VIEW_DEADLINE_S="5", GW_PERF_RECOVER_LAUNCH_S="1")
        self.assertEqual(p.returncode, 0, p.stderr[-1500:])
        entry = c["tiers"]["typical"]
        self.assertNotIn("page", entry)
        self.assertEqual(entry["timed_out_after"], "usable")
        rep = self.build(self.last_out)
        samples = rep["detail"]["vitro_waits"][0]["views"]["typical"]
        self.assertEqual([x["elapsed_ms"] for x in samples], [500, 1000])
        self.assertNotIn("nonce", samples[0])
        self.assertIn("typical (timed out)", report.markdown(rep))
        self.assertEqual(rep["graded"]["reference"]["bad_page_lines"], 0)
        for e in c["tiers"].values():
            e.pop("vitro_waits", None)
        self.assertEqual(report.reference_run(c), rep["graded"]["reference"]["per_run"][0])

    def test_a_view_drawn_but_never_free_keeps_its_open_and_blocks_for_the_deadline(self):
        """#264's verifier: rubric 2 times the open to the draw, so a view that draws fast and is never
        free gets its real open; its blocking takes the deadline, and usable isn't measured."""
        p, c, _ = self.run_short(90, FAKE_NEVER_FREE="typical", GW_PERF_VIEW_DEADLINE_S="5", GW_PERF_STAGE_IDLE_S="60",
                                 GW_PERF_RECOVER_LAUNCH_S="1")
        self.assertEqual(p.returncode, 0, p.stderr[-1500:])
        self.assertEqual(c["timed_out"], ["typical"])
        self.assertEqual(c["tiers"]["typical"]["timed_out_after"], "usable")
        self.assertNotIn("page", c["tiers"]["typical"])
        # Its own draw: the fake draws each view at its own time (typical 210 ms after its navigation).
        d = c["tiers"]["typical"]["drawn"]
        self.assertEqual(d["tier"], "typical")
        self.assertEqual(round(d["usable"]["rendered_tick_ms"] - d["nav_ms"]), 210)
        for v in ("light", "heavy"):
            self.assertEqual(c["tiers"][v]["drawn"]["tier"], v)
        self.assertTrue(c["tiers"]["heavy"]["done"])
        t = self.build(self.last_out)["graded"]["reference"]["tiers"]["typical"]
        self.assertEqual(t["timed_out_tasks"], ["blocking", "camera", "dialog", "scroll", "tap", "updates"])
        self.assertLess(t["load_ms"]["median"], 1000)             # drawn 210 ms after the navigation (and its frame)
        self.assertEqual(t["blocking_ms"]["median"], c["tiers"]["typical"]["timed_out_s"] * 1000)
        self.assertIsNone((t.get("usable_ms") or {}).get("median"))

    def test_a_test_hold_before_each_view_and_no_wake_after_it(self):
        """#240: the hold goes out before each view opens (a long run would outlast one), and from the
        first one on nothing else wakes the screen."""
        p, c, log = self.run_short(90)
        self.assertEqual(p.returncode, 0, p.stderr[-1500:])
        self.assert_held_views(c, log)

    def test_the_views_get_the_hold_without_the_restart_page_too(self):
        """CodeRabbit on #332: a kiosk that comes back on its own page, with no restart page, opens the
        views by the other path. They get the hold too, and the wake key stops."""
        tmp = tempfile.mkdtemp()
        env, state = fake_env(tmp, GW_PERF_COLD_SETTLE="0", FAKE_SCREEN_SLEEP_S="4", GW_PERF_RESTART_WAKE_S="1")
        p = subprocess.run([sys.executable, os.path.join(os.path.dirname(HERE), "perfrun.py"), "refstart",
                            "--out", tmp, "--run", "1", "--settle", "0", "--url", HA.url,
                            "--taps", "0"], env=env, capture_output=True, text=True, timeout=120)
        self.assertEqual(p.returncode, 0, p.stderr[-2000:])
        with open(os.path.join(tmp, "refstart-1.json")) as f:
            c = json.load(f)
        with open(os.path.join(state, "commands.log")) as f:
            log = f.read().splitlines()
        self.assertNotEqual(c["own_page_state"], "reference")
        self.assert_held_views(c, log)
        self.assertNotIn("screen_off", c)

    def assert_held_views(self, c, log):
        views = [i for i, x in enumerate(log) if x.startswith("view ")]
        holds = [i for i, x in enumerate(log) if "--ez test_hold true" in x]
        self.assertEqual(len(views), c["holds"])
        self.assertEqual(len(holds), c["holds"])
        for h, v in zip(holds, views):
            self.assertLess(h, v)
        self.assertLess(next(i for i, x in enumerate(log) if x.startswith("shell am force-stop")), holds[0])
        self.assertEqual([x for x in log[holds[0]:] if "KEYCODE_WAKEUP" in x], [])
        self.assertEqual([x for x in log if "--es screen" in x], [])

    def test_a_warm_up_view_that_is_also_graded_is_refused(self):
        with FakeHA() as ha:
            tmp = tempfile.mkdtemp()
            env, _ = fake_env(tmp, FAKE_HA_URL=ha.url)
            p = subprocess.run([sys.executable, os.path.join(os.path.dirname(HERE), "perfrun.py"), "refstart", "--out", tmp,
                                "--url", ha.url, "--warmup-tier", "light"], env=env, capture_output=True, text=True, timeout=60)
        self.assertNotEqual(p.returncode, 0)
        self.assertIn("cached the second time", p.stderr)

    def test_no_reference_dashboard_after_the_restart_is_not_measured(self):
        """If the kiosk came back to something else, the restart isn't measured (never engine ready instead)."""
        tmp = tempfile.mkdtemp()
        p, c = refstart(tmp, FAKE_RESTART_PAGE_LOST="1")
        self.assertEqual(p.returncode, 0, p.stderr[-1500:])
        rep = self.build(tmp)
        run = rep["graded"]["reference"]["per_run"][0]
        self.assertIsNone(run["start_ms"])
        self.assertEqual(run["start_error"], "the kiosk didn't come back to a reference dashboard")
        self.assertIn("start", rep["grade"]["missing"])


class Cameras(unittest.TestCase):
    """#174: the views with streams carry a camera line; a stream that never plays fails the task
    (it was measured: the panel didn't play it), it doesn't make the page "not measured"."""

    def build(self, tmp):
        with open(os.path.join(tmp, "device.json"), "w") as f:
            json.dump({"frame": "f", "mem_total_kb": 1, "display": {"density": "240"}, "app": {"package": "sh.edm.s1kiosk"}}, f)
        return report.build(tmp)

    def test_a_stream_that_never_plays_fails_the_task(self):
        tmp = tempfile.mkdtemp()
        p, c = refstart(tmp, FAKE_NO_VIDEO="heavy")
        self.assertEqual(p.returncode, 0, p.stderr[-1500:])
        rep = self.build(tmp)
        self.assertEqual(rep["graded"]["reference"]["tiers"]["heavy"]["camera_level"], "slow")
        self.assertNotIn("heavy.camera", rep["grade"]["missing"])
        self.assertEqual(rep["grade"]["bands"]["heavy"]["camera"], "slow")


class MoreInfoDialogs(unittest.TestCase):
    """Clarity v3 (#211): each graded view opens HA's more-info dialogs after its swipes, one page line
    each, and the report grades the slowest to settle: a dialog that never opens fails the task (it was
    measured: the panel didn't show it), and a slow history graph slows it, on its own view only."""

    build = Cameras.build

    def test_a_dialog_that_never_opens_fails_the_task(self):
        tmp = tempfile.mkdtemp()
        p, c = refstart(tmp, FAKE_DIALOG_NEVER_OPENS="typical")
        self.assertEqual(p.returncode, 0, p.stderr[-1500:])
        self.assertEqual({d["error"] for d in c["tiers"]["typical"]["dialogs"]}, {"it never opened within 20 s"})
        rep = self.build(tmp)
        tiers = rep["graded"]["reference"]["tiers"]
        self.assertEqual((tiers["typical"]["dialog_level"], tiers["heavy"]["dialog_level"]), ("slow", "premium"))
        self.assertEqual(rep["grade"]["bands"]["typical"]["dialog"], "slow")
        self.assertNotIn("typical.dialog", rep["grade"]["missing"])
        self.assertIn("light: it never opened within 20 s", tiers["typical"]["dialog_errors"])

    def test_a_view_left_for_the_start_view_keeps_its_results_and_says_so(self):
        """#410 (s1v3a): HA held two of heavy's dialogs past its own wait; the page left heavy for the
        start view (untimed) so they didn't land on the next view. The runner keeps how (detail), the
        report says it, and nothing graded changes."""
        tmp = tempfile.mkdtemp()
        p, c = refstart(tmp, FAKE_SETTLE_VIA="heavy")
        self.assertEqual(p.returncode, 0, p.stderr[-1500:])
        heavy = c["tiers"]["heavy"]
        self.assertEqual((heavy["settle"]["via"], heavy["settle"]["clean"]), ("start", True))
        self.assertEqual(heavy["settle_first"]["pending"], ["climate.clarity_0", "sensor.clarity_10"])
        self.assertEqual(c["tiers"]["light"]["settle"], {"ms": 0, "clean": True, "closed": 0, "pending": [],
                                                         "open": False, "history": False})
        rep = self.build(tmp)
        tiers = rep["graded"]["reference"]["tiers"]
        self.assertEqual(len(tiers["heavy"]["dialog_settles_away"]), 1)
        self.assertEqual(tiers["light"]["dialog_settles_away"], [])
        self.assertEqual((tiers["heavy"]["dialog_level"], tiers["heavy"]["dialog_settled_ms"]["median"]), ("premium", 320.0))
        self.assertIn("heavy: HA still held climate.clarity_0, sensor.clarity_10 after the view's own wait in 1 of 1 run(s)",
                      report.markdown(rep))

    def test_the_warm_ups_settle_is_kept_even_after_the_first_view_opened(self):
        """#410's verifier: the restart's warm-up settles as a view does. Its lines have no nonce and can
        come after the runner opened the first view; they are still the restart's (warmup_settle), and
        the views are measured as usual."""
        tmp = tempfile.mkdtemp()
        p, c = refstart(tmp, FAKE_SETTLE_VIA="warmup")
        self.assertEqual(p.returncode, 0, p.stderr[-1500:])
        ws = c["warmup_settle"]
        self.assertEqual([(w["stage"], w["clean"], w.get("via")) for w in ws], [("warmup", False, None), ("warmup", False, "start")])
        self.assertEqual(ws[-1]["pending"], ["sensor.clarity_10"])
        self.assertTrue(all(c["tiers"][t].get("done") for t in ("light", "typical-nocam", "typical", "heavy")))

    def test_a_view_that_would_start_on_a_held_dialog_is_not_measured(self):
        """#410: HA still held the view before's dialogs at a view's check before its navigation. The page
        logs an `error` for that view (its nonce), and nothing of it is graded in that run."""
        tmp = tempfile.mkdtemp()
        p, c = refstart(tmp, FAKE_DIALOG_HELD="typical")
        self.assertEqual(p.returncode, 0, p.stderr[-1500:])
        typical = c["tiers"]["typical"]
        self.assertIn("this view isn't measured on them", typical["error"])
        self.assertNotIn("done", typical)
        self.assertTrue(all(c["tiers"][t].get("done") for t in ("light", "typical-nocam", "heavy")))   # the run goes on
        rep = self.build(tmp)
        self.assertNotIn("typical", rep["graded"]["reference"]["tiers"])
        for task in ("load", "blocking", "scroll", "updates", "camera", "dialog"):
            self.assertIn(f"typical.{task}", rep["grade"]["missing"])
        self.assertTrue(rep["grade"]["provisional"])                   # not graded on what it didn't measure

    def test_a_slow_history_graph_slows_the_task(self):
        tmp = tempfile.mkdtemp()
        p, c = refstart(tmp, FAKE_DIALOG_SLOW_GRAPH="1500")
        self.assertEqual(p.returncode, 0, p.stderr[-1500:])
        sensor = [d for d in c["tiers"]["light"]["dialogs"] if d["kind"] == "sensor"][0]
        self.assertEqual((sensor["graph_ms"], sensor["settled_ms"]), (1500.0, 1500.0))
        tiers = self.build(tmp)["graded"]["reference"]["tiers"]
        self.assertEqual((tiers["light"]["dialog_level"], tiers["light"]["dialog_settled_ms"]["median"]), ("fluid", 1500.0))


class NoisyLogcat(unittest.TestCase):
    """logcat follows the whole device, so its queue is almost never empty. No wait may depend on it."""

    def test_unrelated_lines_twice_a_second(self):
        p, c = refstart(tempfile.mkdtemp(), FAKE_LOGCAT_NOISE="0.5")
        self.assertEqual(p.returncode, 0, p.stderr[-1500:])
        self.assertEqual(sorted(c["tiers"]), ["heavy", "light", "typical", "typical-nocam"])

    def test_unrelated_lines_twenty_a_second(self):
        p, c = refstart(tempfile.mkdtemp(), FAKE_LOGCAT_NOISE="0.05")
        self.assertEqual(p.returncode, 0, p.stderr[-1500:])
        self.assertEqual(c["own_page_state"], "reference")

    def test_the_own_page_wait_with_noise_when_the_kiosk_shows_its_own_dashboard(self):
        """The fallback, when the kiosk wasn't pointed at the fake HA: wait for its own page."""
        p, c = refstart(tempfile.mkdtemp(), FAKE_LOGCAT_NOISE="0.05", FAKE_SAVED_URL="")
        self.assertEqual(p.returncode, 0, p.stderr[-1500:])
        self.assertEqual(c["own_page_state"], "finished-still")

    def test_a_reload_more_than_2_s_later_restarts_the_wait_even_with_noise(self):
        p, c = refstart(tempfile.mkdtemp(), FAKE_OWN_RELOAD="1", FAKE_OWN_RELOAD_DELAY="2.6", FAKE_LOGCAT_NOISE="0.05",
                        FAKE_SAVED_URL="")
        self.assertEqual(p.returncode, 0, p.stderr[-1500:])
        self.assertEqual(c["own_page_loads"], 2)
        self.assertIsNone(c["error"])
        # The recorded stop is the second load's, and the first reference page opened 2 s after it.
        self.assertGreater(c["own_page_stop_mono"], c["own_page_start_mono"])
        # The first view opens 2 s after the kiosk's own page stopped (it says so in its refdash line:
        # a view opened by navigation loads no page).
        self.assertGreaterEqual(c["tiers"]["light"]["page"]["mono"] - c["own_page_stop_mono"], 2.0)


class ForeignPage(unittest.TestCase):
    """While the reference dashboards are measured, any other page the kiosk loads, before the
    reference page starts or after, makes the run an error: it isn't graded."""

    def run_with(self, where):
        tmp = tempfile.mkdtemp()
        env, _ = fake_env(tmp, FAKE_FOREIGN_PAGE=where, GW_PERF_COLD_SETTLE="0")
        p = subprocess.run([sys.executable, os.path.join(os.path.dirname(HERE), "perfrun.py"), "refstart",
                            "--out", tmp, "--run", "1", "--settle", "0", "--url", HA.url,
                            "--taps", "0"], env=env, capture_output=True, text=True, timeout=120)
        with open(os.path.join(tmp, "refstart-1.json")) as f:
            return p.returncode, json.load(f)

    def test_a_page_before_the_reference_page(self):
        code, c = self.run_with("before")
        self.assertNotEqual(code, 0)
        self.assertEqual(c["error"], "the kiosk loaded another page while a reference dashboard was measured")

    def test_a_page_after_the_last_reference_page(self):
        code, c = self.run_with("end")
        self.assertNotEqual(code, 0)
        self.assertEqual(c["error"], "the kiosk loaded another page while a reference dashboard was measured")

    def test_a_second_load_of_the_kiosks_own_page_restarts_the_wait(self):
        tmp = tempfile.mkdtemp()
        env, _ = fake_env(tmp, FAKE_OWN_RELOAD="1", GW_PERF_COLD_SETTLE="0")
        p = subprocess.run([sys.executable, os.path.join(os.path.dirname(HERE), "perfrun.py"), "refstart",
                            "--out", tmp, "--run", "1", "--settle", "0", "--url", HA.url,
                            "--taps", "0"], env=env, capture_output=True, text=True, timeout=120)
        self.assertEqual(p.returncode, 0, p.stderr[-2000:])
        with open(os.path.join(tmp, "refstart-1.json")) as f:
            c = json.load(f)
        self.assertEqual(c["own_page_loads"], 2)
        self.assertEqual(c["engine_uri"], "about:blank")
        self.assertIsNone(c["error"])

    def test_a_page_after_the_reference_page(self):
        code, c = self.run_with("after")
        self.assertNotEqual(code, 0)
        self.assertEqual(c["error"], "the kiosk loaded another page while a reference dashboard was measured")


class ReferenceRun(unittest.TestCase):
    """One unmodified S1 run. Each check reads the same recording, command log and report."""

    @classmethod
    def setUpClass(cls):
        with tempfile.TemporaryDirectory() as tmp:
            proc, cls.run_data = refstart(tmp)
            if proc.returncode:
                raise AssertionError(proc.stderr[-2000:])
            cls.stderr = proc.stderr
            with open(os.path.join(tmp, "state", "commands.log")) as f:
                cls.commands = f.read()
            with open(os.path.join(tmp, "device.json"), "w") as f:
                json.dump({"frame": "f", "mem_total_kb": 1, "display": {"density": "240"}, "app": {"package": "sh.edm.s1kiosk"}}, f)
            cls.report = report.build(tmp)

    def test_a_force_stop_that_works_is_unchanged(self):
        """The S1, the tablet, the Mirror: the force-stop works, and nothing of the fallback runs or shows."""
        self.assertEqual(self.run_data["launch"], "am-start")
        for k in ("stop_via", "force_stop_ignored"):
            self.assertNotIn(k, self.run_data)
        log = self.commands
        self.assertNotIn("--ez restart true", log)
        self.assertNotIn("pidof", log)
        self.assertNotIn("Android ignored", self.stderr)

    def test_the_s1_reads_once_after_each_window_and_never_inside_one(self):
        # Every read is Device.sf()'s: a --list, then --latency of the fake S1's one layer. A read during a window
        # (SfReads) or at the poll rhythm is a --latency alone, so --latency would outnumber --list. (Counted, not
        # paired: the frame log's thread and a window's read can list at the same time and interleave.)
        sf = [l for l in self.commands.splitlines() if "dumpsys SurfaceFlinger" in l]
        lists, reads = sum("--list" in l for l in sf), sum("--latency" in l for l in sf)
        self.assertGreater(reads, 0)
        self.assertLessEqual(reads, lists)
        self.assertGreaterEqual(reads, lists - 1)        # the frame log's thread may stop between its two calls
        for t, e in self.run_data["tiers"].items():
            for sw in e["swipes"]:
                self.assertEqual(list(sw["sf"]), ["period_ms", "window_ms", "oldest_ms", "presents_ms"], t)  # no "reads"
        self.assertTrue(all(r["sf_valid"] for r in self.report["graded"]["reference"]["per_run"][0]["tiers"].values()))

    def test_a_run_with_real_sized_lines_completes(self):
        self.assertIsNone(self.run_data["error"])
        self.assertEqual((self.run_data["missing_steps"], self.run_data["bad_page_lines"]), ([], 0))
        for t, e in self.run_data["tiers"].items():
            self.assertEqual(len(e["step"]["changes"]), 48, t)            # about 1.8 KB, joined from parts

    def test_restart_ends_at_the_usable_reference_dashboard(self):
        self.assertEqual(self.run_data["restart_page"]["usable"]["first_screen_cards"], 13)
        run = self.report["graded"]["reference"]["per_run"][0]
        self.assertIsNone(run["start_error"])
        # Usable comes after the engine is ready: the restart now includes loading HA's frontend.
        self.assertGreater(run["start_ms"], run["engine_ready_ms"])

    def test_streams_that_play(self):
        self.assertEqual(self.run_data["tiers"]["heavy"]["camera"]["expected"], 4)
        self.assertNotIn("camera", self.run_data["tiers"]["light"])
        tiers = self.report["graded"]["reference"]["tiers"]
        self.assertEqual((tiers["typical"]["camera_level"], tiers["heavy"]["camera_level"]), ("good", "good"))
        self.assertIsNone(tiers["light"]["camera_level"])
        # Heavy's camera line is longer than a logcat line: it went out in parts and came back whole.
        with open(os.path.join(HERE, "page-lines.json")) as f:
            line_max = json.load(f)["max_line_bytes"]
        heavy = self.run_data["tiers"]["heavy"]["camera"]
        self.assertGreater(len(json.dumps({k: v for k, v in heavy.items() if k != "mono"}, separators=(",", ":"))), line_max)
        self.assertEqual((heavy["fetches"]["streams"], len(heavy["streams"])), (4, 4))
        self.assertEqual(tiers["heavy"]["camera_runs"][0]["fetches"]["segment"]["n"], 20)
        # Protocol 6: the graded streams play over WebRTC, which the S1 decodes in software (#202's
        # step 0): no hardware decoder in logcat. The HLS copies' decoders: FullRun.
        self.assertEqual({r["path"] for r in tiers["heavy"]["camera_runs"]}, {"web_rtc"})
        self.assertEqual(self.run_data.get("media") or {}, {})
        self.assertIsNone(tiers["heavy"]["camera_runs"][0]["media"])

    def test_every_view_opens_its_dialogs(self):
        for t in ("light", "typical-nocam", "typical", "heavy"):
            ds = self.run_data["tiers"][t]["dialogs"]
            self.assertEqual([d["kind"] for d in ds], ["light", "climate", "sensor"], t)
            self.assertTrue(all(d["stage"] == t and d["nonce"] == self.run_data["tiers"][t]["nonce"] for d in ds), t)
        rep = self.report
        tiers = rep["graded"]["reference"]["tiers"]
        for t in ("light", "typical-nocam", "typical", "heavy"):
            self.assertEqual((tiers[t]["dialog_level"], tiers[t]["dialog_settled_ms"]["median"]), ("premium", 320.0), t)
        self.assertNotIn("light.dialog", rep["grade"]["missing"])


class PageGone(unittest.TestCase):
    """The lululemon Mirror (2026-11-23): the low-memory killer closed typical's browser page mid-view, the app loaded
    the kiosk's start view again, and every graded run failed as a whole for "another page". Now the app's own line
    before the reload (MainActivity.onContentGone) makes it that view's loss: the view fails every task in that run,
    and the run carries on once the start view is back. A reload with no such line still fails the run."""
    build = Restart.build
    run_short = Restart.run_short

    def test_a_page_killed_mid_view_is_lost_and_the_run_carries_on(self):
        p, c, log = self.run_short(90, fallback="typical-hls", FAKE_PAGE_GONE="typical", FAKE_LMK="kernel")
        self.assertEqual(p.returncode, 0, p.stderr[-1500:])
        self.assertIsNone(c["error"])
        gone = c["tiers"]["typical"]["content_gone"]
        self.assertEqual((gone["cause"], gone["low_memory"], gone["after"]), ("killed", True, "warmup"))
        self.assertNotIn("done", c["tiers"]["typical"])
        self.assertTrue(c["tiers"]["heavy"].get("done"))                  # opened once the start view was back
        self.assertTrue(c["fallback"]["typical-hls"].get("done"))
        self.assertEqual(c["recoveries"], [{"after": "typical", "content_gone": "killed", "back_s": c["recoveries"][0]["back_s"],
                                            "launch": "session-restart"}])
        self.assertEqual([x["during"] for x in c["content_gone"]], ["typical"])
        self.assertEqual(c["missing_steps"], [])
        # The app reloaded its own page: no force-stop, no am start after the run's own restart.
        order = [x for x in log if x.startswith(("view ", "page gone", "shell am force-stop", "shell am start -W -n", "shell dmesg"))]
        i = order.index("page gone")
        self.assertEqual(order[i + 1], "shell dmesg", order)                 # read once, for the killer's line
        self.assertTrue(order[i + 2].startswith("view heavy"), order)
        self.assertEqual(sum(1 for x in log if x.startswith("shell am force-stop")), 1)
        self.assertEqual(c["restart_page"]["tier"], "start")                # the run's restart stays the first one's
        self.assertLess(c["restart_page"]["mono"], c["tiers"]["light"]["page"]["mono"])
        rep = self.build(self.last_out)
        g, ref = rep["grade"], rep["graded"]["reference"]
        self.assertEqual(g["levels"]["typical"], None)
        self.assertTrue(all(b in ("slow", "poor") for b in g["bands"]["typical"].values()), g["bands"]["typical"])
        self.assertEqual([m for m in g["missing"] if m.startswith("typical.")], [])      # failing, not missing
        self.assertFalse(any("typical" in r for r in g.get("provisional_reasons") or []), g.get("provisional_reasons"))
        why = "the panel ran out of memory and its browser page was closed (low-memory killer)"
        self.assertEqual(ref["lost"], [[1, "typical", why]])
        self.assertEqual((ref["tiers"]["typical"]["lost_runs"], ref["tiers"]["typical"]["lost_why"]), (1, [why]))
        self.assertNotIn("lost_runs", ref["tiers"]["heavy"])
        self.assertTrue(ref["tiers"]["heavy"]["dialog_level"])              # heavy graded as usual
        md = report.markdown(rep)
        self.assertIn(f"typical in 1 of 1 run(s) (run 1): {why}", md)
        self.assertIn(f"On typical with a camera, the page was lost in 1 of 1 runs: {why}.", rep["notes"]["text"])
        out = summary.summarise(rep, allow_provisional=True)
        self.assertEqual((out["pages"]["typical"]["lost_runs"], out["pages"]["typical"]["lost_why"]), (1, [why]))
        self.assertEqual(out["pages"]["typical"]["scroll"]["runs"][0].get("lost"), True)
        self.assertEqual([m for m in grade.grade_summary(out).get("missing") or [] if m.startswith("typical.")], [])

    def test_without_the_killers_line_it_doesnt_name_it(self):
        p, c, _ = self.run_short(90, FAKE_PAGE_GONE="typical-nocam")
        self.assertEqual(p.returncode, 0, p.stderr[-1500:])
        self.assertEqual(c["tiers"]["typical-nocam"]["content_gone"]["low_memory"], False)
        rep = self.build(self.last_out)
        self.assertEqual(rep["graded"]["reference"]["lost"], [[1, "typical-nocam", "Android closed the panel's browser page"]])

    def test_lmkds_line_in_logcat_names_it_and_a_crash_is_a_crash(self):
        p, c, _ = self.run_short(90, FAKE_PAGE_GONE="light", FAKE_LMK="lmkd")
        self.assertEqual(p.returncode, 0, p.stderr[-1500:])
        self.assertEqual(c["tiers"]["light"]["content_gone"]["low_memory"], True)
        p, c, _ = self.run_short(90, FAKE_PAGE_GONE="light", FAKE_PAGE_GONE_HOW="crashed", FAKE_LMK="lmkd")
        self.assertEqual(p.returncode, 0, p.stderr[-1500:])
        self.assertEqual((c["tiers"]["light"]["content_gone"]["cause"], c["tiers"]["light"]["content_gone"]["low_memory"]),
                         ("crashed", False))
        self.assertEqual(self.build(self.last_out)["graded"]["reference"]["lost"], [[1, "light", "the panel's browser page crashed"]])

    def test_a_kill_long_before_isnt_the_pages(self):
        """The kernel's line names the page's process, but from minutes before (an earlier kill): not this one's."""
        p, c, _ = self.run_short(90, FAKE_PAGE_GONE="typical", FAKE_LMK="kernel", FAKE_LMK_AGO_S="600")
        self.assertEqual(p.returncode, 0, p.stderr[-1500:])
        self.assertEqual(c["tiers"]["typical"]["content_gone"]["low_memory"], False)

    def test_a_long_child_name_the_kernel_cut_is_still_the_pages(self):
        """CodeRabbit on #781: the kernel keeps a process name's last 15 characters, so a long child name keeps no
        colon (`le_art_image_24`). Its pid and the full name ActivityManager started it under say it is the page's."""
        p, c, _ = self.run_short(90, FAKE_PAGE_GONE="typical", FAKE_LMK="kernel",
                                 FAKE_CHILD_PROC="sandboxed_tab_disable_art_image_24")
        self.assertEqual(p.returncode, 0, p.stderr[-1500:])
        self.assertEqual(c["tiers"]["typical"]["content_gone"]["low_memory"], True)
        self.assertEqual(self.build(self.last_out)["graded"]["reference"]["lost"],
                         [[1, "typical", "the panel ran out of memory and its browser page was closed (low-memory killer)"]])

    def test_which_names_are_the_kiosks(self):
        sys.path.insert(0, os.path.dirname(HERE))
        import perfrun
        pkg, full = "sh.edm.s1kiosk", "sh.edm.s1kiosk:sandboxed_tab_disable_art_image_24"
        procs = {"4301": full}
        own = lambda name, pid="1": perfrun.own_process(name, pid, pkg, procs)  # noqa: E731
        self.assertTrue(own(full[-15:]))                   # the kernel's cut: no colon left
        self.assertTrue(own(full[-15:-1]))                 # a zygote that copies one character fewer
        self.assertTrue(own("anything", "4301"))           # its pid
        self.assertTrue(own(full))                         # lmkd's full name
        self.assertTrue(own("edm.s1kiosk:tab"))            # unknown start, the colon kept
        self.assertFalse(own("com.other.app:tab"))
        self.assertFalse(own("system_server"))
        self.assertFalse(own("tab_disable_art_image_24_and_more"))   # longer than the kernel keeps: not a cut name
        self.assertFalse(own("sh"))                        # CodeRabbit on #781: a short name inside a longer one
        self.assertFalse(own(full[-14:]))                  # CodeRabbit on #781: 14 characters, but not the cut minus one
        self.assertFalse(own(full[-16:-1]))                # 15 characters, but not the kernel's cut
        self.assertFalse(own(full[16:31]))                 # 15 characters from the middle, no colon: not the kernel's cut

    def test_the_kernels_name_alone_when_the_start_wasnt_seen(self):
        """No Start proc line for the page's process: a cut name that keeps its colon is still matched by name; one
        that keeps none names nothing, so the report doesn't blame the killer."""
        p, c, _ = self.run_short(90, FAKE_PAGE_GONE="typical", FAKE_LMK="kernel", FAKE_NO_CHILD_START="1")
        self.assertEqual(p.returncode, 0, p.stderr[-1500:])
        self.assertEqual(c["tiers"]["typical"]["content_gone"]["low_memory"], True)
        p, c, _ = self.run_short(90, FAKE_PAGE_GONE="typical", FAKE_LMK="kernel", FAKE_NO_CHILD_START="1",
                                 FAKE_CHILD_PROC="sandboxed_tab_disable_art_image_24")
        self.assertEqual(p.returncode, 0, p.stderr[-1500:])
        self.assertEqual(c["tiers"]["typical"]["content_gone"]["low_memory"], False)

    def test_the_lost_view_ends_before_the_kernels_log_is_read(self):
        """CodeRabbit on #781: dmesg can take up to 20 s while the app already loads its page again. The lost view's
        command is cancelled before that read, so the page coming back, asking for one, gets none to run."""
        p, c, log = self.run_short(90, FAKE_PAGE_GONE="typical", FAKE_LMK="kernel")
        self.assertEqual(p.returncode, 0, p.stderr[-1500:])
        self.assertIn("dmesg: the page back got no command", log)
        self.assertEqual(c["tiers"]["typical"]["content_gone"]["low_memory"], True)
        self.assertTrue(c["tiers"]["heavy"].get("done"))

    def test_a_lost_done_line_after_the_page_came_back_doesnt_stall_the_run(self):
        """CodeRabbit on #781: the start view came back usable and its done line was lost in logcat. As for the run's
        own restart, the usable line ends the wait after RESTART_DONE_WAIT_S, and the rest of the views open."""
        p, c, _ = self.run_short(90, FAKE_PAGE_GONE="typical", FAKE_LMK="kernel", FAKE_PAGE_GONE_NO_DONE="1")
        self.assertEqual(p.returncode, 0, p.stderr[-1500:])
        self.assertIsNone(c["error"])
        self.assertTrue(c["recoveries"][0].get("done_missing"), c["recoveries"])
        self.assertTrue(c["tiers"]["heavy"].get("done"))

    def test_a_page_usable_just_before_the_recovery_deadline_still_ends_the_wait(self):
        """CodeRabbit on #781: the start view came back usable shortly before RECOVER_WAIT_S and its done line was
        lost. The deadline is for coming back usable, so the fallback still ends the wait and the run goes on."""
        p, c, _ = self.run_short(90, FAKE_PAGE_GONE="typical", FAKE_LMK="kernel", FAKE_PAGE_GONE_NO_DONE="1",
                                 FAKE_PAGE_GONE_LATE_S="2", GW_PERF_RECOVER_WAIT_S="7")
        self.assertEqual(p.returncode, 0, p.stderr[-1500:])
        self.assertIsNone(c["error"])
        self.assertTrue(c["recoveries"][0].get("done_missing"), c["recoveries"])
        self.assertTrue(c["tiers"]["heavy"].get("done"))

    def test_a_reload_without_a_kill_still_fails_the_run(self):
        """A sign-in or a navigation: the page the kiosk loads again with no line before it."""
        p, c, _ = self.run_short(90, FAKE_PAGE_GONE="typical", FAKE_PAGE_GONE_HOW="none")
        self.assertNotEqual(p.returncode, 0)
        self.assertEqual(c["error"], "the kiosk loaded another page while a reference dashboard was measured")
        self.assertNotIn("content_gone", c)
        self.assertNotIn("content_gone", c["tiers"]["typical"])

    def test_a_kill_on_the_last_view_ends_the_run_graded(self):
        """Run 1's last view is heavy: nothing is left to open, so the run ends there, graded."""
        p, c, log = self.run_short(90, FAKE_PAGE_GONE="heavy", FAKE_LMK="kernel")
        self.assertEqual(p.returncode, 0, p.stderr[-1500:])
        self.assertIn("dmesg: the page back got no command", log)
        self.assertIsNone(c["error"])
        self.assertEqual(c["tiers"]["heavy"]["content_gone"]["low_memory"], True)
        self.assertNotIn("recoveries", c)
        self.assertTrue(all(c["tiers"][t].get("done") for t in ("light", "typical-nocam", "typical")))
        rep = self.build(self.last_out)
        self.assertEqual(rep["graded"]["reference"]["graded_runs"], 1)
        self.assertEqual(rep["grade"]["levels"]["heavy"], None)
        self.assertEqual([m for m in rep["grade"]["missing"] if m.startswith("heavy.")], [])

    def test_on_android_6(self):
        """The Mirror's logcat has wall-clock stamps (perflib ties them to the monotonic clock), and its kernel's
        low-memory killer writes only to dmesg."""
        p, c, _ = self.run_short(90, FAKE_ANDROID6="1", FAKE_PAGE_GONE="typical", FAKE_LMK="kernel")
        self.assertEqual(p.returncode, 0, p.stderr[-1500:])
        self.assertEqual(c["tiers"]["typical"]["content_gone"]["low_memory"], True)
        self.assertTrue(c["tiers"]["heavy"].get("done"))


class LiveLayer(unittest.TestCase):
    """After a restart SurfaceFlinger can still list the old layer; frames come from the live one."""

    def test_the_layer_with_the_newest_frame_wins(self):
        sys.path.insert(0, os.path.dirname(HERE))
        import perfrun
        dev = perfrun.Device(None, "sh.edm.s1kiosk", ".MainActivity")
        old = "SurfaceView - sh.edm.s1kiosk/sh.edm.s1kiosk.MainActivity#0"
        live = "SurfaceView - sh.edm.s1kiosk/sh.edm.s1kiosk.MainActivity#2"
        lat = {old: "16666666\n1\t5000\t1\n", live: "16666666\n1\t9000\t1\n1\t9016\t1\n"}
        dev.sh = lambda cmd, timeout=60: (f"{old}\nBackground for -{live}\n{live}\n" if cmd.endswith("--list")
                                          else lat[cmd.split("'")[1]])
        self.assertEqual(dev.sf(), (16.666666, [9000, 9016]))


class FailedColdStart(unittest.TestCase):
    def test_the_run_goes_on_and_takes_no_idle_sample_for_it(self):
        tmp = tempfile.mkdtemp()
        env, _ = fake_env(tmp, FAKE_NO_DASHBOARD="1", GW_PERF_COLD_SETTLE="0", GW_PERF_COLD_TIMEOUT="3")
        out = os.path.join(tmp, "out")
        p = subprocess.run([RUN, "--frame", "test-frame", "--runs", "1", "--out", out, "--skip-synthetic", "--skip-reference"],
                           env=env, capture_output=True, text=True, timeout=120)
        self.assertEqual(p.returncode, 0, p.stderr[-2000:])
        self.assertIn("cold start 1 failed", p.stderr)
        self.assertFalse(os.path.exists(os.path.join(out, "idle-all-on-1.json")))
        with open(os.path.join(out, "report.json")) as f:
            r = json.load(f)["real_use"]
        self.assertEqual(len(r["errors"]), 1)
        self.assertIsNone(r["app_start_to_dashboard_ms"])
        with open(os.path.join(tmp, "state", "commands.log")) as f:
            shell = [c for c in f.read().splitlines() if c.startswith("shell am ")]
        self.assertEqual(shell[-3:], ["shell am force-stop sh.edm.s1kiosk", "shell am start -n sh.edm.s1kiosk/.MainActivity",
                                      "shell am start -n sh.edm.s1kiosk/.MainActivity --ez test_hold false"])


class NoTestHold(unittest.TestCase):
    def test_a_kiosk_without_the_test_hold_is_refused_before_anything_changes(self):
        """#240: a kiosk that ignores `test_hold` would let the screen sleep partway. No fallback."""
        tmp = tempfile.mkdtemp()
        env, state = fake_env(tmp, FAKE_NO_TEST_HOLD="1")
        p = subprocess.run([RUN, "--frame", "test-frame", "--runs", "1", "--out", os.path.join(tmp, "out"), "--port", port(86)], env=env, capture_output=True, text=True, timeout=120)
        self.assertEqual(p.returncode, 2, p.stderr[-2000:])
        self.assertIn("didn't take Clarity's test hold", p.stderr)
        with open(os.path.join(state, "commands.log")) as f:
            am = [c for c in f.read().splitlines() if c.startswith("shell am ")]
        self.assertEqual([c for c in am if "test_hold" not in c], [])


class ReusedOut(unittest.TestCase):
    def test_a_full_run_refuses_a_directory_with_an_earlier_run(self):
        tmp = tempfile.mkdtemp()
        env, _ = fake_env(tmp)
        out = os.path.join(tmp, "out")
        os.makedirs(out)
        with open(os.path.join(out, "idle-all-on-1.json"), "w") as f:
            f.write("{}")
        p = subprocess.run([RUN, "--frame", "test-frame", "--out", out, "--skip-synthetic"],
                           env=env, capture_output=True, text=True, timeout=60)
        self.assertEqual(p.returncode, 2)
        self.assertIn("use a new --out", p.stderr)


class PortInUse(unittest.TestCase):
    def test_a_port_another_fake_holds_is_refused(self):
        """An earlier run's fake left on the port would answer for this run's, with its own code."""
        tmp = tempfile.mkdtemp()
        env, state = fake_env(tmp)
        port = HA.url.rsplit(":", 1)[1]
        p = subprocess.run([RUN, "--frame", "test-frame", "--out", os.path.join(tmp, "out"), "--port", port, "--skip-synthetic",
                            "--skip-real-use"], env=env, capture_output=True, text=True, timeout=60)
        self.assertEqual(p.returncode, 2)
        self.assertIn(f"port {port} is already in use", p.stderr)
        with open(os.path.join(state, "commands.log")) as f:
            self.assertNotIn("--es url", f.read())           # the kiosk was never pointed anywhere


    def test_the_relays_port_held_is_refused(self):
        """#202: the WebRTC relay listens on --port + 1; a fake left there would answer the panel's TURN."""
        tmp = tempfile.mkdtemp()
        env, state = fake_env(tmp)
        # Both from this worker's block: an ephemeral port's neighbour may be another test's.
        at = port(76)
        held = socket.socket()
        held.bind(("127.0.0.1", int(at) + 1))
        held.listen(1)
        self.addCleanup(held.close)
        p = subprocess.run([RUN, "--frame", "test-frame", "--out", os.path.join(tmp, "out"), "--port", at, "--skip-synthetic",
                            "--skip-real-use"], env=env, capture_output=True, text=True, timeout=60)
        self.assertEqual(p.returncode, 2, p.stderr[-800:])
        self.assertIn(f"port {held.getsockname()[1]} (the WebRTC relay's, --port + 1) is already in use", p.stderr)
        with open(os.path.join(state, "commands.log")) as f:
            self.assertNotIn("--es url", f.read())


class CamerasOnlyWhenNeeded(unittest.TestCase):
    """CodeRabbit on cbc2be6: the camera segments (ffmpeg with libx264) are made only when the
    reference dashboards run; the animation test page alone doesn't need them."""

    def test_without_libx264_only_the_reference_part_refuses(self):
        tmp = tempfile.mkdtemp()
        env, _ = fake_env(tmp)
        env.pop("GW_PERF_CAMERA", None)
        env["GW_PERF_CACHE"] = os.path.join(tmp, "cache")
        bindir = os.path.join(tmp, "bin")
        os.makedirs(bindir)
        with open(os.path.join(bindir, "ffmpeg"), "w") as f:
            f.write("#!/bin/sh\necho ' V..... mpeg4  MPEG-4 part 2'\n")   # an ffmpeg without libx264
        os.chmod(os.path.join(bindir, "ffmpeg"), 0o755)
        env["PATH"] = bindir + os.pathsep + env["PATH"]
        p = subprocess.run([RUN, "--frame", "test-frame", "--runs", "1", "--out", os.path.join(tmp, "a"), "--port", port(81),
                            "--skip-reference", "--skip-real-use"], env=env, capture_output=True, text=True, timeout=180)
        self.assertEqual(p.returncode, 0, p.stderr[-1500:])
        p = subprocess.run([RUN, "--frame", "test-frame", "--runs", "1", "--out", os.path.join(tmp, "b"), "--port", port(81),
                            "--skip-synthetic", "--skip-real-use"],
                           env=env, capture_output=True, text=True, timeout=180)
        self.assertEqual(p.returncode, 2)
        self.assertIn("need ffmpeg with libx264", p.stderr)


class SyntheticScreenOff(unittest.TestCase):
    def test_a_run_the_screen_went_off_in_is_recorded_and_left_out(self):
        """The test page isn't graded, but a run with the screen off isn't the panel's frames: the
        runner writes the screen-off into the run's log and the report leaves the run out."""
        tmp = tempfile.mkdtemp()
        env, _ = fake_env(tmp, FAKE_SYNTH_SCREEN_OFF="1")
        out = os.path.join(tmp, "out")
        p = subprocess.run([RUN, "--frame", "test-frame", "--runs", "1", "--out", out, "--port", port(87),
                            "--skip-reference", "--skip-real-use"], env=env, capture_output=True, text=True, timeout=180)
        self.assertEqual(p.returncode, 0, p.stderr[-2000:])
        with open(os.path.join(out, "synthetic-1.jsonl")) as f:
            self.assertIn("screen_off", [json.loads(l)["t"] for l in f if l.strip()])
        with open(os.path.join(out, "report.json")) as f:
            s = json.load(f)["detail"]["synthetic"]
        self.assertEqual((s["runs"], s["screen_off_runs"]), (0, 1))
        with open(os.path.join(out, "report.md")) as f:
            self.assertIn("The screen went off in 1 run(s)", f.read())


class SignInStays(unittest.TestCase):
    """The Pixel Tablet's run of 2026-11-18: the runner pointed the saved dashboard at the fake HA, the panel's Home
    Assistant address moved, and since #496 the kiosk asked to sign in again: the graded runs failed, and the panel
    still asked after the run. FAKE_SIGNED_IN: a kiosk signed in to its HA, which moves its sign-in on any new address."""

    def test_a_signed_in_kiosk_is_graded_and_stays_signed_in(self):
        tmp = tempfile.mkdtemp()
        env, state = fake_env(tmp, FAKE_SIGNED_IN="http://192.0.2.10:8123", FAKE_HA_URL=f"http://127.0.0.1:{port(81)}",
                              GW_PERF_COLD_SETTLE="0", GW_PERF_RUN_GAP="0", GW_PERF_BETWEEN_QUIET="0.3")
        out = os.path.join(tmp, "out")
        p = subprocess.run([RUN, "--frame", "test-frame", "--runs", "1", "--out", out, "--port", port(81), "--taps", "0",
                            "--skip-synthetic"], env=env, capture_output=True, text=True, timeout=300)
        self.assertEqual(p.returncode, 0, p.stderr[-3000:])
        self.assertFalse(os.path.exists(os.path.join(state, "signin_moved.json")), "the sign-in moved")
        self.assertFalse(os.path.exists(os.path.join(state, "saved_url.json")), "the saved dashboard changed")
        with open(os.path.join(out, "report.json")) as f:
            r = json.load(f)
        self.assertEqual(r["graded"]["reference"]["errors"], [])
        self.assertEqual(r["real_use"]["errors"], [])                   # its own dashboard after

    def refused_dashboard(self, *extra):
        tmp = tempfile.mkdtemp()
        self.addCleanup(shutil.rmtree, tmp)
        env, state = fake_env(tmp, FAKE_NO_TEST_DASHBOARD="1", FAKE_HA_URL=f"http://127.0.0.1:{port(79)}")
        p = subprocess.run([RUN, "--frame", "test-frame", "--runs", "1", "--out", os.path.join(tmp, "out"), "--port", port(79),
                            "--skip-synthetic", "--skip-real-use", *extra], env=env, capture_output=True, text=True, timeout=120)
        self.assertEqual(p.returncode, 2, p.stderr[-2000:])
        self.assertIn("didn't take Clarity's test dashboard", p.stderr)
        with open(os.path.join(state, "commands.log")) as f:
            commands = f.read().splitlines()
        self.assertEqual([c for c in commands if c.startswith("view ")], [])
        self.assertEqual([c for c in commands if "--es url" in c], [])
        return commands

    def test_a_kiosk_without_the_test_dashboard_is_refused_before_the_graded_part(self):
        commands = self.refused_dashboard("--sf-poll", "0")
        self.assertEqual([c for c in commands if c.startswith("shell am force-stop")], [])

    def test_refusal_after_the_display_check_restores_the_dashboard_once(self):
        commands = self.refused_dashboard()
        check = next(i for i, cmd in enumerate(commands) if "/sfcheck.html" in cmd)
        stops = [i for i, cmd in enumerate(commands) if cmd.startswith("shell am force-stop")]
        self.assertEqual(len(stops), 1)
        self.assertGreater(stops[0], check)
        self.assertEqual(commands[stops[0]], "shell am force-stop sh.edm.s1kiosk")
        after = [cmd for cmd in commands[stops[0] + 1:] if cmd.startswith("shell am ")]
        self.assertEqual(after[0], "shell am start -n sh.edm.s1kiosk/.MainActivity")


def lan_address():
    """An address of this computer for the fake Home Assistant over the LAN that isn't 127.0.0.1, so a URL left on
    loopback shows: 127.0.0.2 where loopback takes it (Linux), else this computer's own LAN address (macOS), found
    at run time and never written down, if the kiosk would take it (perflib.local_address: not a VPN's or a public
    one). None when neither works here."""
    for addr in ("127.0.0.2", None):
        try:
            if addr is None:
                import webrtc
                addr = webrtc.media_address()
            with socket.socket() as s:
                s.bind((addr, 0))
            if P.local_address(addr):
                return addr
        except Exception:      # noqa: BLE001 (no such address here, no route, no ifaddr)
            continue
    return None


class HaOverLan(unittest.TestCase):
    """run.sh --ha-transport lan (the Mirror's Android 6 over network adb, where `adb reverse` fails): the fake listens on
    this computer's LAN address only, every page the panel gets is there, no reverse is made or removed, and the
    report and the network check say the fake's traffic crossed the network."""

    def run_sh(self, n, *extra, **env_extra):
        self.lan = lan_address()
        if not self.lan:
            self.skipTest("no address here for the fake over the LAN")
        tmp = tempfile.mkdtemp()
        env, state = fake_env(tmp, **dict(dict(FAKE_HA_URL=f"http://{self.lan}:{port(n)}", GW_PERF_WEBRTC_ADDR=self.lan,
                                               GW_PERF_COLD_SETTLE="0", GW_PERF_RUN_GAP="0", GW_PERF_BETWEEN_QUIET="0.3"),
                                          **env_extra))
        out = os.path.join(tmp, "out")
        p = subprocess.run([RUN, "--frame", "test-frame", "--runs", "1", "--out", out, "--port", port(n), "--taps", "2",
                            "--quick", *extra], env=env, capture_output=True, text=True, timeout=300)
        with open(os.path.join(state, "commands.log")) as f:
            commands = f.read().splitlines()
        rep = None
        if p.returncode == 0:
            with open(os.path.join(out, "report.json")) as f:
                rep = json.load(f)
        return p, out, commands, rep

    def assert_over_the_lan(self, n, out, commands, rep, chosen_by):
        urls = [u for c in commands for u in re.findall(r"http://[^/' ]+", c)]
        self.assertTrue(urls)
        self.assertEqual(set(urls), {f"http://{self.lan}:{port(n)}"})   # the test page, the check, the reference views
        self.assertTrue(any("--es test_dashboard 'http://" in c for c in commands))
        self.assertTrue(any("/clarity/page/sfcheck.html" in c for c in commands))
        self.assertTrue(any("/clarity/page/index.html" in c for c in commands))
        with open(os.path.join(out, "ha_transport.json")) as f:
            text = f.read()
        self.assertNotIn(self.lan, text)                                          # no address recorded
        self.assertEqual((json.loads(text)["transport"], json.loads(text)["chosen_by"]), ("lan", chosen_by))
        self.assertEqual(rep["ha_transport"]["transport"], "lan")
        n_ = rep["test_network"]
        self.assertIs(n_["ha_over_lan"], True)
        self.assertIn("live updates", n_["carried"])     # USB adb, but the fake's stream crossed this computer's network
        # Nothing went through adb: the camera video takes the LAN too (no toybox nc answered: the relay over TCP).
        self.assertEqual(rep["webrtc_transport"]["transport"], "lan-turn")
        with open(os.path.join(out, "report.md")) as f:
            self.assertIn("**Home Assistant over the LAN:**", f.read())
        with open(os.path.join(out, "server.log")) as f:
            # Bound there, not every address; a LAN address isn't written in the run's directory (loopback is).
            self.assertIn(f"on http://{self.lan}:{port(n)}" if self.lan.startswith("127.")
                          else f"on this computer's LAN address, port {port(n)}", f.read())
        self.assertEqual(rep["grade"]["grade"], "A+")
        self.assertFalse(rep["grade"]["provisional"], rep["grade"].get("provisional_reasons"))

    def test_explicit_lan_makes_no_reverse_and_every_url_is_on_the_lan(self):
        p, out, commands, rep = self.run_sh(85, "--ha-transport", "lan")
        self.assertEqual(p.returncode, 0, p.stderr[-3000:])
        self.assertEqual([c for c in commands if c.startswith("reverse")], [])
        self.assert_over_the_lan(85, out, commands, rep, "flag")
        self.assertIn("over the LAN, on this computer's LAN address only", p.stderr)
        self.assertNotIn(self.lan, p.stderr)                                       # the run's log names no address

    def test_auto_takes_the_lan_when_adb_reverse_fails_as_on_the_mirror(self):
        p, out, commands, rep = self.run_sh(87, "--ha-transport", "auto", FAKE_REVERSE_FAILS="1")
        self.assertEqual(p.returncode, 0, p.stderr[-3000:])
        # One try, which failed: nothing made, nothing removed.
        self.assertEqual([c for c in commands if c.startswith("reverse")], [f"reverse tcp:{port(87)} tcp:{port(87)}"])
        self.assertIn("more than one device/emulator", p.stderr)
        self.assert_over_the_lan(87, out, commands, rep, "auto")
        self.assertIn("more than one device/emulator", rep["ha_transport"]["reason"])

    def test_the_default_fails_where_adb_reverse_does(self):
        """Off by default: a device whose reverse fails stops the run, as before, rather than going over the LAN."""
        p, out, commands, _ = self.run_sh(99, "--skip-synthetic", "--skip-real-use", FAKE_REVERSE_FAILS="1")
        self.assertEqual(p.returncode, 2, p.stderr[-2000:])
        self.assertIn("run with --ha-transport lan", p.stderr)
        self.assertFalse(os.path.exists(os.path.join(out, "ha_transport.json")))
        self.assertEqual([c for c in commands if c.startswith("shell am force-stop")], [])

    def test_auto_where_adb_reverse_works_keeps_it(self):
        # With reverse working the fake binds only to loopback. The simulated panel must poll it there.
        p, out, commands, rep = self.run_sh(91, "--ha-transport", "auto", "--skip-synthetic", "--skip-real-use",
                                            FAKE_HA_URL=f"http://127.0.0.1:{port(91)}")
        self.assertEqual(p.returncode, 0, p.stderr[-3000:])
        self.assertIn(f"reverse tcp:{port(91)} tcp:{port(91)}", commands)
        self.assertIn(f"reverse --remove tcp:{port(91)}", commands)
        urls = {u for c in commands for u in re.findall(r"http://[^/' ]+", c)}
        self.assertEqual(urls, {f"http://127.0.0.1:{port(91)}"})
        self.assertEqual(rep["ha_transport"], {"transport": "adb", "chosen_by": "auto", "reason": "adb reverse works on this device"})
        self.assertNotIn("ha_over_lan", rep["test_network"])

    def test_a_lan_address_the_kiosk_wouldnt_take_stops_the_run_first(self):
        """A VPN's or a public address on this computer's default route: the kiosk refuses a test dashboard there, so
        the run stops before the fake starts, saying it's the address (not the app). 192.0.2.10 is TEST-NET-1."""
        p, out, commands, _ = self.run_sh(77, "--ha-transport", "lan", "--skip-synthetic", "--skip-real-use",
                                          GW_PERF_WEBRTC_ADDR="192.0.2.10")
        self.assertEqual(p.returncode, 2, p.stderr[-2000:])
        self.assertIn("isn't on a private network", p.stderr)
        self.assertNotIn("192.0.2.10", p.stderr)
        self.assertFalse(os.path.exists(os.path.join(out, "server.log")))
        self.assertEqual([c for c in commands if "test_dashboard 'http" in c], [])

    def test_an_app_that_takes_loopback_only_is_refused_with_why(self):
        p, out, commands, _ = self.run_sh(93, "--ha-over-lan", "--skip-synthetic", "--skip-real-use",
                                          FAKE_TEST_DASH_LOOPBACK_ONLY="1")
        self.assertEqual(p.returncode, 2, p.stderr[-2000:])
        self.assertIn("takes a test dashboard on a local network address", p.stderr)

    def test_lan_refuses_webrtc_over_adb(self):
        p = subprocess.run([RUN, "--frame", "test-frame", "--ha-transport", "lan", "--webrtc-transport", "adb"],
                           capture_output=True, text=True, timeout=30)
        self.assertEqual(p.returncode, 2)
        self.assertIn("doesn't use", p.stderr)
        p = subprocess.run([RUN, "--frame", "test-frame", "--ha-transport", "usb"], capture_output=True, text=True, timeout=30)
        self.assertEqual(p.returncode, 2)
        self.assertIn("--ha-transport is adb, lan or auto", p.stderr)


class Android6(unittest.TestCase):
    """The lululemon Mirror's Android 6 (FAKE_ANDROID6, as an API 23 emulator answered on 2026-11-18): logcat has
    no -v monotonic, ps ignores -A -o, there is no nproc, the app's layer is plain `SurfaceView`, and the kiosk is
    the generic app, whose activity (dev.glassworks.MainActivity) sits behind a launcher alias."""

    @classmethod
    def setUpClass(cls):
        cls.tmp = tempfile.mkdtemp()
        env, cls.state = fake_env(cls.tmp, FAKE_ANDROID6="1", FAKE_HA_URL=f"http://127.0.0.1:{port(83)}", GW_PERF_COLD_SETTLE="0",
                                  GW_PERF_RUN_GAP="0", GW_PERF_BETWEEN_QUIET="0.5")
        cls.out = os.path.join(cls.tmp, "out")
        cls.proc = subprocess.run([RUN, "--frame", "test-frame", "--runs", "1", "--out", cls.out, "--port", port(83), "--taps", "2",
                                   "--quick"], env=env, capture_output=True, text=True, timeout=300)
        with open(os.path.join(cls.state, "commands.log")) as f:
            cls.commands = f.read().splitlines()
        cls.rep = None
        if cls.proc.returncode == 0:
            with open(os.path.join(cls.out, "report.json")) as f:
                cls.rep = json.load(f)

    def test_the_whole_run_is_graded(self):
        self.assertEqual(self.proc.returncode, 0, self.proc.stderr[-3000:])
        g = self.rep["grade"]
        self.assertEqual(g["grade"], "A+")
        self.assertFalse(g["provisional"], g["missing"])
        ref = self.rep["graded"]["reference"]
        self.assertEqual(ref["errors"], [])
        for t in ("light", "typical-nocam", "typical", "heavy"):
            # The plain SurfaceView layer's frames, cut to windows on the monotonic clock logcat's wall stamps went to.
            self.assertEqual(ref["tiers"][t]["sf_valid"], [True], t)
            self.assertEqual(ref["tiers"][t]["scrolled_px"]["median"], 1400, t)
            self.assertIsNotNone(ref["tiers"][t]["inp_ms"], t)
        ru = self.rep["real_use"]
        self.assertEqual(ru["android_ttid_ms"]["median"], 1714)                  # displayed under the launcher alias
        self.assertEqual(ru["memory"]["idle"]["app_pss_kb"]["median"], 570000)   # meminfo's "kB"
        self.assertEqual(self.rep["frame"]["device"]["cpu"]["cores"], 4)         # no nproc

    def test_its_intents_go_to_the_activity_behind_the_alias(self):
        am = [c for c in self.commands if c.startswith("shell am start")]
        self.assertTrue(am)
        self.assertEqual([c for c in am if "sh.edm.s1kiosk/dev.glassworks.MainActivity" not in c], [])
        # Read once by run.sh, and once by each perfrun process that wasn't told it.
        self.assertEqual(self.commands.count("shell dumpsys activity recents"), 1)

    def test_logcat_is_read_on_its_wall_clock(self):
        streams = [c for c in self.commands if c.startswith("logcat ")]
        self.assertTrue(streams)
        self.assertEqual([c for c in streams if c != "logcat -v usec -T 1"], [])
        self.assertEqual([c for c in self.commands if c.startswith("shell logcat -d -v monotonic") and "-t 1" not in c], [])
        with open(os.path.join(self.out, "refstart-1.json")) as f:
            note = json.load(f)["logcat_clock"]
        self.assertEqual(note["format"], "usec")
        # The fake's pairs are this computer's own clock reads, microseconds apart on the 0.2 clock.
        self.assertLess(note["offset_err_ms"], 50)
        self.assertLess(abs(note["drift_ms"]), 100)


class NoTouch(unittest.TestCase):
    """Rubric 2 (2026-11-23): the Mirror has no touch (frames/lululemon-mirror/design/installer.json), so nobody scrolls
    it. The runner reads that from the frame data, sends its graded views no swipes (the taps still go), and the report
    grades it without scrolling: n/a, said plainly, and not provisional for it."""

    @classmethod
    def setUpClass(cls):
        cls.tmp = tempfile.mkdtemp()
        env, cls.state = fake_env(cls.tmp, FAKE_HA_URL=f"http://127.0.0.1:{port(84)}", GW_PERF_COLD_SETTLE="0",
                                  GW_PERF_RUN_GAP="0", GW_PERF_BETWEEN_QUIET="0.5")
        cls.out = os.path.join(cls.tmp, "out")
        cls.proc = subprocess.run([RUN, "--frame", "lululemon-mirror", "--name", "lululemon Mirror", "--runs", "1",
                                   "--out", cls.out, "--port", port(84), "--taps", "2", "--skip-synthetic",
                                   "--skip-real-use"], env=env, capture_output=True, text=True, timeout=300)
        with open(os.path.join(cls.state, "commands.log")) as f:
            cls.commands = f.read().splitlines()
        cls.rep = None
        if cls.proc.returncode == 0:
            with open(os.path.join(cls.out, "report.json")) as f:
                cls.rep = json.load(f)

    def test_no_swipe_is_sent_and_the_taps_are(self):
        self.assertEqual(self.proc.returncode, 0, self.proc.stderr[-3000:])
        self.assertEqual([c for c in self.commands if "input swipe" in c], [])
        self.assertTrue([c for c in self.commands if "input tap" in c])
        self.assertIn("lululemon-mirror has no touch: no swipes, and scrolling isn't graded", self.proc.stderr)
        with open(os.path.join(self.out, "device.json")) as f:
            self.assertIs(json.load(f)["touch"], False)

    def test_the_grade_comes_from_the_other_tasks(self):
        self.assertEqual(self.proc.returncode, 0, self.proc.stderr[-3000:])
        g = self.rep["grade"]
        self.assertEqual((g["grade"], g["provisional"], g["missing"]), ("A+", False, []))   # the fake holds 60 fps
        self.assertEqual({b["scroll"] for b in g["bands"].values()}, {"n/a"})
        self.assertEqual(g["not_applicable"], {"scroll": "this frame has no touch"})
        self.assertNotIn("scroll", g["headline"].lower())
        for t, s_ in self.rep["graded"]["reference"]["tiers"].items():
            self.assertIsNotNone(s_["inp_ms"], t)
            self.assertIsNotNone(s_["latency_p95_ms"], t)
        with open(os.path.join(self.out, "report.md")) as f:
            self.assertIn("Scrolling: not applicable, this frame has no touch.", f.read())


class PaneRamTestDashboard(unittest.TestCase):
    def test_a_kiosk_that_ignores_the_test_dashboard_takes_no_pane_sample(self):
        """CodeRabbit on #623: am says "Status: ok" to a kiosk that ignores the extra, and the pane samples would be of
        its own dashboard. --pane-ram checks the kiosk's log first, as the graded part does."""
        tmp = tempfile.mkdtemp()
        env, state = fake_env(tmp, FAKE_NO_TEST_DASHBOARD="1")
        out = os.path.join(tmp, "out")
        p = subprocess.run([RUN, "--frame", "aqara-s1-plus", "--runs", "1", "--out", out, "--port", port(77),
                            "--skip-synthetic", "--skip-reference", "--skip-real-use",
                            "--pane-ram", "assist=on,sendspin=on,mic=on,wall-base=on,time-zone=on,diagnostics=on"],
                           env=env, capture_output=True, text=True, timeout=120)
        self.assertEqual(p.returncode, 2, p.stderr[-2000:])
        self.assertIn("didn't take Clarity's test dashboard", p.stderr)
        self.assertFalse(os.path.exists(os.path.join(state, "intents.json")))       # no pane switched
        self.assertEqual([f for f in os.listdir(out) if f.startswith("idle-")], [])


class Android6ClockStep(unittest.TestCase):
    def test_a_wall_clock_step_during_a_graded_run_fails_it(self):
        """CodeRabbit on #619: on Android 6 the logcat lines carry the wall clock; a step of it moves the windows away
        from SurfaceFlinger's frames. The run fails rather than grade frames it didn't measure."""
        tmp = tempfile.mkdtemp()
        p, r = refstart(tmp, FAKE_ANDROID6="1", FAKE_CLOCK_STEP_S="2")
        self.assertNotEqual(p.returncode, 0)
        self.assertIn("the device's wall clock moved +", r["error"])
        # 2 s, give or take the two calibrations' errors (1999.8 ms in CI, 2026-11-19), and 5 ms of rounding slack.
        c = r["logcat_clock"]
        self.assertAlmostEqual(c["drift_ms"], 2000, delta=c["offset_err_ms"] + c["end_err_ms"] + 5)


class Android6Refusals(unittest.TestCase):
    def test_no_task_to_read_the_activity_from_is_refused_before_anything_changes(self):
        tmp = tempfile.mkdtemp()
        env, state = fake_env(tmp, FAKE_ANDROID6="1", FAKE_NO_TASK="1")
        p = subprocess.run([RUN, "--frame", "test-frame", "--runs", "1", "--out", os.path.join(tmp, "out"), "--port", port(85)], env=env, capture_output=True, text=True, timeout=120)
        self.assertEqual(p.returncode, 2, p.stderr[-2000:])
        self.assertIn("give --activity", p.stderr)
        self.assertIn("--activity dev.glassworks.MainActivity", p.stderr)
        with open(os.path.join(state, "commands.log")) as f:
            self.assertEqual([c for c in f.read().splitlines() if c.startswith("shell am ")], [])

    def test_activity_names_it_and_nothing_is_read(self):
        tmp = tempfile.mkdtemp()
        env, state = fake_env(tmp, FAKE_ANDROID6="1", FAKE_NO_TASK="1")
        p = subprocess.run([RUN, "--frame", "test-frame", "--out", os.path.join(tmp, "out"), "--idle-only", "all-on",
                            "--activity", "dev.glassworks.MainActivity"], env=env, capture_output=True, text=True, timeout=120)
        self.assertEqual(p.returncode, 0, p.stderr[-2000:])
        with open(os.path.join(state, "commands.log")) as f:
            commands = f.read().splitlines()
        self.assertNotIn("shell dumpsys activity recents", commands)
        self.assertIn("shell am start -n sh.edm.s1kiosk/dev.glassworks.MainActivity --ez test_hold false", commands)

    def test_the_legacy_engines_lockdown_skips_the_animation_page_and_the_run_goes_on(self):
        """#198: the legacy engine loads only its dashboard's origin, and refuses the test page opened on the fake's."""
        tmp = tempfile.mkdtemp()
        env, state = fake_env(tmp, FAKE_ANDROID6="1", FAKE_LOCKDOWN="1", GW_PERF_COLD_SETTLE="0", GW_PERF_RUN_GAP="0")
        out = os.path.join(tmp, "out")
        p = subprocess.run([RUN, "--frame", "test-frame", "--runs", "2", "--out", out, "--port", port(87), "--quick",
                            "--skip-reference"], env=env, capture_output=True, text=True, timeout=180)
        self.assertEqual(p.returncode, 0, p.stderr[-2000:])
        self.assertIn("lockdown refused the animation test page", p.stderr)
        self.assertEqual(p.stderr.count("synthetic run "), 2)       # one try, and its refusal: no second run
        self.assertFalse(os.path.exists(os.path.join(out, "idle-after-synthetic-1.json")))
        self.assertTrue(os.path.exists(os.path.join(out, "idle-all-on-1.json")))


class IdleOnly(unittest.TestCase):
    """The pane-diff steps in docs/perf.md, starting from an empty directory."""

    def test_samples_count_up_and_the_pane_diff_appears(self):
        tmp = tempfile.mkdtemp()
        env, _ = fake_env(tmp)
        out = os.path.join(tmp, "panes")
        apk = os.path.join(tmp, "app.apk")
        with zipfile.ZipFile(apk, "w") as z:
            z.writestr("lib/armeabi-v7a/libxul.so", b"y" * 300)
        for label, more in (("all-on", ["--apk", apk]), ("all-on", []), ("sendspin-off", [])):
            p = subprocess.run([RUN, "--frame", "test-frame", "--out", out, "--idle-only", label] + more,
                               env=env, capture_output=True, text=True, timeout=120)
            self.assertEqual(p.returncode, 0, p.stderr[-2000:])
        self.assertTrue(os.path.exists(os.path.join(out, "idle-all-on-0.json")))
        self.assertTrue(os.path.exists(os.path.join(out, "idle-all-on-1.json")))
        with open(os.path.join(out, "report.json")) as f:
            rep = json.load(f)
        panes = {p["id"]: p for p in rep["real_use"]["panes"]}
        self.assertEqual(panes["sendspin"]["samples_on"], 2)
        self.assertEqual(rep["apk"][0]["abis"], ["armeabi-v7a"])   # kept from the first call

    def test_a_sample_the_screen_went_off_in_is_recorded_and_left_out(self):
        """s1v7: the screen went off at the end of an idle window. The sample says so (from logcat,
        only lines after the window began), and the report leaves it out."""
        tmp = tempfile.mkdtemp()
        out = os.path.join(tmp, "panes")
        for label, extra in (("all-on", {}), ("all-on", {"FAKE_IDLE_SCREEN_OFF": "1"})):
            env, _ = fake_env(tmp, **extra)
            p = subprocess.run([RUN, "--frame", "test-frame", "--out", out, "--idle-only", label],
                               env=env, capture_output=True, text=True, timeout=120)
            self.assertEqual(p.returncode, 0, p.stderr[-2000:])
        with open(os.path.join(out, "idle-all-on-0.json")) as f:
            self.assertEqual(json.load(f)["screen_off"], [])
        with open(os.path.join(out, "idle-all-on-1.json")) as f:
            self.assertEqual(len(json.load(f)["screen_off"]), 1)
        with open(os.path.join(out, "report.json")) as f:
            r = json.load(f)["real_use"]
        self.assertEqual((r["idle"]["samples"], r["screen_off_samples"]), (1, ["all-on-1"]))



class PaneRam(unittest.TestCase):
    """#68, --pane-ram: each switchable pane on by itself against every pane off, on the typical
    reference dashboard, with the kiosk's own extras; the panes and the dashboard go back after. The
    fake's Assist adds 30 MB, Sendspin 10 MB, the wall base 3 MB, the time zone 1 MB and diagnostics 2 MB."""

    @classmethod
    def setUpClass(cls):
        cls.tmp = tempfile.mkdtemp()
        env, cls.state = fake_env(cls.tmp)
        cls.out = os.path.join(cls.tmp, "out")
        cls.proc = subprocess.run([RUN, "--frame", "aqara-s1-plus", "--runs", "2", "--out", cls.out, "--port", port(91),
                                   "--skip-synthetic", "--skip-reference", "--skip-real-use",
                                   "--pane-ram", "assist=on,sendspin=off,mic=on,wall-base=on,time-zone=on,diagnostics=on"],
                                  env=env, capture_output=True, text=True, timeout=300)

    def read(self, name):
        with open(os.path.join(self.state, name)) as f:
            return json.load(f)

    def test_run_succeeds(self):
        self.assertEqual(self.proc.returncode, 0, self.proc.stderr[-3000:])

    def test_each_pane_on_by_itself_then_all_back(self):
        """Per state: the live settings (the other panes' switches, the microphone mute) in an intent
        that doesn't restart the app, then voice_enabled and a restart (s1v7: in one intent, the
        writes were lost; since #67 voice applies live, so the restart is asked for)."""
        def st(on=None, mic_muted="true"):
            flag = lambda pid: "true" if pid == on else "false"
            return [{"mic_muted": mic_muted, "sendspin_enabled": flag("sendspin"), "wall_base_enabled": flag("wall-base"),
                     "time_zone_enabled": flag("time-zone"), "diagnostics_enabled": flag("diagnostics")},
                    {"voice_enabled": flag("assist"), "restart": "true"}]
        cycle = st() + st("assist", mic_muted="false") + st("diagnostics") + st("sendspin") + st("time-zone") + st("wall-base")
        restore = [{"mic_muted": "false", "sendspin_enabled": "false", "wall_base_enabled": "true", "time_zone_enabled": "true",
                    "diagnostics_enabled": "true"}, {"voice_enabled": "true", "restart": "true"}]
        # A warm-up cycle first (#186), then the two recorded ones.
        self.assertEqual(self.read("intents.json"), cycle * 3 + restore)
        self.assertEqual(self.read("settings.json"), {"voice_enabled": "true", "sendspin_enabled": "false", "mic_muted": "false",
                                                      "wall_base_enabled": "true", "time_zone_enabled": "true", "diagnostics_enabled": "true"})   # as given
        self.assertFalse(os.path.exists(os.path.join(self.state, "saved_url.json")))          # never the saved dashboard
        # Checked once before the samples, then with each state's intent (18), and cleared after.
        self.assertEqual(self.read("test_dashes_set.json"), [f"http://127.0.0.1:{port(91)}/clarity-ref/typical"] * 19 + [""])

    def test_the_warm_up_cycle_is_sampled_but_not_reported(self):
        """#186: s1p3's first sample had the GPU process 15 MB low. Cycle 0 runs every state and keeps
        its files in warmup/, which the report doesn't read."""
        self.assertEqual(sorted(os.listdir(os.path.join(self.out, "warmup"))),
                         sorted([f"{k}-ref-{s}-0.json" for k in ("idle", "panes")
                                 for s in ("panes-off", "assist-on", "sendspin-on", "wall-base-on", "time-zone-on", "diagnostics-on")]
                                + ["thermal.tsv"]))
        self.assertFalse([f for f in os.listdir(self.out) if f.endswith("-0.json")])
        with open(os.path.join(self.out, "thermal.tsv")) as f:
            self.assertFalse([l for l in f if l.split("\t")[0].endswith("-0")])         # its heat rows stay in warmup/
        with open(os.path.join(self.out, "report.json")) as f:
            ram = json.load(f)["ram"]
        self.assertEqual({(p["samples_on"], p["samples_off"]) for p in ram["panes"]}, {(2, 2)})

    def test_the_report_gives_each_panes_share(self):
        with open(os.path.join(self.out, "report.json")) as f:
            ram = json.load(f)["ram"]
        panes = {p["id"]: p for p in ram["panes"]}
        self.assertEqual(set(panes), {"assist", "sendspin", "wall-base", "time-zone", "diagnostics"})
        self.assertEqual([panes[k]["pss_kb"] for k in ("assist", "sendspin", "wall-base", "time-zone", "diagnostics")],
                         [30000, 10000, 3000, 1000, 2000])
        self.assertTrue(panes["wall-base"]["verified"])                   # checked against the kiosk's `Pane wall-base on` line
        self.assertEqual(panes["assist"]["by_role_pss_kb"]["main"], 30000)
        self.assertEqual((panes["assist"]["samples_on"], panes["assist"]["samples_off"]), (2, 2))
        self.assertEqual(panes["assist"]["pss_tolerance_kb"], 0)
        self.assertTrue(panes["assist"]["pss_measurable"])
        self.assertEqual(panes["assist"]["method"], "on-alone")
        self.assertTrue(panes["assist"]["verified"])                      # every sample ran what its label says
        self.assertNotIn("off_by", panes["assist"])
        with open(os.path.join(self.out, "panes-ref-assist-on-1.json")) as f:
            self.assertEqual(json.load(f)["state"], {"voice": True, "sendspin": False, "mic": True,
                                                     "pane:wall-base": False, "pane:time-zone": False, "pane:diagnostics": False})
        # Two runs: a share, but no budget verdict (that needs three samples a side).
        self.assertEqual(ram["pane_budget"]["assist"], {"value_kb": 30000, "budget_kb": 49152, "tolerance_kb": 0,
                                                        "measurable": False, "ok": None})
        self.assertEqual({p["id"] for p in ram["panes_not_switched"]}, {"radio", "timers", "bluetooth-proxy", "notifications", "camera", "video"})
        self.assertIsNone(ram["reference_idle"])          # no graded runs here


class PaneRamRuns(unittest.TestCase):
    """--pane-ram runs of their own: what goes back, and what is refused (#68). Apart from PaneRam,
    whose tests share one run, so parallel.py runs each of these on its own."""

    def test_a_pane_setting_it_cant_put_back_is_refused_before_the_device_is_touched(self):
        tmp = tempfile.mkdtemp()
        env, state = fake_env(tmp)
        for spec in ("assist=on", "assist=yes,sendspin=on,mic=on", "radio=on,assist=on,sendspin=on,mic=on", "assist=on,sendspin=on"):
            with self.subTest(spec):
                p = subprocess.run([RUN, "--frame", "aqara-s1-plus", "--out", os.path.join(tmp, "out"), "--skip-synthetic",
                                    "--skip-reference", "--skip-real-use", "--pane-ram", spec],
                                   env=env, capture_output=True, text=True, timeout=60)
                self.assertEqual(p.returncode, 2, p.stderr)
                self.assertIn("--pane-ram", p.stderr)
                self.assertFalse(os.path.exists(os.path.join(state, "intents.json")))

    def test_a_tested_frame_switches_its_base_frames_panes(self):
        """#23: the Pixel Tablet's --pane-ram asks for Glassworks for generic Android's panes (its frame.json `base`)."""
        tmp = tempfile.mkdtemp()
        env, state = fake_env(tmp)
        p = subprocess.run([RUN, "--frame", "google-pixel-tablet", "--out", os.path.join(tmp, "out"), "--skip-synthetic",
                            "--skip-reference", "--skip-real-use", "--pane-ram", "assist=on"],
                           env=env, capture_output=True, text=True, timeout=60)
        self.assertEqual(p.returncode, 2, p.stderr)
        self.assertIn("--pane-ram needs the setting now of: assist, camera, diagnostics, mic, sendspin", p.stderr)
        self.assertFalse(os.path.exists(os.path.join(state, "intents.json")))

    def test_a_run_that_stops_partway_puts_the_panes_and_the_dashboard_back(self):
        tmp = tempfile.mkdtemp()
        env, state = fake_env(tmp, FAKE_IDLE_FAILS="1")
        p = subprocess.run([RUN, "--frame", "aqara-s1-plus", "--runs", "1", "--out", os.path.join(tmp, "out"), "--port", port(93),
                            "--skip-synthetic", "--skip-reference", "--skip-real-use",
                            "--pane-ram", "assist=off,sendspin=on,mic=on,wall-base=on,time-zone=on,diagnostics=on"],
                           env=env, capture_output=True, text=True, timeout=120)
        self.assertNotEqual(p.returncode, 0)                       # the first idle sample failed
        with open(os.path.join(state, "intents.json")) as f:
            intents = json.load(f)
        self.assertEqual(len(intents), 4)                          # all off (two intents), then the exit trap's two
        self.assertEqual(intents[-2:], [{"mic_muted": "false", "sendspin_enabled": "true", "wall_base_enabled": "true",
                                         "time_zone_enabled": "true", "diagnostics_enabled": "true"},
                                        {"voice_enabled": "false", "restart": "true"}])
        with open(os.path.join(state, "test_dashes_set.json")) as f:
            self.assertEqual(json.load(f)[-1], "")
        self.assertFalse(os.path.exists(os.path.join(state, "saved_url.json")))

    def test_a_kiosk_that_loses_voice_enabled_is_measured_by_its_mute_and_says_so(self):
        """The S1 app 0.4.3 saves voice_enabled asynchronously and exits to restart: the write is lost
        (s1v7). Assist is then off by its microphone mute, which stops the wake word: its running
        cost, labelled as such; the runner tries voice_enabled twice and goes on."""
        tmp = tempfile.mkdtemp()
        env, state = fake_env(tmp, FAKE_VOICE_LOST="1")
        with open(os.path.join(state, "settings.json"), "w") as f:
            json.dump({"voice_enabled": "true"}, f)                # on, as on the panel in s1v7
        out = os.path.join(tmp, "out")
        p = subprocess.run([RUN, "--frame", "aqara-s1-plus", "--runs", "1", "--out", out, "--port", port(99),
                            "--skip-synthetic", "--skip-reference", "--skip-real-use",
                            "--pane-ram", "assist=on,sendspin=on,mic=on,wall-base=on,time-zone=on,diagnostics=on"],
                           env=env, capture_output=True, text=True, timeout=300)
        self.assertEqual(p.returncode, 0, p.stderr[-2000:])
        with open(os.path.join(out, "panes-ref-panes-off-1.json")) as f:
            off = json.load(f)
        self.assertEqual((off["ok"], off["voice_applied"], off["attempts"]), (True, False, 2))
        self.assertEqual(off["state"], {"voice": True, "sendspin": False, "mic": False,
                                        "pane:wall-base": False, "pane:time-zone": False, "pane:diagnostics": False})
        with open(os.path.join(out, "report.json")) as f:
            panes = {x["id"]: x for x in json.load(f)["ram"]["panes"]}
        self.assertEqual(panes["assist"]["off_by"], "mute")
        self.assertEqual(panes["assist"]["pss_kb"], 30000)
        self.assertIn("voice_enabled didn't take", p.stderr)

    def test_a_refused_restore_url_fails_even_when_the_panes_match(self):
        """The last sample (Sendspin on by itself) already has the panes to put back, so only the
        test dashboard intent's answer can tell that the kiosk is still on the fake: am exits 0 either way."""
        tmp = tempfile.mkdtemp()
        env, state = fake_env(tmp, FAKE_RESTORE_FAILS="1")
        p = subprocess.run([RUN, "--frame", "aqara-s1-plus", "--runs", "1", "--out", os.path.join(tmp, "out"), "--port", port(85),
                            "--skip-synthetic", "--skip-reference", "--skip-real-use",
                            "--pane-ram", "assist=off,sendspin=on,mic=off,wall-base=on,time-zone=on,diagnostics=on"],
                           env=env, capture_output=True, text=True, timeout=300)
        self.assertEqual(p.returncode, 3, p.stderr[-2000:])
        self.assertIn("COULD NOT put the panes back", p.stderr)
        self.assertIn('"url_taken": false', p.stderr)
        with open(os.path.join(state, "hold_log.json")) as f:
            said = [m for _, m in json.load(f)]
        # The refused clear left it on; the hold's end at exit ended it, as on a kiosk.
        self.assertEqual(said[-2:], ["test hold off (ended)", "test dashboard off (ended)"])

    def test_a_refused_sample_dashboard_takes_no_sample(self):
        """The verifier's note 15: when the kiosk refuses the reference dashboard's intent, the panes
        may still match, but the idle sample wouldn't be on that dashboard. No sample is taken."""
        tmp = tempfile.mkdtemp()
        env, state = fake_env(tmp, FAKE_REF_URL_FAILS="1")
        out = os.path.join(tmp, "out")
        p = subprocess.run([RUN, "--frame", "aqara-s1-plus", "--runs", "1", "--out", out, "--port", port(83),
                            "--skip-synthetic", "--skip-reference", "--skip-real-use",
                            "--pane-ram", "assist=on,sendspin=on,mic=on,wall-base=on,time-zone=on,diagnostics=on"],
                           env=env, capture_output=True, text=True, timeout=300)
        self.assertEqual(p.returncode, 0, p.stderr[-2000:])                 # the restore isn't refused
        self.assertIn("no sample taken", p.stderr)
        self.assertEqual([f for f in os.listdir(out) if f.startswith("idle-ref-")], [])
        with open(os.path.join(out, "panes-ref-panes-off-1.json")) as f:
            self.assertFalse(json.load(f)["url_taken"])


FAKE_PKG = "sh.edm.s1kiosk"     # fake_adb's kiosk


def vitro_run(tmp, *extra, **env_extra):
    """run.sh against the fake panel drawing with Vitro (FAKE_VITRO: the kiosk's setting at the start)."""
    env, state = fake_env(tmp, FAKE_HA_URL=f"http://127.0.0.1:{port(97)}", GW_PERF_COLD_SETTLE="0", GW_PERF_RUN_GAP="0",
                          GW_PERF_BETWEEN_QUIET="0.5", **env_extra)
    out = os.path.join(tmp, "out")
    proc = subprocess.run([RUN, "--frame", "test-frame", "--runs", "1", "--out", out, "--port", port(97), "--taps", "2",
                           *extra], env=env, capture_output=True, text=True, timeout=300)
    with open(os.path.join(state, "commands.log")) as f:
        commands = f.read().splitlines()
    rep = None
    if proc.returncode == 0:
        with open(os.path.join(out, "report.json")) as f:
            rep = json.load(f)
    return proc, state, out, commands, rep


class SwipePolicy(unittest.TestCase):
    def run_engine(self, engine, **extra):
        return vitro_run(tempfile.mkdtemp(), "--engine", engine, "--skip-synthetic", "--skip-real-use",
                         FAKE_VITRO="true" if engine == "vitro" else "false", FAKE_VITRO_CAMERAS="web_rtc", **extra)

    def test_pre_beta_two_is_rejected_before_holding_or_restarting_either_engine(self):
        for engine in ("web", "vitro"):
            with self.subTest(engine=engine):
                proc, _, _, commands, _ = self.run_engine(engine, FAKE_VERSION_CODE="10251")
                self.assertEqual(proc.returncode, 2)
                self.assertEqual(proc.stderr.strip(), "Update Glassworks to 1.3.0 or newer, then run Clarity again. This version is too old for it.")
                self.assertFalse(any("am start" in c or "force-stop" in c or "compile" in c for c in commands))

    def test_missing_version_gives_a_recovery_step(self):
        proc, _, _, commands, _ = self.run_engine("web", FAKE_VERSION_CODE="unknown")
        self.assertEqual(proc.returncode, 2)
        self.assertIn("Check that Glassworks is installed and the panel is connected", proc.stderr)
        self.assertFalse(any("am start" in c for c in commands))

    def test_unchecked_vitro_stops_at_the_first_swipe_and_restores_everything(self):
        legacy = {"t": "swipe-ready", "n": 0, "x": 720, "y1": 612, "y2": 108, "ms": 300}
        proc, state, out, commands, _ = vitro_run(
            tempfile.mkdtemp(), "--engine", "vitro", "--runs", "3", "--skip-synthetic", "--skip-real-use",
            "--sf-poll", "0", FAKE_VITRO="false", FAKE_VERSION_CODE="10252", FAKE_BAD_SWIPE=json.dumps(legacy))
        self.assertEqual(proc.returncode, 2, proc.stderr[-1200:])
        self.assertEqual(proc.stderr.count("Update Glassworks to 1.3.0 or newer, then run Clarity again. This version is too old for it."), 1)
        # A new fake logcat reader can observe the same pending nonce again. Count
        # actual /clarity/open commands at the fixture, independent of how often it was read.
        with open(os.path.join(out, "fakeha.jsonl")) as f:
            opens = [r["open"]["view"] for r in map(json.loads, f) if "open" in r]
        self.assertEqual(opens, ["light"])
        self.assertFalse(any("input swipe" in c for c in commands))
        self.assertTrue(os.path.isfile(os.path.join(out, "refstart-1.json")))
        self.assertFalse(os.path.exists(os.path.join(out, "refstart-2.json")))
        with open(os.path.join(state, "test_dashes_set.json")) as f:
            self.assertEqual(json.load(f)[-1], "")
        with open(os.path.join(state, "settings.json")) as f:
            self.assertEqual(json.load(f)["vitro"], "false")
        self.assertTrue(any("--ez test_hold false" in c for c in commands))

    def test_mixed_swipes_cost_the_view_without_a_retry(self):
        self.check_policy("mixed", 1, 1)

    def test_a_clean_replacement_completes_the_sample(self):
        self.check_policy("first", 2, 1)

    def test_a_second_invalid_attempt_never_gets_a_letter(self):
        self.check_policy("always", 2, 0)

    def check_policy(self, mode, attempted, valid):
        for engine in ("web", "vitro"):
            with self.subTest(engine=engine):
                proc, _, out, _, rep = self.run_engine(engine, FAKE_SWIPE_FAILURE=mode, FAKE_VERSION_CODE="10252")
                self.assertEqual(proc.returncode, 0, proc.stderr[-1200:])
                ref = rep["graded"]["reference"]
                self.assertEqual((rep["runs_attempted"], ref["graded_runs"]), (attempted, valid))
                self.assertEqual(len([f for f in os.listdir(out) if f.startswith("refstart-")]), attempted)
                self.assertEqual(len(ref["errors"]), attempted - valid)
                self.assertEqual(bool(rep["grade"]["grade"]), bool(valid))
                if mode == "mixed":
                    self.assertEqual(ref["tiers"]["light"]["scroll_level"], grade.BELOW)
                else:
                    self.assertEqual(ref["per_run"][0]["order"], ref["per_run"][1]["order"])
                    self.assertIn("no movement", ref["errors"][0])


class Vitro(unittest.TestCase):
    """docs/perf.md, "Vitro": --engine vitro on a kiosk with Vitro off switches Settings → Labs → Vitro on for the run,
    grades the native harness's lines (VitroClarity) as it grades the web harness's, reads the frames off the app's
    window, and puts the setting back on exit. The cameras can't be measured the same way, so they're missing, under
    the rules for any missing measurement: here (every other task premium) that leaves the letter open, provisional."""

    @classmethod
    def setUpClass(cls):
        cls.tmp = tempfile.mkdtemp()
        cls.proc, cls.state, cls.out, cls.commands, cls.rep = vitro_run(cls.tmp, "--engine", "vitro", FAKE_VITRO="false")

    def test_run_succeeds(self):
        self.assertEqual(self.proc.returncode, 0, self.proc.stderr[-3000:])

    def test_the_setting_goes_on_for_the_run_and_back_after(self):
        with open(os.path.join(self.state, "intents.json")) as f:
            vitro = [i["vitro"] for i in json.load(f) if "vitro" in i]
        self.assertEqual(vitro, ["true", "false"])
        with open(os.path.join(self.state, "settings.json")) as f:
            self.assertEqual(json.load(f)["vitro"], "false")
        # Back last but for the hold: after the test dashboard ended, before the hold did.
        i = max(k for k, c in enumerate(self.commands) if "--ez vitro false" in c)
        self.assertLess(max(k for k, c in enumerate(self.commands) if "test_dashboard ''" in c), i)
        self.assertLess(i, max(k for k, c in enumerate(self.commands) if "--ez test_hold false" in c))

    def test_vitros_build_split_is_kept_on_each_view(self):
        with open(os.path.join(self.out, "refstart-1.json")) as f:
            heavy = json.load(f)["tiers"]["heavy"]
        self.assertEqual(heavy["vitro_build"]["chunks"], 14)
        self.assertTrue(heavy["done"])                       # not the view's last word
        self.assertEqual(self.rep["detail"]["open_split"]["heavy"]["vitro"]["cards_ms"]["entities"], 420.0)
        self.assertEqual(self.rep["detail"]["vitro_waits"][0]["views"]["heavy"][-1]["live"], 3)
        self.assertIn("GPU GC NanoUltra", report.markdown(self.rep))

    def test_it_is_recorded_as_vitro(self):
        self.assertEqual(self.rep["frame"]["device"]["engine"], "vitro")
        self.assertEqual(self.rep["graded"]["reference"]["engine_uris"], ["vitro"])
        with open(os.path.join(self.out, "report.md")) as f:
            self.assertIn("measured on Vitro", f.read())

    def test_the_frames_are_the_windows(self):
        reads = [c for c in self.commands if "--latency" in c]
        self.assertTrue(any(f"'{FAKE_PKG}/{FAKE_PKG}.MainActivity#0'" in c for c in reads))
        # The SurfaceView only for the check page (GeckoView's fallback, sfcheck).
        sfcheck_at = max(k for k, c in enumerate(self.commands) if "sfcheck.html" in c)
        self.assertFalse(any("--latency 'SurfaceView" in c for c in self.commands[sfcheck_at + 30:]))

    def test_every_task_but_the_cameras_is_graded(self):
        ref = self.rep["graded"]["reference"]
        self.assertEqual(ref["errors"], [])
        self.assertGreater(ref["start_ms"]["median"], 0)
        self.assertEqual(ref["restart_to"], "usable")
        for t in ("light", "typical-nocam", "typical", "heavy"):
            s_ = ref["tiers"][t]
            for k in ("load_ms", "inp_ms", "blocking_ms"):
                self.assertIsNotNone(s_[k], (t, k))
            self.assertEqual(s_["updates_level"], "premium", t)
            self.assertEqual(s_["scroll_sources"], ["surfaceflinger"], t)
            self.assertEqual(len(s_["dialog_runs"]), 1, t)
        g = self.rep["grade"]
        self.assertEqual(sorted(g["missing"]), ["heavy.camera", "typical.camera"])
        # Every other task premium: the cameras alone decide between A+ and C (typical without a camera is premium).
        self.assertTrue(g["provisional"])
        self.assertIn("typical, heavy: cameras not measured on Vitro (this build's cameras don't report to Clarity: it "
                      "plays them over MJPEG, and the reference views' cameras are WebRTC)", g["provisional_reasons"])

    def test_no_web_page_parts(self):
        outs = os.listdir(self.out)
        self.assertFalse([f for f in outs if f.startswith(("synthetic-", "coldstart-"))], outs)
        self.assertIn("Vitro: skipping the animation test page", self.proc.stderr)

    def test_the_summary_says_vitro_and_is_published_only_as_vitros(self):
        """docs/perf.md, "Published results": a frame's results sit in one folder per engine. A Vitro summary goes to
        clarity/vitro/clarity.json, never to the top-level clarity.json (the web engine's copy) or web/'s."""
        s_ = summary.measurements(self.rep)
        self.assertEqual(s_["engine"], "vitro")
        clarity = os.path.join("frames", "aqara-s1-plus", "clarity")
        with self.assertRaisesRegex(summary.Refused, "not the web engine's.*clarity/vitro/clarity.json"):
            summary.check_publishable(s_, os.path.join(clarity, "clarity.json"))
        with self.assertRaisesRegex(summary.Refused, "web/clarity.json is the web engine's.*vitro/clarity.json"):
            summary.check_publishable(s_, os.path.join(clarity, "web", "clarity.json"))
        summary.check_publishable(s_, os.path.join(clarity, "vitro", "clarity.json"))      # its engine's folder
        summary.check_publishable(s_, os.path.join(self.tmp, "vitro-summary.json"))        # elsewhere: written
        web = {k: v for k, v in s_.items() if k != "engine"}
        summary.check_publishable(web, os.path.join(clarity, "clarity.json"))
        summary.check_publishable(web, os.path.join(clarity, "web", "clarity.json"))
        summary.check_publishable(dict(s_, engine="web"), "clarity.json")
        with self.assertRaisesRegex(summary.Refused, "vitro/clarity.json is the vitro engine's"):
            summary.check_publishable(web, os.path.join(clarity, "vitro", "clarity.json"))

    def test_given_a_frames_clarity_folder_the_summary_goes_to_its_engines_folder(self):
        folder = os.path.join(self.tmp, "frames", "x", "clarity")
        os.makedirs(folder, exist_ok=True)
        with open(os.path.join(self.tmp, "vitro-report.json"), "w") as f:
            json.dump(self.rep, f)
        p = subprocess.run([sys.executable, os.path.join(os.path.dirname(HERE), "summary.py"), os.path.join(self.tmp, "vitro-report.json"), folder,
                            "--allow-provisional"], capture_output=True, text=True, timeout=60)
        self.assertEqual(p.returncode, 0, p.stderr)
        written = os.path.join(folder, "vitro", "clarity.json")
        self.assertIn(written, p.stdout)
        with open(written) as f:
            self.assertEqual(json.load(f)["engine"], "vitro")
        self.assertFalse(os.path.exists(os.path.join(folder, "clarity.json")))
        # An engine's own folder: its clarity.json.
        self.assertEqual(summary.out_path({"engine": "vitro"}, os.path.join(folder, "vitro")), written)
        self.assertEqual(summary.out_path({}, os.path.join(folder, "nope.json")), os.path.join(folder, "nope.json"))
        # Any other folder (a run's, perf-s1/) is refused, not filled with a web/ or vitro/ folder.
        run = os.path.join(self.tmp, "perf-s1")
        os.makedirs(run, exist_ok=True)
        with self.assertRaisesRegex(summary.Refused, "not a frame's clarity folder"):
            summary.out_path({}, run)
        p = subprocess.run([sys.executable, os.path.join(os.path.dirname(HERE), "summary.py"), os.path.join(self.tmp, "vitro-report.json"), run,
                            "--allow-provisional"], capture_output=True, text=True, timeout=60)
        self.assertNotEqual(p.returncode, 0)
        self.assertIn("summary not written", p.stderr)
        self.assertEqual(os.listdir(run), [])


class VitroCameras(unittest.TestCase):
    """docs/perf.md, "Vitro": a build whose cameras report to Clarity (ClarityCameras) logs the camera line the web
    harness logs, from each stream's own pictures, and the camera task is graded as on the web engine: with every task
    measured the letter is firm, not provisional. Which kind each camera played is recorded and said."""

    @classmethod
    def setUpClass(cls):
        cls.tmp = tempfile.mkdtemp()
        cls.proc, cls.state, cls.out, cls.commands, cls.rep = vitro_run(
            cls.tmp, "--engine", "vitro", "--skip-synthetic", "--skip-real-use", FAKE_VITRO="false",
            FAKE_VITRO_CAMERAS="web_rtc")

    def test_run_succeeds(self):
        self.assertEqual(self.proc.returncode, 0, self.proc.stderr[-3000:])

    def test_the_cameras_are_graded_and_the_grade_is_firm(self):
        g = self.rep["grade"]
        self.assertEqual(g["missing"], [])
        self.assertFalse(g["provisional"], g.get("provisional_reasons"))
        for t in ("typical", "heavy"):
            s_ = self.rep["graded"]["reference"]["tiers"][t]
            self.assertEqual(s_["camera_level"], "good", t)
            (run,) = s_["camera_runs"]
            self.assertEqual(run["path"], "web_rtc")
            self.assertEqual(run["first_frame_ms"], 640.0)
            self.assertEqual(run["uncovered_ms"], 0.0)
            self.assertNotIn("stalls_reported", run)

    def test_the_transport_is_recorded_and_said(self):
        tiers = self.rep["graded"]["reference"]["tiers"]
        self.assertEqual(tiers["typical"]["camera_runs"][0]["transports"], ["web_rtc"])
        self.assertEqual(tiers["heavy"]["camera_runs"][0]["transports"], ["web_rtc"] * 4)
        self.assertEqual(tiers["heavy"]["camera_runs"][0]["detail"][0]["gaps_source"], "vitro-frames (freeze rule)")
        # The HLS copies play HLS, detail as on the web engine.
        self.assertEqual(tiers["typical"]["camera_fallback"]["runs"][0]["transports"], ["hls"])
        with open(os.path.join(self.out, "report.md")) as f:
            md = f.read()
        self.assertIn("typical cameras on Vitro: over WebRTC, 1 of 1 camera in 1 run.", md)
        self.assertIn("heavy cameras on Vitro: over WebRTC, 4 of 4 cameras in 1 run.", md)
        self.assertNotIn("fell back", md)


class VitroCamerasFellBack(unittest.TestCase):
    """A Vitro run whose cameras fell back to MJPEG (WebRTC never played): measured, as on the web engine a camera that
    doesn't play over WebRTC is, so the camera task fails, and the report says plainly that they fell back."""

    def test_the_fallback_fails_the_cameras_and_says_so(self):
        tmp = tempfile.mkdtemp()
        proc, state, out, commands, rep = vitro_run(tmp, "--engine", "vitro", "--skip-synthetic", "--skip-real-use",
                                                    FAKE_VITRO="false", FAKE_VITRO_CAMERAS="mjpeg")
        self.assertEqual(proc.returncode, 0, proc.stderr[-3000:])
        g = rep["grade"]
        self.assertEqual(g["missing"], [])
        self.assertFalse(g["provisional"], g.get("provisional_reasons"))
        tiers = rep["graded"]["reference"]["tiers"]
        for t in ("typical", "heavy"):
            self.assertEqual(tiers[t]["camera_level"], "slow", t)
            self.assertEqual(tiers[t]["camera_runs"][0]["fell_back"], ["mjpeg"])
        # Typical without a camera is premium; with one, the fallback holds it at C.
        self.assertEqual(g["grade"], "C")
        with open(os.path.join(out, "report.md")) as f:
            md = f.read()
        self.assertIn("typical cameras on Vitro: over WebRTC, 0 of 1 camera in 1 run; **fell back to MJPEG, 1 of 1 camera "
                      "in 1 run**, graded on WebRTC as on the web engine (web_rtc: no answer to the offer).", md)
        self.assertIn("a camera fell back to MJPEG on Vitro (it never played over WebRTC)", md)


class VitroAlreadyOn(unittest.TestCase):
    """A kiosk already on Vitro, with no --engine: the run grades Vitro (the engine the kiosk said with the hold) and
    changes no setting."""

    def test_it_grades_vitro_and_switches_nothing(self):
        tmp = tempfile.mkdtemp()
        proc, state, out, commands, rep = vitro_run(tmp, "--skip-synthetic", "--skip-real-use", FAKE_VITRO="true")
        self.assertEqual(proc.returncode, 0, proc.stderr[-3000:])
        self.assertFalse([c for c in commands if "--ez vitro" in c])
        self.assertEqual(rep["frame"]["device"]["engine"], "vitro")


class VitroSwitchFails(unittest.TestCase):
    """The kiosk saves vitro=true but never says it runs Vitro (FAKE_VITRO_STUCK): the run stops, and the setting is put
    back all the same, from what the hold said before anything was sent."""

    def test_the_setting_goes_back_after_a_failed_switch(self):
        tmp = tempfile.mkdtemp()
        proc, state, out, commands, rep = vitro_run(tmp, "--engine", "vitro", "--skip-synthetic", "--skip-real-use",
                                                    FAKE_VITRO="false", FAKE_VITRO_STUCK="1")
        self.assertEqual(proc.returncode, 2, proc.stderr[-3000:])
        self.assertIn("didn't switch to vitro", proc.stderr)
        with open(os.path.join(state, "intents.json")) as f:
            self.assertEqual([i["vitro"] for i in json.load(f) if "vitro" in i], ["true", "false"])
        with open(os.path.join(state, "settings.json")) as f:
            self.assertEqual(json.load(f)["vitro"], "false")


class VitroRestoreFails(unittest.TestCase):
    """The setting can't be put back after the run (FAKE_VITRO_NO_RESTORE): the run says how to, and fails (exit 3), as
    when the dashboard can't be put back."""

    def test_a_setting_left_changed_fails_the_run(self):
        tmp = tempfile.mkdtemp()
        proc, state, out, commands, rep = vitro_run(tmp, "--engine", "vitro", "--skip-synthetic", "--skip-real-use",
                                                    "--skip-reference", FAKE_VITRO="false", FAKE_VITRO_NO_RESTORE="1")
        self.assertEqual(proc.returncode, 3, proc.stderr[-3000:])
        self.assertIn("COULD NOT put Vitro back in 3 tries, the last one: the kiosk didn't switch to web "
                      "(it says Vitro 0.0.1 (experimental), Vitro setting on)", proc.stderr)
        self.assertIn("send it yourself: adb shell am start -n sh.edm.s1kiosk/.MainActivity --ez vitro false", proc.stderr)
        with open(os.path.join(state, "intents.json")) as f:
            self.assertEqual([i["vitro"] for i in json.load(f) if "vitro" in i], ["true"] + ["false"] * 3)


class VitroRestoreTakesTwoTries(unittest.TestCase):
    """#1062, the S1: on exit the app didn't answer, or didn't switch, the first time. It does the second time, so the run
    puts the setting back itself and ends with 0."""

    def goes_back(self, first_try, **env):
        tmp = tempfile.mkdtemp()
        proc, state, out, commands, rep = vitro_run(tmp, "--engine", "vitro", "--skip-synthetic", "--skip-real-use",
                                                    "--skip-reference", FAKE_VITRO="false", **env)
        self.assertEqual(proc.returncode, 0, proc.stderr[-3000:])
        self.assertIn(f"Vitro isn't back yet (1/3): {first_try}", proc.stderr)
        self.assertNotIn("COULD NOT", proc.stderr)
        with open(os.path.join(state, "settings.json")) as f:
            self.assertEqual(json.load(f)["vitro"], "false")

    def test_an_app_that_answers_late(self):
        self.goes_back("sh.edm.s1kiosk didn't say within 20 s which engine draws its page", FAKE_VITRO_SILENT="1")

    def test_an_app_that_switches_late(self):
        self.goes_back("the kiosk didn't switch to web (it says Vitro 0.0.1 (experimental), Vitro setting on)", FAKE_VITRO_LATE="1")

    def test_profile_sh_tries_again_too(self):
        tmp = tempfile.mkdtemp()
        p, out, commands = profile_sh(tmp, "--engine", "vitro", FAKE_VITRO="false", FAKE_VITRO_LATE="1")
        self.assertEqual(p.returncode, 0, p.stderr[-3000:])
        self.assertIn("Vitro isn't back yet (1/3): the kiosk didn't switch to web", p.stderr)
        self.assertEqual(len([c for c in commands if "--ez vitro false" in c]), 2)


class TestDashboardLost(unittest.TestCase):
    """#1609: in graded run 1's restart the app loses the test hold and the test dashboard (a crash loop), and it doesn't
    take them before run 2 either. Run 3 is shown the test dashboard again and measured, and the report says all of it."""

    def test_the_next_runs_go_on(self):
        tmp = tempfile.mkdtemp()
        env, state = fake_env(tmp, FAKE_HA_URL=f"http://127.0.0.1:{port(97)}", GW_PERF_COLD_SETTLE="0", GW_PERF_RUN_GAP="0",
                              GW_PERF_BETWEEN_QUIET="0.3", FAKE_HOLD_LOST="1", FAKE_HOLD_LOST_REFUSES="1")
        out = os.path.join(tmp, "out")
        p = subprocess.run([RUN, "--frame", "test-frame", "--runs", "3", "--out", out, "--port", port(97), "--taps", "0",
                            "--skip-synthetic", "--skip-real-use"], env=env, capture_output=True, text=True, timeout=300)
        self.assertEqual(p.returncode, 0, p.stderr[-3000:])

        def restarted(k):
            """Run k came back to the reference dashboard: on its own one, the panel never says it is usable."""
            with open(os.path.join(out, f"refstart-{k}.json")) as f:
                return json.load(f).get("restart_page") is not None
        self.assertFalse(restarted(1))
        self.assertIn("graded run 2 failed: the app didn't take the test dashboard again before it", p.stderr)
        self.assertFalse(os.path.exists(os.path.join(out, "refstart-2.json")))
        self.assertTrue(restarted(3))
        with open(os.path.join(out, "report.json")) as f:
            rep = json.load(f)
        self.assertEqual(rep["test_dashboard"], {"again": [3], "refused": [2]})
        self.assertTrue(rep["grade"]["provisional"])
        with open(os.path.join(out, "report.md")) as f:
            md = f.read()
        self.assertIn("**The app lost the test dashboard** before graded run 3, so it crashed or was restarted", md)
        self.assertIn("**The app didn't take the test dashboard again** before graded run 2: not measured", md)
        self.assertIn("1 of 3 graded runs failed or are missing", md)

        # The folder grades again from its raw files: the run left out is written down, not lost.
        def regrade():
            return subprocess.run([sys.executable, os.path.join(os.path.dirname(HERE), "regrade.py"), out, "--allow-provisional",
                                   "--dry-run"], capture_output=True, text=True, timeout=60)
        again = regrade()
        self.assertEqual(again.returncode, 0, again.stderr)
        journal = os.path.join(out, "testdash.jsonl")
        with open(journal) as f:
            lines = f.readlines()
        self.assertEqual(len(lines), 2)
        with open(journal, "w") as f:
            f.write(lines[0])                       # run 2's: run 3's is gone, which only the stored report still says
        self.assertIn("some of testdash.jsonl", regrade().stderr)
        with open(journal, "w") as f:
            f.write(lines[1])
        self.assertIn("some are missing", regrade().stderr)


class EngineNotSaid(unittest.TestCase):
    """A kiosk that doesn't say its engine: --engine vitro is refused before anything changes; without --engine the run
    is the web engine's, as before."""

    def test_vitro_is_refused(self):
        tmp = tempfile.mkdtemp()
        proc, state, out, commands, rep = vitro_run(tmp, "--engine", "vitro", "--skip-synthetic", "--skip-real-use",
                                                    FAKE_NO_ENGINE_LINE="1")
        self.assertEqual(proc.returncode, 2, proc.stderr[-3000:])
        self.assertIn("didn't switch to vitro", proc.stderr)
        self.assertFalse([c for c in commands if "--ez vitro" in c])


if __name__ == "__main__":
    unittest.main()
