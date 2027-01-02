/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.radio.ui

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.ColorDrawable
import android.view.View
import android.view.ViewGroup
import dev.glassworks.radio.FixedReadout
import dev.glassworks.radio.HelperFacts
import dev.glassworks.radio.RadioMode
import dev.glassworks.radio.ZigbeeStack
import dev.glassworks.radio.radioDefinition
import dev.glassworks.settings.KioskSettingsOverlay
import dev.glassworks.settings.MenuFixture
import dev.glassworks.ui.Mockup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.junit.Rule
import dev.glassworks.ui.LightInPlace

/**
 * The Radio page asks in two places: the page's switch in the settings' own sheet ("Turn the radio off?"), a role or a
 * button in [RadioDialog] ("Leave the Thread network?"). With the same words in both, they're the same picture.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = Mockup.LANDSCAPE)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class RadioDialogLookTest {
    @get:Rule val light = LightInPlace()

    @Test fun theDialogLooksLikeTheSettingsSheet() = same(Mockup.W, Mockup.H)

    @Test @Config(qualifiers = Mockup.PORTRAIT)
    fun theDialogLooksLikeTheSettingsSheetUpright() = same(750, 1334)

    @Test @Config(qualifiers = "w480dp-h480dp-notlong-mdpi")
    fun theDialogLooksLikeTheSettingsSheetOnASmallSquare() = same(480, 480)

    private fun same(w: Int, h: Int) {
        Mockup.interFromSources()
        val a = Mockup.activity()
        val o = KioskSettingsOverlay(a)
        a.setContentView(o, ViewGroup.LayoutParams(-1, -1))
        val facts = RadioFollowUp.Facts(RadioMode.THREAD_ROUTER, "ok Thread router (repeater): ready", HelperFacts(true, 4), ZigbeeStack.AQARA,
            true, null, "http://homeassistant.local:8123", "192.0.2.10")
        val model = MenuFixture.model(a, radioDefinition(a, FixedReadout(facts)))
        o.show(model)
        o.previewSection("radio")
        Mockup.idle()

        o.previewConfirm("radio")
        Mockup.layout(o, w, h)
        val sheet = checkNotNull(o.previewSheet()) { "no sheet" }
        val (sheetAt, sheetLook, sheetDim) = Triple(at(sheet), picture(sheet), dim(sheet))

        val asked = model.sections.single { it.id == "radio" }.master!!.confirm(false)!!
        val dialog = (o.previewNative("radio") as RadioSettingsView).previewDialog
        dialog.show(RadioFollowUp.Ask(RadioFollowUp.Request.Mode(RadioMode.OFF), asked.title, asked.detail, asked.action)) {}
        Mockup.layout(o, w, h)
        val card = dialog.getChildAt(0)
        assertEquals("where it sits", sheetAt, at(card))
        assertEquals("how far the page behind it is dimmed", sheetDim, dim(card))
        assertTrue("the same picture", sheetLook.sameAs(picture(card)))
    }

    private fun at(v: View) = listOf(v.left, v.top, v.right, v.bottom)
    private fun dim(card: View) = ((card.parent as View).background as ColorDrawable).color
    private fun picture(v: View) = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888).also { v.draw(Canvas(it)) }
}
