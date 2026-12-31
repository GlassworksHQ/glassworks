/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.CustomButtonCardView
import dev.glassworks.engine.vitro.cards.EntitiesCardView
import dev.glassworks.engine.vitro.cards.HeadingCardView
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.FrontendLocale
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.GeckoCutText
import dev.glassworks.engine.vitro.ui.MdiIcons
import dev.glassworks.engine.vitro.ui.VitroFonts
import dev.glassworks.engine.vitro.ui.cssTypeface
import dev.glassworks.engine.vitro.ui.dashboardContext
import dev.glassworks.engine.vitro.ui.setCssLetterSpacing
import org.json.JSONObject
import org.junit.After
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper.idleMainLooper
import java.io.File
import kotlin.math.roundToInt

/** Side-by-side 2x renders for #5688. Run with `-PvitroMockupDir=<dir>`. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CutSpace5688Mockups {
    private val store = EntityStore().apply {
        putLocal(EntityState("switch.a", "on", mapOf("friendly_name" to "Pause all pumps")))
        putLocal(EntityState("sensor.a", "On", mapOf("friendly_name" to "Pause all pumps")))
        putLocal(EntityState("sensor.he", "פעיל", mapOf("friendly_name" to "שלום עולם גדול")))
        putLocal(EntityState("sensor.ar", "يعمل", mapOf("friendly_name" to "مرحبا شمس كبير")))
    }

    @After
    fun resetLocale() = HaLocale.set(FrontendLocale(), notify = false)

    @Test
    fun renderSideBySideCards() {
        val dirProp = System.getProperty("vitro.mockupDir")
        assumeTrue("only with -PvitroMockupDir", dirProp != null)
        val dir = File(dirProp!!).apply { mkdirs() }
        RuntimeEnvironment.setQualifiers("w440dp-h1600dp-320dpi")
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val host = controller.get()
            MdiIcons.init(host)
            MdiIcons.catalogSize()
            val dp = host.resources.displayMetrics.density
            val theme = testTheme(dark = true)
            val pad = (12 * dp).roundToInt()
            val gap = (10 * dp).roundToInt()
            val colW = (220 * dp).roundToInt()

            data class Item(val label: String, val wCss: Int, val lang: String, val build: (android.content.Context) -> View)
            fun mush(name: String, entity: String = "switch.a"): (android.content.Context) -> View = { page ->
                TileCardView(
                    testContext(page, store, theme = theme),
                    LovelaceParser.parseCard(JSONObject().apply {
                        put("type", "custom:mushroom-entity-card")
                        put("entity", entity)
                        put("name", name)
                        put("icon", "mdi:pause")
                    }),
                )
            }
            val items = listOf(
                Item("1. Mushroom 119px (#5688)", 119, "en", mush("Pause all pumps")),
                Item("2. Mushroom 118px (tight)", 118, "en", mush("Pause all pumps")),
                Item("3. Mushroom punct+sp 124px", 124, "en", mush("Pause, all pumps")),
                Item("4. Mushroom NBSP 119px", 119, "en", mush("Pause\u00A0all pumps")),
                Item("5. Mushroom CJK 108px", 108, "en", mush("寝室 照明ランプ")),
                Item("6. Mushroom Hebrew RTL 112px", 112, "he", mush("שלום עולם גדול", "sensor.he")),
                Item("7. Mushroom Arabic RTL 112px", 112, "ar", mush("مرحبا شمس كبير", "sensor.ar")),
                Item("8. Tile 123px", 123, "en") { page ->
                    TileCardView(
                        testContext(page, store, theme = theme),
                        LovelaceParser.parseCard(JSONObject("""{"type":"tile","entity":"switch.a","name":"Pause all pumps","icon":"mdi:pause"}""")),
                    )
                },
                Item("9. Heading 70px", 70, "en") { page ->
                    HeadingCardView(
                        testContext(page, store, theme = theme),
                        LovelaceParser.parseCard(JSONObject("""{"type":"heading","heading":"Pause all pumps"}""")),
                    )
                },
                Item("10. Entity row 170px", 170, "en") { page ->
                    EntitiesCardView(
                        testContext(page, store, theme = theme),
                        LovelaceParser.parseCard(JSONObject("""{"type":"entities","entities":["sensor.a"]}""")),
                    )
                },
                Item("11. Button-card 66px", 66, "en") { page ->
                    CustomButtonCardView(
                        testContext(page, store, theme = theme),
                        LovelaceParser.parseCard(JSONObject("""{"type":"custom:button-card","entity":"switch.a","name":"Pause all pumps","show_icon":false}""")),
                    )
                },
            )

            val bitmaps = items.map { item ->
                val rtl = item.lang == "he" || item.lang == "ar"
                HaLocale.set(FrontendLocale(language = item.lang), notify = false)
                val page = dashboardContext(host, null)
                val block = LinearLayout(page).apply {
                    orientation = LinearLayout.VERTICAL
                    setBackgroundColor(Color.rgb(17, 17, 17))
                }
                block.addView(TextView(page).apply {
                    text = item.label
                    setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11f)
                    typeface = Typeface.MONOSPACE
                    setTextColor(Color.rgb(153, 170, 170))
                    setPadding(0, 0, 0, (3 * dp).roundToInt())
                })
                val cardW = (item.wCss * dp).roundToInt()
                val wrap = FrameLayout(page).apply {
                    layoutDirection = if (rtl) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
                }
                wrap.addView(item.build(page), FrameLayout.LayoutParams(cardW, ViewGroup.LayoutParams.WRAP_CONTENT))
                block.addView(wrap, LinearLayout.LayoutParams(cardW, ViewGroup.LayoutParams.WRAP_CONTENT))
                host.setContentView(block)
                idleMainLooper()
                val wSpec = View.MeasureSpec.makeMeasureSpec(colW - 2 * pad, View.MeasureSpec.EXACTLY)
                val hSpec = View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.AT_MOST)
                repeat(2) {
                    block.measure(wSpec, hSpec)
                    block.layout(0, 0, block.measuredWidth, block.measuredHeight)
                }
                Bitmap.createBitmap(block.width.coerceAtLeast(1), block.height.coerceAtLeast(1), Bitmap.Config.ARGB_8888).also { bmp ->
                    block.draw(Canvas(bmp))
                }
            }
            HaLocale.set(FrontendLocale(), notify = false)
            val totalH = pad * 2 + bitmaps.sumOf { it.height + gap }
            val out = Bitmap.createBitmap(colW, totalH, Bitmap.Config.ARGB_8888)
            val c = Canvas(out)
            c.drawColor(Color.rgb(17, 17, 17))
            var y = pad
            for (b in bitmaps) {
                c.drawBitmap(b, pad.toFloat(), y.toFloat(), null)
                y += b.height + gap
            }
            File(dir, "vitro-cards-2x.png").outputStream().use { out.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }

    /** 1x and 2x renders of letter-spaced ellipsis cuts (#5688 review) to inspect beside Firefox. */
    @Test
    fun renderLetterSpacedEllipsisAt1xAnd2x() {
        val dirProp = System.getProperty("vitro.mockupDir")
        assumeTrue("only with -PvitroMockupDir", dirProp != null)
        val dir = File(dirProp!!).apply { mkdirs() }
        data class Case(val label: String, val text: String, val wCss: Int, val lsCss: Float, val weight: Int, val lang: String)
        val cases = listOf(
            Case("1. LTR space +12px (125px)", "Pause Spotify", 125, 12f, 400, "en"),
            Case("2. LTR mid +12px (104px)", "Pause Spotify", 104, 12f, 400, "en"),
            Case("3. LTR space -3px (34px)", "Pause Spotify", 34, -3f, 400, "en"),
            Case("4. LTR mid -3px (29px)", "Pause Spotify", 29, -3f, 400, "en"),
            Case("5. RTL space +10px (88px)", "שלום עולם גדול", 88, 10f, 400, "he"),
            Case("6. RTL space -2px (32px)", "שלום עולם גדול", 32, -2f, 400, "he"),
            Case("7. Mushroom 0.1px (55px)", "Pause all pumps", 55, 0.1f, 500, "en"),
        )
        for ((qual, name) in listOf("w260dp-h520dp-160dpi" to "vitro-spacing-1x.png", "w260dp-h520dp-320dpi" to "vitro-spacing-2x.png")) {
            RuntimeEnvironment.setQualifiers(qual)
            Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
                val host = controller.get()
                val dp = host.resources.displayMetrics.density
                val pad = (12 * dp).roundToInt()
                val gap = (10 * dp).roundToInt()
                val colW = (260 * dp).roundToInt()
                val bitmaps = cases.map { c ->
                    val rtl = c.lang == "he"
                    HaLocale.set(FrontendLocale(language = c.lang), notify = false)
                    val page = dashboardContext(host, null)
                    val block = LinearLayout(page).apply {
                        orientation = LinearLayout.VERTICAL
                        setBackgroundColor(Color.rgb(17, 17, 17))
                    }
                    block.addView(TextView(page).apply {
                        text = c.label
                        setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11f)
                        typeface = Typeface.MONOSPACE
                        setTextColor(Color.rgb(153, 170, 170))
                        setPadding(0, 0, 0, (3 * dp).roundToInt())
                    })
                    val border = (1 * dp).roundToInt().coerceAtLeast(1)
                    val boxW = (c.wCss * dp).roundToInt()
                    val frame = FrameLayout(page).apply {
                        background = GradientDrawable().apply {
                            setColor(Color.rgb(28, 28, 28))
                            setStroke(border, Color.rgb(44, 44, 44))
                        }
                        setPadding(border, border, border, border)
                        layoutDirection = if (rtl) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
                    }
                    val tv = GeckoCutText(page).apply {
                        pageParagraph = true
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.END
                        setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14f)
                        cssTypeface = VitroFonts.typeface(page, c.weight, 14f)
                        if (c.lsCss != 0f) setCssLetterSpacing(c.lsCss / 14f)
                        setTextColor(Color.WHITE)
                        gravity = (if (rtl) Gravity.RIGHT else Gravity.LEFT) or Gravity.CENTER_VERTICAL
                        text = c.text
                    }
                    frame.addView(tv, FrameLayout.LayoutParams(boxW, (22 * dp).roundToInt()))
                    block.addView(frame, LinearLayout.LayoutParams(boxW + 2 * border, ViewGroup.LayoutParams.WRAP_CONTENT))
                    host.setContentView(block)
                    idleMainLooper()
                    val wSpec = View.MeasureSpec.makeMeasureSpec(colW - 2 * pad, View.MeasureSpec.EXACTLY)
                    val hSpec = View.MeasureSpec.makeMeasureSpec(300, View.MeasureSpec.AT_MOST)
                    repeat(2) {
                        block.measure(wSpec, hSpec)
                        block.layout(0, 0, block.measuredWidth, block.measuredHeight)
                    }
                    Bitmap.createBitmap(block.width.coerceAtLeast(1), block.height.coerceAtLeast(1), Bitmap.Config.ARGB_8888).also { bmp ->
                        block.draw(Canvas(bmp))
                    }
                }
                HaLocale.set(FrontendLocale(), notify = false)
                val totalH = pad * 2 + bitmaps.sumOf { it.height + gap }
                val out = Bitmap.createBitmap(colW, totalH, Bitmap.Config.ARGB_8888)
                val canvas = Canvas(out)
                canvas.drawColor(Color.rgb(17, 17, 17))
                var y = pad
                for (b in bitmaps) {
                    canvas.drawBitmap(b, pad.toFloat(), y.toFloat(), null)
                    y += b.height + gap
                }
                File(dir, name).outputStream().use { out.compress(Bitmap.CompressFormat.PNG, 100, it) }
            }
        }
    }
}
