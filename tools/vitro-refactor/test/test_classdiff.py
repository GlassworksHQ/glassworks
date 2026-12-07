"""classdiff.py's normalizing and comparing, on hand-written javap output (no JDK needed).

What it touches: nothing (temporary files only for the map test).

    python3 -m unittest discover -s tools/vitro-refactor/test
"""
import io
import json
import os
import sys
import tempfile
import unittest

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, os.path.dirname(HERE))
import classdiff  # noqa: E402

NULL_CHECK = """\
       0: aload_0
       1: ldc           #9                  // String t
       3: invokestatic  #15                 // Method kotlin/jvm/internal/Intrinsics.checkNotNullParameter:(Ljava/lang/Object;Ljava/lang/String;)V
"""


def helper_body(start, extra=""):
    o = start
    return f"""\
    Code:
{extra}      {o}: aload_0
      {o + 1}: invokevirtual #20                 // Method android/widget/TextView.length:()I
      {o + 4}: ireturn
"""


BEFORE = """\
Compiled from "Big.kt"
public final class p.BigKt {
  private static final int ONLY;

  private static final int helper(android.widget.TextView);
""" + helper_body(0) + """
  public static final int access$helper(android.widget.TextView);
    Code:
       0: aload_0
       1: invokestatic  #30                 // Method helper:(Landroid/widget/TextView;)I
       4: ireturn

  static {};
    Code:
       0: iconst_3
       1: putstatic     #40                 // Field ONLY:I
       4: ldc           #41                 // String x
       6: putstatic     #42                 // Field NAME:Ljava/lang/String;
       9: return
}
Compiled from "Big.kt"
public final class p.SecondCardView {
  public p.SecondCardView();
    Code:
       0: aload_0
       1: invokespecial #8                  // Method java/lang/Object."<init>":()V
       4: return

  public final int go(android.widget.TextView);
    Code:
       0: aload_1
       1: invokestatic  #14                 // Method p/BigKt.access$helper:(Landroid/widget/TextView;)I
       4: ireturn
}
"""

AFTER = """\
Compiled from "CardHelpers.kt"
public final class p.CardHelpersKt {
  public static final int helper(android.widget.TextView);
""" + helper_body(6, NULL_CHECK) + """
  static {};
    Code:
       0: ldc           #41                 // String x
       2: putstatic     #42                 // Field NAME:Ljava/lang/String;
       5: return
}
Compiled from "SecondCard.kt"
public final class p.SecondCardKt {
  private static final int ONLY;

  static {};
    Code:
       0: iconst_3
       1: putstatic     #4                  // Field ONLY:I
       4: return
}
Compiled from "SecondCard.kt"
public final class p.SecondCardView {
  public p.SecondCardView();
    Code:
       0: aload_0
       1: invokespecial #8                  // Method java/lang/Object."<init>":()V
       4: return

  public final int go(android.widget.TextView);
    Code:
       0: aload_1
       1: invokestatic  #114                // Method p/CardHelpersKt.helper:(Landroid/widget/TextView;)I
       4: ireturn
}
"""


def diff(before, after, renames=None, widened=None):
    out = io.StringIO()
    n = classdiff.diff_trees(classdiff.parse_javap(before), classdiff.parse_javap(after), renames, widened, out=out)
    return n, out.getvalue()


class ParseTest(unittest.TestCase):
    def test_parses_several_classes(self):
        cs = classdiff.parse_javap(BEFORE)
        self.assertEqual([c.name for c in cs], ["p.BigKt", "p.SecondCardView"])
        self.assertEqual(cs[0].source, "Big.kt")
        self.assertEqual([classdiff.member_name(d) for d, _ in cs[0].members], ["ONLY", "helper", "access$helper", "<clinit>"])

    def test_facades_are_named_after_their_file(self):
        cs = classdiff.parse_javap(BEFORE + AFTER)
        self.assertEqual(classdiff.facades(cs), {"p.BigKt", "p.CardHelpersKt", "p.SecondCardKt"})

    def test_member_name_of_a_constant_with_parentheses(self):
        self.assertEqual(classdiff.member_name('private static final java.lang.String SEP = " (x) ";'), "SEP")


class DiffTest(unittest.TestCase):
    def test_a_move_with_a_widening_is_the_same(self):
        n, out = diff(BEFORE, AFTER, widened={"helper"})
        self.assertEqual(n, 0, out)

    def test_without_the_widening_the_access_and_null_checks_show(self):
        n, out = diff(BEFORE, AFTER)
        self.assertGreater(n, 0)
        self.assertIn("helper", out)

    def test_a_changed_constant_shows(self):
        n, out = diff(BEFORE, AFTER.replace("0: iconst_3", "0: iconst_4"), widened={"helper"})
        self.assertGreater(n, 0)
        self.assertIn("a field initializer only", out)

    def test_a_class_only_one_side_has_shows(self):
        extra = 'Compiled from "X.kt"\npublic final class p.Extra {\n}\n'
        n, out = diff(BEFORE, AFTER + extra, widened={"helper"})
        self.assertEqual(n, 1)
        self.assertIn("class only after: p.Extra", out)

    def test_offsets_and_constant_pool_widths_dont_count(self):
        before = """\
Compiled from "A.kt"
public final class p.A {
  public final int f(int);
    Code:
       0: iload_1
       1: ifeq          9
       4: ldc           #5                  // String yes
       6: goto          11
       9: ldc           #6                  // String no
      11: lookupswitch  { // 2
               104: 40
             99999: 44
           default: 48
          }
      40: iconst_1
      41: ireturn
      44: iconst_2
      45: ireturn
      48: iconst_3
      49: ireturn
    Exception table:
       from    to  target type
           0    11    48   Class java/lang/Exception
}
"""
        after = """\
Compiled from "A.kt"
public final class p.A {
  public final int f(int);
    Code:
       0: iload_1
       1: ifeq          10
       4: ldc_w         #305                // String yes
       7: goto          13
      10: ldc_w         #306                // String no
      13: lookupswitch  { // 2
               104: 42
             99999: 46
           default: 50
          }
      42: iconst_1
      43: ireturn
      46: iconst_2
      47: ireturn
      50: iconst_3
      51: ireturn
    Exception table:
       from    to  target type
           0    13    50   Class java/lang/Exception
}
"""
        n, out = diff(before, after)
        self.assertEqual(n, 0, out)
        n, out = diff(before, after.replace("99999: 46", "99999: 42"))
        self.assertEqual(n, 1, out)


GRAPH_BEFORE = """\
Compiled from "Graph.kt"
public final class p.GraphKt {
  private static final int label(int);
    Code:
       0: iconst_1
       1: ireturn

  static int label$default(int, int, java.lang.Object);
    Code:
       0: iload_0
       1: invokestatic  #8                  // Method label:(I)I
       4: ireturn

  public static final int access$label(int);
    Code:
       0: iload_0
       1: invokestatic  #8                  // Method label:(I)I
       4: ireturn
}
Compiled from "Mush.kt"
public final class p.MushKt {
  private static final int label(int);
    Code:
       0: iconst_2
       1: ireturn

  public static final int access$label(int);
    Code:
       0: iload_0
       1: invokestatic  #8                  // Method label:(I)I
       4: ireturn
}
Compiled from "Graph.kt"
public final class p.GraphCardView {
  public final int a();
    Code:
       0: iconst_0
       1: invokestatic  #12                 // Method p/GraphKt.access$label:(I)I
       4: ireturn
}
Compiled from "Mush.kt"
public final class p.MushCardView {
  public final int a();
    Code:
       0: iconst_0
       1: invokestatic  #12                 // Method p/MushKt.access$label:(I)I
       4: ireturn
}
"""

GRAPH_AFTER = """\
Compiled from "CardText.kt"
public final class p.CardTextKt {
  public static final int graphLabel(int);
    Code:
       0: iconst_1
       1: ireturn

  public static int graphLabel$default(int, int, java.lang.Object);
    Code:
       0: iload_0
       1: invokestatic  #8                  // Method graphLabel:(I)I
       4: ireturn

  public static final int mushroomLabel(int);
    Code:
       0: iconst_2
       1: ireturn
}
Compiled from "GraphCard.kt"
public final class p.GraphCardView {
  public final int a();
    Code:
       0: iconst_0
       1: invokestatic  #12                 // Method p/CardTextKt.graphLabel:(I)I
       4: ireturn
}
Compiled from "MushCard.kt"
public final class p.MushCardView {
  public final int a();
    Code:
       0: iconst_0
       1: invokestatic  #12                 // Method p/CardTextKt.mushroomLabel:(I)I
       4: ireturn
}
"""

RENAMES = {"p.GraphKt": {"label": "graphLabel"}, "p.MushKt": {"label": "mushroomLabel"}}


class RenameTest(unittest.TestCase):
    def test_two_same_signature_helpers_renamed_apart_are_the_same(self):
        n, out = diff(GRAPH_BEFORE, GRAPH_AFTER, RENAMES, {"graphLabel", "mushroomLabel"})
        self.assertEqual(n, 0, out)

    def test_a_card_calling_the_other_label_shows(self):
        swapped = GRAPH_AFTER.replace("p/CardTextKt.graphLabel:(I)I\n       4: ireturn\n}\nCompiled from \"MushCard.kt\"",
                                      "p/CardTextKt.mushroomLabel:(I)I\n       4: ireturn\n}\nCompiled from \"MushCard.kt\"")
        self.assertNotEqual(swapped, GRAPH_AFTER)
        n, out = diff(GRAPH_BEFORE, swapped, RENAMES, {"graphLabel", "mushroomLabel"})
        self.assertEqual(n, 1, out)
        self.assertIn("p.GraphCardView: code differs", out)

    def test_the_map_gives_renames_by_source_facade_and_limits_by_step(self):
        data = {"_steps": {"1a": ["x/src/main/java/p/Graph.kt"], "1b": ["x/src/main/java/p/Mush.kt"]},
                "x/src/main/java/p/Graph.kt": [{"decl": "label", "to": "CardText.kt", "visibility": "internal", "rename": "graphLabel"}],
                "x/src/main/java/p/Mush.kt": [{"decl": "label", "to": "CardText.kt", "visibility": "internal", "rename": "mushroomLabel"},
                                              {"decl": "helper", "to": "H.kt", "visibility": "internal"}]}
        with tempfile.NamedTemporaryFile("w", suffix=".json", delete=False) as fh:
            json.dump(data, fh)
        self.addCleanup(os.remove, fh.name)
        renames, widened = classdiff.map_renames_and_widenings(fh.name)
        self.assertEqual(renames, RENAMES)
        self.assertEqual(widened, {"graphLabel", "mushroomLabel", "helper"})
        renames, widened = classdiff.map_renames_and_widenings(fh.name, through="1a")
        self.assertEqual(renames, {"p.GraphKt": {"label": "graphLabel"}})
        self.assertEqual(widened, {"graphLabel"})
        renames, widened = classdiff.map_renames_and_widenings(fh.name, steps=["1b"])
        self.assertEqual(set(renames), {"p.MushKt"})


class NullCheckTest(unittest.TestCase):
    def test_drops_only_the_leading_checks(self):
        body = ["Code:"] + NULL_CHECK.rstrip("\n").split("\n") + [
            "       6: aload_1",
            "       7: ldc           #9                  // String later",
            "       9: invokestatic  #15                 // Method kotlin/jvm/internal/Intrinsics.checkNotNullParameter:(Ljava/lang/Object;Ljava/lang/String;)V",
        ]
        self.assertEqual(classdiff.drop_null_checks(body), ["Code:"])
        body2 = ["Code:", "       0: iconst_0"] + NULL_CHECK.rstrip("\n").split("\n")
        self.assertEqual(classdiff.drop_null_checks(body2), body2)


if __name__ == "__main__":
    unittest.main()
