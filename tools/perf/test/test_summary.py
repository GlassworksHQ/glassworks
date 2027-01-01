"""python3 -m unittest discover -s tools/perf/test

The summary (tools/perf/summary.py) holds measurements only; the letter is derived from it and
rubric.json. These tests build fixture reports, export their summaries, and check that grade.py and
grade.ts give each one the report's own grade. They also check that each frame's published
clarity.json is exactly what summary.py writes from the report.json beside it (#115)."""
import difflib
import glob
import json
import os
import re
import shutil
import subprocess
import sys
import tempfile
import unittest

HERE = os.path.dirname(os.path.abspath(__file__))
REPO = os.path.dirname(os.path.dirname(os.path.dirname(HERE)))
sys.path.insert(0, os.path.dirname(HERE))
sys.path.insert(0, HERE)
import grade as G  # noqa: E402
import report as R  # noqa: E402
import summary as S  # noqa: E402
import test_report as T  # noqa: E402

SUMMARY_KEYS = {"schema", "test", "clarity", "protocol_version", "report_schema", "measured_on", "frame", "app_version", "viewport",
                "runs", "pages", "restart_ms", "gaps", "not_comparable", "report", "complete", "ram", "apk", "notes",
                "webrtc_transport"}
PAGE_KEYS = {"inp_ms", "open_ms", "blocking_ms", "usable_ms", "scroll", "updates", "camera", "runs", "timed_out_runs",
             "dialog"}   # Clarity v3 (#211): the more-info dialogs, in a report that has them
GRADE_KEYS = ("grade", "meaning", "levels", "bands", "capped_by_start", "missing", "provisional", "start")
OPTIONAL_GRADE_KEYS = ("not_applicable",      # rubric 2: only on a frame without touch
                       "missing_settled_by")  # only when something missing can't change the letter


def fixture(variant):
    """A finished report.json for one variant of test_report's fixture runs."""
    b = T.Build()
    b.setUp()
    with open(os.path.join(b.dir, "device.json")) as f:
        # Rubric 2: a frame without touch (the Mirror) says so in device.json, from its frame data.
        touch = {"touch": False} if variant == "no-touch" else {}
        b.write("device.json", dict(json.load(f), measured_on="2026-11-20", **touch))
    for k in (1, 2, 3):
        run = T.refstart(k, [120, 180, 150][k - 1])
        if variant == "A":
            run = T.refstart(k, 100, heavy_missed=0)
        elif variant == "E":           # smoke5's shape
            run["tiers"]["light"]["swipes"] = [T.swipe(30.0, i, T.late(60, 45, 66.67)) for i in range(3)]
            run["tiers"]["typical"]["swipes"] = [T.swipe(40.0, i, T.late(60, 45, 66.67)) for i in range(3)]
            run["tiers"]["typical-nocam"]["swipes"] = [T.swipe(70.0, i, T.late(60, 45, 66.67)) for i in range(3)]
            run["tiers"]["light"]["page"]["usable"]["first_screen_cards"] = 5     # light's open not measured
        elif variant == "mixed-scroll":
            run["tiers"]["light"]["swipes"][0].update(scrolled_px=0, hit_edge=False)
        elif variant == "capped":
            run["proc_mono"], run["engine_mono"] = 20.0, 26.0
        elif variant == "zoom":
            for t in run["tiers"].values():
                t["page"]["dpr"] = 2.25
        elif variant == "premium":
            run = T.refstart(k, 100, heavy_missed=0)
            run["tiers"]["heavy"]["swipes"] = [T.swipe(50.0, i, T.late(60, 6)) for i in range(3)]   # good, not premium
        elif variant in ("no-touch", "no-swipes"):   # rubric 2: no swipes ran (the runner sends none without touch)
            run = T.refstart(k, 100, heavy_missed=0)
            for t in run["tiers"].values():
                t["swipes"] = []
        elif variant == "raf-only":
            run["tiers"]["heavy"]["swipes"] = [T.swipe(50.0, i, T.late(60, 20), sf=False) for i in range(3)]
        elif variant == "pre-v10":      # a report without typical-nocam: C's page is missing, provisional
            del run["tiers"]["typical-nocam"]
        elif variant == "lost-one" and k == 2:    # the panel closed typical's browser page in run 2 (the Mirror)
            run["tiers"]["typical"]["content_gone"] = {"cause": "killed", "low_memory": True, "after_s": 3.0, "after": "warmup"}
        elif variant == "lost-all":     # ... and in every run
            run["tiers"]["typical"]["content_gone"] = {"cause": "killed", "low_memory": True, "after_s": 3.0, "after": "warmup"}
        elif variant == "even":         # two runs: the worse middle band
            if k == 3:
                continue
            if k == 2:
                run["tiers"]["heavy"]["swipes"] = [T.swipe(50.0, i, T.late(60, 40, 50.0)) for i in range(3)]
        b.write(f"refstart-{k}.json", run)
    if variant == "even":
        os.remove(os.path.join(b.dir, "refstart-3.json"))
    if variant == "missing-run":
        b.write("plan.json", {"runs": 4})
    rep = R.build(b.dir)
    shutil.rmtree(b.dir)
    return rep


VARIANTS = ["B", "A", "premium", "E", "capped", "zoom", "raf-only", "even", "missing-run", "pre-v10", "no-touch", "no-swipes",
            "lost-one", "lost-all", "mixed-scroll"]


def ts_grades(summaries):
    node = shutil.which("node")
    if not node:
        if os.environ.get("CI"):
            raise AssertionError("node is needed for the grade.ts parity test")
        raise unittest.SkipTest("node isn't installed (CI has it)")
    p = subprocess.run([node, os.path.join(HERE, "grade_cli.mjs")], input=json.dumps({"summaries": summaries}),
                       capture_output=True, text=True, timeout=60)
    if p.returncode:
        raise AssertionError(p.stderr)
    return json.loads(p.stdout)


class Export(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.reps = {v: fixture(v) for v in VARIANTS}

    def test_the_site_identifies_a_different_head_without_changing_the_letter(self):
        rep = self.reps["B"]
        summaries = [S.summarise(rep)]  # before the runner recorded the layout
        for head in ("standard", "compact"):
            frame = dict(rep["frame"], device=dict(rep["frame"]["device"], head=head))
            result = dict(rep, frame=frame)
            self.assertIn("First screen: " + head, R.markdown(result))
            summaries.append(S.summarise(result))
            self.assertEqual(summaries[-1]["head"], head)
        for grades in (list(map(G.grade_summary, summaries)), ts_grades(summaries)):
            old, normal, small = grades
            self.assertEqual(old, normal)
            self.assertEqual(small, dict(normal, meaning=normal["meaning"] + " (compact first screen, compare timings only with compact)"))

    def test_vitros_camera_numbers_from_two_test_homes_dont_compare(self):
        web, old, new = {}, {"engine": "vitro"}, {"engine": "vitro", "test_home": 2}
        self.assertIn("test home 2 here and test home 1 there", S.homes_differ(new, old))
        for a, b in ((new, new), (old, old), (new, web), (web, dict(web, test_home=2)), (new, None)):
            self.assertIsNone(S.homes_differ(a, b), (a, b))

    def test_replacing_a_vitro_result_from_another_test_home_warns(self):
        d = tempfile.mkdtemp()
        self.addCleanup(shutil.rmtree, d)
        rep = json.loads(json.dumps(self.reps["A"]))
        rep["frame"]["device"]["engine"] = "vitro"
        rp, sp = os.path.join(d, "report.json"), os.path.join(d, "summary.json")

        def export(**home):
            with open(rp, "w") as f:
                json.dump(dict(rep, **home), f)
            p = subprocess.run([sys.executable, os.path.join(os.path.dirname(HERE), "summary.py"), rp, sp], capture_output=True, text=True)
            self.assertEqual(p.returncode, 0, p.stderr)
            return p.stderr
        self.assertEqual(export(), "")
        self.assertIn("don't compare them", export(test_home=2))
        with open(sp) as f:
            self.assertEqual(json.load(f)["test_home"], 2)
        self.assertEqual(export(test_home=2), "")

    def test_round_trips_from_a_fixture_report(self):
        d = tempfile.mkdtemp()
        rp, sp = os.path.join(d, "report.json"), os.path.join(d, "summary.json")
        with open(rp, "w") as f:
            json.dump(self.reps["B"], f)
        p = subprocess.run([sys.executable, os.path.join(os.path.dirname(HERE), "summary.py"), rp, sp,
                            "--report-url", "reports/aqara-s1-plus.json"], capture_output=True, text=True)
        self.assertEqual(p.returncode, 0, p.stderr)
        with open(sp) as f:
            s = json.load(f)
        self.assertEqual(s, S.summarise(self.reps["B"], "reports/aqara-s1-plus.json"))
        self.assertEqual(json.loads(json.dumps(s)), s)
        self.assertEqual(set(s), SUMMARY_KEYS)
        self.assertEqual(s["schema"], "glassworks.perf-summary/3")
        self.assertEqual(s["test"], "Clarity")                     # the name, from rubric.json
        self.assertEqual((s["protocol_version"], s["report_schema"]), (G.PROTOCOL_VERSION, "glassworks.perf/4"))
        self.assertEqual(s["measured_on"], "2026-11-20")
        self.assertEqual(s["frame"], {"id": "test-frame", "name": "test-frame"})
        self.assertEqual(s["app_version"], "0.4.3")
        self.assertEqual(s["viewport"], {"css": [960, 480], "dpr": 1.5, "default_dpr": 1.5})
        self.assertEqual(s["runs"], {"attempted": 3, "graded": 3})
        self.assertEqual(s["restart_ms"], 800)
        self.assertEqual((s["gaps"], s["not_comparable"], s["complete"]), ([], None, True))
        self.assertEqual(s["report"], "reports/aqara-s1-plus.json")
        heavy = s["pages"]["heavy"]
        self.assertEqual(set(heavy), PAGE_KEYS)
        self.assertEqual((heavy["inp_ms"], heavy["open_ms"]), (150, 200))      # rubric 2: open is the first screen drawn
        self.assertEqual((heavy["blocking_ms"], heavy["usable_ms"]), (40, 300))
        self.assertEqual(heavy["camera"]["runs"][0], {"first_frame_ms": 600.0, "shown_pct": 100.0, "max_gap_ms": 70.0, "stall_total_ms": 0.0})
        self.assertEqual(heavy["runs"]["camera"], 3)
        self.assertEqual(s["pages"]["light"]["camera"], {"runs": [], "path": None, "fallback": None})
        # #202 (additive): the graded path, and the page's cameras over HLS as detail.
        self.assertEqual(heavy["camera"]["path"], "web_rtc")
        self.assertEqual(heavy["camera"]["fallback"]["path"], "hls")
        self.assertEqual(heavy["camera"]["fallback"]["runs"][0],
                         {"first_frame_ms": 3700.0, "shown_pct": 35.0, "max_gap_ms": 4600.0, "stall_total_ms": 26600.0})
        self.assertEqual((heavy["scroll"]["fps"], heavy["scroll"]["p95_ms"], heavy["scroll"]["scrolled_px"]), (45.0, 33.33, 2100))
        self.assertEqual(heavy["scroll"]["sf_valid"], [True, True, True])
        self.assertEqual((heavy["scroll"]["swipes_moved"], heavy["scroll"]["swipes_at_edge"]), (9, 0))
        self.assertEqual(len(heavy["scroll"]["runs"]), 3)
        self.assertEqual(heavy["runs"], {"tap": 3, "scroll": 3, "updates": 3, "open": 3, "blocking": 3, "camera": 3, "dialog": 3})
        # Clarity v3 (#211): each run's more-info record, what both graders grade from.
        self.assertEqual(heavy["dialog"]["settled_ms"], 320)
        self.assertEqual(heavy["dialog"]["runs"][0], {"n": 3, "failed": 0, "settled_ms": 320.0, "frames": {
            "p95_ms": 16.67, "jank_pct": 0.0, "frozen_pct": 0.0, "fps": 60.0, "n": 54}})

    def test_ram_and_apk_are_carried_and_dont_change_the_grade(self):
        """#68: the summary may carry RAM (reference dashboards) and APK sizes; neither is graded."""
        import test_report as TR
        budgets = {"ram": {"app_pss_max_pct_of_ram": 50, "device_available_min_pct": 15},
                   "panes": {"assist": {"switch": "voice_enabled", "ram_pss_max_kb": 49152}, "radio": {"not_switched": "its mode"}}}
        # Samples checked against the kiosk's log (panes_state), as since 2026-11-13.
        ram = R.reference_ram({"ref-idle": [TR.ram_idle("ref-idle", 300_000)] * 2,
                               "ref-panes-off": [TR.ran(TR.ram_idle("ref-panes-off", 100_000), False, False, False)],
                               "ref-assist-on": [TR.ran(TR.ram_idle("ref-assist-on", 130_000), True, False, True)]},
                              [{"memory": [TR.ram_idle("x", 340_000)]}], "sh.edm.s1kiosk", budgets, 2_000_000)
        rep = dict(self.reps["B"], ram=ram, apk=[{"file": "s1-kiosk.apk", "abis": ["armeabi-v7a"], "bytes": 90_000_000, "parts_bytes": {}}])
        s = S.summarise(rep)
        self.assertEqual(s["ram"], {"idle_app_pss_kb": 500_000, "idle_by_process_pss_kb": {"gpu": 200_000, "main": 300_000},
                                    "peak_app_pss_kb": 540_000, "peak_by_process_pss_kb": {"gpu": 200_000, "main": 340_000},
                                    # One sample a side: no tolerance, so no claim (s1p1 read ±0.0 MB and "ok").
                                    "panes": [{"id": "assist", "pss_kb": 30_000, "tolerance_kb": None, "measurable": False, "runs": 1,
                                               "budget_kb": 49152, "budget_ok": None, "budget_measurable": False}],
                                    "panes_waiting": [], "panes_not_switched": ["radio"], "budget_ok": True})
        self.assertEqual(s["apk"], [{"file": "s1-kiosk.apk", "abis": ["armeabi-v7a"], "bytes": 90_000_000}])
        plain = S.summarise(self.reps["B"])
        self.assertEqual((plain["ram"], plain["apk"]), (None, None))
        self.assertEqual(G.grade_summary(s), G.grade_summary(plain))
        self.assertEqual(ts_grades([s]), ts_grades([plain]))

    def test_a_budget_the_tolerance_cant_check_isnt_ok(self):
        """#186: s1p3 exported budget_ok true for a ±31.6 MB share against a 48 MB budget."""
        ram = {"panes": [{"id": "assist", "pss_kb": 5_300, "pss_tolerance_kb": 32_400, "pss_measurable": False,
                          "samples_on": 3, "samples_off": 3, "verified": True,
                          "cpu_pct_of_core": 36.3, "cpu_tolerance_pct": 1.2, "cpu_measurable": True}]}
        ram["pane_budget"] = G.pane_budgets(ram["panes"], {"assist": {"ram_pss_max_kb": 49152}})
        p = S.ram_summary(ram)["panes"][0]
        self.assertEqual((p["budget_ok"], p["budget_measurable"]), (None, False))
        self.assertIn("48 MB, not measurable", "\n".join(R.ram_markdown(ram)))

    def test_unverified_panes_arent_exported(self):
        """The verifier's note 14: s1v7's panes (no log check; the kiosk lost the switches) read
        measurable and within budget in the report. The summary leaves them out."""
        import test_report as TR
        budgets = {"ram": {"app_pss_max_pct_of_ram": 50, "device_available_min_pct": 15},
                   "panes": {"assist": {"switch": "voice_enabled", "ram_pss_max_kb": 49152}}}
        ram = R.reference_ram({"ref-panes-off": [TR.ram_idle("ref-panes-off", 100_000)],
                               "ref-assist-on": [TR.ram_idle("ref-assist-on", 130_000)]},
                              [], "sh.edm.s1kiosk", budgets, 2_000_000)
        self.assertEqual(ram["panes"][0]["verified"], False)
        self.assertEqual(S.ram_summary(ram)["panes"], [])
        del ram["panes"][0]["verified"]                  # a report from before the field existed
        self.assertEqual(S.ram_summary(ram)["panes"], [])

    def test_measurements_only_never_the_letter(self):
        text = json.dumps(S.summarise(self.reps["B"]))
        for word in ('"grade"', '"meaning"', '"level"', '"levels"', '"band"', "good wall panel", "rubric_version"):
            self.assertNotIn(word, text)

    def test_nothing_device_unique(self):
        s = S.summarise(self.reps["B"])
        text = json.dumps(s)
        self.assertNotIn("serial", text)
        self.assertIsNone(re.search(r"\b\d{1,3}(\.\d{1,3}){3}\b", text))     # no addresses
        self.assertIsNone(re.search(r"([0-9a-f]{2}:){5}", text))             # no MACs

    def test_incomplete_or_not_comparable_is_refused_unless_asked(self):
        for v in ("zoom", "raf-only", "missing-run"):
            with self.subTest(v):
                with self.assertRaises(S.Refused):
                    S.summarise(self.reps[v])
                s = S.summarise(self.reps[v], allow_provisional=True)
                self.assertFalse(s["complete"])
        # E's light open is missing, but light already fails on scrolling: the letter is final, so it is exported
        # without the flag, still incomplete.
        s = S.summarise(self.reps["E"])
        self.assertFalse(s["complete"])
        self.assertFalse(G.grade_summary(s)["provisional"])
        self.assertIn("expected 1.5", S.summarise(self.reps["zoom"], allow_provisional=True)["not_comparable"])
        self.assertIn("1 of 4 graded runs failed or are missing", S.summarise(self.reps["missing-run"], allow_provisional=True)["gaps"])

    def test_the_cli_refuses_without_the_flag(self):
        d = tempfile.mkdtemp()
        rp = os.path.join(d, "report.json")
        with open(rp, "w") as f:
            json.dump(self.reps["zoom"], f)
        p = subprocess.run([sys.executable, os.path.join(os.path.dirname(HERE), "summary.py"), rp, os.path.join(d, "s.json")],
                           capture_output=True, text=True)
        self.assertNotEqual(p.returncode, 0)
        self.assertIn("summary not written", p.stderr)
        self.assertFalse(os.path.exists(os.path.join(d, "s.json")))


class Parity(unittest.TestCase):
    """For every fixture report, grade.py and grade.ts give the summary the report's own grade."""

    @classmethod
    def setUpClass(cls):
        cls.reps = {v: fixture(v) for v in VARIANTS}
        cls.sums = {v: S.summarise(r, allow_provisional=True) for v, r in cls.reps.items()}
        cls.ts = dict(zip(VARIANTS, ts_grades([cls.sums[v] for v in VARIANTS])))

    def test_the_variants_cover_every_status(self):
        letters = {v: self.reps[v]["grade"]["grade"] for v in VARIANTS}
        self.assertEqual(letters["A"], "A+")
        self.assertEqual(letters["premium"], "A")        # heavy good, not premium
        self.assertEqual(letters["B"], "B")
        self.assertEqual(letters["E"], "E")
        self.assertEqual(self.ts["mixed-scroll"]["bands"]["light"]["scroll"], G.BELOW)
        self.assertEqual(self.sums["mixed-scroll"]["runs"]["graded"], 3)
        self.assertEqual(letters["capped"], "C")
        self.assertIsNone(letters["zoom"])
        self.assertTrue(self.reps["raf-only"]["grade"]["provisional"])
        # Rubric v10 (#205): without typical-nocam, B still stands on typical with its camera. The camera-free typical
        # wasn't measured, but only C needs it: the B can't change, so it isn't provisional (heavy decides A).
        g = self.reps["pre-v10"]["grade"]
        self.assertEqual((g["grade"], g["provisional"]), ("B", False))
        self.assertIn("typical-nocam.scroll", g["missing"])
        self.assertEqual(g["missing_settled_by"]["limits"][0]["page"], "heavy")

    def test_python_from_the_summary_equals_the_report(self):
        for v in VARIANTS:
            with self.subTest(v):
                rep_g, py = self.reps[v]["grade"], G.grade_summary(self.sums[v])
                if rep_g["grade"] is None:
                    self.assertEqual((py["status"], py["grade"]), ("not-comparable", None))
                    continue
                self.assertEqual(py["status"], "graded")
                for k in GRADE_KEYS:
                    self.assertEqual(py[k], rep_g[k], k)
                for k in OPTIONAL_GRADE_KEYS:
                    self.assertEqual(py.get(k), rep_g.get(k), k)

    def test_typescript_equals_python(self):
        for v in VARIANTS:
            with self.subTest(v):
                py, ts = G.grade_summary(self.sums[v]), self.ts[v]
                self.assertEqual(ts["status"], py["status"])
                for k in GRADE_KEYS + ("limits", "why"):
                    if k in py:
                        self.assertEqual(ts[k], py[k], k)
                for k in OPTIONAL_GRADE_KEYS:
                    self.assertEqual(ts.get(k), py.get(k), k)

    def test_a_frame_without_touch_is_graded_without_scrolling_in_both(self):
        """Rubric 2: the no-touch fixture ran no swipes. Its summary says touch: false, and both graders make its
        scroll n/a: the letter comes from the other tasks (A+ here, as A's fixture), not provisional for the scroll.
        The same runs on a frame with touch are short of scrolling on every page: provisional, as before."""
        s, rep_g = self.sums["no-touch"], self.reps["no-touch"]["grade"]
        self.assertIs(s["touch"], False)
        self.assertTrue(s["complete"])
        for g in (G.grade_summary(s), self.ts["no-touch"], rep_g):
            self.assertEqual((g["grade"], g["provisional"], g["missing"]), ("A+", False, []))
            self.assertEqual({b["scroll"] for b in g["bands"].values()}, {"n/a"})
            self.assertEqual(g["not_applicable"], {"scroll": "this frame has no touch"})
        touch, rep_t = self.sums["no-swipes"], self.reps["no-swipes"]["grade"]
        self.assertNotIn("touch", touch)                 # a frame with touch: the summary as it was
        for g in (G.grade_summary(touch), self.ts["no-swipes"], rep_t):
            self.assertTrue(g["provisional"])
            self.assertEqual([m for m in g["missing"] if m.endswith(".scroll")], [f"{t}.scroll" for t in G.TIERS])
            self.assertNotIn("not_applicable", g)
        self.assertFalse(touch["complete"])
        self.assertNotEqual(rep_t["grade"], "A+")

    def test_a_lost_page_fails_its_runs_in_both_and_never_makes_it_provisional(self):
        """The Mirror (2026-11-23): the panel closed typical's browser page. Lost in one of three runs, the other two
        decide typical's median and the letter stays B. Lost in all three, typical reaches no level and the letter
        drops, final: the panel couldn't hold the page, which is a result, not a missing measurement."""
        why = "the panel ran out of memory and its browser page was closed (low-memory killer)"
        one, every = self.sums["lost-one"], self.sums["lost-all"]
        self.assertEqual((one["pages"]["typical"]["lost_runs"], one["pages"]["typical"]["lost_why"]), (1, [why]))
        self.assertEqual(every["pages"]["typical"]["lost_runs"], 3)
        self.assertNotIn("lost_runs", one["pages"]["heavy"])
        self.assertNotIn("lost_runs", self.sums["B"]["pages"]["typical"])      # other summaries as they were
        self.assertEqual([r.get("lost") for r in one["pages"]["typical"]["camera"]["runs"]], [None, True, None])
        self.assertEqual(one["pages"]["typical"]["dialog"]["runs"][1], {"lost": True})
        # A lost run has no transport (CodeRabbit on #781): the path comes from the measured runs, unknown with none.
        self.assertEqual(one["pages"]["typical"]["camera"]["path"], self.sums["B"]["pages"]["typical"]["camera"]["path"])
        self.assertIsNone(every["pages"]["typical"]["camera"]["path"])
        rtc = S.camera_summary({"camera_runs": [{"path": "web_rtc", "first_frame_ms": 900}, {"lost": True}]})
        self.assertEqual((rtc["path"], rtc["runs"][1]), ("web_rtc", {"first_frame_ms": None, "shown_pct": None,
                                                                     "max_gap_ms": None, "stall_total_ms": None, "lost": True}))
        self.assertTrue(one["complete"] and every["complete"])
        for g in (G.grade_summary(one), self.ts["lost-one"], self.reps["lost-one"]["grade"]):
            self.assertEqual((g["grade"], g["provisional"], g["missing"]), ("B", False, []))
        for g in (G.grade_summary(every), self.ts["lost-all"], self.reps["lost-all"]["grade"]):
            self.assertEqual((g["grade"], g["provisional"], g["missing"], g["levels"]["typical"]), ("C", False, [], None))
            self.assertEqual(set(g["bands"]["typical"].values()), {"slow", "poor"})
        rep = self.reps["lost-all"]
        self.assertIn(f"Held back by typical dashboards with a camera: the page was lost in 3 of 3 run(s) because {why}.",
                      rep["grade"]["headline"])
        self.assertIn(f"On typical with a camera, the page was lost in 3 of 3 runs: {why}.", rep["notes"]["text"])
        self.assertNotIn("Memory isn't the limit", rep["notes"]["text"])
        self.assertNotIn("typical with a camera takes", rep["notes"]["text"])  # no deadline quoted as a time
        md = R.markdown(rep)
        self.assertIn(f"typical in 3 of 3 run(s) (runs 1, 2 and 3): {why}", md)
        self.assertIn("the page was lost in 3 of 3 run(s), slow", md)        # its camera cell
        one_md = R.markdown(self.reps["lost-one"])
        self.assertIn(f"typical in 1 of 3 run(s) (run 2): {why}", one_md)
        self.assertNotIn("had a stream that showed no frame", one_md)

    def test_the_transport_goes_with_the_letter_in_both_and_never_changes_it(self):
        """Protocol 7 (#202, option B): the camera video's path is in the summary, and both graders pass
        it on with the letter (results over different paths aren't comparable); over adb, a caveat."""
        rep = dict(self.reps["B"], webrtc_transport={"transport": "adb", "chosen_by": "auto", "reason": "no LAN",
                                                     "limited": "heavy's camera video went through adb"})
        s = S.summarise(rep, allow_provisional=True)
        self.assertEqual(s["webrtc_transport"], {"transport": "adb", "chosen_by": "auto", "reason": "no LAN", "possibly_limited": True})
        lan = dict(s, webrtc_transport={"transport": "lan-udp", "chosen_by": "auto", "reason": "LAN", "possibly_limited": False})
        for summ, want in ((s, ("adb", G.TRANSPORT_CAVEAT)), (lan, ("lan-udp", None)), (dict(s, webrtc_transport=None), (None, None))):
            py, ts = G.grade_summary(summ), ts_grades([summ])[0]
            self.assertEqual((py["transport"], py["transport_caveat"]), want)
            self.assertEqual((ts["transport"], ts["transport_caveat"]), want)
            self.assertEqual(py["grade"], G.grade_summary(self.sums["B"])["grade"])     # the letter doesn't move
        self.assertIsNone(self.sums["B"]["webrtc_transport"])                           # a run without transport.json

    def test_another_protocol_is_re_measured_in_both(self):
        for v in (G.PROTOCOL_VERSION + 1, None):
            with self.subTest(protocol=v):
                s = dict(self.sums["B"], protocol_version=v)
                ts = ts_grades([s])[0]
                py = G.grade_summary(s)
                self.assertEqual((py["status"], py["grade"]), ("re-measure", None))
                self.assertEqual((ts["status"], ts["grade"], ts["why"]), ("re-measure", None, py["why"]))
        self.assertIn("measured with protocol unknown", G.grade_summary(dict(self.sums["B"], protocol_version=None))["why"])

    def test_stalls_not_reported_survive_the_round_trip_in_both(self):
        """#205's verifier: a camera run whose stalls are n/a (stalls_reported false) must reach the
        summary as such, and both graders must read that run as not measured, not as 0 stalls."""
        rep = json.loads(json.dumps(self.reps["B"]))
        heavy = rep["graded"]["reference"]["tiers"]["heavy"]
        heavy["camera_runs"] = [dict(r, stall_total_ms=None, max_gap_ms=None, stalls_reported=False) for r in heavy["camera_runs"]]
        s = S.summarise(rep, allow_provisional=True)
        runs = s["pages"]["heavy"]["camera"]["runs"]
        self.assertTrue(all(r["stalls_reported"] is False and r["stall_total_ms"] is None for r in runs), runs)
        ts, py = ts_grades([s])[0], G.grade_summary(s)
        self.assertIn("heavy.camera", py["missing"])
        self.assertEqual((ts["grade"], ts["missing"]), (py["grade"], py["missing"]))
        # Without the flag the same runs are the summary's ordinary records.
        self.assertNotIn("stalls_reported", self.sums["B"]["pages"]["heavy"]["camera"]["runs"][0])

    def test_what_the_counts_left_out_reaches_both_graders(self):
        """#265's verifier: `uncovered_ms` must reach the summary, and both graders must hold the fluid
        total bar against stalls + it (600 + 400 ms: open, so heavy's camera is missing)."""
        rep = json.loads(json.dumps(self.reps["B"]))
        heavy = rep["graded"]["reference"]["tiers"]["heavy"]
        heavy["camera_runs"] = [dict(r, first_frame_ms=1200, shown_pct=99.0, stall_total_ms=600.0, max_gap_ms=600.0,
                                     uncovered_ms=400.0) for r in heavy["camera_runs"]]
        s = S.summarise(rep, allow_provisional=True)
        self.assertTrue(all(r["uncovered_ms"] == 400.0 for r in s["pages"]["heavy"]["camera"]["runs"]))
        ts, py = ts_grades([s])[0], G.grade_summary(s)
        self.assertIn("heavy.camera", py["missing"])
        self.assertEqual((ts["grade"], ts["missing"]), (py["grade"], py["missing"]))
        for r in heavy["camera_runs"]:
            r["uncovered_ms"] = 399.0
        s = S.summarise(rep, allow_provisional=True)
        ts, py = ts_grades([s])[0], G.grade_summary(s)
        self.assertNotIn("heavy.camera", py["missing"])
        self.assertEqual(py["bands"]["heavy"]["camera"], "fluid")
        self.assertEqual((ts["grade"], ts["missing"], ts["bands"]), (py["grade"], py["missing"], py["bands"]))

    def test_a_pre_release_summary_is_re_measured_in_both(self):
        """Clarity v1 (2026-11-14): a summary without `clarity: 1` is pre-release, even at protocol 1."""
        for extra in ({"clarity": None}, {"clarity": None, "protocol_version": 7}):
            with self.subTest(**{k: str(v) for k, v in extra.items()}):
                s = dict(self.sums["B"], **extra)
                ts, py = ts_grades([s])[0], G.grade_summary(s)
                self.assertEqual((py["status"], py["grade"]), ("re-measure", None))
                self.assertIn("measured with a pre-release version of Clarity", py["why"])
                self.assertEqual((ts["status"], ts["why"]), (py["status"], py["why"]))
        s = {k: v for k, v in self.sums["B"].items() if k != "clarity"}             # an old summary: no key at all
        self.assertEqual((G.grade_summary(s)["status"], ts_grades([s])[0]["status"]), ("re-measure", "re-measure"))
        self.assertEqual((self.sums["B"]["clarity"], self.sums["B"]["protocol_version"]), (G.CLARITY, G.PROTOCOL_VERSION))

    def test_an_earlier_clarity_summary_is_re_measured_in_both(self):
        """Clarity v1 (2026-11-19) starts the numbers again at 1: a summary of the earlier v2 or v3 is never graded by
        v1's rules, in either grader, and says which Clarity it came from; one of the first v1 (it also said 1,
        measured 2026-11-14) says that. A v1 summary measured from clarity_measured_since on is graded."""
        self.assertEqual((G.CLARITY, G.PROTOCOL_VERSION, G.CLARITY_SINCE), (1, 1, "2026-11-16"))
        for v in (2, 3):
            s = dict(self.sums["B"], clarity=v, protocol_version=v)
            ts, py = ts_grades([s])[0], G.grade_summary(s)
            for g in (py, ts):
                self.assertEqual((g["status"], g["grade"]), ("re-measure", None))
                self.assertEqual(g["why"], f"measured with Clarity v{v}; these rules are Clarity v1's: re-measure")
        for day, status in (("2026-11-14", "re-measure"), ("2026-11-15", "re-measure"), ("2026-11-16", "graded"), (None, "graded")):
            s = dict(self.sums["B"], measured_on=day)
            ts, py = ts_grades([s])[0], G.grade_summary(s)
            self.assertEqual((py["status"], ts["status"]), (status, status), day)
            if status == "re-measure":
                self.assertEqual((py["why"], ts["why"]), (f"{G.FIRST_V1}: re-measure",) * 2)

    def test_graded_medians_go_out_unrounded(self):
        """#264's CodeRabbit (/3): a blocking median of 600.4 ms is poor; rounded to 600 it would read
        needs-improvement in the summary but poor in the report. Every graded median goes out as the
        report graded it, and both graders band it as the report did."""
        rep = json.loads(json.dumps(self.reps["B"]))
        t = rep["graded"]["reference"]["tiers"]["typical-nocam"]
        t["blocking_ms"] = dict(t["blocking_ms"], median=600.4)
        t["load_ms"] = dict(t["load_ms"], median=2500.5)
        rep["graded"]["reference"]["start_ms"] = dict(rep["graded"]["reference"]["start_ms"], median=2500.5)
        s = S.summarise(rep, allow_provisional=True)
        p = s["pages"]["typical-nocam"]
        self.assertEqual((p["blocking_ms"], p["open_ms"], s["restart_ms"]), (600.4, 2500.5, 2500.5))
        ts, py = ts_grades([s])[0], G.grade_summary(s)
        self.assertEqual((py["bands"]["typical-nocam"]["blocking"], py["bands"]["typical-nocam"]["load"]), ("poor", "needs-improvement"))
        self.assertEqual(ts["bands"], py["bands"])

    def test_not_comparable_wins_over_a_missing_protocol_in_both(self):
        """--skip-reference: nothing measured, so no protocol either. Both say why, not "re-measure"."""
        s = dict(self.sums["B"], protocol_version=None, not_comparable="the reference dashboards weren't measured")
        ts, py = ts_grades([s])[0], G.grade_summary(s)
        self.assertEqual((py["status"], py["why"]), ("not-comparable", "the reference dashboards weren't measured"))
        self.assertEqual((ts["status"], ts["why"]), (py["status"], py["why"]))


class Published(unittest.TestCase):
    """#115: a frame's published summary (frames/<id>/clarity/clarity.json) is generated, never
    edited by hand: it is exactly what summary.py writes from the report.json beside it."""

    def assertGenerated(self, folder):
        with open(os.path.join(folder, "clarity.json")) as f:
            text = f.read()
        committed = json.loads(text)
        with tempfile.TemporaryDirectory() as d:
            out = os.path.join(d, "clarity.json")
            cmd = [sys.executable, os.path.join(os.path.dirname(HERE), "summary.py"), os.path.join(folder, "report.json"), out,
                   "--report-url", committed.get("report", "report.json")]
            # A summary of an earlier Clarity version (the S1's v2, published before v3, #211) stays as it
            # was published, and the site shows it as re-measure: these rules refuse it as complete, so
            # it is exported marked, and `complete` is the one byte left as it was decided then. Every
            # measurement must still be summary.py's output.
            earlier = committed.get("clarity") != G.CLARITY
            if committed.get("complete") is False or earlier:
                cmd.append("--allow-provisional")
            p = subprocess.run(cmd, capture_output=True, text=True, timeout=60)
            self.assertEqual(p.returncode, 0, p.stderr)
            with open(out) as f:
                want = f.read()
            if earlier:
                got = json.loads(want)
                self.assertLess(committed.get("clarity") or 0, G.CLARITY, "a summary of a later Clarity than this code's")
                got["complete"] = committed.get("complete")
                want = json.dumps(got, indent=1) + "\n"
        if text != want:
            name = f"{os.path.relpath(folder, REPO)}/clarity.json"
            diff = difflib.unified_diff(text.splitlines(True), want.splitlines(True), name, "summary.py's output", n=1)
            self.fail(f"{name} isn't summary.py's output for the report.json beside it: regenerate it "
                      f"(docs/perf.md, Published results)\n{''.join(diff)}")

    def test_each_published_summary_is_generated_from_its_report(self):
        # The top-level folder (the web engine's copy, when the frame has a web result) and each engine's folder
        # (docs/perf.md "Published results").
        folders = sorted([d for d in glob.glob(os.path.join(REPO, "frames", "*", "clarity"))
                          if os.path.exists(os.path.join(d, "clarity.json"))] +
                         glob.glob(os.path.join(REPO, "frames", "*", "clarity", "*", "")))
        self.assertTrue(folders, "no frames/*/clarity to check")
        for folder in folders:
            with self.subTest(folder=os.path.relpath(folder, REPO)):
                self.assertGenerated(folder)

    def test_each_engines_folder_holds_that_engines_result(self):
        """frames/<id>/clarity/<engine>/: clarity.json, report.json and report.md, the summary of that engine's run, for
        an engine the frame's frame.json lists. A web summary has no `engine`; a Vitro one says so (summary.py)."""
        folders = sorted(glob.glob(os.path.join(REPO, "frames", "*", "clarity", "*", "")))
        self.assertTrue(folders, "no frames/*/clarity/<engine> to check")
        for folder in folders:
            engine = os.path.basename(os.path.dirname(folder))
            frame = os.path.basename(os.path.dirname(os.path.dirname(os.path.dirname(folder))))
            with self.subTest(frame=frame, engine=engine):
                self.assertIn(engine, S.ENGINES)
                self.assertEqual(sorted(os.listdir(folder)), ["clarity.json", "report.json", "report.md"])
                with open(os.path.join(folder, "clarity.json"), encoding="utf-8") as f:
                    summ = json.load(f)
                with open(os.path.join(folder, "report.json"), encoding="utf-8") as f:
                    rep = json.load(f)
                self.assertEqual(S.engine_of(summ), engine)
                self.assertEqual((rep["frame"]["device"].get("engine") or "web"), engine)
                self.assertEqual(summ["frame"]["id"], frame)
                S.check_publishable(summ, os.path.join(folder, "clarity.json"))
                with open(os.path.join(REPO, "frames", frame, "design", "frame.json"), encoding="utf-8") as f:
                    listed = [e["id"] for e in json.load(f).get("engines") or []]
                self.assertIn(engine, listed, f"frames/{frame}/design/frame.json doesn't list {engine} in engines")

    def test_the_top_level_result_is_the_web_engines_copy(self):
        """Until glassworks.dev reads the engine folders, the site and the README's Clarity badge read the top-level
        frames/<id>/clarity/clarity.json: it is web/'s, byte for byte, with its report, and never another engine's. A frame
        with no web result yet (only vitro/) has no top-level copy, so the site shows it no grade, as before."""
        folders = sorted(glob.glob(os.path.join(REPO, "frames", "*", "clarity")))
        for folder in folders:
            with self.subTest(frame=os.path.basename(os.path.dirname(folder))):
                web = os.path.join(folder, "web")
                top = [n for n in ("clarity.json", "report.json", "report.md") if os.path.exists(os.path.join(folder, n))]
                if not os.path.isdir(web):
                    self.assertEqual(top, [], f"{os.path.relpath(folder, REPO)} has a top-level result but no web/ folder")
                    continue
                self.assertEqual(top, ["clarity.json", "report.json", "report.md"],
                                 f"{os.path.relpath(folder, REPO)} has a web/ folder but not all of its top-level copy: "
                                 "copy web/ over it")
                for name in ("clarity.json", "report.json", "report.md"):
                    with open(os.path.join(folder, name), "rb") as a, open(os.path.join(web, name), "rb") as b:
                        self.assertEqual(a.read(), b.read(), f"{name} isn't web/{name}: copy web/ over it")

    def test_a_hand_edited_summary_fails(self):
        src = os.path.join(REPO, "frames", "aqara-s1-plus", "clarity")
        with tempfile.TemporaryDirectory() as d:
            for name in ("report.json", "clarity.json"):
                shutil.copy(os.path.join(src, name), d)
            with open(os.path.join(d, "clarity.json")) as f:
                s = json.load(f)
            s["restart_ms"] = (s["restart_ms"] or 0) - 1
            with open(os.path.join(d, "clarity.json"), "w") as f:
                json.dump(s, f, indent=1)
                f.write("\n")
            with self.assertRaisesRegex(AssertionError, "isn't summary.py's output"):
                self.assertGenerated(d)


if __name__ == "__main__":
    unittest.main()
