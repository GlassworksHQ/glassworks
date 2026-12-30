/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.content.pm.ApplicationInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import dev.glassworks.engine.vitro.cards.ButtonChip
import dev.glassworks.engine.vitro.cards.DrawnText
import dev.glassworks.engine.vitro.cards.EntitiesCardView
import dev.glassworks.engine.vitro.cards.EntityRowLayout
import dev.glassworks.engine.vitro.cards.EntityRowView
import dev.glassworks.engine.vitro.cards.HaSwitchView
import dev.glassworks.engine.vitro.cards.PictureFallback
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.device.ShownChars
import dev.glassworks.engine.vitro.model.EntityFilterConfig
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.TimestampText
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.PictureBox
import dev.glassworks.engine.vitro.ui.VitroImageCache
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Duration
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * The entities card's plain row drawn as one view ([EntityRowView]): it draws what the row of four views it replaced
 * drew, pixel for pixel, on Android 8, the S1's Android 10 and Android 14 (whose TextViews lay text out differently),
 * and it taps, holds, toggles, reads and updates as that row did, with one view a row (two with a toggle).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [26, 29, 34], application = Application::class, qualifiers = "w960dp-h480dp-land-hdpi")
class EntityRowViewTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()
    private val calls = ArrayList<Triple<String, String, JSONObject?>>()
    private val moreInfo = ArrayList<String>()
    private var dark = true

    @After fun reset() {
        EntityRowView.enabled = true
        fontFamily = null
        activity.applicationInfo.flags = activity.applicationInfo.flags and ApplicationInfo.FLAG_SUPPORTS_RTL.inv()
    }

    /** The font list the cards are built with: null for the theme's (Roboto here), else a card's own. */
    private var fontFamily: String? = null

    private fun ctx() = VitroCardContext(
        context = fontFamily?.let { dev.glassworks.engine.vitro.ui.VitroFontContext(activity, it) } ?: activity, haBase = FakeHaServer.BASE, store = store,
        theme = ThemeResolver.resolve(ThemeCatalog(), dark), resources = emptyList(),
        accessToken = { FakeHaServer.TOKEN },
        callService = { d, s, data, _ -> calls += Triple(d, s, data) },
        navigate = {}, openMoreInfo = { moreInfo += it },
        fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
        now = { NOW },
    )

    private fun idle() = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(50))

    private fun put(id: String, state: String, vararg attrs: Pair<String, Any?>) =
        store.putLocal(EntityState(id, state, mapOf(*attrs), lastChanged = (NOW - 5 * 60_000) / 1000.0))

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    private fun count(v: View): Int = all(v).size

    /** [json]'s card on screen in a column [widthPx] wide ([rtl]: a right-to-left page), and its pixels. */
    private fun render(json: String, widthPx: Int = 464, rtl: Boolean = false): Pair<EntitiesCardView, IntArray> {
        // A view resolves right-to-left only in an app that says it supports it (the test app doesn't by itself).
        if (rtl) activity.applicationInfo.flags = activity.applicationInfo.flags or ApplicationInfo.FLAG_SUPPORTS_RTL
        val root = FrameLayout(activity)
        if (rtl) root.layoutDirection = View.LAYOUT_DIRECTION_RTL
        activity.setContentView(root)
        val parsed = LovelaceParser.parseCard(JSONObject(json))
        val card = if (parsed.type == "entity-filter") EntitiesCardView(ctx(), EntityFilterConfig.innerCard(parsed), parsed.raw)
        else EntitiesCardView(ctx(), parsed)
        root.addView(card, FrameLayout.LayoutParams(widthPx, ViewGroup.LayoutParams.WRAP_CONTENT))
        repeat(3) { idle() }
        val rows = all(card).filter { it is EntityRowView || it.javaClass.simpleName == "EntityRowLayout" }
        assertTrue("the card has rows", rows.isNotEmpty())
        val want = if (rtl) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
        assertTrue("every row is laid out ${if (rtl) "right to left" else "left to right"}", rows.all { it.layoutDirection == want })
        return card to pixels(card)
    }

    private fun pixels(v: View): IntArray {
        val bmp = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
        v.draw(Canvas(bmp))
        return IntArray(v.width * v.height).also { bmp.getPixels(it, 0, v.width, 0, 0, v.width, v.height) }
    }

    /** [json] drawn with the one-view rows and with the row of views they replace: the same size and the same pixels. */
    private fun assertSamePixels(json: String, widthPx: Int = 464, rtl: Boolean = false) {
        EntityRowView.enabled = false
        val (old, before) = render(json, widthPx, rtl)
        EntityRowView.enabled = true
        val (new, after) = render(json, widthPx, rtl)
        assertTrue("the old card has no one-view rows", all(old).none { it is EntityRowView })
        assertTrue("the new card has one-view rows", all(new).any { it is EntityRowView })
        assertEquals("size", old.width to old.height, new.width to new.height)
        val differ = before.indices.filter { before[it] != after[it] }
        if (differ.isNotEmpty()) dump(old.width, old.height, before, after)
        System.getProperty("vitro.mockupDir")?.takeIf { it.isNotBlank() }?.let { dump(old.width, old.height, before, after, java.io.File(it)) }
        assertTrue(
            "${differ.size} pixels differ, first at ${differ.take(5).map { it % old.width to it / old.width }}",
            differ.isEmpty(),
        )
    }

    /**
     * A failure's two renders, for a look: `build/reports/entity-row-view/<n>-{views,row}.png`; with
     * `-PvitroMockupDir=<dir>`, every case's, there (a PR's before and after).
     */
    private fun dump(w: Int, h: Int, before: IntArray, after: IntArray, dir: java.io.File = java.io.File("build/reports/entity-row-view")) {
        dir.mkdirs()
        val n = dir.list()?.size ?: 0
        for ((name, px) in listOf("views" to before, "row" to after)) {
            val bmp = Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888)
            java.io.File(dir, "$n-$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }

    private fun plainHome() {
        put("light.desk", "on", "friendly_name" to "Desk lamp", "rgb_color" to listOf(255, 120, 0))
        put("light.hall", "off", "friendly_name" to "Hall")
        put("switch.fan", "on", "friendly_name" to "Fan")
        put("switch.gone", "unavailable", "friendly_name" to "Gone")
        put("sensor.temp", "21.456", "friendly_name" to "Living room temperature", "unit_of_measurement" to "°C", "device_class" to "temperature", "state_class" to "measurement")
        put("binary_sensor.door", "on", "friendly_name" to "Front door", "device_class" to "door")
        put("sensor.unknown", "unknown", "friendly_name" to "Mystery")
    }

    @Test
    fun aRowsIconAndToggleFollowStateBadgeAndEntityToggle() {
        // hui-entities-card's rows get `color: "state"`: state-badge's stateColorCss (the unavailable color when
        // unavailable), under stateColorBrightness; ha-entity-toggle is disabled while unavailable.
        put("light.full", "on", "friendly_name" to "Full", "brightness" to 255)
        put("light.dim", "on", "friendly_name" to "Dim", "brightness" to 13)
        put("light.gone", "unavailable", "friendly_name" to "Gone light")
        put("binary_sensor.closed", "off", "friendly_name" to "Closed", "device_class" to "door")
        put("binary_sensor.gone", "unavailable", "friendly_name" to "Gone sensor", "device_class" to "door")
        val json = """{"type": "entities", "entities": ["light.full", "light.dim", "light.gone", "binary_sensor.closed", "binary_sensor.gone"]}"""
        for (flat in listOf(true, false)) {
            EntityRowView.enabled = flat
            val (card, _) = render(json)
            val icons: List<Int> = if (flat) {
                all(card).filterIsInstance<EntityRowView>().map { it.iconColor }
            } else {
                all(card).filter { it.javaClass.simpleName == "EntityRowLayout" }
                    .map { r -> all(r).filterIsInstance<dev.glassworks.engine.vitro.ui.MdiIconView>().first().tintColor }
            }
            val (full, dim, goneLight, closed, goneSensor) = icons
            val f = (13 + 245) / 500f
            fun ch(c: Int) = (c * f).roundToInt()
            assertEquals("a dimmed light's icon is HA's brightness filter of the full one",
                android.graphics.Color.rgb(ch(android.graphics.Color.red(full)), ch(android.graphics.Color.green(full)), ch(android.graphics.Color.blue(full))) and 0xFFFFFF,
                dim and 0xFFFFFF)
            assertEquals("unavailable rows share the unavailable color", goneLight, goneSensor)
            assertTrue("an unavailable binary sensor isn't --state-icon-color", goneSensor != closed)
            val switches = all(card).filterIsInstance<HaSwitchView>()
            assertEquals(listOf(true, true, false), switches.map { it.isEnabled })
            assertEquals(0.3f, switches[2].alpha, 0.001f)
        }
    }

    @Test
    fun anArabicNameShapesWithItsOwnFallbackWithoutChangingTheStateOrNextRow() {
        put("sensor.first", "21", "friendly_name" to "درجة الحرارة")
        put("sensor.second", "18", "friendly_name" to "Kitchen")
        val (card, _) = render("""{"type":"entities","entities":["sensor.first","sensor.second"]}""", widthPx = 672)
        val rows = all(card).filterIsInstance<EntityRowView>()
        val name = rows.first().drawnTexts().first()
        assertTrue(name.paint.isElegantTextHeight)
        assertEquals(android.text.Layout.getDesiredWidth(name.layout.text, name.paint), name.layout.getLineWidth(0), 0.5f)
        assertFalse(rows.first().drawnTexts().last().paint.isElegantTextHeight)
        assertFalse(rows.last().drawnTexts().first().paint.isElegantTextHeight)
    }

    @Test
    fun plainRowsDrawAsTheirViewsDid() {
        plainHome()
        for (d in listOf(true, false)) {
            dark = d
            assertSamePixels("""{"type": "entities", "title": "Home", "entities": ["light.desk", "light.hall", "switch.fan", "switch.gone", "sensor.temp", "binary_sensor.door", "sensor.unknown", "sensor.missing"]}""")
            assertSamePixels("""{"type": "entities", "entities": ["light.desk", {"entity": "sensor.temp", "name": "Temp", "icon": "mdi:thermometer"}]}""")
        }
    }

    @Test
    fun longNamesAndStatesDrawAsTheirViewsDid() {
        put("sensor.long_state", "AStateLongEnoughToPushTheNameAllTheWayOutOfTheRowAndThenSomeMore", "friendly_name" to "Squeezed out")
        put("sensor.long_name", "on", "friendly_name" to "A sensor name far too long for its column, cut with an ellipsis at its end")
        put("switch.long_name", "off", "friendly_name" to "A switch name far too long for its column, cut with an ellipsis at its end")
        put("sensor.wide", "1234567.89", "friendly_name" to "Energy used this year so far", "unit_of_measurement" to "kWh")
        val json = """{"type": "entities", "entities": ["sensor.long_state", "sensor.long_name", "switch.long_name", "sensor.wide"]}"""
        assertSamePixels(json)
        assertSamePixels(json, widthPx = 260)
        // The squeezed name keeps its first letters in the 8 px after it.
        val (card, _) = render(json)
        assertTrue(all(card).filterIsInstance<EntityRowView>().first().nameSqueezed)
    }

    @Test
    fun aNarrowRowDrawsAsGeckoViewDoes() {
        // The device parity run at 150 px (225 px here): a toggle leaves the name 16 px, too little for its first
        // letter and the ellipsis, so GeckoView draws "Kitc" cut, not "…"; a state wider than what's left runs on
        // past the row's padding, as HA's row overflows.
        put("light.kitchen", "on", "friendly_name" to "Kitchen Pendant")
        put("sensor.washer", "UnavailableForNow", "friendly_name" to "Laundry Washer")
        put("sensor.temp", "21.4", "friendly_name" to "Living Room", "unit_of_measurement" to "°C")
        val json = """{"type": "entities", "entities": ["light.kitchen", "sensor.washer", "sensor.temp"]}"""
        val width = (150 * activity.resources.displayMetrics.density).roundToInt()
        assertSamePixels(json, widthPx = width)
        val (card, _) = render(json, widthPx = width)
        val rows = all(card).filterIsInstance<EntityRowView>()
        assertTrue("the toggle row's name is cut, not ellipsized", rows[0].nameSqueezed)
        assertFalse(rows[0].drawnTexts().first().layout.text.contains('\u2026'))
        // The cut name's clip, as the device run's dump reads its shown letters: from where the name starts, across its
        // box and the 8 px after it up to the toggle, far narrower than its unbounded line.
        val cut = rows[0].drawnTexts().single()
        assertEquals(all(rows[0]).filterIsInstance<HaSwitchView>().single().left - cut.left, cut.clipWidth)
        assertTrue(cut.clipWidth < cut.layout.getLineWidth(0))
        assertTrue(cut.clipHeight > 0)
        val state = rows[1].drawnTexts().last()
        assertTrue("the long state runs past the row's padding", state.left + state.layout.width > rows[1].width - rows[1].paddingRight)
        assertEquals("…and is drawn whole", "UnavailableForNow", state.text.toString())
    }

    /** The letters the device run's dump reads of a row's [t], as VitroDump reads them ([ShownChars]), in row px. */
    private fun shownLetters(t: DrawnText): String {
        val clipRight = t.left + t.clipWidth
        val edge = ShownChars.rightEdge(clipRight, t.exact?.clipRightPx)
        val l = t.layout
        return (l.getLineStart(0) until l.getLineEnd(0)).filter { o ->
            val (a, b) = ShownChars.span(l, 0, o, t.left.toFloat(), 0f, t.exact)
            ShownChars.shows(a, b, t.left, edge)
        }.map { l.text[it] }.joinToString("").trim()
    }

    @Test
    fun aNameCutBareAtItsBoxIsReadAtGeckosAdvances() {
        // The device run's `entities-nested-conditional` at 150 px (#1305): both engines clip a toggle row's name at
        // 143.0 device px from the card's left, 34 px after it starts, and draw the same pixels there. "Hal" is 31.5 px
        // in Gecko (599 + 457 + 204 app units at 40 a px) and 31.51 in Android, so the last "l" of "Hall" has its
        // middle 0.05 px past the edge: the web probe read "Hal", and the dump, which gave a whole-px clip half a px of
        // slack, "Hall". Read at Gecko's advances to the exact edge, the dump reads what the probe reads, kerning
        // included ("Pati": the P-a pair pulls the "i" to 142.975, inside).
        val names = linkedMapOf("light.hall" to "Hall Lamp", "light.stair" to "Stair Lamp", "light.porch" to "Porch Lamp",
            "switch.patio" to "Patio Heater", "light.kitchen" to "Kitchen Pendant")
        for ((id, name) in names) put(id, "on", "friendly_name" to name)
        val ids = names.keys.joinToString(", ") { "\"$it\"" }
        val width = (150 * activity.resources.displayMetrics.density).roundToInt()
        val (card, _) = render("""{"type": "entities", "entities": [$ids]}""", widthPx = width)
        val rows = all(card).filterIsInstance<EntityRowView>()
        val read = rows.map { row ->
            val t = row.drawnTexts().first()
            assertTrue("${t.text} is cut bare", row.nameSqueezed)
            // The clip's edge on the card, as the device run measured it on both sides.
            val inCard = IntArray(2).also { row.getLocationInWindow(it) }[0] - IntArray(2).also { card.getLocationInWindow(it) }[0]
            assertEquals("${t.text}'s start on the card", 109, inCard + t.left)
            assertEquals("${t.text}'s clip on the card", 143, inCard + t.left + t.clipWidth)
            shownLetters(t)
        }
        assertEquals(listOf("Hal", "Stai", "Por", "Pati", "Kitc"), read)
    }

    /**
     * #2828: HA's `hui-generic-entity-row` sets no `dir` on its name, so the name takes the page's direction. In a
     * left-to-right dashboard a name in Hebrew or Arabic is a left-to-right paragraph, from the name box's left edge by
     * the icon, where Android's first-strong default set it against the box's right edge, by the toggle.
     */
    @Test
    fun aRightToLeftNameInALeftToRightCardStartsByTheIcon() {
        val names = linkedMapOf("light.kitchen" to "מנורת המטבח", "light.hall" to "مصباح المدخل", "light.porch" to "2. (מנורה) בכניסה")
        for ((id, name) in names) put(id, "on", "friendly_name" to name)
        val ids = names.keys.joinToString(", ") { "\"$it\"" }
        val (card, _) = render("""{"type": "entities", "entities": [$ids]}""", widthPx = 464)
        val rows = all(card).filterIsInstance<EntityRowView>()
        assertEquals(names.size, rows.size)
        for (row in rows) {
            val t = row.drawnTexts().first()
            assertEquals("${t.text}: a left-to-right paragraph", android.text.Layout.DIR_LEFT_TO_RIGHT, t.layout.getParagraphDirection(0))
            assertTrue("${t.text}: at its box's left edge, ${t.layout.getLineLeft(0)}", t.layout.getLineLeft(0) < 0.5f)
        }
    }

    /** #2828: in a Hebrew dashboard the row keeps its name's first strong direction (#3027 tracks right-to-left pages). */
    @Test
    fun inARightToLeftLanguageANameKeepsItsFirstStrongDirection() {
        put("light.kitchen", "on", "friendly_name" to "מנורת המטבח")
        dev.glassworks.engine.vitro.data.HaLocale.set(dev.glassworks.engine.vitro.data.FrontendLocale(language = "he"), notify = false)
        try {
            val (card, _) = render("""{"type": "entities", "entities": ["light.kitchen"]}""", widthPx = 464)
            val t = all(card).filterIsInstance<EntityRowView>().single().drawnTexts().first()
            val paint = android.text.TextPaint(t.paint)
            val firstStrong = android.text.StaticLayout.Builder.obtain(t.text, 0, t.text.length, paint, 400)
                .setTextDirection(android.text.TextDirectionHeuristics.FIRSTSTRONG_LTR).build()
            assertEquals("${t.text}: the first strong letter's paragraph", firstStrong.getParagraphDirection(0), t.layout.getParagraphDirection(0))
        } finally {
            dev.glassworks.engine.vitro.data.HaLocale.set(dev.glassworks.engine.vitro.data.FrontendLocale(), notify = false)
        }
    }

    @Test
    fun aNameThatFitsKeepsAndroidsReading() {
        // Only a name cut bare is read at Gecko's advances: one that fits its box has no exact clip and shows every
        // character.
        put("light.kitchen", "on", "friendly_name" to "Kitchen Pendant")
        val (card, _) = render("""{"type": "entities", "entities": ["light.kitchen"]}""", widthPx = 464)
        val t = all(card).filterIsInstance<EntityRowView>().single().drawnTexts().first()
        assertEquals(null, t.exact)
        assertEquals("Kitchen Pendant", shownLetters(t))
    }

    private fun pictureUrl(sizeCss: Int = 40): String {
        val url = FakeHaServer.BASE + "/local/restart-picture.png"
        val picture = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.MAGENTA) }
        // As a badge picture is kept: in full color, for its size.
        val side = Math.round(sizeCss * activity.resources.displayMetrics.density)
        val key = VitroImageCache.accessKey(url, false) + "#argb8888" + VitroImageCache.boxKey(url, PictureBox(side, side, fills = true, most = 720, small = true))
        VitroImageCache.putBitmap(key, picture, VitroImageCache.generation)
        return url
    }

    @Test fun buttonStripsUseLocalPicturesUnlessAnIconIsSpecifiedAndClearThemOnChange() {
        val picture = pictureUrl(18)
        put("sensor.a", "1")
        put("person.sam", "home", "entity_picture_local" to picture, "entity_picture" to "/local/other.png")
        val strip = """{"type":"buttons","entities":["person.sam",{"entity":"person.sam","icon":"mdi:star"}]}"""
        val (card, _) = render("""{"type":"entities","header":$strip,"entities":["sensor.a",$strip],"footer":$strip}""")
        showWindow(activity.window.decorView)
        idle()
        val chips = all(card).filterIsInstance<ButtonChip>()
        fun portraits() = chips.map { chip -> pixels(chip).any { it == Color.MAGENTA } }
        assertEquals(List(3) { listOf(true, false) }.flatten(), portraits())
        put("person.sam", "away")
        idle()
        assertEquals(List(6) { false }, portraits())
        put("person.sam", "home", "entity_picture" to picture)
        idle()
        assertEquals(List(3) { listOf(true, false) }.flatten(), portraits())
    }

    @Test fun explicitButtonImageWinsOverTheIconAndNeedsAStateButNoEntityPicture() {
        val picture = pictureUrl(18)
        put("sensor.a", "1")
        put("person.sam", "home", "entity_picture" to picture)
        put("person.pat", "away")
        val (card, _) = render(
            """{"type":"entities","entities":["sensor.a",{"type":"buttons","entities":[
                {"entity":"person.pat","image":"$picture","icon":"mdi:star"},
                {"entity":"person.sam","image":""},
                {"entity":"person.missing","image":"$picture"},
                {"entity":"person.pat","image":"$picture"}
            ]}]}""",
        )
        showWindow(activity.window.decorView)
        idle()
        val chips = all(card).filterIsInstance<ButtonChip>()
        fun portraits() = chips.map { chip -> pixels(chip).any { it == Color.MAGENTA } }
        assertEquals(listOf(true, false, false, true), portraits())
        put("person.missing", "home")
        idle()
        assertEquals(listOf(true, false, true, true), portraits())
    }

    private fun assertPictureBounds(row: View) {
        val drawn = pixels(row)
        val ink = drawn.indices.filter { drawn[it] == Color.MAGENTA }
        assertEquals("40 CSS px wide", 60, ink.map { it % row.width }.distinct().size)
        val lines = ink.map { it / row.width }.distinct()
        assertEquals("40 CSS px tall", 60, lines.size)
        assertEquals("top", 20, lines.first())
        assertEquals("bottom", 79, lines.last())
    }

    private fun timestampPicture(flat: Boolean): View {
        EntityRowView.enabled = flat
        put("button.restart", java.time.Instant.ofEpochMilli(NOW - 3_600_000L).toString(),
            "friendly_name" to "Restart", "entity_picture" to pictureUrl())
        val json = """{"type":"entities","entities":[{"type":"simple-entity","entity":"button.restart","time_format":"relative"}]}"""
        val (card, _) = render(json, widthPx = 225)
        showWindow(activity.window.decorView)
        idle()
        return if (flat) all(card).filterIsInstance<EntityRowView>().single()
            else all(card).filterIsInstance<EntityRowLayout>().single()
    }

    /** Different from HA on purpose (docs/vitro-differences.md): its row leaves an empty space for a picture that doesn't load. */
    @Test fun aRowWhosePictureCantBeLoadedKeepsItsIcon() {
        val json = """{"type": "entities", "entities": ["person.sam"]}"""
        for (flat in listOf(true, false)) {
            EntityRowView.enabled = flat
            put("person.sam", "home", "friendly_name" to "Sam")
            val (plain, _) = render(json, widthPx = 225)
            showWindow(activity.window.decorView)
            idle()
            val icon = pixels(plain)
            val broken = "data:image/png;base64,AAAA$flat"
            put("person.sam", "home", "friendly_name" to "Sam", "entity_picture" to broken)
            val (card, _) = render(json, widthPx = 225)
            showWindow(activity.window.decorView)
            val end = System.nanoTime() + 3_000_000_000L
            while (System.nanoTime() < end && !PictureFallback.skip(broken)) { idle(); Thread.sleep(5) }
            assertTrue("the load failed", PictureFallback.skip(broken))
            idle()
            assertTrue("flat=$flat: the same row as without a picture", icon.contentEquals(pixels(card)))
        }
    }

    // The 60 px picture in a 100.8 px row starts at 20.4 (20). Subtracting 12 from the snapped SVG's 33 gives 21.
    @Test fun flatTimestampPictureSnapsToTheBadge() {
        assertPictureBounds(timestampPicture(flat = true))
    }

    @Test fun layoutTimestampPictureSnapsToTheBadge() {
        assertPictureBounds(timestampPicture(flat = false))
    }

    @Test fun unplacedPictureStaysCenteredAroundTheIcon() {
        val row = EntityRowLayout(activity, endPadPx = 12, bodyCssPx = 14f, badgeInsetAu = 0).apply {
            gravity = android.view.Gravity.CENTER_VERTICAL
            setPadding(12, 0, 12, 0)
            addView(MdiIconView(activity), 36, 36)
            setPicture(ctx(), pictureUrl(), entityId = "sensor.timestamp")
        }
        idle()
        // Only LinearLayout has run. No fractional column has called placeAt yet.
        row.measure(View.MeasureSpec.makeMeasureSpec(225, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(101, View.MeasureSpec.EXACTLY))
        row.layout(0, 0, 225, 101)
        assertEquals(32, row.getChildAt(0).top)
        assertPictureBounds(row)
    }

    @Test
    fun theInlineBadgeIconSnapsInsideAThreeLineTimestamp() {
        put("button.restart", java.time.Instant.ofEpochMilli(NOW - 3_600_000L).toString(), "friendly_name" to "Restart")
        val json = """{"type":"entities","entities":[{"type":"simple-entity","entity":"button.restart","time_format":"relative"}]}"""
        val (card, _) = render(json, widthPx = 225)
        val row = all(card).filterIsInstance<EntityRowView>().single()
        assertEquals("1 hour ago", row.stateText.toString())
        assertEquals(3, row.drawnTexts().last().layout.lineCount)
        // GeckoView at 1.5×: row y=1270, badge y=1290.4, 36.25 px line y=1302.275, SVG y=1302.525.
        // Centering just the 36 px SVG would put it 32.4 px into the row, one device pixel too high.
        assertEquals(33, row.iconBounds().top)
        val (wide, _) = render(json, widthPx = 486)
        val single = all(wide).filterIsInstance<EntityRowView>().single()
        assertEquals(1, single.drawnTexts().last().layout.lineCount)
        assertEquals(12, single.iconBounds().top)
    }

    /** The device run's rows in 24 languages (#4010): the state's exact width leaves the name room for "T…" at 150 px, and at 324 px the Italian date wraps before "ore". */
    @Test
    fun theStatesExactWidthDecidesTheNamesCutAndTheWrap() {
        put("sensor.time", "01:05", "friendly_name" to "Time")
        put("sensor.date", "9 novembre 2026 alle ore 01:05", "friendly_name" to "Datetime")
        val d = activity.resources.displayMetrics.density
        fun rows(css: Int) = all(render("""{"type": "entities", "entities": ["sensor.time", "sensor.date"]}""", widthPx = (css * d).roundToInt()).first).filterIsInstance<EntityRowView>()
        val time = rows(150)[0]
        assertFalse(time.nameSqueezed)
        assertEquals("T\u2026", time.drawnTexts().first().layout.text.toString().filter { it != '\u200e' && it != '\ufeff' })
        val date = rows(324)[1].drawnTexts().last()
        assertEquals("9 novembre 2026 alle", date.layout.text.substring(0, date.layout.getLineEnd(0)).trim())
    }

    /** The device run's rows at 150 px (#4085, #4091): lines end between Chinese characters and after a hyphen, so no text runs off the card. */
    @Test
    fun aStateWrapsBetweenChineseCharactersAndAfterAHyphen() {
        put("sensor.zh", "2026年11月9日 凌晨1:05", "friendly_name" to "時間")
        put("sensor.mode", "Semi-automatic cleaning", "friendly_name" to "Mode")
        val d = activity.resources.displayMetrics.density
        val rows = all(render("""{"type": "entities", "entities": ["sensor.zh", "sensor.mode"]}""", widthPx = (150 * d).roundToInt()).first).filterIsInstance<EntityRowView>()
        fun lines(row: EntityRowView) = row.drawnTexts().last().layout.let { l -> (0 until l.lineCount).map { l.text.substring(l.getLineStart(it), l.getLineEnd(it)).trim { c -> c == '\u200b' || c.isWhitespace() } } }
        assertEquals(listOf("2026", "年11", "月9日", "凌晨", "1:05"), lines(rows[0]))
        assertEquals(listOf("Semi-", "automatic", "cleaning"), lines(rows[1]))
        for (row in rows) row.drawnTexts().last().let { st -> assertTrue("${st.text} fits", (0 until st.layout.lineCount).all { st.layout.getLineMax(it) <= st.clipWidth + 1f }) }
    }

    /** The device run at 150 px (#4115): what GeckoView breaks a line after with no blank there, and what it doesn't. */
    @Test
    fun aStateBreaksAfterAQuestionMarkButNotAfterADot() {
        val texts = mapOf(
            "News?page=two" to listOf("News?", "page=two"), "Ready!start now" to listOf("Ready!", "start", "now"), "This|that and so" to listOf("This|", "that", "and", "so"),
            "Wait\u2026more text" to listOf("Wait\u2026", "more", "text"), "50%off today" to listOf("50%off", "today"), "Living.room.lamp on" to listOf("Living.room.lamp", "on"),
            "Warm(ish)room" to listOf("Warm(ish)room"),
        )
        texts.keys.forEachIndexed { i, t -> put("sensor.t$i", t, "friendly_name" to "State") }
        val d = activity.resources.displayMetrics.density
        val rows = all(render("""{"type": "entities", "entities": [${texts.keys.indices.joinToString { "\"sensor.t$it\"" }}]}""", widthPx = (150 * d).roundToInt()).first).filterIsInstance<EntityRowView>()
        for ((row, want) in rows.zip(texts.values)) {
            val l = row.drawnTexts().last().layout
            assertEquals(want, (0 until l.lineCount).map { l.text.substring(l.getLineStart(it), l.getLineEnd(it)).trim() })
        }
    }

    /** The same beside two lines, where the state is a view of its own. */
    @Test
    fun aHyphenatedStateBesideTwoLinesWrapsAfterItsHyphen() {
        put("sensor.mode", "Semi-automatic cleaning", "friendly_name" to "Mode")
        val d = activity.resources.displayMetrics.density
        val card = render("""{"type": "entities", "entities": [{"entity": "sensor.mode", "secondary_info": "entity-id"}]}""", widthPx = (150 * d).roundToInt()).first
        val state = all(card).filterIsInstance<android.widget.TextView>().single { it.text.startsWith("Semi-") }
        val l = state.layout
        assertEquals(listOf("Semi-", "automatic", "cleaning"), (0 until l.lineCount).map { l.text.substring(l.getLineStart(it), l.getLineEnd(it)).trim { c -> c == '\u200b' || c.isWhitespace() } })
        assertEquals("the view's own text is the state's", "Semi-automatic cleaning", state.text.toString())
        // The same state again, with another attribute changed: nothing to lay out.
        put("sensor.mode", "Semi-automatic cleaning", "friendly_name" to "Mode", "battery" to 80)
        repeat(3) { idle() }
        assertSame(l, state.layout)
        put("sensor.mode", "Off", "friendly_name" to "Mode")
        repeat(3) { idle() }
        assertEquals("Off", state.layout.text.toString())
    }

    /** The device run at 324 px (#4110): an event's type and a state beside two lines wrap by the row's exact width too, as #4010 has it. */
    @Test
    fun anEventAndAStateBesideTwoLinesWrapByTheExactWidth() {
        put("event.bell", "2026-11-09T07:05:00+00:00", "friendly_name" to "Bell", "event_type" to "客廳的燈被打開了兩次")
        put("sensor.date", "9 novembre 2026 alle ore 01:05", "friendly_name" to "Datetime")
        val d = activity.resources.displayMetrics.density
        val card = render("""{"type": "entities", "entities": ["event.bell", {"entity": "sensor.date", "secondary_info": "entity-id"}]}""", widthPx = (324 * d).roundToInt()).first
        fun lines(start: String) = all(card).filterIsInstance<android.widget.TextView>().single { it.text.startsWith(start) }.layout.let { l ->
            (0 until l.lineCount).map { l.text.substring(l.getLineStart(it), l.getLineEnd(it)).trim() }
        }
        assertEquals(listOf("客廳的燈被打開了兩", "次"), lines("客廳"))
        assertEquals(listOf("9 novembre 2026 alle", "ore 01:05"), lines("9 nov"))
        // A plain row's state that would only just fit on one line wraps the same.
        put("sensor.zh", "客廳的燈被打開了兩次", "friendly_name" to "Bell")
        val plain = all(render("""{"type": "entities", "entities": ["sensor.zh"]}""", widthPx = (324 * d).roundToInt()).first).filterIsInstance<EntityRowView>().single()
        assertEquals(2, plain.drawnTexts().last().layout.lineCount)
        assertEquals(Math.round(2 * 22.4f * d), plain.height)
    }

    /** A row sets its end's bounds in every measure: once they're set, measuring it again asks for no layout. */
    @Test
    fun measuringARowAgainAsksForNoLayoutOfItsEnd() {
        put("sensor.mode", "Semi-automatic cleaning", "friendly_name" to "Mode")
        put("sensor.temp", "21.4", "friendly_name" to "Temperature", "unit_of_measurement" to "°C")
        put("event.bell", "2026-11-09T07:05:00+00:00", "friendly_name" to "Bell", "event_type" to "Pressed two times in a row")
        val d = activity.resources.displayMetrics.density
        val card = render("""{"type": "entities", "entities": [{"entity": "sensor.mode", "secondary_info": "entity-id"}, {"entity": "sensor.temp", "secondary_info": "entity-id"}, "event.bell"]}""", widthPx = (150 * d).roundToInt()).first
        val rows = all(card).filterIsInstance<EntityRowLayout>()
        assertEquals(3, rows.size)
        for (row in rows) {
            val texts = all(row.wrapEnd!!).filterIsInstance<android.widget.TextView>()
            assertTrue(texts.isNotEmpty())
            assertTrue(texts.none { it.isLayoutRequested })
            row.forceLayout()
            row.measure(View.MeasureSpec.makeMeasureSpec(row.width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
            assertEquals(emptyList<String>(), texts.filter { it.isLayoutRequested }.map { it.text.toString() })
        }
    }

    /** #4086: a wrapped state's baselines are 22.4 px apart and where a Latin state's are, whatever font draws its lines. */
    @Test
    fun aWrappedStatesLinesKeepTheRowsLineHeightInAnyFont() {
        put("sensor.zh", "2026年11月9日 凌晨1:05", "friendly_name" to "A")
        put("sensor.latin", "November 9, 2026 at 01:05", "friendly_name" to "A")
        val d = activity.resources.displayMetrics.density
        val rows = all(render("""{"type": "entities", "entities": ["sensor.zh", "sensor.latin"]}""", widthPx = (324 * d).roundToInt()).first).filterIsInstance<EntityRowView>()
        fun baselines(row: EntityRowView) = row.drawnTexts().last().let { st -> (0 until st.layout.lineCount).map { st.top + st.lineShift(it) + st.layout.getLineBaseline(it) } }
        val (zh, latin) = rows.map(::baselines)
        assertEquals(2, zh.size)
        assertEquals(22.4f * d, zh[1] - zh[0], 0.01f)
        assertEquals(latin[0], zh[0], 0.01f)
        assertEquals(latin[1], zh[1], 0.01f)
    }

    @Test
    fun aStateWithBlanksWrapsAsHaFlexShrinksIt() {
        // The device run's `m-entities-alarm` and `entities-timestamp` at 150 px: the state's `div` shrinks with `.info`
        // (`flex: 1 1 30%`) down to its widest word and wraps at its blanks, 22.4 px a line, so "Armed away" makes a
        // 44.8 px row ("Armed" 41.5 px wide in GeckoView) and "2 days ago" three lines, a 67.2 px one.
        put("sensor.alarm", "Armed away", "friendly_name" to "House Alarm")
        put("sensor.when", "2 days ago", "friendly_name" to "Last boot")
        put("sensor.temp", "21.4", "friendly_name" to "Living Room Temperature", "unit_of_measurement" to "°C")
        put("sensor.door", "Open", "friendly_name" to "Back Door")
        val d = activity.resources.displayMetrics.density
        val (card, _) = render("""{"type": "entities", "entities": ["sensor.alarm", "sensor.when", "sensor.temp", "sensor.door"]}""", widthPx = (150 * d).roundToInt())
        val rows = all(card).filterIsInstance<EntityRowView>()
        val paint = EntityRowView.paint(ctx())
        fun widest(text: String) = Math.ceil(text.split(' ').maxOf { android.text.Layout.getDesiredWidth(it, paint).toDouble() }).toInt()
        val armed = rows[0].drawnTexts().last()
        assertEquals("Armed away wraps in two lines", 2, armed.layout.lineCount)
        assertEquals("…at its widest word", widest("Armed away"), armed.clipWidth)
        assertEquals("…a 44.8 px row", Math.round(2 * 22.4f * d), rows[0].height)
        val ago = rows[1].drawnTexts().last()
        assertEquals(3, ago.layout.lineCount)
        assertEquals(Math.round(3 * 22.4f * d), rows[1].height)
        assertEquals("a number and its unit stay together", 1, rows[2].drawnTexts().last().layout.lineCount)
        assertEquals("21.4\u00A0°C", rows[2].stateText.toString())
        assertEquals("one word keeps its line", 1, rows[3].drawnTexts().last().layout.lineCount)
        assertEquals(Math.round(40 * d), rows[3].height)
        // The widest word is the new state's: one word now keeps its line, and two wrap again at the new widest one.
        put("sensor.alarm", "Disarmed", "friendly_name" to "House Alarm")
        repeat(3) { idle() }
        assertEquals("Disarmed", rows[0].stateText.toString())
        assertEquals(1, rows[0].drawnTexts().last().layout.lineCount)
        assertEquals(Math.round(40 * d), rows[0].height)
        put("sensor.alarm", "Armed night", "friendly_name" to "House Alarm")
        repeat(3) { idle() }
        val night = rows[0].drawnTexts().last()
        assertEquals(2, night.layout.lineCount)
        assertEquals("…at the new widest word", widest("Armed night"), night.clipWidth)
        // A wide row has room for all of it.
        val (wide, _) = render("""{"type": "entities", "entities": ["sensor.alarm"]}""", widthPx = (500 * d).roundToInt())
        val one = all(wide).filterIsInstance<EntityRowView>().single()
        assertEquals(1, one.drawnTexts().last().layout.lineCount)
        assertEquals(Math.round(40 * d), one.height)
    }

    @Test
    fun aStateWithAUnitWrapsAfterItsSlashAsGeckoBreaksIt() {
        // The device run's `entities-state-unit-wrap` at 150 px: HA joins "27.6" and "Mbit/s" with a no-break space, and
        // GeckoView breaks the line after the slash, so the state's `div` shrinks to "27.6 Mbit/" and wraps "s" under it.
        put("sensor.wan_down", "27.6", "friendly_name" to "WAN Download", "unit_of_measurement" to "Mbit/s")
        put("sensor.ratio", "1/2", "friendly_name" to "Mix Ratio Between Tanks")
        val d = activity.resources.displayMetrics.density
        val (card, _) = render("""{"type": "entities", "entities": ["sensor.wan_down", "sensor.ratio"]}""", widthPx = (150 * d).roundToInt())
        val rows = all(card).filterIsInstance<EntityRowView>()
        val paint = EntityRowView.paint(ctx())
        val speed = rows[0].drawnTexts().last()
        assertEquals("27.6\u00A0Mbit/s", speed.text.toString())
        assertEquals("27.6 Mbit/s wraps in two lines", 2, speed.layout.lineCount)
        assertEquals("…after its slash", "s", speed.layout.text.subSequence(speed.layout.getLineStart(1), speed.layout.getLineEnd(1)).toString())
        assertEquals("…at the run before it",
            Math.ceil(android.text.Layout.getDesiredWidth("27.6 Mbit/", paint).toDouble()).toInt(), speed.clipWidth)
        assertEquals("…a 44.8 px row", Math.round(2 * 22.4f * d), rows[0].height)
        assertEquals("a slash before a digit holds", 1, rows[1].drawnTexts().last().layout.lineCount)
        // Android's own line breaker breaks there too, so the lines drawn are the ones measured: in a box with room for
        // "27.6 Mbit/se" but not the rest, it puts "sec" whole on the second line, where a break inside the word wouldn't.
        val text = "27.6 Mbit/sec"
        val box = Math.ceil(android.text.Layout.getDesiredWidth(text, 0, text.length - 1, paint).toDouble()).toInt()
        val l = android.text.StaticLayout.Builder.obtain(text, 0, text.length, paint, box)
            .setBreakStrategy(android.text.Layout.BREAK_STRATEGY_HIGH_QUALITY).setIncludePad(false).build()
        assertEquals(2, l.lineCount)
        assertEquals("sec", text.substring(l.getLineStart(1), l.getLineEnd(1)))
    }

    @Test
    fun aSlashNeverBreaksBeforeADigit() {
        // The device run at 150 px (#4116): GeckoView keeps "6.5 L/100km" on one line that runs off the card, as UAX #14
        // revision 49 has it (LB25, `SY × NU`), whatever comes before the slash.
        put("sensor.fuel", "6.5", "friendly_name" to "Average Fuel Consumption", "unit_of_measurement" to "L/100km")
        put("sensor.energy", "17.2", "friendly_name" to "Average Energy Consumption", "unit_of_measurement" to "kWh/100km")
        put("sensor.ratio", "1/2", "friendly_name" to "Mix Ratio Between Tanks")
        put("sensor.dose", "1.5/2", "friendly_name" to "Dose Taken Out Of The Daily")
        put("sensor.odd", "3./4", "friendly_name" to "A Number, A Stop, A Slash")
        // A slash before a Hebrew letter holds as well (LB21b, `SY × HL`).
        put("sensor.wan_he", "27.6", "friendly_name" to "WAN Download Speed", "unit_of_measurement" to "Mbit/אב")
        val d = activity.resources.displayMetrics.density
        val (card, _) = render(
            """{"type": "entities", "entities": ["sensor.fuel", "sensor.energy", "sensor.ratio", "sensor.dose", "sensor.odd", "sensor.wan_he"]}""",
            widthPx = (150 * d).roundToInt(),
        )
        for (st in all(card).filterIsInstance<EntityRowView>().map { it.drawnTexts().last() }) {
            assertEquals("${st.text} holds after its slash", 1, st.layout.lineCount)
        }
    }

    @Test
    fun theEndOfANumberRowIsClippedAtTheRowAsHaClipsItsBlockHost() {
        // `#states > div > * { overflow: clip visible }` on `hui-input-number-entity-row` (`display: block`): a slider
        // that runs past the row's end is cut there, so the card's right padding stays the card's color.
        put("input_number.vol", "35", "min" to 0, "max" to 100, "step" to 5, "mode" to "slider", "friendly_name" to "Speaker volume")
        val d = activity.resources.displayMetrics.density
        val (card, px) = render("""{"type": "entities", "entities": ["input_number.vol"]}""", widthPx = (150 * d).roundToInt())
        val row = all(card).first { it.javaClass.simpleName == "EntityRowLayout" }
        var y = 0
        var p: View = row
        while (p !== card) { y += p.top; p = p.parent as View }
        val centerY = y + row.height / 2
        val x = card.width - (8 * d).roundToInt()
        assertEquals("the slider stops at the row's content edge", px[(y - 2) * card.width + x], px[centerY * card.width + x])
    }

    @Test
    fun aButtonLabelWrapsAtItsBlanksWhenTheRowIsTight() {
        // The device run's `entities-buttons` at 150 px: "Cancel 2" over two lines, "Activate" (one word) on one.
        put("script.chime", "on", "mode" to "queued", "current" to 2, "friendly_name" to "Chime")
        put("scene.movie", "scening", "friendly_name" to "Movie night")
        val json = """{"type": "entities", "entities": ["script.chime", "scene.movie"]}"""
        val d = activity.resources.displayMetrics.density
        fun lines(card: View, label: String) = all(card).filterIsInstance<android.widget.TextView>().first { it.text.toString() == label }
        val (tight, _) = render(json, widthPx = (150 * d).roundToInt())
        val cancel = lines(tight, "Cancel 2")
        assertEquals(2, cancel.lineCount)
        assertTrue("two 14 px lines and 4 px above and below: ${cancel.height}", cancel.height >= (36 * d).roundToInt() - 1)
        assertEquals(1, lines(tight, "Activate").lineCount)
        val (wide, _) = render(json, widthPx = (500 * d).roundToInt())
        assertEquals(1, lines(wide, "Cancel 2").lineCount)
    }

    @Test
    fun anEllipsisNeedsRoomForOneLetter() {
        val paint = EntityRowView.paint(ctx())
        val name = "Kitchen Pendant"
        // GeckoView drops a marker that would leave no letter before it. Around the first letter and the "\u2026",
        // whether one fits is Gecko's call (NativeCut leaves that edge to GeckoTextCut), so Vitro squeezes where it does.
        val fits = kotlin.math.ceil((paint.measureText("K") + paint.measureText("\u2026")).toDouble()).toInt()
        assertTrue("no room at all", EntityRowView.squeezes(name, paint, 0, rtl = false))
        assertTrue("a letter but no ellipsis", EntityRowView.squeezes(name, paint, fits - 3, rtl = false))
        assertFalse("a letter and the ellipsis", EntityRowView.squeezes(name, paint, fits + 2, rtl = false))
        for (w in fits - 2..fits + 1) assertEquals("$w px", dev.glassworks.engine.vitro.ui.GeckoTextCut.keep(name, paint, w.toFloat(), paint.density) == dev.glassworks.engine.vitro.ui.GeckoTextCut.CLIP,
            EntityRowView.squeezes(name, paint, w, rtl = false))
        assertFalse("the whole name fits", EntityRowView.squeezes(name, paint, paint.measureText(name).toInt() + 1, rtl = false))
        assertFalse("an empty name", EntityRowView.squeezes("", paint, 0, rtl = false))
        assertFalse("right to left keeps its ellipsis", EntityRowView.squeezes(name, paint, 5, rtl = true))
    }

    @Test
    fun theSwitchHasHaSwitchColors() {
        // ha-switch.ts over the `--ha-color-*` tokens: on, a primary-60 thumb on a primary-10 track (dark) and a
        // primary-40 thumb on primary-90 (light); off, a neutral-60 thumb on neutral-10 (dark), neutral-40 on 95.
        val cases = mapOf(
            Triple(true, true, "thumb") to 0x37C8FD, Triple(true, true, "track") to 0x002E3E,
            Triple(false, true, "thumb") to 0x009AC7, Triple(false, true, "track") to 0xDFF3FC,
            Triple(true, false, "thumb") to 0x989898, Triple(true, false, "track") to 0x202020,
            Triple(false, false, "thumb") to 0x5E5E5E, Triple(false, false, "track") to 0xF3F3F3,
        )
        for (d in listOf(true, false)) for (on in listOf(true, false)) {
            dark = d
            val sw = HaSwitchView(ctx())
            sw.setOn(on)
            idle()
            sw.measure(View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
            sw.layout(0, 0, sw.measuredWidth, sw.measuredHeight)
            val bmp = Bitmap.createBitmap(sw.width, sw.height, Bitmap.Config.ARGB_8888)
            sw.draw(Canvas(bmp))
            val h = sw.height
            val thumbX = if (on) sw.width - h / 2 else h / 2
            val trackX = if (on) h / 2 else sw.width - h / 2
            assertEquals("dark=$d on=$on thumb", cases.getValue(Triple(d, on, "thumb")), bmp.getPixel(thumbX, h / 2) and 0xFFFFFF)
            assertEquals("dark=$d on=$on track", cases.getValue(Triple(d, on, "track")), bmp.getPixel(trackX, h / 2) and 0xFFFFFF)
        }
    }

    /**
     * The switch's pixels as GeckoView draws ha-switch at 1.5 (device run 46832386994, `d-masonry-home`, dark, on; the
     * track's top-left corner is (0, 0), the strip's column 3 and row 158): the border is one device px (floored from
     * 1.5), the thumb is 21 px across snapped to whole px (columns 32 to 52, rows 5 to 25), and `--ha-box-shadow-s`
     * darkens the track's green channel (46) to 22, 28 and 35 in the three rows under the thumb and 41, 44 and 45 in
     * the three above it. A centered circle and a 1.5 px border blended half a pixel into the next column and row.
     */
    @Test
    fun theSwitchSitsOnWholePixelsAsGeckoDrawsIt() {
        dark = true
        val sw = HaSwitchView(ctx())
        sw.setOn(true)
        idle()
        sw.measure(View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        sw.layout(0, 0, sw.measuredWidth, sw.measuredHeight)
        assertEquals("a 38 x 20 css px track at 1.5", 57 to 30, sw.width to sw.height)
        val bmp = Bitmap.createBitmap(sw.width, sw.height, Bitmap.Config.ARGB_8888)
        sw.draw(Canvas(bmp))
        fun rgb(x: Int, y: Int) = bmp.getPixel(x, y) and 0xFFFFFF
        fun channel(x: Int, y: Int, shift: Int) = (bmp.getPixel(x, y) shr shift) and 0xFF
        // The border: one solid row (the web's 158 is (0, 154, 199)), then the track's own fill.
        assertEquals("the border row", 0x009AC7, rgb(20, 0))
        assertEquals("the track under it", 0x002E3E, rgb(20, 1))
        assertEquals("the border's far row", 0x009AC7, rgb(20, 29))
        // The thumb's whole-pixel columns and rows: its edge pixels are the thumb's own color, the pixels beside them are not.
        assertTrue("the thumb's first column", channel(32, 15, 0) >= 0xF0 && channel(32, 15, 8) >= 0xBE)
        assertTrue("not a half-blended column before it: ${rgb(31, 15).toString(16)}", channel(31, 15, 0) < 0x50)
        assertTrue("the thumb's last column", channel(52, 15, 0) >= 0xF0)
        assertTrue("not a half-blended column after it", channel(53, 15, 0) < 0x50)
        assertTrue("the thumb's first row", channel(42, 5, 0) >= 0xF0)
        assertTrue("not a half-blended row above it", channel(42, 4, 0) < 0x50)
        assertTrue("the thumb's last row", channel(42, 25, 0) >= 0xF0)
        // The shadow rows (green channel): web 22, 28, 35 below the thumb and 41, 44, 45 above it, within 2.
        val column = (0..29).map { channel(42, it, 8) }
        val below = (26..28).map { channel(42, it, 8) }
        val above = listOf(2, 3, 4).map { channel(42, it, 8) }
        for ((i, want) in listOf(22, 28, 35).withIndex()) assertEquals("below the thumb, row ${26 + i}: $below, the column $column", want.toDouble(), below[i].toDouble(), 2.0)
        for ((i, want) in listOf(45, 44, 41).withIndex()) assertEquals("above the thumb, row ${2 + i}: $above", want.toDouble(), above[i].toDouble(), 2.0)
    }

    /**
     * The thumb's shadow makes its gradient stops once: the frames of a slide, each with the thumb in a new place, make
     * only the gradient again at the new center, and draw the pixels a switch drawn there afresh does.
     */
    @Test
    fun aSlidingSwitchDrawsAsOneMadeThereAfresh() {
        dark = true
        fun drawn(sw: HaSwitchView): IntArray {
            sw.measure(View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
            sw.layout(0, 0, sw.measuredWidth, sw.measuredHeight)
            val bmp = Bitmap.createBitmap(sw.width, sw.height, Bitmap.Config.ARGB_8888)
            sw.draw(Canvas(bmp))
            return IntArray(bmp.width * bmp.height).also { bmp.getPixels(it, 0, bmp.width, 0, 0, bmp.width, bmp.height) }
        }
        val sw = HaSwitchView(ctx())
        val frames = (1..4).map { i ->
            sw.setOn(i % 2 == 1)
            idle()
            drawn(sw)
        }
        for ((i, pixels) in frames.withIndex()) {
            val fresh = HaSwitchView(ctx()).apply { setOn(i % 2 == 0) }
            idle()
            assertTrue("frame $i draws as a switch drawn there afresh", pixels.contentEquals(drawn(fresh)))
        }
    }

    @Test
    fun interRowsAtUnroundedTopsDrawAsTheirViewsDidOnGeckosBaselines() {
        // The glass theme's Inter: a titled card's rows start at 97.2 device px, then every 72 (a 40 px row and the 8 px
        // gap), so each is laid out 0.2 px above its unrounded top. GeckoView centers the 22.4 px line in the 40 px row
        // and snaps the baseline: 1500 app units (37.5 px) into it, at 134.7, 206.7, ..., drawn 38 px under each whole
        // top, where centering in the whole row drew it at 37. Both forms of the row put it there.
        fontFamily = "Inter, sans-serif"
        plainHome()
        val json = """{"type": "entities", "title": "Home", "entities": ["light.desk", "switch.fan", "sensor.temp", "binary_sensor.door", "sensor.unknown"]}"""
        assertSamePixels(json)
        val (card, _) = render(json)
        val rows = all(card).filterIsInstance<EntityRowView>()
        assertEquals(5, rows.size)
        // Inter is drawn where Android has the font builder (`Platform.hasFontBuilder`, API 29 up); Android 8 draws the
        // card in Roboto, whose 40 px rows have their baseline 37.0 px in, on a whole px.
        val inter = abs(-rows[0].drawnTexts()[0].paint.fontMetrics.ascent / rows[0].drawnTexts()[0].paint.textSize - 1984f / 2048f) < 0.003f
        for (r in rows) {
            for (t in r.drawnTexts()) assertEquals("${t.text} in its row", if (inter) 38 else 37, t.top + t.layout.getLineBaseline(0))
        }
    }

    @Test
    fun anUnroundedTopMovesARowWithoutPlacingItAgain() {
        // The column gives each row its unrounded top after the row's own layout ([EntityRowView.placeAt]). At the
        // width the row was placed at, only its parts' tops move: no second place, no new cut of the name, and the
        // pixels a full place gives.
        fontFamily = "Inter, sans-serif"
        plainHome()
        val json = """{"type": "entities", "title": "Home", "entities": ["light.desk", "switch.fan", "sensor.temp", "binary_sensor.door"]}"""
        val (card, _) = render(json)
        val rows = all(card).filterIsInstance<EntityRowView>()
        assertEquals(4, rows.size)
        for (row in rows) {
            for (fraction in listOf(0.4f, 0.75f, 0.1f)) {
                val places = row.places
                row.placeAt(row.top + fraction, row.top)
                assertEquals("${row.nameText} at +$fraction: placed again", places, row.places)
                val moved = pixels(row)
                val texts = row.drawnTexts().map { it.text.toString() to it.top }
                val icon = row.iconBounds()
                // The same row placed in full at that fraction: commit() places it across and down.
                row.commit()
                assertEquals("${row.nameText}: commit places it", places + 1, row.places)
                assertEquals("${row.nameText} at +$fraction: its texts' tops", row.drawnTexts().map { it.text.toString() to it.top }, texts)
                assertEquals("${row.nameText} at +$fraction: its icon", row.iconBounds(), icon)
                assertTrue("${row.nameText} at +$fraction: the pixels a full place draws", pixels(row).contentEquals(moved))
            }
        }
        // A new name since the row was placed: placed again in full at the next offset.
        val row = rows[0]
        row.setName("Desk lamp, renamed")
        val places = row.places
        row.placeAt(row.top + 0.3f, row.top)
        assertEquals(places + 1, row.places)
    }

    @Test
    fun otherScriptsDrawAsTheirViewsDid() {
        put("sensor.cjk", "开", "friendly_name" to "客厅温度传感器")
        put("light.emoji", "on", "friendly_name" to "🛋️ Sofa lamp ✨")
        put("sensor.hebrew", "פתוח", "friendly_name" to "דלת כניסה")
        put("sensor.mixed", "12", "friendly_name" to "Salon température", "unit_of_measurement" to "%")
        val json = """{"type": "entities", "entities": ["sensor.cjk", "light.emoji", "sensor.hebrew", "sensor.mixed"]}"""
        assertSamePixels(json)
        assertSamePixels(json, rtl = true)
    }

    @Test
    fun aRightToLeftPageDrawsAsItsViewsDid() {
        plainHome()
        put("sensor.long_state", "AStateLongEnoughToPushTheNameAllTheWayOutOfTheRow", "friendly_name" to "Squeezed")
        assertSamePixels("""{"type": "entities", "title": "Home", "entities": ["light.desk", "switch.fan", "sensor.temp", "binary_sensor.door", "sensor.long_state"]}""", rtl = true)
    }

    @Test
    fun aTimestampDrawsAsItsViewsDidAndKeepsCounting() {
        put("sensor.next_alarm", "2026-11-12T07:30:00+00:00", "friendly_name" to "Next alarm", "device_class" to "timestamp")
        val json = """{"type": "entities", "entities": ["sensor.next_alarm"]}"""
        assertSamePixels(json)
        val (card, _) = render(json)
        val row = all(card).filterIsInstance<EntityRowView>().single()
        assertTrue(row.stateText.toString(), row.stateText.toString().contains("ago") || row.stateText.toString().startsWith("In "))
        assertTrue("its relative time ticks", TimestampText.isTicking(row))
    }

    @Test
    fun aRowIsOneViewAndATogglesRowTwo() {
        plainHome()
        val (card, _) = render("""{"type": "entities", "entities": ["light.desk", "sensor.temp"]}""")
        val rows = all(card).filterIsInstance<EntityRowView>()
        assertEquals(2, rows.size)
        assertEquals("a toggle's row: the row and its toggle", 2, count(rows[0]))
        assertTrue(rows[0].getChildAt(0) is HaSwitchView)
        assertEquals("a state's row: the row alone", 1, count(rows[1]))
        // The rows the old card made of four views each.
        EntityRowView.enabled = false
        val (old, _) = render("""{"type": "entities", "entities": ["light.desk", "sensor.temp"]}""")
        assertEquals("two rows fewer by 5 views", count(old) - 5, count(card))
    }

    @Test
    fun rowsWithAControlOrASecondaryLineKeepTheirViews() {
        put("input_number.level", "40", "friendly_name" to "Level", "min" to 0, "max" to 100, "step" to 1, "mode" to "slider")
        put("cover.garage", "open", "friendly_name" to "Garage")
        put("sensor.temp", "21", "friendly_name" to "Temp")
        val (card, _) = render("""{"type": "entities", "entities": ["input_number.level", "cover.garage", {"entity": "sensor.temp", "secondary_info": "last-changed"}]}""")
        assertTrue(all(card).none { it is EntityRowView })
    }

    @Test
    fun aTapOpensMoreInfoAndTheToggleToggles() {
        plainHome()
        val (card, _) = render("""{"type": "entities", "entities": ["light.desk", "sensor.temp", {"entity": "binary_sensor.door", "tap_action": {"action": "toggle"}, "hold_action": {"action": "none"}}]}""")
        val rows = all(card).filterIsInstance<EntityRowView>()
        assertTrue(rows[0].performClick())
        assertTrue(rows[1].performClick())
        assertEquals(listOf("light.desk", "sensor.temp"), moreInfo)
        assertFalse("no hold_action: HA has no hold (#3639)", rows[1].isLongClickable)
        assertFalse("hold_action none: no long press", rows[2].isLongClickable)
        assertTrue(rows[0].switch!!.performClick())
        assertEquals("light" to "turn_off", calls.last().first to calls.last().second)
        assertEquals("light.desk", calls.last().third!!.optString("entity_id"))
    }

    @Test
    fun talkBackReadsTheNameAndStateAndTheToggleOnItsOwn() {
        plainHome()
        val (card, _) = render("""{"type": "entities", "entities": ["light.desk", "sensor.temp"]}""")
        val rows = all(card).filterIsInstance<EntityRowView>()
        assertEquals("Desk lamp", rows[0].contentDescription.toString())
        assertEquals("Toggle Desk lamp", rows[0].switch!!.contentDescription.toString())
        assertEquals("Living room temperature, 21.456\u00A0°C", rows[1].contentDescription.toString())
        // A tap target as tall as HA's row.
        assertEquals((40 * activity.resources.displayMetrics.density).toInt(), rows[1].height)
    }

    @Test
    fun aNewStateLaysOutTheRowAloneAndUpdatesWhatItShows() {
        plainHome()
        val (card, _) = render("""{"type": "entities", "entities": ["light.desk", "sensor.temp"]}""")
        val rows = all(card).filterIsInstance<EntityRowView>()
        assertTrue(card.isLaidOut && !card.isLayoutRequested)
        put("sensor.temp", "1234.5", "friendly_name" to "Living room temperature", "unit_of_measurement" to "°C", "device_class" to "temperature", "state_class" to "measurement")
        put("light.desk", "off", "friendly_name" to "Desk lamp")
        idle()
        assertEquals("1,234.5\u00A0°C", rows[1].stateText.toString())
        assertFalse("the card isn't laid out again for a new width", card.isLayoutRequested)
        assertFalse(rows[1].isLayoutRequested)
        assertEquals("the light's icon in the inactive color", ctx().theme.stateIconColor, rows[0].iconColor)
        assertEquals("mdi:lightbulb-off", rows[0].icon)
        // And it draws what a card built for the new states draws.
        val now = pixels(card)
        val (_, fresh) = render("""{"type": "entities", "entities": ["light.desk", "sensor.temp"]}""")
        assertTrue("updated in place = built fresh", now.contentEquals(fresh))
    }

    /** A host that counts the layouts asked of it: one from a row's update means the update left the row. */
    private class Root(context: android.content.Context) : FrameLayout(context) {
        var requests = 0
        override fun requestLayout() {
            requests++
            super.requestLayout()
        }
    }

    @Test
    fun aRowHeldShorterThanItsTextUpdatesOnItsOwn() {
        put("sensor.power", "5", "friendly_name" to "Desk power", "unit_of_measurement" to "W")
        val root = Root(activity)
        activity.setContentView(root)
        // The row itself held 50 px tall, less than its 40 dp (60 px here): in a card too low for it, it keeps its height (#3904).
        val card = EntitiesCardView(ctx(), LovelaceParser.parseCard(JSONObject("""{"type": "entities", "entities": ["sensor.power"]}""")))
        root.addView(card, FrameLayout.LayoutParams(464, 100))
        repeat(3) { idle() }
        val row = all(card).filterIsInstance<EntityRowView>().single()
        assertEquals((40 * activity.resources.displayMetrics.density).toInt(), row.height)
        (row.parent as ViewGroup).removeView(row)
        root.addView(row, FrameLayout.LayoutParams(464, 50))
        repeat(3) { idle() }
        val held = row.height
        assertTrue("the row is held shorter than its 60 px ($held)", held in 1 until (40 * activity.resources.displayMetrics.density).toInt())
        root.requests = 0
        for ((v, shown) in listOf("12345" to "12,345\u00A0W", "7" to "7\u00A0W")) {
            put("sensor.power", v, "friendly_name" to "Desk power", "unit_of_measurement" to "W")
            // The second number comes right after the first: it may wait for others ([dev.glassworks.engine.vitro.ui.StateDraws]).
            shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(dev.glassworks.engine.vitro.ui.StateDraws.WINDOW_MS))
            assertEquals(shown, row.stateText.toString())
            assertEquals("no layout asked above the row for $v", 0, root.requests)
            assertFalse(root.isLayoutRequested)
            assertEquals(held, row.height)
        }
    }

    @Test
    fun aRightToLeftRowWithAnOverflowingStateKeepsItsIconOnTheRight() {
        put("sensor.long_state", "a state long enough to push the name all the way out of the row", "friendly_name" to "Squeezed")
        val (card, _) = render("""{"type": "entities", "entities": ["sensor.long_state"]}""", rtl = true)
        val row = all(card).filterIsInstance<EntityRowView>().single()
        val icon = row.iconBounds()
        val pad = (16 * activity.resources.displayMetrics.density).toInt()
        assertEquals("the icon 8 dp in from the right padding", row.width - pad - (8 * activity.resources.displayMetrics.density).toInt(), icon.right)
    }

    @Test
    fun theStateFilterHidesAndShowsRows() {
        put("binary_sensor.a", "on", "friendly_name" to "A")
        put("binary_sensor.b", "off", "friendly_name" to "B")
        // An entity-filter's: an entities card's own `state_filter` is a key HA never reads.
        val (card, _) = render("""{"type": "entity-filter", "state_filter": ["on"], "entities": ["binary_sensor.a", "binary_sensor.b"]}""")
        val rows = all(card).filterIsInstance<EntityRowView>()
        assertEquals(listOf(View.VISIBLE, View.GONE), rows.map { it.visibility })
        put("binary_sensor.b", "on", "friendly_name" to "B")
        idle()
        assertEquals(listOf(View.VISIBLE, View.VISIBLE), rows.map { it.visibility })
    }

    /**
     * The width a toggle row's name box takes from a card [widthPx] wide: a long name's cut line is laid out that wide.
     * The box is the card's width less a fixed part (padding, icon, toggle).
     */
    private fun nameBoxLess(widthPx: Int = 464): Int {
        put("light.probe", "on", "friendly_name" to "Kitchen pendant over the sink by the window, the long one")
        val (card, _) = render("""{"type": "entities", "entities": ["light.probe"]}""", widthPx = widthPx)
        val t = all(card).filterIsInstance<EntityRowView>().single().drawnTexts().first()
        assertTrue("the probe is cut: ${t.layout.text}", t.layout.text.contains('\u2026'))
        return widthPx - t.layout.width
    }

    /** What a row's name layout shows, without direction marks or Android's U+FEFF padding. */
    private fun letters(t: DrawnText) = t.layout.text.toString().filter { it != '\u200E' && it != '\u200F' && it != '\uFEFF' }

    /**
     * #3035 review: a right-to-left name whose logical first letter doesn't fit before the "…" but whose visual first one
     * does is cut as Gecko cuts it, from the left, and isn't clipped bare. The letters are the host's widest and
     * narrowest Hebrew ones (its fonts have their own Hebrew widths).
     */
    @Test
    fun aNameWhoseVisualFirstLetterFitsIsCutFromTheLeft() {
        val less = nameBoxLess()
        val paint = EntityRowView.paint(ctx())
        val hebrew = ('\u05D0'..'\u05EA').filter { Character.getType(it) == Character.OTHER_LETTER.toInt() }
        val wide = hebrew.maxBy { paint.measureText(it.toString()) }
        val narrow = hebrew.minBy { paint.measureText(it.toString()) }
        val ellipsis = paint.measureText("\u2026")
        val box = kotlin.math.ceil(paint.measureText(narrow.toString()) + ellipsis + 1f).toInt()
        assertTrue("$wide is wider than $narrow by 3 px", paint.measureText(wide.toString()) + ellipsis > box + 1f)
        // Three wide letters, so the name overflows; the narrow one ends it, at its left.
        put("light.kitchen", "on", "friendly_name" to "$wide$wide$wide$narrow")
        val (card, _) = render("""{"type": "entities", "entities": ["light.kitchen"]}""", widthPx = less + box)
        val row = all(card).filterIsInstance<EntityRowView>().single()
        assertFalse("not clipped bare", row.nameSqueezed)
        assertEquals("$narrow\u2026", letters(row.drawnTexts().first()))
    }

    /**
     * #3035 review: in a right-to-left page a name keeps the cut it had (#3027 tracks those pages): "Kitchen מנורת
     * המטבח" starts with a Latin word, so it's a left-to-right paragraph, and it keeps its logical start.
     */
    @Test
    fun inARightToLeftPageACutNameKeepsItsLogicalStart() {
        dev.glassworks.engine.vitro.data.HaLocale.set(dev.glassworks.engine.vitro.data.FrontendLocale(language = "he"), notify = false)
        try {
            val less = nameBoxLess()
            val box = kotlin.math.ceil(EntityRowView.paint(ctx()).measureText("Kitchen מנורת")).toInt()
            put("light.kitchen", "on", "friendly_name" to "Kitchen מנורת המטבח")
            val (card, _) = render("""{"type": "entities", "entities": ["light.kitchen"]}""", widthPx = less + box)
            val shown = letters(all(card).filterIsInstance<EntityRowView>().single().drawnTexts().first())
            assertTrue("the logical start: $shown", shown.startsWith("Kitchen מנ"))
            assertFalse("not the second word's end: $shown", shown.contains('ח'))
        } finally {
            dev.glassworks.engine.vitro.data.HaLocale.set(dev.glassworks.engine.vitro.data.FrontendLocale(), notify = false)
        }
    }

    /**
     * #3035's device run (w150 `entities-name-hebrew-full-width`): a Hebrew name cut bare at its box shows its visual
     * left, the end of its text, as GeckoView does. The dump reads those letters: each char at Gecko's advances in
     * visual order ([GeckoBareCut][dev.glassworks.engine.vitro.cards.GeckoBareCut]), not its first letters.
     */
    @Test
    fun aHebrewNameCutBareIsReadFromItsVisualLeft() {
        val less = nameBoxLess()
        // Not even the "…" and a letter fit: the name is clipped bare.
        val box = kotlin.math.ceil(EntityRowView.paint(ctx()).measureText("\u2026")).toInt()
        val name = "מנורת המטבח"
        put("light.kitchen", "on", "friendly_name" to name)
        val (card, _) = render("""{"type": "entities", "entities": ["light.kitchen"]}""", widthPx = less + box)
        val row = all(card).filterIsInstance<EntityRowView>().single()
        assertTrue("clipped bare", row.nameSqueezed)
        val shown = shownLetters(row.drawnTexts().first())
        assertTrue("some letters show", shown.isNotEmpty())
        assertTrue("the end of the name, at its left: $shown", name.endsWith(shown))
    }

    private companion object {
        const val NOW = 1_794_500_000_000L
    }
}
