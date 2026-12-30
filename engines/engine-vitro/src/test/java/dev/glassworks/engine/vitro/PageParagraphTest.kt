/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.text.Layout
import android.text.method.PasswordTransformationMethod
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.AlarmCodeField
import dev.glassworks.engine.vitro.cards.ConfirmView
import dev.glassworks.engine.vitro.cards.EnterCodeView
import dev.glassworks.engine.vitro.cards.HaAlert
import dev.glassworks.engine.vitro.cards.HaConfirmDialog
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.FrontendLocale
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.data.SidebarPanel
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.HaToast
import dev.glassworks.engine.vitro.ui.HaToastHost
import dev.glassworks.engine.vitro.ui.SidebarRows
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroView
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h480dp-land-hdpi")
class PageParagraphTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }

    @After fun english() = HaLocale.set(FrontendLocale(), notify = false)

    private fun hebrew() = HaLocale.set(FrontendLocale(language = "he"), notify = false)

    private fun ctx(store: EntityStore) = VitroCardContext(
        context = activity, haBase = FakeHaServer.BASE, store = store,
        theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
        accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
        fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
    ).apply { cardLayout = "grid" }

    private fun show(view: View, widthPx: Int): View {
        val host = FrameLayout(activity)
        activity.setContentView(host)
        host.addView(view, FrameLayout.LayoutParams(widthPx, ViewGroup.LayoutParams.WRAP_CONTENT))
        repeat(3) { ShadowLooper.idleMainLooper() }
        assertEquals("a panel lays every view out left to right", View.LAYOUT_DIRECTION_LTR, view.layoutDirection)
        return view
    }

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())


    private fun pages(check: (VitroCardContext, Boolean) -> Unit) {
        for (dpi in listOf(160, 213, 240, 320, 420)) {
            RuntimeEnvironment.setQualifiers("+${dpi}dpi")
            for (rtl in listOf(false, true)) {
                if (rtl) hebrew() else english()
                check(ctx(EntityStore()), rtl)
            }
        }
    }

    private fun startsAtPageEdge(text: TextView, rtl: Boolean) {
        val line = text.layout
        assertTrue(line.lineCount > 0)
        for (i in 0 until line.lineCount) {
            assertEquals("direction of line $i", if (rtl) Layout.DIR_RIGHT_TO_LEFT else Layout.DIR_LEFT_TO_RIGHT, line.getParagraphDirection(i))
        }
    }

    @Test fun confirmationTitleAndMessageStartAtThePageEdge() = pages { ctx, rtl ->
        val words = HaConfirmDialog.Words("Kitchen", "Turn off the lights?", "Cancel", "OK")
        val dialog = ConfirmView(ctx, words, {}, {})
        show(dialog, ctx.px(520f))
        startsAtPageEdge(dialog.titleView, rtl)
        startsAtPageEdge(dialog.textView, rtl)
        assertEquals(words.text, dialog.textView.text.toString())
    }

    @Test fun everyWrappedLineOfAnAlertFollowsThePage() = pages { ctx, rtl ->
        val alert = HaAlert(ctx).apply { bind("Unable to load history for the kitchen lights") }
        show(alert, ctx.px(196f))
        val label = all(alert).filterIsInstance<TextView>().single { it.text.contains("Unable") }
        assertTrue(label.lineCount > 1)
        startsAtPageEdge(label, rtl)
    }

    @Test fun toastKeepsEveryParagraphAtThePageEdge() = pages { ctx, rtl ->
        val host = HaToastHost(activity) { ctx.theme }
        show(host, ctx.px(360f))
        val message = if (rtl) "\u05e9\u05dc\u05d5\u05dd\nKitchen" else "Saved\nKitchen"
        host.show(HaToast(message))
        repeat(3) { ShadowLooper.idleMainLooper() }
        val text = all(host).filterIsInstance<TextView>().single { it.text.toString() == message }
        startsAtPageEdge(text, rtl)
        assertEquals(message, text.text.toString())
    }

    @Test fun sidebarEnglishPanelNameAndProfileFollowThePage() = pages { ctx, rtl ->
        val owner = VitroView(activity, EntityStore(), 0)
        val panel = requireNotNull(SidebarPanel.of("lights", JSONObject().put("title", "Lights")))
        val dock = SidebarRows(owner, owner.headerTheme(), false, true, "lights")
            .build(listOf(panel), JSONObject().put("name", "Sam"), 0, 0)
        show(dock, ctx.px(256f))
        for (name in listOf("Lights", "Sam")) {
            val label = all(dock).filterIsInstance<TextView>().single { it.text.toString() == name }
            startsAtPageEdge(label, rtl)
        }
    }

    @Test fun numericCodeKeepsTheEyeAtTheOppositeEdge() = pages { ctx, rtl ->
        val dialog = EnterCodeView(ctx, true, "Home", null, {}, {})
        show(dialog, ctx.px(520f))
        val input = dialog.codeInput
        val box = input.parent as ViewGroup
        val eye = box.getChildAt(box.childCount - 1)
        if (rtl) assertTrue(eye.right <= input.paddingLeft) else assertTrue(eye.left >= input.width - input.paddingRight)
        type(input, rtl, "1234")
        eye.performClick()
        assertEquals("1234", dialog.code)
        assertEquals(4, input.selectionEnd)
    }

    private fun type(input: EditText, rtl: Boolean, value: String) {
        input.requestFocus()
        input.text.replace(0, input.length(), value)
        input.setSelection(value.length)
        repeat(3) { ShadowLooper.idleMainLooper() }
        assertEquals(value, input.text.toString())
        assertEquals(value.length, input.selectionStart)
        val layout = input.layout
        val width = input.width - input.compoundPaddingLeft - input.compoundPaddingRight
        val gap = if (rtl) width - layout.getLineRight(0) + input.scrollX else layout.getLineLeft(0) - input.scrollX
        assertEquals("typed text inset from start", 0f, gap, 1f)
    }

    @Test fun passwordStaysMaskedAndSubmitsOnlyWhatWasTyped() = pages { ctx, rtl ->
        var sent = ""
        val dialog = EnterCodeView(ctx, false, "Home", null, { sent = it }, {})
        show(dialog, ctx.px(520f))
        val input = dialog.codeInput
        type(input, rtl, "Milk")
        assertTrue(input.transformationMethod is PasswordTransformationMethod)
        input.onEditorAction(EditorInfo.IME_ACTION_DONE)
        assertEquals("Milk", sent)
    }

    @Test fun alarmPanelTextCodeStartsAtThePageEdge() = pages { ctx, rtl ->
        val field = AlarmCodeField(ctx).apply { input.visibility = View.VISIBLE }
        show(field, ctx.px(150f))
        type(field.input, rtl, "Milk")
        assertTrue(field.input.transformationMethod is PasswordTransformationMethod)
    }
}
