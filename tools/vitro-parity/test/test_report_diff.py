"""python3 -m unittest discover -s tools/vitro-parity/test

Which host parity results move between two runs (report_diff.py, #3008): a verdict, or a pass's detail (its reasons, a
text found, elided, described, wrapped or moved, an extra or missing text), and the refs only one run has. And CI
uploads the host harness's report.json alone on every run that finishes, so a pull request's run has one to diff."""
import json
import os
import pathlib
import sys
import tempfile
import unittest

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, os.path.dirname(HERE))
import report_diff as D  # noqa: E402

ROOT = pathlib.Path(HERE).resolve().parents[2]


def text(t="Kitchen", **kw):
    return {"text": t, "sizeHa": 14, "sizeVitro": 14, "dx": 0.25, "dy": -0.5, **kw}


def result(case="tile", frame="s1", status="match", reasons=(), texts=None, **kw):
    return {"frame": frame, "case": case, "status": status, "reasons": list(reasons),
            "missingTexts": [], "extraTexts": [], "texts": [text()] if texts is None else texts, **kw}


def report(*results):
    return {"haVersion": "2026.12.0b2", "results": list(results)}


class Moves(unittest.TestCase):
    def test_the_same_results_move_nothing(self):
        d = D.diff(report(result(), result("clock")), report(result(), result("clock")))
        self.assertEqual(([], [], [], []), (d.verdicts, d.details, d.only_base, d.only_head))
        self.assertEqual(2, d.compared)
        self.assertIn("none moved", D.markdown(d))

    def test_a_verdict_change(self):
        d = D.diff(report(result()), report(result(status="drift", reasons=["bounds 3.1 px > 2 px"])))
        self.assertEqual([("s1/tile", "match", "drift", ["bounds 3.1 px > 2 px"])], d.verdicts)
        self.assertEqual([], d.details, "a verdict change is listed once, as a verdict")
        self.assertIn("`s1/tile`: match → drift", D.markdown(d))

    def test_a_reason_change_on_the_same_verdict_is_a_detail(self):
        d = D.diff(report(result(status="drift", reasons=["bounds 3.1 px > 2 px"])),
                   report(result(status="drift", reasons=["bounds 3.4 px > 2 px"])))
        self.assertEqual([], d.verdicts)
        self.assertEqual([("s1/tile", "reasons", ["bounds 3.1 px > 2 px"], ["bounds 3.4 px > 2 px"])], d.details)

    def test_a_text_found_or_lost(self):
        lost = text(sizeVitro=None, dx=None, dy=None)
        d = D.diff(report(result()), report(result(texts=[lost])))
        self.assertEqual([("s1/tile", "“Kitchen” found", True, False)], d.details)

    def test_a_text_elided_described_or_wrapped(self):
        for field, value in (("elided", True), ("described", True), ("wrap", "“Kitchen”: line 2 starts …")):
            d = D.diff(report(result()), report(result(texts=[text(**{field: value})])))
            self.assertEqual([("s1/tile", f"“Kitchen” {field}", None, value)], d.details, field)

    def test_a_text_moves_past_the_tolerance_only(self):
        near = text(dy=-0.5 + D.TOLERANCE / 2)
        far = text(dy=-0.5 + D.TOLERANCE * 2)
        self.assertEqual([], D.diff(report(result()), report(result(texts=[near]))).details)
        self.assertEqual([("s1/tile", "“Kitchen” dy", -0.5, far["dy"])], D.diff(report(result()), report(result(texts=[far]))).details)
        side = text(dx=0.25 + D.TOLERANCE * 2)
        self.assertEqual([("s1/tile", "“Kitchen” dx", 0.25, side["dx"])], D.diff(report(result()), report(result(texts=[side]))).details)

    def test_two_thousandths_of_a_css_px_move_a_text(self):
        # The tolerance is the harness's float noise, far under a device pixel: 0.002 CSS px moves, 0.0005 doesn't.
        self.assertEqual(1, len(D.diff(report(result()), report(result(texts=[text(dy=-0.498)]))).details))
        self.assertEqual(0, len(D.diff(report(result()), report(result(texts=[text(dy=-0.4995)]))).details))

    def test_a_position_only_one_run_has(self):
        # HA cuts a text across in one run only: found in both, its dx (unknown where HA cuts it) on one side.
        cut = text(dx=None)
        self.assertEqual([("s1/tile", "“Kitchen” dx", 0.25, None)], D.diff(report(result()), report(result(texts=[cut]))).details)

    def test_an_extra_or_missing_text(self):
        d = D.diff(report(result()), report(result(extraTexts=["Hall"], missingTexts=["Den"])))
        self.assertEqual([("s1/tile", "missingTexts", [], ["Den"]), ("s1/tile", "extraTexts", [], ["Hall"])], d.details)

    def test_a_ref_only_one_run_has(self):
        d = D.diff(report(result(), result("gauge")), report(result(), result("clock")))
        self.assertEqual((["s1/gauge"], ["s1/clock"]), (d.only_base, d.only_head))
        self.assertEqual(1, d.compared)

    def test_a_different_text_set_is_one_detail(self):
        # A reference recaptured between the runs: its texts aren't comparable one by one.
        d = D.diff(report(result()), report(result(texts=[text("Hall")])))
        self.assertEqual([("s1/tile", "texts", ["Kitchen"], ["Hall"])], d.details)

    def test_a_pipe_in_a_text_stays_in_its_table_cell(self):
        d = D.diff(report(result(texts=[text("A | B")])), report(result(texts=[text("A | B", elided=True)])))
        row = [line for line in D.markdown(d).splitlines() if line.startswith("| `s1/tile`")]
        self.assertEqual(["| `s1/tile` | “A \\| B” elided | None | True |"], row)

    def test_a_pipe_in_a_base_or_head_value_stays_in_its_table_cell(self):
        d = D.diff(report(result(texts=[text("A | B")])), report(result(texts=[text("C | D")])))
        row = [line for line in D.markdown(d).splitlines() if line.startswith("| `s1/tile`")]
        self.assertEqual(["| `s1/tile` | texts | ['A \\| B'] | ['C \\| D'] |"], row)


class Runs(unittest.TestCase):
    def test_a_folder_of_chunked_runs_reads_as_one(self):
        with tempfile.TemporaryDirectory() as base, tempfile.TemporaryDirectory() as head:
            for root, status in ((base, "match"), (head, "drift")):
                for i, case in enumerate(("tile", "clock")):
                    os.makedirs(os.path.join(root, f"chunk-{i}"))
                    json.dump(report(result(case, status=status if case == "clock" else "match")),
                              open(os.path.join(root, f"chunk-{i}", "report.json"), "w"))
            d = D.diff(D.load(base), D.load(head))
        self.assertEqual(2, d.compared)
        self.assertEqual([("s1/clock", "match", "drift", [])], d.verdicts)

    def test_a_missing_or_empty_run_is_refused_not_read_as_clean(self):
        # A wrong -D or a run whose report never uploaded would otherwise diff 0 refs and print "none moved".
        with tempfile.TemporaryDirectory() as t:
            good = os.path.join(t, "good.json")
            json.dump(report(result()), open(good, "w"))
            empty_dir = os.path.join(t, "nothing-here")
            os.makedirs(os.path.join(empty_dir, "logs"))
            no_results = os.path.join(t, "no-results.json")
            json.dump(report(), open(no_results, "w"))
            for name, bad, said in (("a missing path", os.path.join(t, "nope"), "no such file or folder"),
                                    ("a folder with no report.json", empty_dir, "no report.json under"),
                                    ("a report with no results", no_results, "no results in")):
                for side, argv in (("base", [bad, good]), ("head", [good, bad])):
                    with self.subTest(name, side=side):
                        with self.assertRaises(SystemExit) as e:
                            D.main(argv)
                        self.assertIsInstance(e.exception.code, str, f"{name} as the {side}: exits non-zero with a message")
                        self.assertIn(said, e.exception.code)
                        self.assertIn(bad, e.exception.code)

    def test_a_ref_in_two_chunks_is_refused_with_both_files(self):
        # Overlapping chunks: which copy wins would depend on file order, so name the ref and where it came from.
        with tempfile.TemporaryDirectory() as t:
            for i, status in enumerate(("match", "drift")):
                os.makedirs(os.path.join(t, f"chunk-{i}"))
                json.dump(report(result(), result(f"only-{i}", status=status)),
                          open(os.path.join(t, f"chunk-{i}", "report.json"), "w"))
            with self.assertRaises(SystemExit) as e:
                D.main([t, t])
        self.assertIsInstance(e.exception.code, str)
        self.assertIn("s1/tile", e.exception.code)
        self.assertIn(os.path.join(t, "chunk-0", "report.json"), e.exception.code)
        self.assertIn(os.path.join(t, "chunk-1", "report.json"), e.exception.code)

    def test_the_command_prints_the_markdown(self):
        with tempfile.TemporaryDirectory() as t:
            a, b = os.path.join(t, "a.json"), os.path.join(t, "b.json")
            json.dump(report(result()), open(a, "w"))
            json.dump(report(result(status="regression", reasons=["pixels 9% > 2%"])), open(b, "w"))
            out = D.main([a, b])
        self.assertIn("`s1/tile`: match → regression", out)


class Workflow(unittest.TestCase):
    def test_ci_uploads_the_host_report_alone_on_every_finished_run(self):
        wf = (ROOT / ".github/workflows/pr.yml").read_text()
        at = wf.index("name: vitro-parity-host-report")
        step = wf[wf.rindex("- uses: actions/upload-artifact@", 0, at):]
        step = step[:step.index("\n      - ", 1)]
        cond = step.split("if:", 1)[1].split("\n", 1)[0]
        self.assertIn("!cancelled()", cond)
        self.assertIn("matrix.shard == 'engine-vitro-parity'", cond)
        self.assertNotIn("failure()", cond)
        self.assertNotIn("event_name", cond, "a passing pull request uploads it too")
        path = step.split("path:", 1)[1].split("\n", 1)[0].strip()
        self.assertEqual("engines/engine-vitro/build/reports/vitro-parity/report.json", path, "the report alone, no images")


if __name__ == "__main__":
    unittest.main()
