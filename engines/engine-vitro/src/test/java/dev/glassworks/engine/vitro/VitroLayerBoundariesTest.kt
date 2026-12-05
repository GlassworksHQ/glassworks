/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import dev.glassworks.testing.RepoFiles
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Which of the engine's packages may reach which, held where the split left them (#1503–#1510):
 *
 * - data/, model/, compat/ and theme/ never touch Android's views (`android.view`, `android.widget`): they run on any
 *   thread and in JVM tests. data/ never reaches cards/ or ui/; model/, compat/ and theme/ only reach the card
 *   registry and the pure parsers that live beside their cards ([UP_ALLOWED], one reason each).
 * - cards/ and ui/ reach Home Assistant through VitroSession's hooks, never through the WebSocket's parts
 *   (`HaWsTransport`, `HaEntitySync`, `HaBootstrapMetadata`), the client (`HaDashboardClient`) or the engine
 *   (`VitroEngine`). The client's two error codes are the exception, in [CLIENT_CODES_ALLOWED].
 * - Only ui/BuildScheduler.kt (a build's chunks) and clarity/ (frame timing) use `Choreographer`.
 * - cards/ never reaches clarity/: Clarity measures the cards, they don't report to it.
 *
 * A source scan of the engine's Kotlin and Java with comments and string text taken out ([KotlinComments.code]), so a
 * name in a KDoc link or a log line is not a use. It sees imports, fully qualified names and wildcard imports. An
 * allowlist entry the code no longer needs fails too, so the lists only shrink.
 */
class VitroLayerBoundariesTest {
    private val engine = RepoFiles.modules.single { RepoFiles.rel(it) == "engines/engine-vitro" }

    /** Each main source by its path below the engine's package (`data/HaWsTransport.kt`), as code only. */
    private val sources: Map<String, String> by lazy {
        RepoFiles.code(atLeast = 200, inModules = listOf(engine))
            .associate { f -> RepoFiles.packagePath(f).removePrefix(PKG_PATH) to KotlinComments.code(f.readText()) }
    }

    @Test
    fun theModelLayersNeverTouchViews() = assertNone("android.view / android.widget in data/, model/, compat/ or theme/", Rules.viewsInModel(sources))

    @Test
    fun theModelLayersReachCardsAndUiOnlyThroughTheAllowlist() {
        val found = Rules.upwardRefs(sources)
        assertNone(
            "data/, model/, compat/ or theme/ reaching cards/ or ui/ (move what they need down, or add it to UP_ALLOWED with a reason)",
            found.filter { (file, target) -> target !in UP_ALLOWED[file].orEmpty().keys }.map { (f, t) -> "$f → $t" },
        )
        val stale = UP_ALLOWED.flatMap { (file, targets) -> targets.keys.filter { (file to it) !in found }.map { "$file → $it" } }
        assertNone("UP_ALLOWED entries the code no longer needs, to remove", stale)
    }

    @Test
    fun cardsAndUiNeverReachTheSocketsPartsOrTheEngine() {
        val found = Rules.dataInternals(sources)
        assertNone(
            "cards/ or ui/ naming the WebSocket's parts, the client or VitroEngine (go through VitroSession's hooks)",
            found.filterNot { it.second == CLIENT_CODE && it.first in CLIENT_CODES_ALLOWED }.map { (f, t) -> "$f: $t" },
        )
        val stale = CLIENT_CODES_ALLOWED.keys.filter { (it to CLIENT_CODE) !in found }
        assertNone("CLIENT_CODES_ALLOWED entries that no longer name the client's error codes, to remove", stale)
    }

    @Test
    fun onlyTheBuildSchedulerAndClarityUseChoreographer() {
        val users = Rules.choreographerUsers(sources)
        assertNone("Choreographer outside ui/BuildScheduler.kt and clarity/", users.filterNot { it == SCHEDULER || it.startsWith("clarity/") })
        assertTrue("the scan sees BuildScheduler's Choreographer", SCHEDULER in users)
    }

    @Test
    fun cardsNeverReachClarity() = assertNone("cards/ reaching clarity/", Rules.cardsToClarity(sources))

    // ---- Each rule catches what it is for, and not a name in a comment or a string ----

    @Test
    fun eachRuleCatchesAViolation() {
        fun code(src: String) = KotlinComments.code(src)
        val fake = mapOf(
            "data/Fake.kt" to code("import android.view.View\nimport dev.glassworks.engine.vitro.ui.VitroView\nclass Fake"),
            "model/Fake.kt" to code("val w = android.widget.FrameLayout::class\nval s = dev.glassworks.engine.vitro.cards.CardSpecs"),
            "theme/Fake.kt" to code("import dev.glassworks.engine.vitro.cards.*"),
            "cards/Fake.kt" to code(
                "import dev.glassworks.engine.vitro.clarity.VitroClarity\nfun f(t: HaWsTransport) = VitroEngine.TAG\n" +
                    "val c = HaDashboardClient.DISCONNECTED\nval d = HaDashboardClient.Listener::class",
            ),
            "ui/Fake.kt" to code("val c = android.view.Choreographer.getInstance()\nval m: HaBootstrapMetadata? = null"),
        )
        assertEquals(listOf("data/Fake.kt", "model/Fake.kt"), Rules.viewsInModel(fake).map { it.substringBefore(':') }.distinct())
        assertEquals(
            setOf("data/Fake.kt" to "ui.VitroView", "model/Fake.kt" to "cards.CardSpecs", "theme/Fake.kt" to "cards.*"),
            Rules.upwardRefs(fake),
        )
        assertEquals(
            setOf("cards/Fake.kt" to "HaWsTransport", "cards/Fake.kt" to "VitroEngine", "cards/Fake.kt" to CLIENT_CODE,
                "cards/Fake.kt" to "HaDashboardClient", "ui/Fake.kt" to "HaBootstrapMetadata"),
            Rules.dataInternals(fake),
        )
        assertEquals(listOf("ui/Fake.kt"), Rules.choreographerUsers(fake))
        assertEquals(listOf("cards/Fake.kt"), Rules.cardsToClarity(fake))
    }

    @Test
    fun anImportUnderAnotherNameAWildcardOrATemplateIsAUse() {
        fun internals(src: String) = Rules.dataInternals(mapOf("ui/Fake.kt" to KotlinComments.code(src))).map { it.second }.toSet()
        assertEquals(setOf("data.HaWsTransport"), internals("import dev.glassworks.engine.vitro.data.HaWsTransport as T\nval t = T()"))
        assertEquals(setOf("data.*"), internals("import dev.glassworks.engine.vitro.data.*\nval t = HaEntitySyncLike()"))
        assertEquals(setOf("HaDashboardClient"), internals("import dev.glassworks.engine.vitro.data.HaDashboardClient as C\nval l = C.Listener::class"))
        assertEquals(setOf("VitroEngine"), internals("import dev.glassworks.engine.vitro.VitroEngine\nval s = \"tag \$VitroEngine\""))
        assertEquals(setOf("VitroEngine"), internals("val s = \"tag \$VitroEngine and \${x}\""))
        // The plain import the error codes need, and a code imported from the companion, are the codes' use.
        assertEquals(setOf(CLIENT_CODE), internals("import dev.glassworks.engine.vitro.data.HaDashboardClient\nval c = HaDashboardClient.SEND_FAILED"))
        assertEquals(setOf(CLIENT_CODE), internals("import dev.glassworks.engine.vitro.data.HaDashboardClient.Companion.DISCONNECTED"))
        assertEquals(setOf("HaDashboardClient"), internals("import dev.glassworks.engine.vitro.data.HaDashboardClient.Listener"))
    }

    @Test
    fun aNameInACommentOrAStringIsNoUse() {
        val src = KotlinComments.code(
            """
            /** Not [android.view.View], nor [dev.glassworks.engine.vitro.ui.VitroView] or HaWsTransport. */
            // Choreographer, dev.glassworks.engine.vitro.clarity.VitroClarity
            val s = "android.widget.FrameLayout HaDashboardClient VitroEngine Choreographer dev.glassworks.engine.vitro.cards.X"
            val r = ${"\"\"\""}android.view.View dev.glassworks.engine.vitro.ui.Y${"\"\"\""}
            """.trimIndent(),
        )
        val fake = listOf("data", "model", "cards", "ui").associate { "$it/Fake.kt" to src }
        assertEquals(emptyList<String>(), Rules.viewsInModel(fake))
        assertEquals(emptySet<Pair<String, String>>(), Rules.upwardRefs(fake))
        assertEquals(emptySet<Pair<String, String>>(), Rules.dataInternals(fake))
        assertEquals(emptyList<String>(), Rules.choreographerUsers(fake))
        assertEquals(emptyList<String>(), Rules.cardsToClarity(fake))
    }

    private fun assertNone(what: String, found: Collection<String>) =
        assertTrue("$what:\n${found.joinToString("\n")}", found.isEmpty())

    /** The rules, over sources already reduced to code ([KotlinComments.code]), by path below the engine's package. */
    private object Rules {
        private val MODEL_LAYERS = listOf("data/", "model/", "compat/", "theme/")
        private val VIEWS = Regex("""\bandroid\s*\.\s*(view|widget)\b""")
        private val UP = Regex("""\bdev\.glassworks\.engine\.vitro\.(cards|ui)\.(\w+|\*)""")
        private val INTERNALS = Regex("""\b(HaWsTransport|HaEntitySync|HaBootstrapMetadata|VitroEngine|HaDashboardClient)\b(\s*\.\s*(DISCONNECTED|SEND_FAILED)\b)?""")
        private val IMPORT = Regex("""^\s*import\s+([\w.]*\w(?:\.\*)?)(\s+as\s+\w+)?""")

        /** The imports cards/ and ui/ may not have: the WebSocket's parts, the engine, and data/ whole. */
        private val INTERNAL_IMPORT = Regex("""^dev\.glassworks\.engine\.vitro\.(data\.(HaWsTransport|HaEntitySync|HaBootstrapMetadata)\b|VitroEngine\b|data\.\*$)""")

        /** The client imported for its error codes alone: the class, or a code from its companion, never under another name. */
        private val CLIENT_IMPORT = Regex("""^dev\.glassworks\.engine\.vitro\.data\.HaDashboardClient(\.Companion\.(DISCONNECTED|SEND_FAILED))?$""")

        fun viewsInModel(src: Map<String, String>): List<String> = src.filterKeys { f -> MODEL_LAYERS.any(f::startsWith) }
            .flatMap { (f, code) -> code.lines().withIndex().filter { VIEWS.containsMatchIn(it.value) }.map { "$f:${it.index + 1}: ${it.value.trim()}" } }

        fun upwardRefs(src: Map<String, String>): Set<Pair<String, String>> = src.filterKeys { f -> MODEL_LAYERS.any(f::startsWith) }
            .flatMap { (f, code) -> UP.findAll(code).map { f to "${it.groupValues[1]}.${it.groupValues[2]}" } }.toSet()

        /**
         * Each name of the WebSocket's parts, the client or the engine in cards/ and ui/, in code and in imports (an import
         * under another name, `as X`, is caught there); the client's error codes, and the import they need, as [CLIENT_CODE].
         */
        fun dataInternals(src: Map<String, String>): Set<Pair<String, String>> = src.filterKeys { it.startsWith("cards/") || it.startsWith("ui/") }
            .flatMap { (f, code) ->
                code.lines().flatMap { line ->
                    val import = IMPORT.find(line)
                    when {
                        import == null -> INTERNALS.findAll(line).map { m -> f to if (m.groupValues[3].isNotEmpty()) CLIENT_CODE else m.groupValues[1] }.toList()
                        else -> {
                            val (fqn, alias) = import.groupValues[1] to import.groupValues[2]
                            when {
                                INTERNAL_IMPORT.containsMatchIn(fqn) -> listOf(f to fqn.removePrefix("dev.glassworks.engine.vitro."))
                                fqn.startsWith("dev.glassworks.engine.vitro.data.HaDashboardClient") ->
                                    listOf(f to if (alias.isEmpty() && CLIENT_IMPORT.matches(fqn)) CLIENT_CODE else "HaDashboardClient")
                                else -> emptyList()
                            }
                        }
                    }
                }
            }.toSet()

        fun choreographerUsers(src: Map<String, String>): List<String> = src.filterValues { Regex("""\bChoreographer\b""").containsMatchIn(it) }.keys.sorted()

        fun cardsToClarity(src: Map<String, String>): List<String> =
            src.filter { (f, code) -> f.startsWith("cards/") && Regex("""\bdev\.glassworks\.engine\.vitro\.clarity\b""").containsMatchIn(code) }.keys.sorted()
    }

    private companion object {
        const val PKG_PATH = "dev/glassworks/engine/vitro/"
        const val SCHEDULER = "ui/BuildScheduler.kt"

        /** What [Rules.dataInternals] calls a use of `HaDashboardClient.DISCONNECTED` or `.SEND_FAILED`. */
        const val CLIENT_CODE = "HaDashboardClient's error codes"

        /** The card registry and the parsers model/, compat/ and theme/ read from cards/ and ui/, by file, and why. */
        val UP_ALLOWED: Map<String, Map<String, String>> = mapOf(
            "model/LovelaceModel.kt" to mapOf(
                "cards.CardSpecs" to "the card registry: each type's masonry size and grid options",
                "cards.MasonrySize" to "a card spec's size, which the masonry model sums",
                "cards.ButtonCardTemplates" to "button-card's templates, expanded into the dashboard as it's parsed",
                "ui.HaGridSize" to "HA's grid sizes, for a Mushroom card's rows in a sections grid",
            ),
            "model/HaConfigErrors.kt" to mapOf("cards.CardSpecs" to "the configs each card's setConfig refuses"),
            "compat/CardCompat.kt" to mapOf(
                "cards.CardSpecs" to "the card registry: which options each native card draws",
                "cards.CssSelector" to "the CSS parser card-mod styles are checked with",
                "cards.MdNode" to "the markdown parser a markdown card's content is checked with",
            ),
            "compat/ButtonCardCompat.kt" to mapOf(
                "cards.ButtonCardCss" to "button-card's style parser",
                "cards.ButtonCardJs" to "button-card's JavaScript template reader",
                "cards.ButtonCardTemplates" to "button-card's templates",
                "cards.CssGridSpec" to "button-card's grid parser",
            ),
            "compat/WebFallback.kt" to mapOf(
                "cards.AutoEntitiesFilter" to "auto-entities' filter, run to see which rows it matches",
                "ui.VitroCardContext" to "VitroCardContext.sameOrigin, for a card's own URLs",
            ),
            "theme/ThemeResolver.kt" to mapOf("cards.CssSelector" to "the CSS parser a theme's card-mod styles are read with"),
        )

        /** The cards/ and ui/ files that compare a result's error code with the client's DISCONNECTED or SEND_FAILED, and why. */
        val CLIENT_CODES_ALLOWED: Map<String, String> = mapOf(
            "cards/MoreInfoSheet.kt" to "a More Info call that failed because the connection went shows HA's \"unknown\" state",
            "cards/WebIslandBridge.kt" to "an island's callWS answered for a dropped connection is retried, as HA's frontend does",
        )
    }
}
