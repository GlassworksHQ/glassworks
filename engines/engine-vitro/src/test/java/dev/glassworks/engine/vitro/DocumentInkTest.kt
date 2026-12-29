/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.MarkdownCardView
import dev.glassworks.engine.vitro.cards.TodoItem
import dev.glassworks.engine.vitro.cards.TodoListCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.parity.ParityViews
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.engine.vitro.ui.buildCard
import dev.glassworks.engine.vitro.ui.releaseBuildListeners
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** hui-*-card.ts: inherited ha-card color vs explicit primary and secondary text variables (#4539). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DocumentInkTest {
    private val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    private val store = EntityStore().apply {
        putLocal(EntityState("todo.list", "2", mapOf("supported_features" to 3)))
    }
    private val view = VitroView(activity, store, Color.BLACK)
    private var answer: ((String) -> Unit)? = null
    private val session = view.useTestSession(
        subscribeTemplate = { _, send -> answer = send; { answer = null } },
    )
    private val ctx = testContext(activity, store, session = session)

    private fun stack(json: String, check: (View, (String) -> Unit) -> Unit) {
        val stack = JSONObject("""{"type":"vertical-stack","card_mod":{"style":":host { {{ shade }} }"},"cards":[$json]}""")
        val root = view.buildCard(LovelaceParser.parseCard(stack), ctx, false)
        try {
            check(root) { css ->
                checkNotNull(answer).invoke(":host { $css }")
                shadowOf(Looper.getMainLooper()).idle()
            }
        } finally {
            releaseBuildListeners(root)
        }
    }

    private inline fun <reified T> View.all() = ParityViews.all(this).filterIsInstance<T>().toList()

    private fun View.ink(word: String): Int {
        val view = all<TextView>().single { word in it.text }
        val start = view.text.indexOf(word)
        return (view.text as? Spanned)?.getSpans(start, start + 1, ForegroundColorSpan::class.java)?.lastOrNull()?.foregroundColor
            ?: view.currentTextColor
    }

    @Test fun markdownRecomputesTheCascadeIncludingExplicitSpans() = stack(
        """{"type":"markdown","content":"Plain [Link](/lovelace) `Code` <font color='#ff00ff'>Fixed</font>"}""",
    ) { root, send ->
        fun ink() = listOf("Plain", "Link", "Code", "Fixed").map { root.ink(it) }
        val before = ink()
        send("--primary-text-color: red; --markdown-link-color: blue; --markdown-code-text-color: lime;")
        assertEquals(listOf(Color.RED, Color.BLUE, Color.GREEN, Color.MAGENTA), ink())
        send("")
        assertEquals(before, ink())
    }

    @Test fun localMarkdownColorWinsWhileTheLinkInherits() = stack(
        """{"type":"markdown","content":"Note [Details](/lovelace)","card_mod":{"style":"ha-card { color: cyan; }"}}""",
    ) { root, send ->
        val before = root.ink("Details")
        send("--primary-text-color: red; --primary-color: lime;")
        assertEquals(Color.CYAN, root.ink("Note"))
        assertEquals(Color.GREEN, root.ink("Details"))
        send("")
        assertEquals(Color.CYAN, root.ink("Note"))
        assertEquals(before, root.ink("Details"))
    }

    @Test fun digitalClockKeepsItsViewsAndOwnMinuteStyle() = stack(
        """{"type":"clock","title":"Kitchen","card_mod":{"style":{"hui-clock-card-digital$":".minute { color: cyan; }"}}}""",
    ) { root, send ->
        val views = root.all<TextView>()
        fun colors() = views.map { it.currentTextColor }
        val before = colors()
        send("--primary-text-color: red;")
        assertEquals(views, root.all<TextView>())
        assertEquals(Color.RED, root.ink("Kitchen"))
        assertEquals(Color.RED, root.ink(":"))
        assertEquals(1, colors().count { it == Color.CYAN })
        send("")
        assertEquals(before, colors())
    }

    @Test fun repeatedAnswersBuildNoMoreTodoRowsOrMarkdownBlocks() = stack(
        """{"type":"todo-list","entity":"todo.list"},{"type":"markdown","content":"Note"}""",
    ) { root, send ->
        val list = root.all<TodoListCardView>().single()
        list.setItemsForTest(listOf(TodoItem("one", "Flour", false)))
        // Count attachments to the existing containers. A real color change proves each counter is live.
        fun builds(card: View): () -> Int {
            var count = 0
            val additions = object : ViewGroup.OnHierarchyChangeListener {
                override fun onChildViewAdded(parent: View, child: View) { count++ }
                override fun onChildViewRemoved(parent: View, child: View) = Unit
            }
            card.all<ViewGroup>().forEach { it.setOnHierarchyChangeListener(additions) }
            return { count }
        }
        val rows = builds(list)
        val blocks = builds(root.all<MarkdownCardView>().single().body)
        val colors = "--primary-text-color: red; --secondary-text-color: blue; --primary-color: lime; --warning-color: cyan;"
        send(colors)
        assertEquals(1, rows())
        assertEquals(1, blocks())
        // Different template answers, identical computed colors.
        repeat(60) { send("$colors /* tick $it */") }
        assertEquals(1, rows())
        assertEquals(1, blocks())
        send("")
        assertEquals(2, rows())
        assertEquals(2, blocks())
    }

    @Test fun todoFieldFollowsLiveColorsWithoutReplacingTheDraft() = stack(
        """{"type":"todo-list","entity":"todo.list"}""",
    ) { root, send ->
        val card = root.all<TodoListCardView>().single()
        val input = card.all<EditText>().single()
        val field = input.parent as ViewGroup
        val plus = field.all<MdiIconView>().single()
        val layers = field.background as LayerDrawable
        fun layer(i: Int) = (layers.getDrawable(i) as GradientDrawable).color!!.defaultColor
        fun colors() = listOf(input.currentHintTextColor, plus.tintColor, layer(0), layer(1))
        val before = colors()
        card.draft = "Cherries"
        send("--ha-color-neutral-60: red; --ha-color-text-secondary: blue; --ha-color-form-background: cyan; --ha-color-border-neutral-loud: lime;")
        assertEquals(listOf(Color.RED, Color.BLUE, Color.CYAN, Color.GREEN), colors())
        send("")
        assertEquals(before, colors())
        assertEquals("Cherries", input.text.toString())
    }

    @Test fun todoKeepsTheDraftAndDistinguishesOverdueAndCompleted() = stack(
        """{"type":"todo-list","entity":"todo.list"}""",
    ) { root, send ->
        val card = root.all<TodoListCardView>().single()
        card.draft = "Unsaved"
        card.setItemsForTest(listOf(
            TodoItem("one", "Buy flour", false, due = "2001-01-01", description = "See [Recipe](/lovelace)"),
            TodoItem("two", "Bake", true, due = "2001-01-01"),
        ))
        fun colors() = listOf("Buy flour", "Bake", "See", "Recipe").map { root.ink(it) } +
            root.all<MdiIconView>().filter { it.icon == "mdi:clock" }.map { it.tintColor }
        val before = colors()
        send("--primary-text-color: red; --secondary-text-color: blue; --primary-color: lime; --warning-color: cyan;")
        assertEquals(listOf(Color.RED, Color.RED, Color.BLUE, Color.GREEN, Color.CYAN, Color.BLUE), colors())
        send("")
        assertEquals(before, colors())
        assertEquals("Unsaved", card.draft)
    }
}
