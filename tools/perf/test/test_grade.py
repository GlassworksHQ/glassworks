"""python3 -m unittest discover -s tools/perf/test"""
import json
import re
import os
import sys
import tempfile
import unittest

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, os.path.dirname(HERE))
import grade as G  # noqa: E402
import perflib as P  # noqa: E402
sys.path.insert(0, os.path.join(HERE, "..", ".."))
from pane_ids import main_sources, pane_ids_in  # noqa: E402

GOOD, NI, POOR = G.GOOD, G.NI, G.POOR


class Thresholds(unittest.TestCase):
    """Each published threshold, on both sides of its edge. docs/perf.md cites the same numbers."""

    def check(self, metric, cases):
        for value, want in cases:
            with self.subTest(metric=metric, value=value):
                self.assertEqual(G.band(value, G.METRICS[metric]), want)

    def test_frame_p95_one_and_two_frames_at_60_hz(self):
        self.check("frame_p95_ms", [(16.67, GOOD), (17.1, GOOD), (17.3, NI), (33.33, NI), (33.8, NI), (34.0, POOR)])

    def test_jank_rate(self):
        self.check("frame_jank_pct", [(0, GOOD), (5, GOOD), (5.01, NI), (50, NI), (50.01, POOR)])

    def test_frozen_frames(self):
        self.check("frame_frozen_pct", [(0, GOOD), (0.05, NI), (0.1, NI), (0.11, POOR)])

    def test_load_is_lcp(self):
        self.check("load_ms", [(2500, GOOD), (2501, NI), (4000, NI), (4001, POOR)])

    def test_input_is_inp(self):
        self.check("inp_ms", [(200, GOOD), (201, NI), (500, NI), (501, POOR)])

    def test_cold_start_poor_at_five_seconds_or_more(self):
        self.check("start_ms", [(2500, GOOD), (2501, NI), (4999, NI), (5000, POOR)])

    def test_missing_value_has_no_band(self):
        self.assertIsNone(G.band(None, G.METRICS["inp_ms"]))


INP = {"good": 100, "ni": 300, "poor": 600}
LOAD = {"good": 1000, "ni": 3000, "poor": 5000}
BLOCKING = {"good": 100, "ni": 400, "poor": 900}            # rubric 2: Lighthouse's mobile TBT bands (200, 600)


def page(tap="good", scroll="premium", updates="premium", load="good", camera="good", blocking="good", dialog="premium"):
    """One page's grade inputs: tap and load as values, scroll, live updates, camera and the more-info
    dialog (rubric 3) as median run levels (camera counts only on the pages with streams)."""
    return {"inp_ms": INP[tap] if tap else None, "load_ms": LOAD[load] if load else None,
            "blocking_ms": BLOCKING[blocking] if blocking else None,
            "scroll_level": scroll, "updates_level": updates, "camera_level": camera, "dialog_level": dialog}


def pages(light=None, typical=None, heavy=None, nocam=None):
    """Rubric v10 (#205): typical without its camera is a page too; by default typical's numbers,
    with no camera task (the page has none)."""
    typical = typical or page()
    if nocam is None and typical != "drop":
        nocam = dict(typical, camera_level=None)
    return {t: p for t, p in (("light", light or page()), ("typical-nocam", nocam or page()), ("typical", typical),
                              ("heavy", heavy or page())) if p != "drop"}


PREMIUM, GOOD_, FLUID = page(), page(scroll="good"), page(scroll="fluid")
NEITHER = page(scroll="slow")


def run(fps, p95, jank=0.0, frozen=0.0, n=200):
    return {"n": n, "fps": fps, "p95_ms": p95, "jank_pct": jank, "frozen_pct": frozen}


class ScrollLevel(unittest.TestCase):
    """Rubric v5: scroll is judged per run on average fps over the swipes and a p95 hitch cap."""

    CASES = [
        ("the 60 fps rule", run(59.0, 16.67, jank=2), "premium"),
        ("60 fps but 6% of frames late: not the 60 fps rule", run(57.0, 16.67, jank=6), "good"),
        ("50 fps, p95 three frames", run(50.0, 50.0, jank=30), "good"),
        ("49.9 fps", run(49.9, 33.33, jank=30), "fluid"),
        ("p95 at 50.5 ms: three frames and the slack, still good", run(55.0, 50.5, jank=20), "good"),
        ("p95 just over 50 ms (three frames and the slack)", run(55.0, 50.51, jank=20), "fluid"),
        ("p95 at 67.17 ms: four frames and the slack, still fluid", run(40.0, 67.17, jank=40), "fluid"),
        ("30 fps, p95 four frames", run(30.0, 66.67, jank=60), "fluid"),
        ("a stationary swipe among smooth swipes", dict(run(60.0, 16.67, jank=0), stationary_swipes=1), "slow"),
        ("29.9 fps", run(29.9, 50.0, jank=60), "slow"),
        ("p95 just over 67 ms", run(40.0, 67.18, jank=40), "slow"),
        ("not measured", {"n": 0}, None),
    ]

    def test_each_scroll_level_boundary(self):
        for name, st, want in self.CASES:
            with self.subTest(name):
                self.assertEqual(G.scroll_level(st), want)

    def test_median_level_of_runs(self):
        self.assertEqual(G.median_level(["premium", "good", "fluid"]), "good")
        self.assertEqual(G.median_level(["premium", "slow"]), "slow")      # the worse middle
        self.assertEqual(G.median_level([None, "good"]), "good")
        self.assertIsNone(G.median_level([]))


def upd(p95, frames=True, n=26):
    """One run's live updates: change-to-screen p95, and whether its change frames hold 60 fps."""
    return {"latency_n": n, "latency_median_ms": p95 / 2, "latency_p95_ms": p95,
            "frames": run(59.0, 16.67, jank=2) if frames else run(40.0, 50.0, jank=40)}


class UpdateLevel(unittest.TestCase):
    """Rubric v5: live updates are judged on how fast a change reaches the screen, not frame pacing."""

    CASES = [
        # Clarity v1 (2026-11-19): good within 150 ms, fluid within 250 ms; premium is good at 60 fps.
        ("150 ms and the change frames at 60 fps", upd(150.0), "premium"),
        ("150 ms, change frames at 40 fps: pacing doesn't grade", upd(150.0, frames=False), "good"),
        ("just over 150 ms", upd(150.1), "fluid"),
        ("151 ms", upd(151.0), "fluid"),
        ("100 ms: tap's bar, not live updates'", upd(100.0, frames=False), "good"),
        ("250 ms", upd(250.0, frames=False), "fluid"),
        ("just over 250 ms", upd(250.1), "slow"),
        ("251 ms", upd(251.0), "slow"),
        ("no change measured", upd(80.0, n=0), None),
        ("no pacing frames: not premium", dict(upd(50.0), frames=None), "good"),
    ]

    def test_each_update_level_boundary(self):
        for name, r, want in self.CASES:
            with self.subTest(name):
                self.assertEqual(G.update_level(r), want)


class PageLevel(unittest.TestCase):
    """Each task's pass rule. Premium: every task at 60 fps. Good: scroll at the good rule, the
    other tasks at their 60 fps bars (live updates aren't loosened). Fluid: 30 fps."""

    CASES = [
        ("everything at 60 fps", page(), "premium"),
        ("view loads in up to 4 s: still premium", page(load="ni"), "premium"),
        ("view load over 4 s", page(load="poor"), None),
        ("scroll good", page(scroll="good"), "good"),
        ("scroll good, view loads in up to 4 s", page(scroll="good", load="ni"), "good"),
        ("scroll fluid", page(scroll="fluid"), "fluid"),
        ("scroll slow", page(scroll="slow"), None),
        ("live updates good (within 150 ms), pacing not 60 fps", page(updates="good"), "good"),
        ("live updates fluid (within 250 ms)", page(updates="fluid"), "fluid"),
        ("scroll good, live updates fluid", page(scroll="good", updates="fluid"), "fluid"),
        ("live updates slower than 200 ms", page(updates="slow"), None),
        ("live updates not measured", page(updates=None), None),
        ("a tap over 200 ms", page(tap="ni"), None),
        ("a tap over 500 ms", page(tap="poor"), None),
        ("scroll not measured", page(scroll=None), None),
    ]

    def test_each_task_pass_rule(self):
        for name, p, want in self.CASES:
            with self.subTest(name):
                self.assertEqual(G.page_level(G.tier_bands(p)), want)

    def test_the_camera_task_counts_on_the_pages_with_streams(self):
        self.assertEqual(G.CAMERA_PAGES, ["typical", "heavy"])
        self.assertEqual(G.page_level(G.tier_bands(page(camera="fluid"), "typical")), "fluid")
        self.assertEqual(G.page_level(G.tier_bands(page(camera="slow"), "heavy")), None)
        self.assertEqual(G.page_level(G.tier_bands(page(camera="slow"), "light")), "premium")    # no streams there
        self.assertEqual(G.tier_bands(page(), "light")["camera"], "none")
        self.assertEqual(G.page_level(G.tier_bands(page(camera=None), "heavy")), None)

    def test_limits_names_the_task(self):
        self.assertEqual(G.limits(G.tier_bands(page(scroll="fluid", load="poor")), "good"), ["scroll", "load"])

    def test_the_more_info_dialog_counts_on_every_page(self):
        """Rubric 3 (#211): each level asks the dialog for its own level, as live updates; not measured fails."""
        for p in G.TIERS:
            with self.subTest(p):
                self.assertEqual(G.page_level(G.tier_bands(page(dialog="good"), p)), "good")
                self.assertEqual(G.page_level(G.tier_bands(page(dialog="fluid"), p)), "fluid")
                self.assertEqual(G.page_level(G.tier_bands(page(dialog="slow"), p)), None)
                self.assertEqual(G.page_level(G.tier_bands(page(dialog=None), p)), None)
        self.assertEqual(G.limits(G.tier_bands(page(dialog="fluid")), "good"), ["dialog"])


def dlg(settled, frames=True, failed=0, n=3):
    """One run's more-info dialogs: the slowest to settle, and whether the open animations hold 60 fps."""
    return {"n": n, "failed": failed, "settled_ms": settled,
            "frames": run(59.9, 16.67, n=54) if frames else run(45.0, 33.33, jank=20, n=54)}


class DialogLevel(unittest.TestCase):
    """Rubric 3 (#211): the slowest dialog to settle, 1 s for good (RAIL's focus bound) and 2 s for
    fluid (RAIL's later load); the open animation's 60 fps bar only for premium."""

    CASES = [
        ("1 s, the animation at 60 fps", dlg(1000), "premium"),
        ("1 s, the animation's frames late: good", dlg(1000, frames=False), "good"),
        ("just over 1 s", dlg(1000.1), "fluid"),
        ("2 s", dlg(2000), "fluid"),
        ("just over 2 s", dlg(2000.1), "slow"),
        ("a slow history graph: settled at 3.5 s", dlg(3500), "slow"),
        ("a dialog that never opened", dlg(None, failed=1), "slow"),
        ("one failed, the others quick: the run fails", dlg(300, failed=1), "slow"),
        ("the view didn't get to them", {"timed_out": True}, "slow"),
        ("no animation frames (reduced motion): not premium", dict(dlg(300), frames={"n": 0}), "good"),
        ("not measured", None, None),
    ]

    def test_each_dialog_level_boundary(self):
        for name, r, want in self.CASES:
            with self.subTest(name):
                self.assertEqual(G.dialog_level(r), want)

    def test_the_bars_are_rubric_json_s(self):
        self.assertEqual([(lv["level"], lv["settled_max_ms"]) for lv in G.DIALOG_LEVELS],
                         [("premium", 1000), ("good", 1000), ("fluid", 2000)])


class Letter(unittest.TestCase):
    """Each letter's boundary: the frame that just meets a letter gets it, and moving one page one
    level down drops it. docs/perf.md, "The grade", has the same table."""

    CASES = [
        ("heavy premium: every task at 60 fps", pages(), "A+"),
        ("heavy premium, light and typical slow: A+ needs only heavy", pages(light=NEITHER, typical=NEITHER), "A+"),
        ("heavy good", pages(heavy=GOOD_), "A"),
        ("heavy premium scroll, live updates only good: A", pages(heavy=page(updates="good")), "A"),
        ("heavy premium but a slow tap: heavy fails every level, typical decides", pages(heavy=page(tap="ni")), "B"),
        ("heavy fluid, typical good", pages(typical=GOOD_, heavy=FLUID), "B"),
        ("heavy below fluid, typical good: B asks nothing of heavy (rubric v11)", pages(typical=GOOD_, heavy=NEITHER), "B"),
        ("typical fluid, heavy fluid", pages(typical=FLUID, heavy=FLUID), "C"),
        ("typical fluid", pages(typical=FLUID, heavy=NEITHER), "C"),
        ("typical below fluid, light fluid", pages(light=FLUID, typical=NEITHER, heavy=NEITHER), "D"),
        ("typical below fluid, light premium", pages(typical=NEITHER, heavy=NEITHER), "D"),
        ("light below fluid", pages(light=NEITHER, typical=NEITHER, heavy=NEITHER), "E"),
        ("only heavy good: it is the letter's one condition", pages(light=NEITHER, typical=NEITHER, heavy=GOOD_), "A"),
        ("heavy's live updates fluid: heavy fluid, not good", pages(heavy=page(updates="fluid")), "B"),
        ("heavy good on both: A", pages(heavy=page(scroll="good", updates="good")), "A"),
        ("a slow tap on typical", pages(typical=page(tap="ni"), heavy=NEITHER), "D"),
        ("a slow view on light", pages(light=page(load="poor"), typical=NEITHER, heavy=NEITHER), "E"),
    ]

    def test_each_letter_boundary(self):
        for name, ts, want in self.CASES:
            with self.subTest(name):
                g = G.grade(ts, 1000)
                self.assertEqual(g["grade"], want)
                self.assertEqual(g["meaning"], G.MEANINGS[want])

    def test_a_plus_is_the_premium_letter(self):
        self.assertEqual((G.grade(pages(), 1000)["grade"], G.MEANINGS["A+"]), ("A+", "premium"))
        g = G.grade(pages(), 5000)
        self.assertEqual((g["grade"], g["capped_by_start"]), ("C", True))       # the restart cap reaches A+ too
        self.assertEqual(G.next_limits(G.grade(pages(heavy=GOOD_), 1000)),
                         [{"page": "heavy", "needs": "premium", "tasks": ["scroll"]}])
        self.assertEqual(G.next_limits(G.grade(pages(), 1000)), [])
        self.assertEqual(G.LETTER_ORDER, ["A+", "A", "B", "C", "D", "E"])

    def test_a_poor_restart_caps_the_letter_at_c(self):
        self.assertEqual(G.grade(pages(), 4999)["grade"], "A+")
        g = G.grade(pages(), 5000)
        self.assertEqual((g["grade"], g["capped_by_start"]), ("C", True))
        g = G.grade(pages(typical=NEITHER, heavy=NEITHER), 6000)
        self.assertEqual((g["grade"], g["capped_by_start"]), ("D", False))   # a cap never raises a letter

    def test_a_missing_page_fails_what_needs_it_and_is_provisional(self):
        g = G.grade(pages(heavy="drop"), 1000)
        self.assertEqual(g["grade"], "B")                                  # B asks nothing of heavy (rubric v11)
        self.assertTrue(g["provisional"])
        self.assertEqual(g["missing"], ["heavy.tap", "heavy.scroll", "heavy.updates", "heavy.load", "heavy.camera", "heavy.blocking",
                                        "heavy.dialog"])

    def test_nothing_measured_is_e_and_provisional(self):
        g = G.grade({}, None)
        self.assertEqual(g["grade"], "E")
        self.assertTrue(g["provisional"])
        self.assertIn("start", g["missing"])


class Capacity(unittest.TestCase):
    def stats(self, p95, jank=0):
        return {"n": 120, "p95_ms": p95, "jank_pct": jank, "frozen_pct": 0}

    def test_largest_step_before_the_first_miss(self):
        steps = [(1, self.stats(16.67)), (2, self.stats(16.67)), (4, self.stats(33.33, 20)),
                 (8, self.stats(16.67)), (16, self.stats(50, 80))]
        self.assertEqual(G.capacity(steps, {GOOD}), 2)
        self.assertEqual(G.capacity(steps, {GOOD, NI}), 8)

    def test_no_step_held(self):
        self.assertEqual(G.capacity([(1, self.stats(50, 90))], {GOOD}), 0)


class MemoryBudget(unittest.TestCase):
    def test_budget_is_a_share_of_ram(self):
        b = {"app_pss_max_pct_of_ram": 50, "device_available_min_pct": 15}
        mem = {"mem_total_kb": 2_000_000, "app_pss_peak_kb": 900_000, "mem_available_min_kb": 400_000}
        r = G.memory_budget(mem, b)
        self.assertTrue(r["ok"])
        self.assertEqual(r["checks"]["app_pss_peak"]["budget_kb"], 1_000_000)
        r = G.memory_budget(dict(mem, app_pss_peak_kb=1_100_000), b)
        self.assertFalse(r["ok"])
        r = G.memory_budget(dict(mem, mem_available_min_kb=250_000), b)
        self.assertFalse(r["checks"]["device_available_min"]["ok"])

    def test_not_ok_when_a_budgeted_value_is_missing(self):
        b = {"app_pss_max_pct_of_ram": 50, "device_available_min_pct": 15}
        r = G.memory_budget({"mem_total_kb": 2_000_000, "app_pss_peak_kb": 900_000, "mem_available_min_kb": None}, b)
        self.assertIsNone(r["ok"])
        r = G.memory_budget({"mem_total_kb": 2_000_000, "app_pss_peak_kb": 1_500_000, "mem_available_min_kb": None}, b)
        self.assertFalse(r["ok"])

    def test_a_frame_override_may_name_one_key(self):
        default = {"ram": {"app_pss_max_pct_of_ram": 50, "device_available_min_pct": 15}, "panes": {}}
        mirror = {"ram": {"app_pss_max_pct_of_ram": 60}, "panes": {"assist": {"ram_pss_max_kb": 1000}}}
        self.assertEqual(G.frame_budget(default, mirror),
                         {"ram": {"app_pss_max_pct_of_ram": 60, "device_available_min_pct": 15}, "panes": mirror["panes"]})
        self.assertEqual(G.frame_budget(default), default)

    def test_the_s1_owns_its_budgets(self):
        """#68: the RAM budgets per frame and per pane are in the frame's own config."""
        root = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "..", "..")
        with open(os.path.join(root, "frames", "aqara-s1-plus", "budgets.json")) as f:
            s1 = json.load(f)
        self.assertEqual(set(s1["ram"]), {"app_pss_max_pct_of_ram", "device_available_min_pct"})
        switchable = {k for k, v in s1["panes"].items() if v.get("switch")}
        self.assertEqual(switchable, {"assist", "sendspin", "wall-base", "time-zone", "diagnostics"})
        for k in switchable:
            self.assertIsInstance(s1["panes"][k]["ram_pss_max_kb"], int)
        # Every pane in the S1 app's code (shared panes + frames/aqara-s1-plus) is in the frame's file, so a new
        # one can't be left out of RAM or size.
        ids = pane_ids_in(main_sources(root, frame="aqara-s1-plus"))
        self.assertIn("camera", ids, "a pane declared by a constant is found")
        self.assertEqual(set(), ids - set(s1["panes"]), "panes in the code without a budget in budgets.json")
        self.assertEqual(set(s1["panes"]), ids)
        # #67 gave every pane a switch: the radio's is its mode, and timers come with voice. The Bluetooth
        # proxy has one, but only scans while HA listens, which the reference run doesn't (#121). The S1
        # has no camera, so the camera pane can't run there (#117). Notifications is off by default and
        # idle until a notify call (#118). Video is off by default and idle until a play call.
        unswitched = {"radio", "timers", "bluetooth-proxy", "camera", "notifications", "video"}
        self.assertEqual({k for k, v in s1["panes"].items() if v.get("not_switched")}, unswitched)
        self.assertEqual(set(s1["panes"]), switchable | unswitched)

    def test_pane_ids_are_found_however_they_are_declared(self):
        """A pane's id as a literal, as its own `const val ID`, or as another class's (CameraPane.ID)."""
        d = tempfile.mkdtemp()
        files = {
            "Literal.kt": 'class LiteralPane : Pane {\n    override val id = "literal"\n}\n',
            "Own.kt": 'class OwnPane : Pane {\n    override val id = ID\n    companion object {\n        const val ID = "own"\n    }\n}\n',
            "Other.kt": 'class OtherDefinition : PaneDefinition {\n    override val id = OwnPane.ID\n}\n',
            "Far.kt": 'class FarPane : Pane {\n    override val id = FarPane.ID\n    companion object { const val ID = "far" }\n}\n',
        }
        for name, text in files.items():
            with open(os.path.join(d, name), "w") as f:
                f.write(text)
        self.assertEqual(pane_ids_in(d), {"literal", "own", "far"})
        with open(os.path.join(d, "Lost.kt"), "w") as f:
            f.write("class LostPane : Pane {\n    override val id = Nowhere.ID\n}\n")
        with self.assertRaises(AssertionError):
            pane_ids_in(d)

    def test_a_pane_over_its_budget(self):
        n3 = {"pss_tolerance_kb": 4_000, "samples_on": 3, "samples_off": 3}
        r = G.pane_budgets([dict(n3, id="assist", pss_kb=60_000), dict(n3, id="sendspin", pss_kb=20_000), dict(n3, id="x", pss_kb=1)],
                           {"assist": {"ram_pss_max_kb": 49152}, "sendspin": {"ram_pss_max_kb": 49152}})
        self.assertEqual((r["assist"]["ok"], r["sendspin"]["ok"], r["x"]["ok"]), (False, True, None))

    def test_a_tolerance_wider_than_a_quarter_of_the_budget_is_not_measurable(self):
        """#186: s1p3's ±31.6 MB against 48 MB said "ok" for a share it couldn't place."""
        b = {"assist": {"ram_pss_max_kb": 49152}}
        def check(pss, tol, n=3):
            r = G.pane_budgets([{"id": "assist", "pss_kb": pss, "pss_tolerance_kb": tol, "samples_on": n, "samples_off": n}], b)
            return r["assist"]["measurable"], r["assist"]["ok"]
        self.assertEqual(check(5_300, 32_400), (False, None))
        self.assertEqual(check(5_300, 12_288), (True, True))
        self.assertEqual(check(60_000, 8_700), (True, False))

    def test_a_budget_verdict_needs_three_samples_a_side(self):
        r = G.pane_budgets([{"id": "assist", "pss_kb": 5_300, "pss_tolerance_kb": 0, "samples_on": 3, "samples_off": 2}],
                           {"assist": {"ram_pss_max_kb": 49152}})["assist"]
        self.assertEqual((r["measurable"], r["ok"]), (False, None))
        r = G.pane_budgets([{"id": "assist", "pss_kb": 5_300, "pss_tolerance_kb": None, "samples_on": 1, "samples_off": 1}],
                           {"assist": {"ram_pss_max_kb": 49152}})["assist"]
        self.assertEqual((r["measurable"], r["ok"]), (False, None))


class SharedRules(unittest.TestCase):
    def test_band_cases_the_page_also_checks(self):
        with open(os.path.join(HERE, "band-cases.json")) as f:
            for c in json.load(f):
                with self.subTest(c["name"]):
                    self.assertEqual(G.frame_band(c["stats"]), c["band"])

    def test_frame_bounds_are_one_and_two_frames_plus_slack(self):
        r = G.RUBRIC
        self.assertAlmostEqual(r["metrics"]["frame_p95_ms"]["good_max"], r["one_frame_ms"] + r["vsync_slack_ms"], places=2)
        self.assertAlmostEqual(r["metrics"]["frame_p95_ms"]["poor_above"], 2 * r["one_frame_ms"] + r["vsync_slack_ms"], places=2)


class FrameStats(unittest.TestCase):
    def test_matches_the_shared_cases(self):
        with open(os.path.join(HERE, "stats-cases.json")) as f:
            for c in json.load(f):
                with self.subTest(c["name"]):
                    self.assertEqual(P.frame_stats(c["intervals"], c["vsync_ms"]), c["expect"])




class SharedCases(unittest.TestCase):
    """test/grade-cases.json: the same boundaries grade.ts must meet (grade.test.mjs)."""

    @classmethod
    def setUpClass(cls):
        with open(os.path.join(HERE, "grade-cases.json")) as f:
            cls.data = json.load(f)

    def test_bands(self):
        for c in self.data["bands"]:
            with self.subTest(**c):
                self.assertEqual(G.band(c["value"], G.METRICS[c["metric"]]), c["band"])

    def test_letters_and_levels(self):
        for c in self.data["cases"]:
            with self.subTest(c["name"]):
                g = G.grade(c["tiers"], c["start_ms"], touch=c.get("touch", True))   # touch: false, rubric 2
                got = {k: g[k] for k in c["expect"] if k != "limits" and k in g}
                got["limits"] = G.next_limits(g)
                self.assertEqual(got, c["expect"])
                # Only when something is missing and it can't change the letter (grade.ts the same).
                self.assertEqual("missing_settled_by" in g, "missing_settled_by" in c["expect"])

    def test_missing_makes_it_provisional_only_when_it_could_change_the_letter(self):
        """The shared cases cover each side of the rule: missing on a page that already fails a measured task (not
        provisional, and why), missing that alone holds back the next letter, a missing restart that could cap the
        letter, and one that can't."""
        by = {c["name"]: c["expect"] for c in self.data["cases"]}
        settled = by["missing, can't change the letter: heavy's camera not measured, heavy already fails on blocking: "
                     "B, not provisional"]
        self.assertEqual((settled["grade"], settled["provisional"], settled["missing"]), ("B", False, ["heavy.camera"]))
        self.assertEqual(settled["missing_settled_by"],
                         {"capped_by_start": False, "limits": [{"page": "heavy", "needs": "good", "tasks": ["blocking"]}]})
        alone = by["missing, alone holds back the next letter: heavy's camera not measured, the rest premium: B, provisional"]
        self.assertEqual((alone["grade"], alone["provisional"], alone["missing"]), ("B", True, ["heavy.camera"]))
        start = by["missing restart, could cap the letter at C: A+, provisional"]
        self.assertEqual((start["grade"], start["provisional"], start["missing"]), ("A+", True, ["start"]))
        low = by["missing restart, can't change a D (the cap never raises a letter): not provisional"]
        self.assertEqual((low["grade"], low["provisional"], low["missing"]), ("D", False, ["start"]))
        capped = by["missing, can't change the letter: heavy's camera not measured, a slow restart caps it at C: "
                    "not provisional"]
        self.assertEqual((capped["grade"], capped["provisional"], capped["missing_settled_by"]),
                         ("C", False, {"capped_by_start": True, "limits": []}))
        for c in self.data["cases"]:
            if "provisional" in c["expect"] and not c["expect"].get("missing"):
                self.assertFalse(c["expect"]["provisional"], c["name"])

    def test_the_name_lives_in_rubric_json(self):
        self.assertEqual((G.NAME, G.RUBRIC["name"]), ("Clarity", "Clarity"))

    def test_the_rules_come_from_rubric_json(self):
        self.assertEqual(self.data["rubric_version"], G.RUBRIC_VERSION)
        self.assertEqual([l for l, _, _ in G.LETTERS], [l["letter"] for l in G.RUBRIC["grade"]["letters"]])
        self.assertEqual(G.START_CAP, G.RUBRIC["grade"]["start_cap"]["letter"])

    def test_scroll_levels(self):
        for c in self.data["scroll_levels"]:
            self.assertEqual(G.scroll_level(c["stats"]), c["level"], c["name"])
        for c in self.data["update_levels"]:
            self.assertEqual(G.update_level(c["run"]), c["level"], c["name"])
        for c in self.data["median_levels"]:
            self.assertEqual(G.median_level(c["levels"]), c["level"], c)
        for c in self.data["camera_levels"]:
            self.assertEqual(G.camera_level(c["run"]), c["level"], c["name"])
        self.assertTrue(self.data["dialog_levels"])
        for c in self.data["dialog_levels"]:
            self.assertEqual(G.dialog_level(c["run"]), c["level"], c["name"])

    def test_frames_and_median_bands(self):
        for c in self.data["frames"]:
            self.assertEqual(G.frame_band(c["stats"]), c["band"], c)
        for c in self.data["median_bands"]:
            self.assertEqual(G.median_band(c["bands"]), c["band"], c)


if __name__ == "__main__":
    unittest.main()
