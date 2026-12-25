/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Looper
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.util.AttributeSet
import android.view.View
import android.view.ViewGroup
import android.widget.ScrollView
import android.widget.TextView
import dev.glassworks.engine.ShowsPrivate
import dev.glassworks.engine.vitro.cards.MoreInfoDetails
import dev.glassworks.engine.vitro.cards.MoreInfoDetailsView
import dev.glassworks.engine.vitro.cards.MoreInfoSheet
import dev.glassworks.engine.vitro.cards.TextPieces
import dev.glassworks.engine.vitro.cards.YamlLines
import dev.glassworks.engine.vitro.cards.YamlView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.FrontendLocale
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.HaFeatures
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.HaToast
import dev.glassworks.engine.vitro.ui.MdiIcons
import java.io.File
import java.util.TimeZone
import java.util.concurrent.TimeUnit
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.annotation.RealObject
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowLog
import org.robolectric.shadows.ShadowTextView
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.ClassParameter.from

/** An entity's details, as Home Assistant's `ha-more-info-details` has them (#2473), and that nothing in them leaves the panel. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h480dp-land-hdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MoreInfoDetailsTest {
    private var activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    private val store = EntityStore()
    private val zone = HaLocale.deviceTimeZone
    private val locale = HaLocale.current
    private val worker = MoreInfoDetails.worker
    private val toasts = ArrayList<HaToast>()
    private val went = ArrayList<String>()
    private val waiting = ArrayDeque<Runnable>()
    private val colors = JSONObject(javaClass.getResource("/dev/glassworks/engine/vitro/data/yaml-colors.json")!!.readText())
    private val desk = plain(colors.getJSONObject("attributes")) as Map<String, Any?>

    @Before fun home() {
        MdiIcons.init(activity)
        MdiIcons.catalogSize()
        HaLocale.deviceTimeZone = { TimeZone.getTimeZone("America/Chicago") }
        MoreInfoDetails.worker = java.util.concurrent.Executor { waiting += it }
        HaDisplay.applyRegistry(JSONObject().put("entities", JSONArray()))
        VitroFailures.resetForTest() // it logs each kind once
    }

    @After fun forget() {
        HaLocale.deviceTimeZone = zone
        HaLocale.set(locale, notify = false)
        MoreInfoDetails.worker = worker
        VitroFailures.listener = null
        HaDisplay.reset()
    }

    private fun plain(v: Any?): Any? = when (v) {
        is JSONObject -> LinkedHashMap<String, Any?>().also { m -> for (k in v.keys()) m[k] = plain(v.get(k)) }
        is JSONArray -> (0 until v.length()).map { plain(v.get(it)) }
        JSONObject.NULL -> null
        else -> v
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idleFor(400, TimeUnit.MILLISECONDS)
    private fun work() { while (waiting.isNotEmpty()) waiting.removeFirst().run(); idle() }

    private fun open(attributes: Map<String, Any?>, id: String = "light.desk", dark: Boolean = true, font: Float = 1f): MoreInfoSheet {
        store.putLocal(EntityState(id, "on", attributes, TIME, TIME))
        val session = testSession(store = store, haUser = { JSONObject().put("is_admin", true) }, haConfig = { JSONObject().put("version", "2026.12.2") }, navigate = { went += it }, showToast = { toasts += it })
        return MoreInfoSheet(testContext(activity, store, session = session, viewIndex = -1, theme = ThemeResolver.resolve(ThemeCatalog(), dark).copy(fontScale = font))) { went += "closed" }.also {
            activity.setContentView(it)
            showWindow(activity.window.decorView)
            it.show(id, details = true)
            idle()
        }
    }

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())
    private fun details(sheet: View) = all(sheet).filterIsInstance<MoreInfoDetailsView>().single()
    private fun texts(v: View) = all(v).filterIsInstance<TextView>().map { it.text.toString() }.filter { it.isNotEmpty() }
    private fun button(sheet: View, words: String) = all(sheet).single { it.isClickable && it.contentDescription == words }
    private fun yaml(sheet: View) = all(sheet).filterIsInstance<YamlView>().single()
    private fun pieces(column: ViewGroup) = (0 until column.childCount).map { column.getChildAt(it) as TextView }.sortedBy { it.top }
    private fun scroll(sheet: View, y: Int) = all(sheet).filterIsInstance<ScrollView>().single().let {
        it.scrollTo(0, y)
        // Android tells it with the next frame, which nothing draws here.
        ReflectionHelpers.callInstanceMethod<Unit>(it.viewTreeObserver, "dispatchOnScrollChanged")
        idle()
        it
    }
    private fun braces(sheet: View) { button(sheet, HaText.ui("ui.dialogs.more_info_control.toggle_yaml_mode")).performClick(); idle() }

    @Test fun theListsAreHomeAssistants() {
        val sheet = open(desk + ("schedule" to listOf(mapOf("day" to "monday", "from" to "07:30"), mapOf("day" to "sunday"))))
        val seen = texts(details(sheet))
        assertEquals(listOf("Entity", "ID", "light.desk", "State", "On", "Last changed", "November 12, 2026 at 8:08:00\u202fAM", "Last updated", "November 12, 2026 at 8:08:00\u202fAM", "Attributes").map(::spaced), seen.take(10).map(::spaced))
        val rows = seen.drop(10).chunked(2).associate { it[0] to it[1] }
        assertEquals("by their names, a number in one as a number", listOf("Room 2", "Room 10"), rows.keys.filter { it.startsWith("Room") })
        assertEquals("50%", rows["Brightness"])
        assertEquals("Effect, Flash, Transition", rows["Supported features"])
        assertEquals("Unknown", rows["Empty"])
        assertEquals("None, Colorloop, Slow fade", rows.getValue(rows.keys.single { "ffect" in it && "None, " in rows.getValue(it) }))
        assertEquals("a page folds its white space", "First line Second line with 'quotes' and: a colon", rows["Note"])
        assertEquals("but an object's lines stay", "- day: monday\nfrom: '07:30'\n- day: sunday", rows["Schedule"])
        assertEquals("min: 1\nmax: 254.5\ndeep:\na:\n- 1\n- 2\n- 3\nb: {}", rows["Limits"])
    }

    private fun spaced(s: String) = s.replace('\u202f', ' ')

    @Test fun anEntityWithoutAttributesSaysSo() {
        assertEquals(listOf("Attributes", "None"), texts(details(open(emptyMap(), "sun.sun"))).takeLast(2))
    }

    /** Every character of the editor's text and its color, light and dark, as Chromium drew Home Assistant's own. */
    @Test fun theYamlIsHomeAssistantsWithItsColors() {
        for (dark in listOf(true, false)) {
            val sheet = open(desk, dark = dark)
            braces(sheet)
            val yaml = yaml(sheet)
            val numbers = pieces(yaml.numbers).joinToString("\n") { it.text }
            val lines = pieces(yaml.lines).foldIndexed(SpannableStringBuilder()) { i, all, piece -> if (i > 0) all.append('\n'); all.append(piece.text) }
            val want = colors.getJSONArray(if (dark) "dark" else "light")
            assertTrue("${want.length()}", want.length() > 30)
            val plainColor = pieces(yaml.lines).first().currentTextColor
            val text: Spanned = lines
            var at = 0
            for (i in 0 until want.length()) {
                val runs = want.getJSONArray(i)
                for (r in 0 until runs.length()) {
                    val (words, color) = runs.getJSONArray(r).let { it.getString(0) to it.optString(1).takeIf { c -> c.startsWith("#") } }
                    for (c in words) {
                        assertEquals("line ${i + 1}", c, text[at])
                        val drawn = text.getSpans(at, at + 1, ForegroundColorSpan::class.java).firstOrNull()?.foregroundColor ?: plainColor
                        if (c != ' ' && color != null) assertEquals("line ${i + 1} '$words'", color, "#%06X".format(drawn and 0xFFFFFF))
                        at++
                    }
                }
                assertEquals("line ${i + 1} ends", '\n', text[at++])
            }
            assertEquals("a number for each line, the empty last one too", (1..text.count { it == '\n' } + 1).joinToString("\n"), numbers)
            braces(sheet)
            assertEquals("and back", "Entity", texts(details(sheet)).first())
        }
    }

    /** A theme that makes its cards see-through leaves the editor as it is, and one can color the editor by itself (codemirror.ts, `haTheme`). */
    @Test fun aGlassThemeLeavesTheEditorReadable() {
        for (dark in listOf(true, false)) {
            val solid = if (dark) 0xFF1C1C1C.toInt() else Color.WHITE
            val glass = ThemeResolver.resolve(ThemeCatalog(), dark).let { it.copy(cardBackgroundColor = 0x33FFFFFF, vars = it.vars + ("ha-card-background" to "rgba(255,255,255,0.2)")) }
            fun view(vars: Map<String, String> = emptyMap()) = YamlView(testContext(activity, store, theme = glass.copy(vars = glass.vars + vars), viewIndex = -1)) {}
            fun fill(v: View) = (v.background as GradientDrawable).color!!.defaultColor
            assertEquals("dark $dark", solid, fill(view()))
            assertTrue("text on it", contrast(glass.primaryTextColor, solid) > 4.5)
            val own = view(mapOf("code-editor-background-color" to "#102030", "code-editor-gutter-color" to "var(--my-gutter)", "my-gutter" to "#405060"))
            assertEquals(0xFF102030.toInt(), fill(own))
            assertEquals(0xFF405060.toInt(), fill(own.getChildAt(0)))
            assertEquals(0xFF123456.toInt(), YamlLines.Colors(glass.copy(vars = glass.vars + ("codemirror-property" to "#123456"))).key)
        }
    }

    /** WCAG's contrast of two opaque colors. */
    private fun contrast(a: Int, b: Int): Double {
        fun light(c: Int) = listOf(Color.red(c) to 0.2126, Color.green(c) to 0.7152, Color.blue(c) to 0.0722).sumOf { (v, w) -> (v / 255.0).let { if (it <= 0.04045) it / 12.92 else Math.pow((it + 0.055) / 1.055, 2.4) } * w }
        val (x, y) = listOf(light(a), light(b)).sortedDescending()
        return (x + 0.05) / (y + 0.05)
    }

    @Test fun whatsInAKeyOrATextIsNotAMark() {
        val theme = ThemeResolver.resolve(ThemeCatalog(), true)
        val c = YamlLines.Colors(theme)
        fun colored(yaml: String): List<Pair<String, Int>> = (YamlLines.pieces(yaml, c).single().text as Spanned).let { t ->
            t.getSpans(0, t.length, ForegroundColorSpan::class.java).sortedBy(t::getSpanStart).map { t.substring(t.getSpanStart(it), t.getSpanEnd(it)) to it.foregroundColor }
        }
        assertEquals(listOf("'a: b'" to c.key, ":" to c.mark, "1e3" to c.string), colored("'a: b': 1e3"))
        assertEquals(listOf("'it''s'" to c.key, ":" to c.mark, "-0.5" to c.number), colored("'it''s': -0.5"))
        assertEquals(listOf("\"a\\\"\"" to c.key, ":" to c.mark, "[]" to c.mark), colored("\"a\\\"\": []"))
        assertEquals("a quoted text isn't a key", listOf("-" to c.mark, "'a: b'" to c.string), colored("- 'a: b'"))
        assertEquals("a block ends where its key's column does", listOf("a", ":", ">-", "b", ":", "1").zip(listOf(c.key, c.mark, c.block, c.key, c.mark, c.number)), colored("a: >-\n  x: 1\n\n  - y\nb: 1"))
        assertEquals(listOf("-", "a", ":", "|", "b", ":", "x").zip(listOf(c.mark, c.key, c.mark, c.block, c.key, c.mark, c.string)), colored("- a: |\n    c: 1\n  b: x"))
        assertEquals(listOf("http://a/b" to c.string), colored("http://a/b"))
    }

    // ---- Private ----

    /** A token in every kind of attribute: shown to whoever looks, and nowhere else. */
    @Test fun nothingOfItLeavesThePage() {
        val secrets = mapOf(
            "access_token" to SECRET, "picture" to "https://homeassistant.local/api/camera?token=$SECRET", "path" to "/api/image?authSig=$SECRET",
            "objects" to listOf(mapOf("token" to SECRET)), "map" to mapOf(SECRET to SECRET), "list" to listOf(SECRET, "b"), SECRET to 1,
            "long" to List(400) { mapOf("key" to "$SECRET$it") }, "number" to 5, "supported_features" to 44,
        )
        val errors = ArrayList<Throwable>()
        ShadowLog.clear()
        val sheet = open(secrets)
        work()
        assertTrue(texts(details(sheet)).any { SECRET in it })
        braces(sheet)
        work()
        assertTrue(texts(details(sheet)).any { SECRET in it })
        assertTrue("no picture of this page", ShowsPrivate.on(activity.window.decorView))
        button(sheet, HaText.ui("ui.components.yaml-editor.copy_to_clipboard")).performClick()
        idle()
        // Something in it that can't be written fails with the text it was at in its message.
        VitroFailures.listener = { _, _, e -> errors += e }
        store.putLocal(EntityState("light.desk", "on", secrets + ("bad" to listOf(mapOf("a" to Bad))) + ("pad" to "x".repeat(3_000)), TIME, TIME + 1))
        idle()
        work()
        assertEquals(1, errors.size)
        assertTrue("the test's own failure names it", SECRET in errors.single().message.orEmpty())
        for (l in ShadowLog.getLogs()) assertFalse("${l.tag}: a line of the log", SECRET in l.msg.orEmpty() || SECRET in l.throwable?.message.orEmpty())
        assertTrue("said by its kind", ShadowLog.getLogs().any { "IllegalStateException" in it.msg.orEmpty() })
        button(sheet, HaText.ui("ui.dialogs.more_info_control.back_to_info")).performClick()
        idle()
        assertFalse("the dialog itself is no secret", ShowsPrivate.on(activity.window.decorView))
    }

    /** What fails before it's long enough for the worker fails on the main thread. */
    @Test fun aShortValueThatFailsSaysNoMoreThanItsKind() {
        for ((what, attributes) in listOf("alone" to mapOf("bad" to Bad, "good" to "seen"), "in an object" to mapOf("bad" to listOf(mapOf("a" to Bad)), "good" to "seen"))) for (yaml in listOf(false, true)) {
            val where = "$what, ${if (yaml) "YAML" else "lists"}"
            val errors = ArrayList<Throwable>()
            VitroFailures.listener = { _, _, e -> errors += e }
            ShadowLog.clear()
            val sheet = open(if (yaml) desk else attributes)
            if (yaml) {
                braces(sheet)
                store.putLocal(EntityState("light.desk", "on", attributes, TIME, TIME + 1))
                idle()
            }
            assertTrue("$where: nothing went over the worker", waiting.isEmpty())
            assertTrue(where, errors.isNotEmpty() && errors.all { SECRET in it.message.orEmpty() })
            for (l in ShadowLog.getLogs()) assertFalse("$where: ${l.tag}", SECRET in l.msg.orEmpty() || SECRET in l.throwable?.message.orEmpty())
            assertTrue("$where: the dialog stays", went.isEmpty() && sheet.isAttachedToWindow)
            if (!yaml) assertTrue("$where: and the rest is there", "seen" in texts(details(sheet)))
        }
    }

    private object Bad { override fun toString(): String = error("can't write $SECRET") }

    @Test @Config(shadows = [Seen::class]) fun theRecentAppsShowNothingOfItOnAndroid13() {
        val sheet = open(desk)
        assertEquals(false, recents())
        button(sheet, HaText.ui("ui.dialogs.more_info_control.back_to_info")).performClick()
        idle()
        assertEquals(true, recents())
    }

    @Test @Config(sdk = [28]) fun belowAndroid13ItOpensToo() {
        assertEquals("Entity", texts(details(open(desk))).first())
    }

    private fun recents() = Seen.last

    /** Robolectric keeps no answer of its own for it. */
    @org.robolectric.annotation.Implements(Activity::class, minSdk = 33)
    class Seen : org.robolectric.shadows.ShadowActivity() {
        @org.robolectric.annotation.Implementation fun setRecentsScreenshotEnabled(enabled: Boolean) { last = enabled }
        companion object { var last: Boolean? = null }
    }

    // ---- Copying ----

    @Test fun theIdAndTheYamlAreCopied() {
        val clips = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val sheet = open(desk)
        button(sheet, HaText.ui("ui.dialogs.more_info_control.copy_value", "label" to "ID", "value" to "light.desk")).performClick()
        assertEquals("light.desk", clips.primaryClip!!.getItemAt(0).text.toString())
        assertEquals(HaText.ui("ui.common.copied_clipboard"), toasts.single().message)
        assertNull("an entity's id is no secret", clips.primaryClip!!.description.extras)
        braces(sheet)
        button(sheet, HaText.ui("ui.components.yaml-editor.copy_to_clipboard")).performClick()
        assertEquals(MoreInfoDetails.yaml(store["light.desk"]!!), clips.primaryClip!!.getItemAt(0).text.toString())
        assertTrue("Android shows a copied text unless it's told", clips.primaryClip!!.description.extras.getBoolean("android.content.extra.IS_SENSITIVE"))
    }

    // ---- Long ones ----

    @Test fun aLongAttributeIsWrittenAwayFromThePageAndLaidOutAsItsScrolledTo() {
        val sheet = open(mapOf("forecast" to List(3_000) { mapOf("hour" to it, "price" to it / 7.0) }))
        assertEquals("not on the main thread", 1, waiting.size)
        work()
        fun laidOut() = all(details(sheet)).filterIsInstance<TextView>().sumOf { it.lineCount }
        val first = laidOut()
        assertTrue("$first", first in 100..500)
        repeat(4) { scroll(sheet, Int.MAX_VALUE / 2) }
        assertTrue("${laidOut()}", laidOut() > first + 300)
        // The next state leaves the page where it was.
        val at = all(sheet).filterIsInstance<ScrollView>().single().scrollY
        store.putLocal(store["light.desk"]!!.copy(state = "off"))
        idle(); work()
        assertEquals(at, all(sheet).filterIsInstance<ScrollView>().single().scrollY)
    }

    /** 3,000 lines of YAML, scrolled through 100 at a time: the 15th step costs no more than the second did (#4425). */
    @Test fun scrollingALongYamlCostsTheSameEverywhere() {
        val sheet = open(mapOf("forecast" to List(1_000) { mapOf("hour" to it, "price" to it / 7.0, "note" to "n") }))
        work()
        braces(sheet)
        work()
        val step = Math.round(100 * 19.6f * activity.resources.displayMetrics.density)
        val costs = (1..15).map { i ->
            val before = YamlView.measured
            scroll(sheet, i * step)
            YamlView.measured - before
        }
        assertTrue("$costs", costs[1] > 0)
        for (cost in costs.drop(2)) assertTrue("$costs", cost <= 2 * costs[1])
    }

    /** What's on the page of it is what's near the screen, at its place, wherever one scrolls to and back. */
    @Test fun aLongYamlHoldsOnlyWhatsNearTheScreen() {
        val sheet = open(mapOf("forecast" to List(1_000) { mapOf("hour" to it, "price" to it / 7.0, "note" to "n") }))
        work()
        braces(sheet)
        work()
        val yaml = yaml(sheet)
        val whole = MoreInfoDetails.yaml(store["light.desk"]!!).split('\n')
        val row = 19.6f * activity.resources.displayMetrics.density
        val height = yaml.height
        for (y in listOf(0, 20_000, 60_000, Int.MAX_VALUE / 2, 40_000, 0)) {
            val shown = scroll(sheet, y)
            assertEquals("the page is as long as all of it from the start", height, yaml.height)
            assertFalse("and isn't laid out again", details(sheet).isLayoutRequested)
            val lines = pieces(yaml.lines)
            assertTrue("${lines.size}", lines.sumOf { it.lineCount } in 20..200)
            for ((piece, numbers) in lines.zip(pieces(yaml.numbers))) {
                val first = Math.round((piece.top - 16 * activity.resources.displayMetrics.density) / row)
                assertEquals(whole.subList(first, minOf(first + piece.lineCount, whole.size)).joinToString("\n"), piece.text.toString())
                assertEquals("${first + 1}", numbers.text.toString().substringBefore('\n'))
                assertEquals(piece.top to piece.height, numbers.top to numbers.height)
            }
            val at = android.graphics.Rect().also { shown.offsetDescendantRectToMyCoords(yaml.lines, it) }.top
            val edge = Math.round(16 * activity.resources.displayMetrics.density)
            assertTrue("no gap over the screen at $y", at + lines.first().top <= maxOf(shown.scrollY, at + edge))
            assertTrue("nor under it at $y", at + lines.last().bottom >= minOf(shown.scrollY + shown.height, at + yaml.lines.height - edge) - 1)
        }
        // The next state leaves the page where it was, and the button copies all of it.
        val shown = scroll(sheet, 30_000)
        store.putLocal(store["light.desk"]!!.let { it.copy(attributes = it.attributes + ("more" to 1)) })
        idle(); work()
        assertEquals(30_000, shown.scrollY)
        button(sheet, HaText.ui("ui.components.yaml-editor.copy_to_clipboard")).performClick()
        val clip = activity.getSystemService(ClipboardManager::class.java).primaryClip!!
        assertEquals(MoreInfoDetails.yaml(store["light.desk"]!!), clip.getItemAt(0).text.toString())
    }

    /** Each piece's own lines are as tall as the room it has, or the last ones are cut off: on a panel whose style spaces every text's lines out too. */
    @Test @Config(shadows = [SpacedText::class]) fun noLineOfThePiecesIsCutOff() {
        val lines = List(300) { mapOf("hour" to it, "price" to it / 7.0, "note" to listOf("n", "\u05e9\u05dc\u05d5\u05dd", "\u0e2a\u0e27\u0e31\u0e2a\u0e14\u0e35", "\u4f60\u597d")[it % 4]) }
        for (qualifiers in listOf("w960dp-h480dp-land-hdpi", "w411dp-h800dp-port-420dpi")) for (font in listOf(1f, 1.3f)) {
            RuntimeEnvironment.setQualifiers(qualifiers)
            activity = Robolectric.buildActivity(Activity::class.java).setup().get()
            assertEquals("the style is this panel's", 1.1f, TextView(activity).lineSpacingMultiplier, 0f)
            val sheet = open(mapOf("forecast" to lines), font = font)
            work()
            braces(sheet)
            work()
            val yaml = yaml(sheet)
            for (y in listOf(0, 3_000, 7_000, Int.MAX_VALUE / 2)) {
                scroll(sheet, y)
                for (column in listOf(yaml.numbers, yaml.lines)) {
                    val pieces = pieces(column)
                    for (p in pieces) {
                        // Android gives the empty line after the last one no height of its own. There's nothing in it to cut.
                        val empty = p.text.endsWith("\n")
                        if (empty) assertTrue("only the last", p === pieces.last() && p.layout.height <= p.height)
                        else assertEquals("$qualifiers $font at $y", p.height, p.layout.height)
                    }
                    for ((a, b) in pieces.zipWithNext()) assertEquals(a.bottom, b.top)
                }
            }
            assertTrue("the end was seen", pieces(yaml.numbers).last().text.toString().endsWith("${MoreInfoDetails.yaml(store["light.desk"]!!).count { it == '\n' } + 1}"))
        }
    }

    /** An entity that changes faster than the worker writes: only what's still wanted when its turn comes is written. */
    @Test fun tenStatesInARowAreWrittenOnce() {
        var written = 0
        val counts = object { override fun toString() = "x".also { written++ } }
        fun state(i: Int) = mapOf("number" to i, "long" to listOf(mapOf("a" to counts, "b" to "y".repeat(3_000), "i" to i)))
        for (yaml in listOf(false, true)) {
            val sheet = open(state(0))
            if (yaml) braces(sheet)
            work()
            written = 0
            for (i in 1..10) { store.putLocal(EntityState("light.desk", "on", state(i), TIME, TIME + i)); idle() }
            assertEquals("yaml $yaml", 10, waiting.size)
            work()
            assertEquals("yaml $yaml", 1, written)
            assertTrue("the last one", texts(details(sheet)).any { "i: 10" in it })
            for (i in 11..13) { store.putLocal(EntityState("light.desk", "on", state(i), TIME, TIME + i)); idle() }
            sheet.dismiss()
            work()
            assertEquals("none for a dialog that closed", 1, written)
        }
    }

    @Test fun aLineOfAMegabyteIsFolded() {
        val line = "x".repeat(1_000_000)
        val pieces = TextPieces.cut(line)
        assertEquals(line, pieces.joinToString(""))
        assertTrue(pieces.all { it.length <= 2 * TextPieces.CHARS })
        val yaml = YamlLines.pieces("a: $line\nb: 1\n", YamlLines.Colors(ThemeResolver.resolve(ThemeCatalog(), true)))
        assertTrue(yaml.all { p -> p.text.split('\n').let { l -> l.size <= YamlLines.LINES && l.all { it.length <= YamlLines.WIDE } } })
        assertEquals("one number for all of it", listOf("1", "2", "3"), yaml.flatMap { it.numbers.split('\n') }.filter { it.isNotEmpty() })
    }

    @Test fun aCutTakesWhatItFallsOn() {
        val words = List(3_000) { "word$it" }
        val pieces = TextPieces.cut(words.joinToString(" "))
        assertTrue(pieces.size > 3)
        assertEquals(words, pieces.flatMap { it.split(' ') })
        val lines = List(250) { "$it" }
        assertEquals(listOf(100, 100, 50), TextPieces.cut(lines.joinToString("\n")).map { it.lines().size })
        assertEquals(listOf(""), TextPieces.cut(""))
        assertTrue("no half of a character", TextPieces.cut("\uD83D\uDE00".repeat(9_000) ).all { !it[0].isLowSurrogate() })
    }

    /** Each line takes every word that fits, as a browser's. Android's own way evens them out: seen on a device, the host's fonts don't show it. */
    @Test fun aLongTextFillsEachLine() {
        val words = "A sentence that goes on for quite some time, so that it needs more than one line in the dialog, and more than eighty characters in YAML."
        val text = all(details(open(mapOf("about" to words)))).filterIsInstance<TextView>().single { it.text.startsWith("A sentence") }
        assertEquals(android.text.Layout.BREAK_STRATEGY_SIMPLE, text.breakStrategy)
        assertEquals(android.text.Layout.HYPHENATION_FREQUENCY_NONE, text.hyphenationFrequency)
    }

    @Test fun aLinkOpens() {
        val sheet = open(desk)
        val link = all(details(sheet)).filterIsInstance<TextView>().single { "homeassistant.local" in it.text }
        assertEquals("the browser's own link color", 0xFF00CADB.toInt(), link.currentTextColor)
        assertTrue("underlined", (link as dev.glassworks.engine.vitro.ui.UnderlinesAll).underlineAll)
        generateSequence(link as View) { it.parent as? View }.first { it.isClickable }.performClick()
        idle()
        assertEquals(listOf("https://homeassistant.local/lamps/desk"), went)
    }

    @Test fun whatAnEntityCanDoByName() {
        assertEquals(listOf("Set position", "Set tilt position"), HaFeatures.of("cover", 4 or 128))
        assertEquals(emptyList<String>(), HaFeatures.of("light", 1))
        assertEquals(emptyList<String>(), HaFeatures.of("light", null))
        assertNull(HaFeatures.of("sensor", 1))
        assertEquals(24, HaFeatures.of("media_player", -1)!!.size + 2)
    }

    @Test fun aStateThatGoesTakesThemWithIt() {
        val sheet = open(desk)
        details(sheet).bind(null)
        assertEquals(emptyList<String>(), texts(details(sheet)))
        details(sheet).bind(store["light.desk"])
        assertNotNull(texts(details(sheet)).first())
    }

    /** The page's sides change, the editor's don't. */
    @Test fun inHebrewTheRowsMirrorAndTheYamlDoesNot() {
        HaLocale.set(FrontendLocale(language = "he"), notify = false)
        val sheet = open(desk)
        fun x(v: View) = IntArray(2).also(v::getLocationInWindow)[0]
        val all = all(details(sheet)).filterIsInstance<TextView>()
        val label = all.single { it.text.toString() == HaText.ui("ui.dialogs.more_info_control.entity_id") }
        val value = all.single { it.text.toString() == "light.desk" }
        assertTrue("the label is at the right", x(label) > x(value))
        braces(sheet)
        val yaml = yaml(sheet)
        val (numbers, lines) = pieces(yaml.numbers).first() to pieces(yaml.lines).first()
        assertTrue("the numbers are at the left", x(numbers) < x(lines))
        assertEquals("and so does a line start", 0f, lines.layout.getLineLeft(0), 1f)
    }

    // ---- Pictures ----

    /** For the PR and beside Home Assistant's own, only with `-PvitroMockupDir=<dir>`. */
    @Test @Config(shadows = [Seen::class]) fun pictures() {
        val dir = System.getProperty("vitro.mockupDir")
        assumeTrue(dir != null)
        for ((name, qualifiers) in listOf("s1" to "w960dp-h480dp-land-hdpi", "tall" to "w411dp-h800dp-port-xhdpi", "big" to "w1200dp-h900dp-land-mdpi", "hebrew" to "w411dp-h800dp-port-xhdpi")) for (dark in listOf(true, false)) {
            HaLocale.set(FrontendLocale(language = if (name == "hebrew") "he" else "en"), notify = false)
            RuntimeEnvironment.setQualifiers(qualifiers)
            activity = Robolectric.buildActivity(Activity::class.java).setup().get()
            for ((id, attributes) in listOf("light.desk" to desk, "sun.sun" to emptyMap())) {
                val sheet = open(attributes, id, dark)
                for (mode in listOf("", "-yaml")) {
                    if (mode.isNotEmpty()) braces(sheet)
                    work()
                    val bitmap = Bitmap.createBitmap(sheet.width, sheet.height, Bitmap.Config.ARGB_8888)
                    sheet.draw(Canvas(bitmap))
                    File(dir!!, "$name-${if (dark) "dark" else "light"}-$id$mode.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
                }
            }
        }
    }

    /** TextView on a panel whose own style spaces lines out, as the Aqara S1's does. */
    @Implements(TextView::class)
    class SpacedText : ShadowTextView() {
        @RealObject private lateinit var real: TextView

        @Implementation
        @Suppress("TestFunctionName")
        override fun __constructor__(context: Context, attrs: AttributeSet?, style: Int, styleRes: Int) {
            val int = Int::class.javaPrimitiveType
            Shadow.invokeConstructor(TextView::class.java, real, from(Context::class.java, context), from(AttributeSet::class.java, attrs), from(int, style), from(int, styleRes))
            real.setLineSpacing(0f, 1.1f)
        }
    }

    private companion object {
        const val SECRET = "not-to-be-seen"

        /** 2026-11-12 08:08 in Chicago. */
        const val TIME = 1_794_492_480.0
    }
}
