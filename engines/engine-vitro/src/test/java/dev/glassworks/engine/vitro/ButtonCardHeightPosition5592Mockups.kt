/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import dev.glassworks.engine.vitro.cards.CustomButtonCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.FrontendLocale
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.MdiIcons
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

/** Side-by-side renders for #5592. Run with `-PvitroMockupDir=<dir>`. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ButtonCardHeightPosition5592Mockups {
    private val store = EntityStore()

    @After
    fun resetLocale() = HaLocale.set(FrontendLocale(), notify = false)

    @Test
    fun renderSideBySidePictures() {
        val dirProp = System.getProperty("vitro.mockupDir")
        assumeTrue("only with -PvitroMockupDir", dirProp != null)
        val dir = File(dirProp!!).apply { mkdirs() }
        store.putLocal(EntityState("light.desk", "on", mapOf("friendly_name" to "Desk")))
        for (dpi in listOf(160, 240)) {
            RuntimeEnvironment.setQualifiers("w960dp-h1200dp-${dpi}dpi")
            Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
                val host = controller.get()
                MdiIcons.init(host)
                MdiIcons.catalogSize()
                val dp = host.resources.displayMetrics.density
                val cardW = (200 * dp).roundToInt()
                val gap = (10 * dp).roundToInt()
                val theme = testTheme(dark = true)
                val col = LinearLayout(host).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(gap, gap, gap, gap)
                    setBackgroundColor(Color.rgb(20, 22, 26))
                }
                val cases = listOf(
                    """"entity": "light.desk", "name": "TopL", "show_state": true, "state_display": "BotR", "show_label": true, "label": "PctPos", "custom_fields": {"f": "FlowH"},
                        "styles": {"card": [{"padding": "12px 10px 8px 16px"}, {"border": "none"}, {"height": "120px"}],
                        "grid": [{"grid-template-areas": "'i' 'f'"}, {"grid-template-rows": "40px 1fr"}],
                        "name": [{"position": "absolute"}, {"top": "4px"}, {"left": "6px"}, {"height": "30px"}, {"padding": "4px 0"}, {"background-color": "#244669"}],
                        "state": [{"position": "absolute"}, {"bottom": "4px"}, {"right": "6px"}, {"background-color": "#426842"}],
                        "label": [{"position": "absolute"}, {"top": "25%"}, {"left": "25%"}, {"height": "50%"}, {"background-color": "#6b4c24"}],
                        "custom_fields": {"f": [{"height": "50%"}, {"padding": "4px 0"}, {"background-color": "#4b2c5e"}]}}""",
                    """"entity": "light.desk", "name": "TopL", "show_state": true, "state_display": "BotR", "show_label": true, "label": "PctPos", "custom_fields": {"f": "FlowH"},
                        "styles": {"card": [{"padding": "12px 10px 8px 16px"}, {"border": "4px solid #888"}, {"height": "120px"}],
                        "grid": [{"grid-template-areas": "'i' 'f'"}, {"grid-template-rows": "40px 1fr"}],
                        "name": [{"position": "absolute"}, {"top": "4px"}, {"left": "6px"}, {"height": "30px"}, {"padding": "4px 0"}, {"background-color": "#244669"}],
                        "state": [{"position": "absolute"}, {"bottom": "4px"}, {"right": "6px"}, {"background-color": "#426842"}],
                        "label": [{"position": "absolute"}, {"top": "25%"}, {"left": "25%"}, {"height": "50%"}, {"background-color": "#6b4c24"}],
                        "custom_fields": {"f": [{"height": "50%"}, {"padding": "4px 0"}, {"background-color": "#4b2c5e"}]}}""",
                    """"show_icon": false, "name": "NormDef",
                        "styles": {"card": [{"padding": "0"}, {"border": "1px solid #888"}, {"height": "90px"}],
                        "name": [{"align-self": "normal"}, {"background-color": "#244669"}]}""",
                    """"show_icon": false, "show_name": false, "custom_fields": {"fh": "PadBig", "fw": "PadW"},
                        "styles": {"card": [{"padding": "0"}, {"border": "1px solid #888"}, {"height": "100px"}],
                        "custom_fields": {
                            "fh": [{"position": "absolute"}, {"top": "20px"}, {"bottom": "20px"}, {"left": "10px"}, {"padding": "40px 0"}, {"background-color": "#244669"}],
                            "fw": [{"position": "absolute"}, {"top": "10px"}, {"left": "60px"}, {"right": "60px"}, {"padding": "0 60px"}, {"background-color": "#426842"}]
                        }}""",
                    """"show_icon": false, "show_name": false, "custom_fields": {"f": "Wrap words here"},
                        "styles": {"card": [{"padding": "0"}, {"border": "1px solid #888"}, {"height": "100px"}],
                        "custom_fields": {"f": [{"position": "absolute"}, {"top": "10px"}, {"left": "120px"}, {"padding": "0 30px"}, {"white-space": "normal"}, {"background-color": "#244669"}]}}""",
                )
                for (opts in cases) {
                    val json = """{"type": "custom:button-card", $opts}"""
                    val card = CustomButtonCardView(testContext(host, store, theme = theme), LovelaceParser.parseCard(JSONObject(json)))
                    col.addView(card, LinearLayout.LayoutParams(cardW, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = gap })
                }
                host.setContentView(col)
                idleMainLooper()
                val totalW = cardW + 2 * gap
                col.measure(
                    View.MeasureSpec.makeMeasureSpec(totalW, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(2000, View.MeasureSpec.AT_MOST),
                )
                col.layout(0, 0, totalW, col.measuredHeight)
                val out = Bitmap.createBitmap(col.width.coerceAtLeast(1), col.height.coerceAtLeast(1), Bitmap.Config.ARGB_8888)
                col.draw(Canvas(out))
                File(dir, "vitro-5592-${dpi}dpi.png").outputStream().use { out.compress(Bitmap.CompressFormat.PNG, 100, it) }

                // Review side-by-side: Card 4 (LTR + RTL), Grid padded stretch, painting-order overlaps (P1, P2, O1),
                // plus wrapped single-word ("Bedroom") and multi-word ("Test it Bedroom") examples.
                val reviewCases = listOf(
                    false to """"show_icon": false, "show_name": false, "custom_fields": {"fh": "PadBig", "fw": "PadW"},
                        "styles": {"card": [{"padding": "0"}, {"border": "1px solid #888"}, {"height": "100px"}],
                        "custom_fields": {
                            "fh": [{"position": "absolute"}, {"top": "20px"}, {"bottom": "20px"}, {"left": "10px"}, {"padding": "40px 0"}, {"background-color": "#244669"}],
                            "fw": [{"position": "absolute"}, {"top": "10px"}, {"left": "60px"}, {"right": "60px"}, {"padding": "0 60px"}, {"background-color": "#426842"}]
                        }}""",
                    true to """"show_icon": false, "show_name": false, "custom_fields": {"fh": "PadBig", "fw": "PadW"},
                        "styles": {"card": [{"padding": "0"}, {"border": "1px solid #888"}, {"height": "100px"}],
                        "custom_fields": {
                            "fh": [{"position": "absolute"}, {"top": "20px"}, {"bottom": "20px"}, {"left": "10px"}, {"padding": "40px 0"}, {"background-color": "#244669"}],
                            "fw": [{"position": "absolute"}, {"top": "10px"}, {"left": "60px"}, {"right": "60px"}, {"padding": "0 60px"}, {"background-color": "#426842"}]
                        }}""",
                    false to """"show_icon": false, "show_name": false, "custom_fields": {"f": "PadW"},
                        "styles": {"card": [{"padding": "0"}, {"border": "1px solid #888"}, {"height": "80px"}],
                        "grid": [{"grid-template-areas": "'f'"}, {"grid-template-columns": "60px"}, {"grid-template-rows": "40px"}],
                        "custom_fields": {"f": [{"align-self": "stretch"}, {"justify-self": "stretch"}, {"padding": "30px 40px"}, {"background-color": "#244669"}]}}""",
                    false to """"entity": "light.desk", "show_name": false, "custom_fields": {"i": "StaticUnder"},
                        "styles": {"card": [{"padding": "0"}, {"border": "1px solid #888"}, {"height": "60px"}],
                        "grid": [{"grid-template-areas": "'i'"}, {"grid-template-rows": "1fr"}],
                        "img_cell": [{"width": "60%"}, {"background-color": "#2266aa"}],
                        "custom_fields": {"i": [{"width": "100%"}, {"height": "100%"}, {"background-color": "#aa2222"}]}}""",
                    false to """"entity": "light.desk", "show_name": false, "custom_fields": {"i": "AbsOver"},
                        "styles": {"card": [{"padding": "0"}, {"border": "1px solid #888"}, {"height": "60px"}],
                        "grid": [{"grid-template-areas": "'i'"}, {"grid-template-rows": "1fr"}],
                        "img_cell": [{"background-color": "#2266aa"}],
                        "custom_fields": {"i": [{"position": "absolute"}, {"top": "12px"}, {"left": "40px"}, {"width": "120px"}, {"height": "36px"}, {"background-color": "#aa2222"}]}}""",
                    false to """"show_icon": false, "name": "Op0.8Over", "custom_fields": {"n": "StaticUnder"},
                        "styles": {"card": [{"padding": "0"}, {"border": "1px solid #888"}, {"height": "60px"}],
                        "grid": [{"grid-template-areas": "'n'"}, {"grid-template-rows": "1fr"}],
                        "name": [{"opacity": "0.8"}, {"width": "65%"}, {"height": "100%"}, {"background-color": "#22aa22"}],
                        "custom_fields": {"n": [{"width": "100%"}, {"height": "100%"}, {"background-color": "#aa2222"}]}}""",
                    false to """"show_icon": false, "show_name": false, "custom_fields": {"f": "Bedroom"},
                        "styles": {"card": [{"padding": "0"}, {"border": "1px solid #888"}],
                        "grid": [{"grid-template-areas": "'f'"}, {"grid-template-columns": "80px"}, {"grid-template-rows": "auto"}],
                        "custom_fields": {"f": [{"white-space": "normal"}, {"padding": "0 15px"}, {"background-color": "#244669"}]}}""",
                    false to """"show_icon": false, "show_name": false, "custom_fields": {"f": "Test it Bedroom"},
                        "styles": {"card": [{"padding": "0"}, {"border": "1px solid #888"}],
                        "grid": [{"grid-template-areas": "'f'"}, {"grid-template-columns": "80px"}, {"grid-template-rows": "auto"}],
                        "custom_fields": {"f": [{"white-space": "normal"}, {"padding": "0 20px"}, {"background-color": "#426842"}]}}""",
                )
                val rendered = reviewCases.map { (rtl, opts) ->
                    HaLocale.set(FrontendLocale(language = if (rtl) "ar" else "en"), notify = false)
                    val json = """{"type": "custom:button-card", $opts}"""
                    val wrap = FrameLayout(host).apply {
                        layoutDirection = if (rtl) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
                    }
                    val card = CustomButtonCardView(testContext(host, store, theme = theme), LovelaceParser.parseCard(JSONObject(json)))
                    wrap.addView(card, FrameLayout.LayoutParams(cardW, ViewGroup.LayoutParams.WRAP_CONTENT))
                    host.setContentView(wrap)
                    idleMainLooper()
                    wrap.measure(
                        View.MeasureSpec.makeMeasureSpec(cardW, View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(1200, View.MeasureSpec.AT_MOST),
                    )
                    wrap.layout(0, 0, cardW, wrap.measuredHeight)
                    Bitmap.createBitmap(cardW, wrap.measuredHeight.coerceAtLeast(1), Bitmap.Config.ARGB_8888).also { b ->
                        wrap.draw(Canvas(b))
                    }
                }
                HaLocale.set(FrontendLocale(), notify = false)
                val totalH = gap + rendered.sumOf { it.height + gap }
                val rout = Bitmap.createBitmap(totalW, totalH, Bitmap.Config.ARGB_8888)
                val rc = Canvas(rout)
                rc.drawColor(Color.rgb(20, 22, 26))
                var ry = gap
                for (b in rendered) {
                    rc.drawBitmap(b, gap.toFloat(), ry.toFloat(), null)
                    ry += b.height + gap
                }
                File(dir, "vitro-5592-review-${dpi}dpi.png").outputStream().use { rout.compress(Bitmap.CompressFormat.PNG, 100, it) }

                // Cards 7 (default .ellipsis + text-overflow: clip) and 8 only.
                val cards78 = listOf(
                    """"show_icon": false, "show_name": false, "custom_fields": {"f": "Bedroom"},
                        "styles": {"card": [{"padding": "0"}, {"border": "1px solid #888"}],
                        "grid": [{"grid-template-areas": "'f'"}, {"grid-template-columns": "80px"}, {"grid-template-rows": "auto"}],
                        "custom_fields": {"f": [{"white-space": "normal"}, {"padding": "0 15px"}, {"background-color": "#244669"}]}}""",
                    """"show_icon": false, "show_name": false, "custom_fields": {"f": "Bedroom"},
                        "styles": {"card": [{"padding": "0"}, {"border": "1px solid #888"}],
                        "grid": [{"grid-template-areas": "'f'"}, {"grid-template-columns": "80px"}, {"grid-template-rows": "auto"}],
                        "custom_fields": {"f": [{"white-space": "normal"}, {"text-overflow": "clip"}, {"padding": "0 15px"}, {"background-color": "#244669"}]}}""",
                    """"show_icon": false, "show_name": false, "custom_fields": {"f": "Test it Bedroom"},
                        "styles": {"card": [{"padding": "0"}, {"border": "1px solid #888"}],
                        "grid": [{"grid-template-areas": "'f'"}, {"grid-template-columns": "80px"}, {"grid-template-rows": "auto"}],
                        "custom_fields": {"f": [{"white-space": "normal"}, {"padding": "0 20px"}, {"background-color": "#426842"}]}}""",
                )
                val c78Col = LinearLayout(host).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(gap, gap, gap, gap)
                    setBackgroundColor(Color.rgb(20, 22, 26))
                }
                for (opts in cards78) {
                    val json = """{"type": "custom:button-card", $opts}"""
                    val card = CustomButtonCardView(testContext(host, store, theme = theme), LovelaceParser.parseCard(JSONObject(json)))
                    c78Col.addView(card, LinearLayout.LayoutParams(cardW, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = gap })
                }
                host.setContentView(c78Col)
                idleMainLooper()
                c78Col.measure(
                    View.MeasureSpec.makeMeasureSpec(totalW, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(1200, View.MeasureSpec.AT_MOST),
                )
                c78Col.layout(0, 0, totalW, c78Col.measuredHeight)
                val c78Out = Bitmap.createBitmap(c78Col.width.coerceAtLeast(1), c78Col.height.coerceAtLeast(1), Bitmap.Config.ARGB_8888)
                c78Col.draw(Canvas(c78Out))
                File(dir, "vitro-5592-cards78-${dpi}dpi.png").outputStream().use { c78Out.compress(Bitmap.CompressFormat.PNG, 100, it) }
            }
        }
    }
}
