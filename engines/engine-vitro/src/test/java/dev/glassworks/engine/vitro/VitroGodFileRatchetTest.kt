/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import dev.glassworks.engine.vitro.ui.VitroSession
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.testing.RepoFiles
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.lang.reflect.Modifier
import java.util.jar.JarFile

/**
 * Keeps the engine's big files from growing back after the split (#1503–#1510), and its new seams narrow:
 *
 * - Every Kotlin file under the engine's src/main is at most [MAX_LINES] lines, or at most its ceiling in [CEILINGS]:
 *   today's larger files, each at its size when this was written plus about 50 lines. A file over its ceiling is
 *   split, not given a higher one. A split lowers the ceiling: once a file is more than [MAX_SLACK] lines under its
 *   ceiling, or back within [MAX_LINES], the test asks for the entry to come down or go.
 * - A class in ui/ or cards/ takes at most [MAX_PARAMS] constructor parameters, read from the compiled classes (so a
 *   default-argument bridge isn't counted). One that needs more is doing several things: give it collaborators, or a
 *   value class to carry what's shared. [WIDE_CONSTRUCTORS] lists the ones that do today, and why.
 * - [VitroView] exposes no mutable collection of its own: no field (a property's backing field or a `@JvmField`) that
 *   is reachable from outside and holds a `java.util` or `kotlin.collections` class, a `java.util` interface with no
 *   read-only form (`Deque`), or a `MutableMap`, `MutableList`, `MutableSet` or `MutableCollection` as VitroView.kt
 *   declares it. State like that belongs in a collaborator (ViewCache, LayerPool, BuildScheduler, IslandCoordinator)
 *   with its own threading rule. [VIEW_COLLECTIONS] lists those left, and why. A collaborator that is itself a map
 *   (ViewCache) is its own class, and passes.
 *
 * Every list fails on an entry that no longer applies, so they only shrink.
 */
class VitroGodFileRatchetTest {
    private val engine = RepoFiles.modules.single { RepoFiles.rel(it) == "engines/engine-vitro" }

    /** Each main Kotlin source by its path below the engine's package, with its line count. */
    private val lineCounts: Map<String, Int> by lazy {
        RepoFiles.sources(atLeast = 200, inModules = listOf(engine)) { it.extension == "kt" }
            .associate { f -> RepoFiles.packagePath(f).removePrefix(PKG_PATH) to lineCount(f.readText()) }
    }

    @Test
    fun noFileGrowsPastItsCeiling() {
        val problems = Ratchet.check(lineCounts, CEILINGS)
        assertTrue(problems.joinToString("\n"), problems.isEmpty())
        assertTrue("the scan sees the engine's files", lineCounts.size > 200 && "ui/VitroView.kt" in lineCounts)
    }

    @Test
    fun uiAndCardsClassesTakeFewConstructorParameters() {
        val wide = Constructors.wide(mainClasses().filter { it.packageName.endsWith(".ui") || it.packageName.endsWith(".cards") })
        val unlisted = wide.filterKeys { it !in WIDE_CONSTRUCTORS }
        assertTrue(
            "constructors with more than $MAX_PARAMS parameters in ui/ or cards/ (give the class collaborators or a value class, " +
                "or list it in WIDE_CONSTRUCTORS with a reason): ${unlisted.entries.joinToString { "${it.key} (${it.value})" }}",
            unlisted.isEmpty(),
        )
        val stale = WIDE_CONSTRUCTORS.keys - wide.keys
        assertTrue("WIDE_CONSTRUCTORS entries within $MAX_PARAMS parameters now, to remove: $stale", stale.isEmpty())
    }

    @Test
    fun vitroViewHoldsNoMutableCollectionsOfItsOwn() {
        val source = KotlinComments.code(RepoFiles.source("dev/glassworks/engine/vitro/ui/VitroView.kt").readText())
        val found = ExposedCollections.exposed(VitroView::class.java, source)
        val unlisted = found - VIEW_COLLECTIONS.keys
        assertTrue(
            "VitroView exposes mutable collections $unlisted: keep them in a collaborator (ViewCache, LayerPool, BuildScheduler, " +
                "IslandCoordinator) or private",
            unlisted.isEmpty(),
        )
        val stale = VIEW_COLLECTIONS.keys - found
        assertTrue("VIEW_COLLECTIONS entries VitroView no longer exposes, to remove: $stale", stale.isEmpty())
    }

    // ---- Each check catches what it is for ----

    @Test
    fun theCeilingsCatchGrowthAndAskToBeLowered() {
        val counts = mapOf("a.kt" to 801, "b.kt" to 1_000, "c.kt" to 700, "d.kt" to 1_100, "e.kt" to 1_000)
        val ceilings = mapOf("b.kt" to 990, "c.kt" to 900, "d.kt" to 1_150, "e.kt" to 1_300, "gone.kt" to 900)
        val problems = Ratchet.check(counts, ceilings)
        assertEquals(listOf("a.kt", "b.kt", "c.kt", "e.kt", "gone.kt"), problems.map { it.substringBefore(' ') })
        assertTrue(problems.single { it.startsWith("e.kt") }.contains("lower its ceiling in CEILINGS to 1050"))
        assertEquals(800, lineCount("x\n".repeat(800)))
        assertEquals(2, lineCount("x\ny"))
    }

    @Test
    fun theConstructorCheckCountsRealParametersOnly() {
        assertEquals(mapOf("VitroGodFileRatchetTest.WideForTest" to 13), Constructors.wide(listOf(WideForTest::class.java, NarrowWithDefaults::class.java)))
    }

    @Test
    fun theCollectionCheckSeesExposedMutableCollectionsOnly() {
        val source = KotlinComments.code(RepoFiles.source("dev/glassworks/engine/vitro/VitroGodFileRatchetTest.kt", sourceSet = "test").readText())
        assertEquals(
            setOf("cache", "queue", "byId", "mutable", "jvm", "deque"),
            ExposedCollections.exposed(HolderForTest::class.java, source),
        )
    }

    /** Thirteen parameters: one past the ceiling. */
    @Suppress("unused")
    class WideForTest(
        val a: Int, val b: Int, val c: Int, val d: Int, val e: Int, val f: Int, val g: Int,
        val h: Int, val i: Int, val j: Int, val k: Int, val l: Int, val m: Int,
    )

    /** Twelve, eleven of them with defaults: its default-argument bridge (fourteen on the JVM) isn't counted. */
    @Suppress("unused")
    class NarrowWithDefaults(
        val a: Int, val b: Int = 0, val c: Int = 0, val d: Int = 0, val e: Int = 0, val f: Int = 0,
        val g: Int = 0, val h: Int = 0, val i: Int = 0, val j: Int = 0, val k: Int = 0, val l: Int = 0,
    )

    @Suppress("unused")
    class HolderForTest {
        internal val cache = HashMap<String, Int>()
        val queue = ArrayDeque<Int>()
        var byId = java.util.concurrent.ConcurrentHashMap<Int, String>()
        private val hidden = HashSet<String>()
        val readOnly: List<String> = emptyList()
        val readOnlyMap: Map<String, Int> = HashMap()
        val own = Owned()
        internal val mutable: MutableMap<String, Int> = HashMap()
        @JvmField val jvm = ArrayList<Int>()
        val deque: java.util.Deque<Int> = java.util.ArrayDeque()
        private val hiddenMutable: MutableList<Int> = ArrayList()
    }

    /** A collaborator that is itself a map: its own class, not a JDK collection. */
    class Owned : MutableMap<Int, String> by LinkedHashMap()

    private object Ratchet {
        fun check(counts: Map<String, Int>, ceilings: Map<String, Int>): List<String> {
            val problems = ArrayList<String>()
            for ((path, lines) in counts.toSortedMap()) {
                val ceiling = ceilings[path]
                when {
                    ceiling == null && lines > MAX_LINES -> problems += "$path has $lines lines, over $MAX_LINES: split it (or, for a file " +
                        "that is one thing, add it to CEILINGS at its size + 50 with the reason in the PR)"
                    ceiling == null -> Unit
                    lines > ceiling -> problems += "$path has $lines lines, over its ceiling of $ceiling: split it rather than raising the ceiling"
                    lines <= MAX_LINES -> problems += "$path is within $MAX_LINES lines now ($lines): remove its entry from CEILINGS"
                    ceiling - lines > MAX_SLACK -> problems += "$path is down to $lines lines: lower its ceiling in CEILINGS to ${lines + 50}"
                }
            }
            for (path in ceilings.keys - counts.keys) problems += "$path is gone: remove its entry from CEILINGS"
            return problems.sortedBy { it.substringBefore(' ') }
        }
    }

    private object Constructors {
        /** Each class (by its name below the engine's package) whose widest real constructor takes more than [MAX_PARAMS]. */
        fun wide(classes: List<Class<*>>): Map<String, Int> = classes
            .filterNot { it.isAnonymousClass || it.isLocalClass || it.isSynthetic || it.isInterface }
            .associate { c -> name(c) to (c.declaredConstructors.filterNot { it.isSynthetic }.maxOfOrNull { it.parameterCount } ?: 0) }
            .filterValues { it > MAX_PARAMS }

        fun name(c: Class<*>) = c.name.removePrefix(PKG).replace('$', '.')
    }

    private object ExposedCollections {
        /** The interfaces Kotlin's read-only and mutable collection types both compile to: only the source tells which. */
        private val MAPPED = setOf(Collection::class.java, List::class.java, Set::class.java, Map::class.java)

        /**
         * The properties of [c] that hand out a mutable collection of its own: a field ([c]'s declared fields, so a
         * property's backing field and a `@JvmField` both) reachable from outside (the field itself or its getter isn't
         * private) whose type is a mutable collection: a `java.util` or `kotlin.collections` class (`HashMap`,
         * `ArrayDeque`), a `java.util` interface Kotlin has no read-only form of (`Deque`), or `Collection`, `List`, `Set`
         * or `Map` declared in [c]'s class body in [code] as Kotlin's `Mutable…` (or by its `java.util` name).
         */
        fun exposed(c: Class<*>, code: String): Set<String> {
            val body = classBody(code, c.simpleName)
            val getters = c.declaredMethods
                .filter { m -> !m.isSynthetic && !Modifier.isPrivate(m.modifiers) && !Modifier.isStatic(m.modifiers) && m.parameterCount == 0 }
                .map { m -> m.name.substringBefore('$') }
                .filter { it.startsWith("get") }
                .map { it.removePrefix("get").replaceFirstChar { ch -> ch.lowercaseChar() } }
                .toSet()
            return c.declaredFields
                .filter { f -> !f.isSynthetic && !Modifier.isStatic(f.modifiers) && collection(f.type) }
                .filter { f -> !Modifier.isPrivate(f.modifiers) || f.name in getters }
                .filter { f -> mutable(f.type, declaredType(body, f.name)) }
                .map { it.name }
                .toSet()
        }

        private fun collection(t: Class<*>) =
            Collection::class.java.isAssignableFrom(t) || Map::class.java.isAssignableFrom(t)

        private fun mutable(t: Class<*>, declared: String?): Boolean = when {
            !t.isInterface -> t.name.startsWith("java.util.") || t.name.startsWith("kotlin.collections.")
            t !in MAPPED -> true
            else -> declared != null && (declared.startsWith("Mutable") || declared.startsWith("java.util."))
        }

        /** The type [name] is declared with in [body] (`MutableMap` for `val x: MutableMap<…>`), or null when inferred. */
        private fun declaredType(body: String, name: String): String? =
            Regex("""\b(?:val|var)\s+$name\s*:\s*([\w.]+)""").find(body)?.groupValues?.get(1)

        /** The body of class [name] in [code] (comments and strings out), from its first brace to its match. */
        fun classBody(code: String, name: String): String {
            val at = Regex("""\bclass\s+$name\b""").find(code)?.range?.last ?: error("no class $name in the source")
            var parens = 0
            var i = at
            while (i < code.length && !(code[i] == '{' && parens == 0)) {
                if (code[i] == '(') parens++ else if (code[i] == ')') parens--
                i++
            }
            var depth = 0
            for (j in i until code.length) {
                if (code[j] == '{') depth++ else if (code[j] == '}' && --depth == 0) return code.substring(i, j + 1)
            }
            error("class $name's body never closes")
        }
    }

    /** Every top-level and nested class compiled from the engine's main sources (the folder or jar its classes load from). */
    private fun mainClasses(): List<Class<*>> {
        val url = requireNotNull(VitroSession::class.java.protectionDomain?.codeSource?.location) { "no location for the engine's classes" }
        val location = File(url.toURI())
        val names = if (location.isDirectory) {
            location.walkTopDown().filter { it.isFile && it.extension == "class" }.map { it.relativeTo(location).invariantSeparatorsPath }.toList()
        } else {
            JarFile(location).use { jar -> jar.entries().asSequence().map { it.name }.filter { it.endsWith(".class") }.toList() }
        }
        val loader = VitroSession::class.java.classLoader
        val classes = names.filter { it.startsWith(PKG_PATH) }
            .map { it.removeSuffix(".class").replace('/', '.') }
            .map { Class.forName(it, false, loader) }
        assertTrue("found the engine's compiled classes in $location (${classes.size})", classes.size > 300)
        return classes
    }

    private companion object {
        const val PKG = "dev.glassworks.engine.vitro."
        const val PKG_PATH = "dev/glassworks/engine/vitro/"
        const val MAX_LINES = 800
        const val MAX_SLACK = 200
        const val MAX_PARAMS = 12

        /** Lines, as `wc -l` counts them (a last line without its newline counts too). */
        fun lineCount(text: String) = text.count { it == '\n' } + if (text.isNotEmpty() && !text.endsWith('\n')) 1 else 0

        /**
         * The files over [MAX_LINES] when this was written (2026-12-04), each at its size then plus 50. Lower an entry
         * when a split takes its file down (the test says to what), and remove it once the file is within [MAX_LINES].
         */
        val CEILINGS: Map<String, Int> = mapOf(
            "cards/MoreInfoSheet.kt" to 1515,
            "cards/MarkdownRenderer.kt" to 1739,
            "VitroEngine.kt" to 1886,
            "cards/ThermostatDial.kt" to 1441, // lowered from 1479: ClimateTargets and RingTouch moved out (#3642, #3706)
            "theme/ThemeResolver.kt" to 1745,
            "model/LovelaceModel.kt" to 1115, // lowered from 1544: VisibilityCondition moved to VisibilityCondition.kt
            "cards/CalendarCard.kt" to 1412, // lowered from 1481: its header moved to CalendarHeader.kt (#1860), its days to CalendarDays.kt
            "cards/CustomButtonCard.kt" to 1440,
            "cards/TileCard.kt" to 1410,
            "clarity/VitroClarity.kt" to 1354,
            "cards/EntityRowControls.kt" to 989, // lowered from 1026: what a script takes moved to ScriptServices.kt
            "cards/WebIslandCardView.kt" to 1258,
            "ui/VitroView.kt" to 1282, // raised from 1230: #1515 and #1520 (no native card renders unseen) took it to 1232
            "cards/MoreInfoControls.kt" to 1009,
            // HA 2026.12's cover dialog (#1494), which landed over the line.
            "cards/MoreInfoCover.kt" to 1130,
            "cards/MoreInfoCoverDrawing.kt" to 864,
            "ui/CardSurface.kt" to 1192,
            "cards/MediaControlCard.kt" to 1160,
            "cards/ClockCard.kt" to 1137,
            "cards/MarkdownCss.kt" to 1078,
            "cards/LiveCameraFeed.kt" to 1073,
            "ui/MdiIcons.kt" to 978, // lowered from 1006: MdiIconView moved to MdiIconView.kt
            "data/HaBootstrapMetadata.kt" to 950, // lowered from 965: the registry refetch debounce moved to RegistryBursts.kt
            "data/EntityStore.kt" to 891, // new: #1519 (HA's delivered states, revertLocal) took it from 785 to 841
            "cards/HaChart.kt" to 906, // lowered from 958: the time axis moved to TimeAxis.kt (#3873)
            "island/VitroIslandServer.kt" to 914,
            "cards/EntityRowView.kt" to 892,
            "compat/CardCompat.kt" to 870,
        )

        /** ui/ and cards/ classes over [MAX_PARAMS] constructor parameters today, and why. */
        val WIDE_CONSTRUCTORS: Map<String, String> = mapOf(
            "ui.VitroSession" to "the page's hooks into the engine, one parameter each; built once per page",
            "ui.VitroCardContext" to "its old secondary constructor, session and scope in one list, kept for the cards and tests that build one",
            "cards.LineChartSpec" to "a value: one line chart's ECharts setup",
            "cards.LogbookEntry" to "a value: one logbook row as HA's logbook answers it",
            "cards.MdSvg.ShapeStyle" to "a value: one SVG shape's parsed paint",
            "cards.StatisticsChartData.Input" to "a value: what a statistics graph read on the main thread",
            "cards.WebIslandCardView.Island" to "a value: an island's page and slot handed between builds (the file is #1514's)",
        )

        /** VitroView's exposed mutable collections today, and why (VitroView.kt is step 1b-1's; they move with it). */
        val VIEW_COLLECTIONS: Map<String, String> = mapOf(
            "viewBackStack" to "the views Back returns to; VitroViewRouting.kt and VitroViewBuilders.kt push and pop it",
            "periodicChecks" to "the cards' `time` and `user` visibility re-checks; VitroPeriodicChecks.kt adds them",
            "checkBoundaries" to "the off-minute seconds of those checks; VitroPeriodicChecks.kt adds them",
            "guessedStates" to "entities a build guessed without their state; VitroViewRouting.kt reads them",
        )
    }
}
