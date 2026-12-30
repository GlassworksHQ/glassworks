"""The Mirror camera trial is one view and can never publish a letter."""
import os
import sys
import tempfile
import unittest

sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
import mirror_camera as M  # noqa: E402
import summary  # noqa: E402
from test_runner import vitro_run  # noqa: E402


class MirrorCamera(unittest.TestCase):
    def test_no_trial_in_old_build_cannot_publish_even_with_provisional(self):
        with tempfile.TemporaryDirectory() as tmp:
            proc, _, _, _, rep = vitro_run(
                tmp, "--engine", "vitro", "--frame", "lululemon-mirror-1.1", "--skip-real-use",
                FAKE_VITRO="true", FAKE_VITRO_CAMERAS="web_rtc", GW_PERF_MIRROR_CAMERA="surface")
            self.assertEqual(proc.returncode, 0, proc.stderr[-1000:])
            self.assertIsNone(rep["grade"]["grade"])
            self.assertIn("Mirror", rep["grade"]["refused"])
            self.assertEqual(rep["detail"]["mirror_camera"][0]["error"], "trial not confirmed")
            with self.assertRaises(summary.Refused):
                summary.summarise(rep, allow_provisional=True)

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
        trial = dict(arm="surface", warm=True, missed=0, window_frames=500, window_fps=16.7, command_ms_s=80)
        entry = dict(camera=dict(mirror_trial=trial, streams=[dict(frames=447)]), input=dict(taps=10, inp_ms=130))
        run = dict(run=1, tiers=dict(typical=entry), mirror_layer=dict(layer="video", presents=440))
        row = M.row("surface", run)
        self.assertIsNone(row["error"])
        self.assertIn("447 | video | 440", "\n".join(M.markdown([row])))
        self.assertIsNotNone(M.row("texture", run)["error"])
        trial["missed"] = 1
        self.assertIsNotNone(M.row("surface", run)["error"])
        trial["fallback"] = "scroll"
        self.assertEqual(M.row("surface", run)["error"], "scroll")
