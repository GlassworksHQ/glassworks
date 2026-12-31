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
import dev.glassworks.engine.SidebarRow
import dev.glassworks.engine.vitro.camera.CameraStreamKind
import dev.glassworks.engine.vitro.cards.AlarmCodeField
import dev.glassworks.engine.vitro.cards.CameraStatus
import dev.glassworks.engine.vitro.cards.CameraStreamInfo
import dev.glassworks.engine.vitro.cards.ConfirmView
import dev.glassworks.engine.vitro.cards.DueRow
import dev.glassworks.engine.vitro.cards.EnterCodeView
import dev.glassworks.engine.vitro.cards.HaAlert
import dev.glassworks.engine.vitro.cards.HaConfirmDialog
import dev.glassworks.engine.vitro.cards.MarkdownRenderer
import dev.glassworks.engine.vitro.cards.MoreInfoSheet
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
import dev.glassworks.engine.vitro.ui.GeckoWrapText
import dev.glassworks.engine.vitro.ui.HaToast
import dev.glassworks.engine.vitro.ui.HaToastHost
import dev.glassworks.engine.vitro.ui.SidebarRows
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.engine.vitro.ui.alignPageStart
import dev.glassworks.engine.vitro.ui.pageTypingField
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

    private fun show(view: View, widthPx: Int, heightPx: Int = ViewGroup.LayoutParams.WRAP_CONTENT) {
        val host = FrameLayout(activity)
        activity.setContentView(host)
        host.addView(view, FrameLayout.LayoutParams(widthPx, heightPx))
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

    @Test fun confirmationIsOneHtmlParagraph() = pages { ctx, rtl ->
        val words = HaConfirmDialog.Words("Kitchen", "Turn off\r\n  the lights?", "Cancel", "OK")
        val dialog = ConfirmView(ctx, words, {}, {})
        show(dialog, ctx.px(720f))
        assertEquals("Turn off the lights?", dialog.textView.text.toString())
        startsAtPageEdge(dialog.textView, rtl)
    }

    private fun versioned(version: String) = testContext(activity, session = testSession(haConfig = { JSONObject().put("version", version) }))

    @Test fun untitledAlertCanChangeDirectionOnRebindOnlyFromJanuary() = pages { _, rtl ->
        for (version in listOf("2026.10", "2026.11", "2026.12", "2027.1")) {
            val ctx = versioned(version)
            val alert = HaAlert(ctx)
            for ((message, inherits) in listOf("Kitchen שלום עולם" to true, "Kitchen שלום" to false, "שלום a b" to true, "١٢ OK" to false)) {
                val right = rtl && version == "2027.1" && inherits
                alert.bind(message)
                show(alert, ctx.px(290f))
                assertEquals("$version $message", right, alert.getChildAt(0).left > alert.width / 2)
                if (rtl) startsAtPageEdge(alert.getChildAt(1) as TextView, right)
                (alert.parent as ViewGroup).removeView(alert)
            }
        }
    }

    @Test fun refreshingAnAlertKeepsItsUnwrappedWords() = pages { ctx, _ ->
        val message = "שלום Kitchen lights in the hallway"
        val alert = HaAlert(ctx).apply { bind(message) }
        show(alert, ctx.px(140f))
        alert.refreshLines()
        assertEquals(message, (alert.getChildAt(1) as GeckoWrapText).wholeText.toString())
    }

    @Test fun releaseNotesKeepTheirIconOnTheLeft() = pages { _, _ ->
        for (version in listOf("2026.12", "2027.1")) {
            val ctx = versioned(version)
            val alert = HaAlert(ctx).apply { bindMarkdown("שלום", MarkdownRenderer(ctx)) }
            show(alert, ctx.px(290f))
            assertEquals(version, alert.paddingLeft, alert.getChildAt(0).left)
        }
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
            val gap = if (rtl) alert.width - alert.paddingRight - ctx.px(8f) - label.left - line.getLineRight(i) else line.getLineLeft(i)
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
            if (name == "Sam") {
                val avatar = (label.parent as ViewGroup).getChildAt(0)
                if (rtl) assertTrue(avatar.left >= label.right) else assertTrue(avatar.right <= label.left)
            }
        }
    }

    @Test fun collapsedBadgeKeepsItsPhysicalLeftOffset() = pages { ctx, _ ->
        val owner = VitroView(activity, EntityStore(), 0)
        val dock = SidebarRows(owner, owner.headerTheme(), false, false, "lights").build(emptyList(), null, 3, 0)
        show(dock, ctx.px(56f))
        val badge = all(dock).filterIsInstance<TextView>().single { it.text.toString() == "3" }
        assertEquals(26f * ctx.dp, badge.left.toFloat(), 0.51f)
    }

    @Test fun drawerRowsStartFourPixelsInsideTheDrawer() = pages { ctx, rtl ->
        val owner = VitroView(activity, EntityStore(), 0)
        val app = SidebarRow("sample", "Sample", "M0 0H12V12Z") {}
        val dock = SidebarRows(owner, owner.headerTheme(), true, true, "lights").build(emptyList(), null, 0, 0, listOf(app))
        show(dock, ctx.px(256f))
        for (row in listOf(all(dock).single { it.tag == "notifications" }, all(dock).single { it.tag == "app:sample" }.parent as View)) {
            val inset = if (rtl) (row.parent as View).width - row.right else row.left
            assertEquals(4f * ctx.dp, inset.toFloat(), 0.51f)
        }
    }

    @Test fun webRtcStartsBesideTheIconAndEndsWithTheStatus() = pages { ctx, rtl ->
        val kind = CameraStreamKind.WEB_RTC
        val dialog = CameraStreamInfo(ctx, CameraStatus(kind, false), listOf(kind)).show()
        try {
            val root = dialog.findViewById<ViewGroup>(android.R.id.content).getChildAt(0) as ViewGroup
            fun exact(px: Int) = View.MeasureSpec.makeMeasureSpec(px, View.MeasureSpec.EXACTLY)
            root.measure(exact(ctx.px(960f)), exact(ctx.px(480f)))
            root.layout(0, 0, root.measuredWidth, root.measuredHeight)
            val title = all(root).filterIsInstance<TextView>().single { it.text.toString() == "WebRTC" }
            val heading = title.parent as View
            val row = heading.parent.parent as ViewGroup
            assertEquals(0, if (rtl) heading.width - title.right else title.left)
            assertEquals(0, if (rtl) row.width - row.getChildAt(0).right else row.getChildAt(0).left)
            assertEquals(0, if (rtl) row.getChildAt(2).left else row.width - row.getChildAt(2).right)
        } finally {
            dialog.dismiss()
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
        if (rtl) assertEquals(input.layout.getLineLeft(0), input.layout.getPrimaryHorizontal(input.length()), 1f)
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

    @Test @Config(sdk = [28, 34]) fun passwordStaysMaskedAndSubmitsOnlyWhatWasTyped() = pages { ctx, rtl ->
        var sent = ""
        val dialog = EnterCodeView(ctx, false, "Home", null, { sent = it }, {})
        show(dialog, ctx.px(520f))
        val input = dialog.codeInput
        type(input, rtl, "Milk")
        assertTrue(input.transformationMethod is PasswordTransformationMethod)
        if (rtl) assertEquals(input.layout.getLineLeft(0), input.layout.getPrimaryHorizontal(input.length()), 1f)
        input.onEditorAction(EditorInfo.IME_ACTION_DONE)
        assertEquals("Milk", sent)
    }

    // Android 6 hard-codes LTR for password lines. Its Robolectric text layout also reports
    // LTR for a forced Hebrew paragraph. Test the request and editing here, drawn runs above.
    @Test @Config(sdk = [23]) fun marshmallowKeepsTheOriginalEditableAndMask() = pages { ctx, rtl ->
        val search = pageTypingField(activity).apply {
            setSingleLine()
            alignPageStart()
        }
        show(search, ctx.px(240f))
        type(search, rtl, "Movie?")
        if (rtl) assertEquals(View.TEXT_DIRECTION_RTL, search.textDirection)
        var sent = ""
        val dialog = EnterCodeView(ctx, false, "Home", null, { sent = it }, {})
        show(dialog, ctx.px(520f))
        type(dialog.codeInput, rtl, "Milk")
        assertTrue(dialog.codeInput.transformationMethod is PasswordTransformationMethod)
        dialog.codeInput.onEditorAction(EditorInfo.IME_ACTION_DONE)
        assertEquals("Milk", sent)
    }

    @Test @Config(sdk = [28, 34]) fun mediaSearchAndMatchingOptionFollowThePage() = pages { ctx, rtl ->
        val id = "media_player.room"
        val modes = listOf("Music", "Hall", "Movie", "Game", "Stereo")
        ctx.store.putLocal(EntityState(id, "playing", mapOf("supported_features" to 65536, "sound_mode_list" to modes)))
        val sheet = MoreInfoSheet(ctx) {}
        activity.setContentView(sheet)
        sheet.show(id)
        ShadowLooper.idleMainLooper()
        all(sheet).single { it.isShown && it.contentDescription == HaText.ui("ui.card.media_player.sound_mode") }.performClick()
        ShadowLooper.idleMainLooper()
        val filter = all(sheet).filterIsInstance<EditText>().single { it.isShown }
        type(filter, rtl, "Movie?")
        startsAtPageEdge(filter, rtl)
        type(filter, rtl, "Mus")
        val options = all(sheet).filterIsInstance<TextView>().filter { it.isShown && it.text.toString() in modes }
        assertEquals("Music", options.single().text.toString())
        startsAtPageEdge(options.single(), rtl)
    }

    @Test fun vacuumButtonKeepsItsExplicitLeftAlignment() = pages { ctx, _ ->
        val button = VacuumCleanAreasButton(ctx)
        show(button, ctx.px(160f), ctx.px(48f))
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
        val session = testSession(
            store, haConfig = { JSONObject().put("version", version) },
            subscribeWs = { _, event, _ ->
                event(JSONObject("""{"items":[
                    {"uid":"1","summary":"Kitchen","status":"needs_action"},
                    {"uid":"2","summary":"Buy milk","status":"needs_action","due":"2030-01-15"}
                ]}"""))
                ({ })
            },
            callService = { domain, service, data, _ ->
                assertEquals("todo", domain)
                assertEquals("add_item", service)
                assertEquals("todo.chores", data?.getString("entity_id"))
                send(requireNotNull(data).getString("item"))
            },
        )
        val config = LovelaceParser.parseCard(JSONObject().put("type", "todo-list").put("entity", "todo.chores"))
        return TodoListCardView(testContext(activity, session = session), config).also { show(it, ctx.px(324f)) }
    }

    @Test fun todoSingleAndMultilineSummariesFollowThePage() = pages { ctx, rtl ->
        for (version in listOf("2026.11.0", "2026.12.4", "2027.1.0")) {
            val list = todo(ctx, version)
            val texts = all(list).filterIsInstance<TextView>().filter { it.isShown && it.text.isNotEmpty() }
            for (name in listOf("Kitchen", "Buy milk", HaText.ui("ui.panel.lovelace.cards.todo-list.unchecked_items"))) {
                val label = texts.single { it.text.toString().trimStart('\u200F') == name }
                startsAtPageEdge(label, rtl)
                val gap = if (rtl) label.width - label.layout.getLineRight(0) + label.scrollX else label.layout.getLineLeft(0) - label.scrollX
                assertEquals("$version $name inset from start", 0f, gap, 1f)
            }
            startsAtPageEdge(texts.single { it.parent is DueRow }, rtl)
        }
    }

    @Test fun addItemStartsAtThePageEdgeAndSendsExactlyTheTypedText() = pages { ctx, rtl ->
        val sent = mutableListOf<String>()
        val list = todo(ctx, "2027.1.0") { sent.add(it) }
        val input = all(list).filterIsInstance<EditText>().single()
        type(input, rtl, "Milk?")
        startsAtPageEdge(input, rtl)
        type(input, rtl, "  Buy milk  ")
        input.onEditorAction(EditorInfo.IME_ACTION_DONE)
        assertEquals(listOf("  Buy milk  "), sent)
        assertEquals("", input.text.toString())
    }

    @Test fun alarmPanelTextCodeStartsAtThePageEdge() = pages { ctx, rtl ->
        val field = AlarmCodeField(ctx).apply { input.visibility = View.VISIBLE }
        show(field, ctx.px(150f))
        type(field.input, rtl, "Milk")
        assertTrue(field.input.transformationMethod is PasswordTransformationMethod)
        if (rtl) assertEquals(field.input.layout.getLineLeft(0), field.input.layout.getPrimaryHorizontal(field.input.length()), 1f)
    }
}
