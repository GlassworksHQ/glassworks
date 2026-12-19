"""libprofile.py: profman and oatdump lines in the forms Android 8.1's tools print them, made-up classes."""
import os
import sys
import tempfile
import unittest

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, os.path.dirname(HERE))
import libprofile as L  # noqa: E402

OATDUMP = [
    "12: Lkotlin/collections/ArraysKt___ArraysKt; (offset=0x00000010) (type_idx=1) (StatusVerified) (OatClassNoneCompiled)\n",
    *[f"  {i}: int kotlin.collections.ArraysKt___ArraysKt.m{i}(int[]) (dex_method_idx={i})\n" for i in range(200)],
    "13: Lkotlin/Pair; (offset=0x00000020) (type_idx=2) (StatusVerified) (OatClassNoneCompiled)\n",
    "  0: void kotlin.Pair.<init>(java.lang.Object, java.lang.Object) (dex_method_idx=300)\n",
    "    CODE: (code_offset=0x00000000 size_offset=0x00000000 size=0)\n",
    "  1: java.lang.Object kotlin.Pair.getFirst() (dex_method_idx=301)\n",
    "14: Ldev/glassworks/Thing; (offset=0x00000030) (type_idx=3) (StatusVerified) (OatClassAllCompiled)\n",
    "  0: void dev.glassworks.Thing.<init>() (dex_method_idx=400)\n",
]
PROFMAN = [
    "HSPLkotlin/collections/ArraysKt___ArraysKt;->contains([CC)Z\n",
    "HPLkotlin/collections/ArraysKt___ArraysKt;->getLastIndex([I)I\n",
    "SPLkotlin/collections/ArraysKt___ArraysKt;->toList([I)Ljava/util/List;\n",
    "Lkotlin/collections/ArraysKt___ArraysKt;\n",
    "HSPLkotlin/Pair;->getFirst()Ljava/lang/Object;\n",
    "HSPLdev/glassworks/Thing;-><init>()V\n",
    "HSPLorg/bouncycastle/Digest;->update(B)V\n",
]


class Counts(unittest.TestCase):
    def test_counts_each_class_methods(self):
        counts = L.method_counts(OATDUMP)
        self.assertEqual(counts["kotlin/collections/ArraysKt___ArraysKt"], 200)
        self.assertEqual(counts["kotlin/Pair"], 2)
        self.assertEqual(counts["dev/glassworks/Thing"], 1)


class Hot(unittest.TestCase):
    def test_only_hot_methods_of_kept_libraries(self):
        hot = L.hot_methods(PROFMAN)
        self.assertEqual(set(hot), {"kotlin/collections/ArraysKt___ArraysKt", "kotlin/Pair"})
        # toList ran at start but wasn't hot: it stays out.
        self.assertEqual(hot["kotlin/collections/ArraysKt___ArraysKt"], {"contains([CC)Z", "getLastIndex([I)I"})


class Rules(unittest.TestCase):
    def test_a_big_class_gets_its_hot_methods_and_a_small_one_all(self):
        out = L.rules(L.hot_methods(PROFMAN), L.method_counts(OATDUMP))
        self.assertEqual(out, [
            "# kotlin",
            "HSPLkotlin/Pair;->**(**)**",
            "Lkotlin/Pair;",
            "# kotlin.collections",
            "HSPLkotlin/collections/ArraysKt___ArraysKt;->contains([CC)Z",
            "HSPLkotlin/collections/ArraysKt___ArraysKt;->getLastIndex([I)I",
            "Lkotlin/collections/ArraysKt___ArraysKt;",
        ])

    def test_a_mostly_hot_big_class_gets_every_method(self):
        hot = {"androidx/media3/exoplayer/Big": {f"m{i}()V" for i in range(50)}}
        out = L.rules(hot, {"androidx/media3/exoplayer/Big": 200})
        self.assertEqual(out, ["# androidx.media3.exoplayer", "HSPLandroidx/media3/exoplayer/Big;->**(**)**",
                               "Landroidx/media3/exoplayer/Big;"])


    def test_refuses_a_hot_class_the_method_list_lacks(self):
        with self.assertRaises(SystemExit):
            L.rules({"kotlin/Pair": {"getFirst()Ljava/lang/Object;"}}, {})


class Main(unittest.TestCase):
    def test_refuses_to_empty_the_block_from_a_profile_without_hot_methods(self):
        with tempfile.TemporaryDirectory() as d:
            hot, methods, out = (os.path.join(d, n) for n in ("hot.txt", "methods.txt", "baseline-prof.txt"))
            with open(hot, "w", encoding="utf-8") as f:
                f.write("Lkotlin/Pair;\n")
            with open(methods, "w", encoding="utf-8") as f:
                f.writelines(OATDUMP)
            before = f"{L.BEGIN}\nHSPLkotlin/Pair;->**(**)**\n{L.END}\n"
            with open(out, "w", encoding="utf-8") as f:
                f.write(before)
            with self.assertRaises(SystemExit):
                L.main([hot, methods, "--write", out])
            with open(out, encoding="utf-8") as f:
                self.assertEqual(f.read(), before)


class Write(unittest.TestCase):
    def test_replaces_only_the_block(self):
        with tempfile.TemporaryDirectory() as d:
            path = os.path.join(d, "baseline-prof.txt")
            with open(path, "w", encoding="utf-8") as f:
                f.write(f"# head\nHSPLdev/a/*;->**(**)**\n{L.BEGIN}\nold\n{L.END}\n# tail\n")
            L.write_block(path, ["new 1", "new 2"])
            with open(path, encoding="utf-8") as f:
                self.assertEqual(f.read(), f"# head\nHSPLdev/a/*;->**(**)**\n{L.BEGIN}\nnew 1\nnew 2\n{L.END}\n# tail\n")

    def test_refuses_a_file_without_the_markers(self):
        with tempfile.TemporaryDirectory() as d:
            path = os.path.join(d, "baseline-prof.txt")
            with open(path, "w", encoding="utf-8") as f:
                f.write("HSPLdev/a/*;->**(**)**\n")
            with self.assertRaises(SystemExit):
                L.write_block(path, ["x"])


if __name__ == "__main__":
    unittest.main()
