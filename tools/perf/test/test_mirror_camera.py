"""The Mirror camera trial is one view and can never publish a letter."""
import json
import os
from pathlib import Path
import sys
import tempfile
import unittest

sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
import mirror_camera as M  # noqa: E402
import report  # noqa: E402
import summary  # noqa: E402
from test_runner import vitro_run  # noqa: E402


class MirrorCamera(unittest.TestCase):
    def test_no_trial_in_old_build_cannot_publish_even_with_provisional(self):
        with tempfile.TemporaryDirectory() as tmp:
            proc, _, out, _, rep = vitro_run(
                tmp, "--engine", "vitro", "--frame", "lululemon-mirror-1.1", "--skip-real-use",
                FAKE_VITRO="true", FAKE_VITRO_CAMERAS="web_rtc", GW_PERF_MIRROR_CAMERA="surface")
            self.assertEqual(proc.returncode, 0, proc.stderr[-1000:])
            self.assertIsNone(rep["grade"]["grade"])
            self.assertIn("Mirror", rep["grade"]["refused"])
            self.assertEqual(rep["detail"]["mirror_camera"][0]["error"], "trial not confirmed")
            with self.assertRaises(summary.Refused):
                summary.summarise(rep, allow_provisional=True)
            self.assertFalse(list(Path(out).glob("idle-ref-idle-*.json")))
            # A trial marker in the app line alone still blocks grading, even after regrading.
            for filename in ("device.json", "refstart-1.json"):
                path = Path(out, filename)
                raw = json.loads(path.read_text())
                raw.pop("mirror_camera", None)
                if filename.startswith("refstart"):
                    raw["tiers"]["typical"]["camera"]["mirror_trial"] = {"arm": "surface"}
                path.write_text(json.dumps(raw))
            for rebuilt in (report.build(out), report.regrade_report(report.build(out))):
                self.assertIn("Mirror", rebuilt["grade"]["refused"])
                self.assertIsNone(rebuilt["grade"]["grade"])
                with self.assertRaises(summary.Refused):
                    summary.summarise(rebuilt, allow_provisional=True)

    def test_only_count_one_layer_with_continuous_coverage(self):
        entry = {"camera": {"mirror_trial": {"start_ns": 2_000_000}, "window_ms": 3}}
        for arm, layer in (("texture", "window"), ("surface", "video")):
            reads = M.LayerReads(arm)
            reads.add("a", [1_000_000, 2_000_000, 3_000_000])
            self.assertIsNone(reads.result(entry))
            reads.add("a", [3_000_000, 4_000_000, 5_000_000])
            self.assertEqual(reads.result(entry), {"layer": layer, "presents": 3, "max_gap_ms": 1.0})
            reads.add("b", [1_000_000, 5_000_000])
            self.assertIsNone(reads.result(entry))

    def test_visible_changes_are_independent_and_must_match_the_arm_and_window(self):
        sample = dict(arm="surface", window_ms=200, changes_ms=[10, 70, 140])
        self.assertEqual(M.visible(sample, "surface", 200), {"changes": 3, "max_gap_ms": 70})
        self.assertIsNone(M.visible(sample, "texture", 200))
        self.assertIsNone(M.visible(sample, "surface", 100))
        for bad in ([1, 1], [2, 1], [-1], [200], [None], [False]):
            self.assertIsNone(M.visible(dict(sample, changes_ms=bad), "surface", 200))

    def test_gapped_histories_are_unknown(self):
        reads = M.LayerReads("surface")
        reads.add("a", [1, 2])
        reads.add("a", [3, 4_000_000])
        self.assertIsNone(reads.result({"camera": {"mirror_trial": {"start_ns": 2}, "window_ms": 1}}))

    def test_fallback_or_partial_measurements_do_not_count(self):
        trial = dict(arm="surface", ready=True, warm=True, fallback=None, start_ns=1,
                     missed=0, window_frames=500, window_fps=16.7, command_ms_s=80)
        stream = dict(path="web_rtc", found=True, sessions=1, frames=447, occluded=False, separate=False)
        camera = dict(mirror_trial=trial, streams=[stream], path="web_rtc", window_ms=30000, expected=1, found=1, fps=15)
        entry = dict(camera=camera, input=dict(taps=10, inp_ms=130))
        layer = dict(layer="video", presents=440, max_gap_ms=150)
        run = dict(run=1, tiers=dict(typical=entry), mirror_layer=layer)
        for obj in (trial, stream, camera, entry["input"], layer):
            for field in list(obj):
                with self.subTest(field=field):
                    val = obj.pop(field)
                    self.assertIsNotNone(M.row("surface", run)["error"])
                    obj[field] = val
        for obj, key, bad in [(camera, "expected", 2), (stream, "occluded", True), (camera, "path", "hls"),
                              (layer, "layer", "window"), (trial, "command_ms_s", float("nan"))]:
            val = obj[key]
            obj[key] = bad
            self.assertIsNotNone(M.row("surface", run)["error"])
            obj[key] = val
        self.assertEqual(M.row("surface", run, {"arm": "texture"})["error"], "invalid visible sample")
        trial.update(arm="texture", warm=False)
        layer["layer"] = "window"
        self.assertIsNone(M.row("texture", run)["error"])
        trial.update(arm="surface", warm=True)
        layer["layer"] = "video"
        row = M.row("surface", run)
        self.assertIsNone(row["error"])
        self.assertIn("447 | video | 440", "\n".join(M.markdown([row])))
        self.assertIsNotNone(M.row("texture", run)["error"])
        trial["missed"] = 1
        self.assertIsNotNone(M.row("surface", run)["error"])
        trial["fallback"] = "scroll"
        self.assertEqual(M.row("surface", run)["error"], "scroll")
