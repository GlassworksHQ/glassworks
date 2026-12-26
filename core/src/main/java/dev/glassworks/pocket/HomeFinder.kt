/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.pocket

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.text.TextUtils
import android.view.FocusFinder
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.LinearLayout
import android.widget.LinearLayout.LayoutParams.MATCH_PARENT
import android.widget.LinearLayout.LayoutParams.WRAP_CONTENT
import android.widget.ScrollView
import dev.glassworks.i18n.Catalog
import dev.glassworks.platform.PaneTitle
import dev.glassworks.ui.Glass
import dev.glassworks.ui.Inter
import dev.glassworks.ui.OverlayLook

private val T = Catalog("pocket")

/** What each of [this] is called on screen, by id: its title, numbered where another one has the same title and address. */
internal fun List<Home>.names(): Map<String, String> = groupBy { it.title to it.host }.values
    .flatMap { same -> same.mapIndexed { i, h -> h.id to if (i == 0) h.title else "${h.title} (${i + 1})" } }.toMap()

/** TalkBack says that it's a button. */
internal fun View.saysButton() {
    accessibilityDelegate = object : View.AccessibilityDelegate() {
        override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
            super.onInitializeAccessibilityNodeInfo(host, info)
            info.className = "android.widget.Button"
        }
    }
}

/**
 * Where to go when the page can't say it, over the whole screen: to another home, or on to a new one, which Pocket's setup
 * adds ([dev.glassworks.pocket.setup.PocketSetupActivity]).
 */
@SuppressLint("ViewConstructor")
internal class HomeFinder(context: Context, look: OverlayLook, val why: Why, private val open: Home?, private val homes: List<Home>, private val addresses: Boolean = false, private val actions: Actions) : LinearLayout(context) {
    enum class Why {
        /** The open home can't be reached. */
        OTHERS,
        /** Back from the open home's login page. */
        LOGIN,
        /**
         * Whoever answers at the open home's address refused its sign-in (`HaAuth.homeRefused`). Only a person can tell
         * another house from a sign-in that's over.
         */
        REFUSED,
    }

    interface Actions {
        /** To a new home. */
        fun add()
        /** To the open home's addresses: it can't be reached as things are ([addresses]). */
        fun addresses()
        fun open(id: String)
        /** This is the house whose sign-in was refused: that sign-in is over. */
        fun signInAgain()
        /** Back to what's behind it. */
        fun close()
        /** The sign at the top, which does what Android's Back does. */
        fun back()
    }

    private val ui = Glass(context, look.colors)
    private val c = ui.colors
    private fun px(v: Int) = ui.px(v.toFloat())
    private val body = LinearLayout(context).apply { orientation = VERTICAL; setPadding(px(20), px(8), px(20), px(24)) }
    private val names = homes.names()
    private val others = homes.filter { it.id != open?.id }

    /** The screens someone came through, the one that shows last. */
    private val steps = ArrayDeque<() -> Unit>()

    /** It shows the question, and nobody has gone on from it. */
    val asking get() = why == Why.REFUSED && steps.size == 1

    init {
        orientation = VERTICAL
        setBackgroundColor(c.bg)
        addView(PocketSettings.Sign(context, PocketSettings.Sign.BACK, c.tx).apply {
            contentDescription = T("pocket.homes.close")
            isFocusable = true
            isClickable = true
            saysButton()
            setOnClickListener { actions.back() }
        }, LayoutParams(px(48), px(48)).apply { setMargins(px(6), px(6), 0, 0) })
        addView(ScrollView(context).apply { isVerticalScrollBarEnabled = false; isFocusable = false; addView(body) }, LayoutParams(MATCH_PARENT, 0, 1f))
        go(if (why == Why.REFUSED && open != null) { { ask(open) } } else ::list)
    }

    /** One screen back. False on the first one. */
    fun back(): Boolean {
        if (steps.size < 2) return false
        steps.removeLast()
        show()
        return true
    }

    private fun go(step: () -> Unit) { steps += step; show() }

    private fun show() {
        body.removeAllViews()
        steps.last()()
        if (isAttachedToWindow) arrive()
    }

    /** TalkBack starts at the title, and a keyboard at the first thing to pick. */
    private fun arrive() = post {
        if (!isAttachedToWindow) return@post
        if (!isInTouchMode) body.requestFocus()
        body.getChildAt(0)?.performAccessibilityAction(AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        arrive()
    }

    /** Nothing under it gets a touch. Not clickable: that would make it a stop for the keyboard and TalkBack, with no name. */
    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent) = true

    override fun focusSearch(focused: View?, direction: Int): View? = FocusFinder.getInstance().findNextFocus(this, focused, direction) ?: focused

    private fun title(words: String) {
        PaneTitle.set(this, words)
        body.addView(ui.heading(28f).apply { text = words; PaneTitle.heading(this) }, LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = px(20) })
    }

    private fun says(words: String) = body.addView(ui.text(15f, c.mu).apply { text = words; setLineSpacing(px(3).toFloat(), 1f) },
        LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = px(20) })

    private fun home(h: Home) = body.addView(row(names.getValue(h.id), h.host) { actions.open(h.id) })
    private fun more(words: String = T("pocket.homes.add")) = body.addView(row(words, "") { actions.add() })

    /** The other homes and a new one. From its login page, the open one too: back to that page. */
    private fun list() {
        title(T("pocket.homes.others"))
        if (why == Why.LOGIN && open != null) body.addView(row(names.getValue(open.id), T("pocket.homes.signIn")) { actions.close() })
        others.forEach(::home)
        if (addresses && open != null) body.addView(row(T("pocket.addresses.title"), names.getValue(open.id)) { actions.addresses() })
        more()
    }

    /**
     * Which house is this? The answer can be any home at a plain `http` address: it may be known by another address than the
     * one that answered. One over `https` is reached from anywhere, and says nothing of where someone is.
     */
    private fun ask(refused: Home) {
        val here = others.filter { it.base?.startsWith("http://") == true }
        val name = names.getValue(refused.id)
        title(if (here.isEmpty()) T("pocket.homes.here", "home" to name) else T("pocket.homes.which"))
        says(if (here.isEmpty()) T("pocket.homes.here.body") else T("pocket.homes.which.body", "home" to name))
        here.forEach(::home)
        body.addView(row(name, T("pocket.homes.signInAgain")) { actions.signInAgain() })
        if (here.isEmpty() && others.isNotEmpty()) body.addView(row(T("pocket.homes.others"), "") { go(::list) })
        more(if (here.isEmpty()) T("pocket.homes.add") else T("pocket.homes.none"))
    }

    private fun row(words: String, under: String, act: () -> Unit) = LinearLayout(context).apply {
        orientation = VERTICAL
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = px(60)
        setPadding(px(16), px(10), px(16), px(10))
        fun line(sp: Float, text: String, ink: Int) = ui.text(sp, ink).apply { this.text = text; setSingleLine(); ellipsize = TextUtils.TruncateAt.END }
        addView(line(16f, words, c.tx))
        if (under.isNotEmpty() && under != words) addView(line(12.5f, under, c.mu), LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = px(3) })
        isFocusable = true
        background = android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(OverlayLook.withAlpha(c.tx, 0.12f)), ui.surface(16f), ui.surface(16f, Color.WHITE, Color.TRANSPARENT))
        saysButton()
        setOnClickListener { act() }
        layoutParams = LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = px(10) }
    }
}
