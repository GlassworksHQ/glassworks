"""split.py on made-up Kotlin in a temporary tree, and the real move map against the sources it was written for.

What it touches: temporary folders only; the last test reads the engine's card sources (no writes).

    python3 -m unittest discover -s tools/vitro-refactor/test
"""
import io
import json
import os
import shutil
import sys
import tempfile
import unittest
from contextlib import redirect_stdout

HERE = os.path.dirname(os.path.abspath(__file__))
TOOL = os.path.dirname(HERE)
ROOT = os.path.dirname(os.path.dirname(TOOL))
sys.path.insert(0, TOOL)
import split  # noqa: E402

DIR = "engines/x/src/main/java/p/cards"
LICENCE = "/* SPDX-License-Identifier: MPL-2.0 */"
OTHER_LICENCE = "/* SPDX-License-Identifier: MIT\n * Ported from somewhere. */"

BIG = LICENCE + """

package p.cards

import android.view.View
import android.widget.TextView
import kotlin.math.max
import kotlin.properties.getValue
import p.ui.Unused

// File-level prose about the old file.

/** The first card. */
class FirstCardView(val v: View) {
    fun width() = max(1, 2)
}

/** Shared by both cards: becomes internal. */
private fun helper(t: TextView): Int = 1

private const val ONLY_SECOND = 3

class SecondCardView {
    val lazyThing by lazy { 1 }
    fun go(t: TextView) = helper(t) + ONLY_SECOND
}
"""


def entries(*rows):
    return [dict(zip(("decl", "to", "visibility", "rename"), r)) for r in rows]


def clean(es):
    return [{k: v for k, v in e.items() if v is not None} for e in es]


class SplitTest(unittest.TestCase):
    def setUp(self):
        self.root = tempfile.mkdtemp()
        self.addCleanup(shutil.rmtree, self.root)
        os.makedirs(os.path.join(self.root, DIR))

    def put(self, name, text):
        with open(os.path.join(self.root, DIR, name), "w", encoding="utf-8", newline="") as fh:
            fh.write(text)

    def get(self, name):
        with open(os.path.join(self.root, DIR, name), encoding="utf-8", newline="") as fh:
            return fh.read()

    def has(self, name):
        return os.path.exists(os.path.join(self.root, DIR, name))

    def run_split(self, mapping, *args):
        path = os.path.join(self.root, "map.json")
        data = {"_about": "test", "_steps": {"1a": [DIR + "/" + k for k in mapping]}}
        data.update({DIR + "/" + k: clean(v) for k, v in mapping.items()})
        with open(path, "w", encoding="utf-8") as fh:
            json.dump(data, fh)
        out = io.StringIO()
        with redirect_stdout(out):
            code = split.main(["--map", path, "--root", self.root] + list(args))
        return code, out.getvalue()

    def big_map(self, **override):
        rows = {
            "FirstCardView": ("FirstCardView", "FirstCard.kt", None, None),
            "helper": ("helper", "CardHelpers.kt", "internal", None),
            "ONLY_SECOND": ("ONLY_SECOND", "SecondCard.kt", None, None),
            "SecondCardView": ("SecondCardView", "SecondCard.kt", None, None),
        }
        rows.update(override)
        return {"Big.kt": entries(*rows.values())}

    def test_moves_exact_lines_with_kdoc_and_deletes_the_source(self):
        self.put("Big.kt", BIG)
        code, out = self.run_split(self.big_map())
        self.assertEqual(code, 0, out)
        self.assertFalse(self.has("Big.kt"))
        first = self.get("FirstCard.kt")
        self.assertEqual(first, LICENCE + "\n\npackage p.cards\n\nimport android.view.View\nimport kotlin.math.max\n"
                         "import kotlin.properties.getValue\n\n/** The first card. */\nclass FirstCardView(val v: View) {\n"
                         "    fun width() = max(1, 2)\n}\n")
        self.assertNotIn("File-level prose", first)
        self.assertIn("file-level prose not copied", out)

    def test_widens_and_keeps_neighbours_spacing(self):
        self.put("Big.kt", BIG)
        self.run_split(self.big_map())
        helpers = self.get("CardHelpers.kt")
        self.assertIn("/** Shared by both cards: becomes internal. */\ninternal fun helper(t: TextView): Int = 1\n", helpers)
        self.assertIn("import android.widget.TextView", helpers)
        second = self.get("SecondCard.kt")
        # ONLY_SECOND and SecondCardView were neighbours: their blank line is the source's own.
        self.assertIn("private const val ONLY_SECOND = 3\n\nclass SecondCardView {", second)
        self.assertTrue(second.endswith("}\n") and not second.endswith("\n\n"))

    def test_prunes_imports_but_never_operator_or_delegate_ones(self):
        self.put("Big.kt", BIG)
        self.run_split(self.big_map())
        second = self.get("SecondCard.kt")
        self.assertIn("import kotlin.properties.getValue", second)  # `by lazy` uses it without naming it
        self.assertNotIn("import p.ui.Unused", second)
        self.assertNotIn("import kotlin.math.max", second)

    def test_check_writes_nothing(self):
        self.put("Big.kt", BIG)
        code, out = self.run_split(self.big_map(), "--check")
        self.assertEqual(code, 0, out)
        self.assertTrue(self.has("Big.kt"))
        self.assertFalse(self.has("FirstCard.kt"))
        self.assertIn("FirstCard.kt (new): FirstCardView", out)
        self.assertIn("private -> internal: helper", out)

    def test_refuses_a_declaration_missing_from_the_map(self):
        self.put("Big.kt", BIG)
        m = self.big_map()
        m["Big.kt"] = [e for e in m["Big.kt"] if e["decl"] != "ONLY_SECOND"]
        code, out = self.run_split(m)
        self.assertEqual(code, 1)
        self.assertIn("ONLY_SECOND (line", out)
        self.assertIn("isn't in the move map", out)
        self.assertTrue(self.has("Big.kt"))
        self.assertFalse(self.has("FirstCard.kt"))

    def test_refuses_a_map_entry_the_file_lacks(self):
        self.put("Big.kt", BIG)
        m = self.big_map()
        m["Big.kt"].append({"decl": "GhostCardView", "to": "Ghost.kt"})
        code, out = self.run_split(m)
        self.assertEqual(code, 1)
        self.assertIn("names GhostCardView, which the file doesn't declare", out)

    def test_refuses_a_private_declaration_left_behind(self):
        self.put("Big.kt", BIG)
        m = self.big_map(helper=("helper", "CardHelpers.kt", None, None))
        code, out = self.run_split(m)
        self.assertEqual(code, 1)
        self.assertIn("helper stays private in CardHelpers.kt, but SecondCardView uses it", out)

    def test_refuses_widening_a_declaration_that_isnt_private(self):
        self.put("Big.kt", BIG)
        m = self.big_map(FirstCardView=("FirstCardView", "FirstCard.kt", "internal", None))
        code, out = self.run_split(m)
        self.assertEqual(code, 1)
        self.assertIn("isn't private", out)

    def test_refuses_widening_onto_a_name_another_file_declares(self):
        self.put("Big.kt", BIG)
        self.put("Other.kt", LICENCE + "\n\npackage p.cards\n\nprivate fun helper(x: Int) = x\n")
        code, out = self.run_split(self.big_map())
        self.assertEqual(code, 1)
        self.assertIn("would share the name helper with", out)

    def test_refuses_widening_when_the_module_has_star_imports(self):
        self.put("Big.kt", BIG)
        self.put("Other.kt", LICENCE + "\n\npackage p.other\n\nimport p.cards.*\n\nfun other() = 1\n")
        code, out = self.run_split(self.big_map())
        self.assertEqual(code, 1)
        self.assertIn("star imports", out)

    def test_rename_changes_the_declaration_and_calls_only(self):
        text = LICENCE + """

package p.cards

/** The graph [label]: no scaling. */
private fun label(n: Int): String = "g$n"

class GraphCardView {
    val a = label(1)
    val b = listOf(1).map(::label)
    val c = other.label(2)
    val label = "a property, not a call"
}
"""
        self.put("Graph.kt", text)
        m = {"Graph.kt": entries(("label", "CardText.kt", "internal", "graphLabel"), ("GraphCardView", "GraphCard.kt", None, None))}
        code, out = self.run_split(m)
        self.assertEqual(code, 0, out)
        self.assertIn("internal fun graphLabel(n: Int)", self.get("CardText.kt"))
        self.assertIn("/** The graph [label]: no scaling. */", self.get("CardText.kt"))
        card = self.get("GraphCard.kt")
        self.assertIn("val a = graphLabel(1)", card)
        self.assertIn("map(::graphLabel)", card)
        self.assertIn("other.label(2)", card)
        self.assertIn("val label = ", card)
        self.assertIn("renamed label -> graphLabel (3 site(s)", out)

    def test_refuses_a_rename_a_member_function_would_shadow(self):
        text = LICENCE + """

package p.cards

private fun label(n: Int): String = "g$n"

class GraphCardView {
    private fun label(n: Int): String = "member"
    val a = label(1)
}
"""
        self.put("Graph.kt", text)
        m = {"Graph.kt": entries(("label", "CardText.kt", "internal", "graphLabel"), ("GraphCardView", "GraphCard.kt", None, None))}
        code, out = self.run_split(m)
        self.assertEqual(code, 1)
        self.assertIn("another `fun label(`", out)

    def test_refuses_a_rename_that_would_touch_a_string_or_comment(self):
        text = LICENCE + """

package p.cards

private fun label(n: Int): String = "g$n"

class GraphCardView {
    // label(…) draws it
    val a = label(1)
}
"""
        self.put("Graph.kt", text)
        m = {"Graph.kt": entries(("label", "CardText.kt", "internal", "graphLabel"), ("GraphCardView", "GraphCard.kt", None, None))}
        code, out = self.run_split(m)
        self.assertEqual(code, 1)
        self.assertIn("in a comment or a string", out)

    def test_appends_to_an_existing_target_and_adds_imports(self):
        self.put("CardHelpers.kt", LICENCE + "\n\npackage p.cards\n\nimport android.graphics.Color\n\nfun older() = Color.RED\n")
        self.put("Big.kt", BIG)
        code, out = self.run_split(self.big_map())
        self.assertEqual(code, 0, out)
        helpers = self.get("CardHelpers.kt")
        self.assertIn("import android.graphics.Color\nimport android.widget.TextView\n", helpers)
        self.assertLess(helpers.index("fun older()"), helpers.index("internal fun helper("))
        self.assertIn("CardHelpers.kt (appended)", out)

    def test_refuses_appending_under_another_licence(self):
        self.put("CardHelpers.kt", OTHER_LICENCE + "\n\npackage p.cards\n\nfun older() = 1\n")
        self.put("Big.kt", BIG)
        code, out = self.run_split(self.big_map())
        self.assertEqual(code, 1)
        self.assertIn("licence header differs", out)

    def test_refuses_appending_a_name_the_target_has(self):
        self.put("CardHelpers.kt", LICENCE + "\n\npackage p.cards\n\nprivate fun helper(x: Int) = x\n")
        self.put("Big.kt", BIG)
        code, out = self.run_split(self.big_map())
        self.assertEqual(code, 1)  # the module check sees it first
        self.assertIn("helper", out)

    def test_keeps_declarations_mapped_to_the_source_itself(self):
        self.put("Big.kt", BIG)
        m = self.big_map(FirstCardView=("FirstCardView", "Big.kt", None, None))
        code, out = self.run_split(m)
        self.assertEqual(code, 0, out)
        big = self.get("Big.kt")
        self.assertIn("class FirstCardView", big)
        self.assertNotIn("SecondCardView", big)
        self.assertNotIn("import p.ui.Unused", big)
        self.assertIn("// File-level prose about the old file.", big)  # a kept file keeps its own header

    def test_moves_a_whole_file_byte_for_byte(self):
        self.put("Big.kt", BIG)
        m = {"Big.kt": entries(*[(n, "Renamed.kt", None, None) for n in ("FirstCardView", "helper", "ONLY_SECOND", "SecondCardView")])}
        code, out = self.run_split(m)
        self.assertEqual(code, 0, out)
        self.assertEqual(self.get("Renamed.kt"), BIG)
        self.assertFalse(self.has("Big.kt"))
        self.assertIn("byte for byte", out)

    def test_several_sources_build_on_each_other(self):
        self.put("Big.kt", BIG)
        self.put("Small.kt", LICENCE + "\n\npackage p.cards\n\nimport android.view.View\n\nfun smallThing(v: View) = v\n")
        m = self.big_map()
        m["Small.kt"] = entries(("smallThing", "CardHelpers.kt", None, None))
        code, out = self.run_split(m, "--check")
        self.assertEqual(code, 0, out)
        self.assertIn("CardHelpers.kt (new)", out)
        self.assertIn("CardHelpers.kt (appended): smallThing", out)

    def test_the_parser_is_affected_py(self):
        import affected
        self.assertIs(split.decls_kinds, affected.decls_kinds)


SOURCES = os.path.join(ROOT, "engines/engine-vitro/src/main/java/dev/glassworks/engine/vitro/cards")


@unittest.skipUnless(os.path.isfile(os.path.join(SOURCES, "CoreCards.kt")), "the card files are split already")
class RealMapTest(unittest.TestCase):
    def test_the_map_plans_every_declaration_with_no_refusal(self):
        out = io.StringIO()
        with redirect_stdout(out):
            code = split.main(["--check"])
        self.assertEqual(code, 0, out.getvalue())
        self.assertIn("9 of 9 source file(s) planned", out.getvalue())

    def test_the_map_widens_the_plans_nineteen_and_renames_the_two_labels(self):
        files, steps = split.load_map(split.MAP)
        widened = sorted(e.get("rename") or e["decl"] for v in files.values() for e in v if e.get("visibility") == "internal")
        self.assertEqual(len(widened), 19)
        renames = sorted((e["decl"], e["rename"]) for v in files.values() for e in v if e.get("rename"))
        self.assertEqual(renames, [("label", "graphLabel"), ("label", "mushroomLabel")])
        self.assertEqual(list(steps), ["1a", "1b", "1c", "1d", "1e", "1f", "1g", "1h"])


if __name__ == "__main__":
    unittest.main()
