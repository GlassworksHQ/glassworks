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
import dev.glassworks.engine.vitro.cards.MoreInfoSheet
import dev.glassworks.engine.vitro.cards.TodoItem
import dev.glassworks.engine.vitro.cards.TodoListCardView
import dev.glassworks.engine.vitro.cards.VacuumCleanAreasButton
import dev.glassworks.engine.vitro.cards.WeatherCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.FrontendLocale
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.data.SidebarPanel
import dev.glassworks.engine.vitro.model.LovelaceParser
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

    private fun show(view: View, widthPx: Int) {
        val host = FrameLayout(activity)
        activity.setContentView(host)
        host.addView(view, FrameLayout.LayoutParams(widthPx, ViewGroup.LayoutParams.WRAP_CONTENT))
        repeat(3) { ShadowLooper.idleMainLooper() }
        assertEquals("a panel lays every view out left to right", View.LAYOUT_DIRECTION_LTR, view.layoutDirection)
    }

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    private fun pages(check: (VitroCardContext, Boolean) -> Unit) {
        for (dpi in listOf(160, 213, 240, 320, 420)) {
            RuntimeEnvironment.setQualifiers("+${dpi}dpi")
            for (rtl in listOf(false, true)) {
                if (rtl) hebrew() else english()
                check(testContext(activity), rtl)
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
        // The untitled alert uses .ltr even in Hebrew, but --float-start still aligns each line right.
        val line = label.layout
        for (i in 0 until line.lineCount) {
            assertEquals(Layout.DIR_LEFT_TO_RIGHT, line.getParagraphDirection(i))
            val gap = if (rtl) label.width - line.getLineRight(i) else line.getLineLeft(i)
            assertEquals("alert line $i", 0f, gap, 1f)
        }
    }

    @Test fun toastKeepsEveryParagraphAtThePageEdge() = pages { ctx, rtl ->
        val host = HaToastHost(activity) { ctx.theme }
        show(host, ctx.px(360f))
        val message = if (rtl) "\u05e9\u05dc\u05d5\u05dd\nKitchen" else "Saved\nKitchen"
        host.show(HaToast(message, action = HaToast.Action("Undo") {}))
        repeat(3) { ShadowLooper.idleMainLooper() }
        val text = all(host).filterIsInstance<TextView>().single { it.text.toString() == message }
        startsAtPageEdge(text, rtl)
        assertEquals(message, text.text.toString())
        val action = all(host).filterIsInstance<TextView>().single { it.text.toString() == "Undo" }
        val actions = action.parent as View
        if (rtl) assertTrue(actions.right <= text.left) else assertTrue(text.right <= actions.left)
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

    @Test fun mediaSearchAndMatchingOptionFollowThePage() = pages { ctx, rtl ->
        val id = "media_player.room"
        val modes = listOf("Music", "Hall", "Movie", "Game", "Stereo")
        ctx.store.putLocal(EntityState(id, "playing", mapOf("supported_features" to 65536, "sound_mode_list" to modes)))
        val sheet = MoreInfoSheet(ctx) {}
        activity.setContentView(sheet)
        sheet.show(id)
        ShadowLooper.idleMainLooper()
        all(sheet).single { it.isShown && it.contentDescription == HaText.ui("ui.card.media_player.sound_mode") }.performClick()
        ShadowLooper.idleMainLooper()
        type(all(sheet).filterIsInstance<EditText>().single { it.isShown }, rtl, "Mus")
        val options = all(sheet).filterIsInstance<TextView>().filter { it.isShown && it.text.toString() in modes }
        assertEquals("Music", options.single().text.toString())
        startsAtPageEdge(options.single(), rtl)
    }

    @Test fun vacuumButtonKeepsItsExplicitLeftAlignment() = pages { ctx, _ ->
        val button = VacuumCleanAreasButton(ctx)
        show(button, ctx.px(280f))
        val labels = all(button).filterIsInstance<TextView>()
        assertEquals(2, labels.size)
        for (label in labels) assertEquals(0f, label.layout.getLineLeft(0) - label.scrollX, 1f)
    }

    @Test fun weatherNameInheritsDirectionButTheTemperatureStaysLeftToRight() = pages { ctx, rtl ->
        val id = "weather.home"
        ctx.store.putLocal(EntityState(id, "sunny", mapOf("temperature" to 22, "temperature_unit" to "C")))
        val config = JSONObject().put("type", "weather-forecast").put("entity", id).put("name", "Home").put("show_forecast", false)
        val weather = WeatherCardView(ctx, LovelaceParser.parseCard(config))
        show(weather, ctx.px(400f))
        val texts = all(weather).filterIsInstance<TextView>()
        startsAtPageEdge(texts.single { it.text.toString() == "Home" }, rtl)
        startsAtPageEdge(texts.single { it.text.toString().startsWith("22") }, false)
    }

    private fun todo(ctx: VitroCardContext, version: String, send: (String) -> Unit = {}): TodoListCardView {
        val store = EntityStore().apply { putLocal(EntityState("todo.chores", "2", mapOf("supported_features" to 5))) }
        val session = testSession(store = store, haConfig = { JSONObject().put("version", version) }, callService = { domain, service, data, target ->
            assertEquals("todo", domain)
            assertEquals("add_item", service)
            assertEquals("todo.chores", data?.getString("entity_id"))
            assertEquals(null, target)
            send(requireNotNull(data).getString("item"))
        })
        val config = LovelaceParser.parseCard(JSONObject().put("type", "todo-list").put("entity", "todo.chores"))
        return TodoListCardView(testContext(activity, session = session), config).apply {
            show(this, ctx.px(324f))
            setItemsForTest(listOf(TodoItem("1", "Kitchen", false), TodoItem("2", "Buy milk", false, due = "2030-01-15")))
            repeat(3) { ShadowLooper.idleMainLooper() }
        }
    }

    @Test fun todoSingleAndMultilineSummariesFollowThePage() = pages { ctx, rtl ->
        for (version in listOf("2026.11.0", "2026.12.4", "2027.1.0")) {
            val list = todo(ctx, version)
            for (name in listOf("Kitchen", "Buy milk")) {
                val label = all(list).filterIsInstance<TextView>().single { it.text.toString() == name }
                startsAtPageEdge(label, rtl)
            }
        }
    }

    @Test fun addItemStartsAtThePageEdgeAndSendsExactlyTheTypedText() = pages { ctx, rtl ->
        val sent = mutableListOf<String>()
        val list = todo(ctx, "2026.12.4") { sent.add(it) }
        val input = all(list).filterIsInstance<EditText>().single()
        type(input, rtl, "Milk")
        input.onEditorAction(EditorInfo.IME_ACTION_DONE)
        assertEquals(listOf("Milk"), sent)
        assertEquals("", input.text.toString())
    }

    @Test fun alarmPanelTextCodeStartsAtThePageEdge() = pages { ctx, rtl ->
        val field = AlarmCodeField(ctx).apply { input.visibility = View.VISIBLE }
        show(field, ctx.px(150f))
        type(field.input, rtl, "Milk")
        assertTrue(field.input.transformationMethod is PasswordTransformationMethod)
    }
}
