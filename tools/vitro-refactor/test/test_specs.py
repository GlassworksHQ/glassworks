"""specs.py's `when` reader on made-up Kotlin: each arm's labels, its comments and its body as a lambda's text.

What it touches: nothing (strings in memory).

    python3 -m unittest discover -s tools/vitro-refactor/test
"""
import os
import sys
import unittest

HERE = os.path.dirname(os.path.abspath(__file__))
TOOL = os.path.dirname(HERE)
sys.path.insert(0, TOOL)
import specs  # noqa: E402

WHEN = """object Sizes {
    fun size(card: CardConfig): Int {
        return when (card.type) {
            // The tile's size.
            "tile" -> if (card.entity == null) 1 else 2
            "a", "b" -> 3
            "c",
            "d" -> {
                val x = 4
                x + 1
            }
            "e" ->
                if (wide) 5
                else 6
            in BIG -> 7
            // Never reached for `a`: the first arm takes it.
            "a" -> 8
            ErrorCardView.TYPE -> 1
            else -> 0
        }
    }
}
"""


class ArmsTest(unittest.TestCase):
    def arms(self):
        body = specs.when_body(WHEN, r"fun size\(", r"return when \(card\.type\) \{\s*$", "Sizes.kt")
        return specs.arms(body, "Sizes.kt")

    def test_labels_comments_and_bodies(self):
        arms = self.arms()
        self.assertEqual([a[0] for a in arms], [
            [("type", "tile")], [("type", "a"), ("type", "b")], [("type", "c"), ("type", "d")], [("type", "e")],
            [("set", "BIG")], [("type", "a")], [("type", "error")], [("else", None)]])
        self.assertEqual(arms[0][1], ["// The tile's size."])
        self.assertEqual(arms[5][1], ["// Never reached for `a`: the first arm takes it."])

    def test_lambda_text(self):
        arms = self.arms()
        at = arms[0][3]
        self.assertEqual(specs.lambda_text(arms[0][2], at), "{ if (card.entity == null) 1 else 2 }")
        self.assertEqual(specs.lambda_text(arms[2][2], at), "{\n        val x = 4\n        x + 1\n    }")
        self.assertEqual(specs.lambda_text(arms[3][2], at), "{\n        if (wide) 5\n        else 6\n    }")

    def test_a_return_returns_from_the_lambda(self):
        lines = ['{', '    val e = raw.opt("x") as? JSONArray ?: return "none"', '    e.length()', '}']
        lines = [lines[0]] + ["            " + l for l in lines[1:]]
        lines[-1] = "            }"
        body = [l.replace("return", "return@configError") for l in lines]
        self.assertEqual(specs.lambda_text(body, 12, label="configError"),
                         'configError@{\n        val e = raw.opt("x") as? JSONArray ?: return@configError "none"\n        e.length()\n    }')

    def test_names(self):
        # A spec is an object named for its card (CardSpec.kt: `internal object TileCardSpec : CardSpec(…)`), never a
        # top-level `val`; the engine's specs are named so.
        names = {
            "tile": "TileCardSpec",
            "custom:mushroom-light-card": "MushroomLightCardSpec",
            "custom:mini-media-player": "MiniMediaPlayerCardSpec",
            "custom:button-card": "CustomButtonCardSpec",
        }
        cards = os.path.join(TOOL, "..", "..", "engines", "engine-vitro", "src", "main", "java", "dev", "glassworks",
                             "engine", "vitro", "cards")
        engine = "".join(open(os.path.join(cards, f), encoding="utf-8").read() for f in os.listdir(cards) if f.endswith(".kt"))
        for card, name in names.items():
            self.assertEqual(specs.val_name(card), name)
            self.assertIn(f"internal object {name} : CardSpec(", engine, name)


if __name__ == "__main__":
    unittest.main()
