/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.pocket.setup

import android.content.Context
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.pocket.setup.SetupStage.Pose
import dev.glassworks.setup.HomeSearch
import dev.glassworks.setup.SetupMore
import dev.glassworks.ui.Glass

/**
 * What [HomeSearch] says, as Pocket's own scenes. A new one comes in ([show]) when it's another question; else what changed is
 * put right in the one that's there, and a field that's typed in stays as it is.
 */
internal class SearchScenes(private val context: Context, private val redraw: () -> Unit, private val show: (SetupScene, Pose) -> Unit) : dev.glassworks.setup.SetupScene {
    private class Button(val text: String, val tap: () -> Unit)

    /** One draw. What it doesn't set isn't there. */
    private class Said {
        var title = ""
        var body = ""
        var line: String? = null
        var bad = false
        var content: View? = null
        var seeks = false
        var remedy: Button? = null
        var go: Button? = null
        val quiet = arrayOfNulls<Button>(QUIET)
    }

    private inner class Up(said: Said) {
        val title = said.title
        val content = said.content
        val scene = SetupScene(context, title)
        private val body: TextView
        private val line: TextView
        private val remedy: TextView
        private val go: TextView
        private val quiet: List<TextView>

        init {
            scene.steady = true
            scene.heading()
            body = scene.sub("")
            content?.let(scene::content)
            line = scene.problem()
            remedy = scene.link {}
            go = scene.primary("") {}
            quiet = List(QUIET) { scene.link {} }
            put(said)
        }

        fun put(said: Said) {
            body.says(said.body)
            line.setTextColor(if (said.bad) Glass.ROSE else scene.ui.colors.mu)
            line.says(said.line)
            remedy.leads(said.remedy)
            go.leads(said.go)
            quiet.forEachIndexed { i, v -> v.leads(said.quiet[i]) }
            val first = scene.ui.px(if (said.go == null) 14f else 8f)
            (quiet[0].layoutParams as LinearLayout.LayoutParams).let { if (it.topMargin != first) { it.topMargin = first; quiet[0].requestLayout() } }
        }

        /** The [line] says itself as it changes, but not when it comes with the scene: then TalkBack gets it once that's on screen. */
        fun tells() {
            val what = line.text
            if (said.bad && what.isNotEmpty()) line.post { if (up === this && line.isShown && line.text == what) line.announceForAccessibility(what) }
        }

        private fun TextView.says(what: String?) {
            if (text.toString() != what.orEmpty()) text = what.orEmpty()
            visibility = if (what.isNullOrEmpty()) View.GONE else View.VISIBLE
        }

        private fun TextView.leads(to: Button?) {
            says(to?.text)
            setOnClickListener { to?.tap?.invoke() }
        }
    }

    private var said = Said()
    private var up: Up? = null

    fun draw(say: () -> Unit) {
        val now = Said().also { said = it }
        say()
        up?.takeIf { it.title == now.title && it.content === now.content }?.let { return it.put(now) }
        show(Up(now).also { up = it }.scene, when {
            now.seeks -> Pose.FIND
            now.content != null && now.content !is EditText -> Pose.FOUND
            else -> Pose.LOST
        })
        up?.tells()
    }

    /** Another step has the screen: the next draw brings a scene of its own. */
    fun gone() { up = null }

    /** It's looking for a home on the network, or asking one. */
    val seeking: Boolean get() = up != null && said.seeks

    /** Pocket's own, under all of [HomeSearch]'s. */
    fun last(text: String, tap: () -> Unit) { said.quiet[QUIET - 1] = Button(text, tap) }

    override fun title(text: String) { said.title = text }
    override fun body(text: String) { said.body = text }
    override fun line(text: String, bad: Boolean) { said.line = text; said.bad = bad }
    override fun content(view: View) { said.content = view }
    override fun seeks() { said.seeks = true }
    override fun trouble(dot: Boolean) = Unit // its plates are dark until a home is found
    override fun go(text: String, tap: () -> Unit) { said.go = Button(text, tap) }
    override fun remedy(text: String, tap: () -> Unit) { said.remedy = Button(text, tap) }
    override fun quiet(text: String, tap: () -> Unit) { said.quiet[0] = Button(text, tap) }
    override fun quieter(text: String, tap: () -> Unit) { said.quiet[1] = Button(text, tap) }
    override fun more(title: String, items: List<SetupMore.Item>) = Unit // only the Wi-Fi step has more
    override fun again() = redraw()

    private companion object {
        /** [quiet], [quieter] and [last]. */
        const val QUIET = 3
    }
}
