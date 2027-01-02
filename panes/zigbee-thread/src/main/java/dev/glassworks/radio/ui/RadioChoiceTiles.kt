/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.radio.ui

import android.content.Context
import android.graphics.Rect
import android.view.Gravity
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.LinearLayout
import dev.glassworks.radio.RadioMode
import dev.glassworks.radio.radioText
import dev.glassworks.radio.ui.RadioAnswers.Choice
import dev.glassworks.radio.ui.RadioAnswers.Offer
import dev.glassworks.radio.ui.RadioAnswers.Pick
import dev.glassworks.ui.ChoiceTile
import dev.glassworks.ui.LineIcon

/**
 * "Got smart lights or sensors?" on the panel's setup (#1878): a tile for each of the [RadioAnswers] there are. The one
 * that's picked is lit, and has Zigbee or Thread in it ([RadioTechChoice]). [onPick] hears every tap. Main thread.
 */
class RadioChoiceTiles(context: Context, private val onPick: () -> Unit) : LinearLayout(context) {
    private val gap = (8 * resources.displayMetrics.density).toInt()
    private val tiles = Choice.entries.associateWith(::tile)
    private val techs = RadioTechChoice(context) { tech -> take(Pick(pick.choice, tech)) }
    private var offers = emptyList<Offer>()
    private var now = RadioMode.OFF

    var pick = Pick()
        private set

    init { orientation = VERTICAL }

    /** What there is to choose, what's picked of it, and what the radio does [now]. */
    fun show(offers: List<Offer>, pick: Pick, now: RadioMode) {
        if (this.offers.map { it.choice } != offers.map { it.choice }) {
            removeAllViews()
            offers.forEachIndexed { i, o -> addView(tiles.getValue(o.choice), LayoutParams(-1, -2).apply { if (i > 0) topMargin = gap }) }
        }
        this.offers = offers
        this.now = now
        this.pick = pick
        rebind()
    }

    private fun tile(c: Choice) = ChoiceTile(context, icon(c), wide = true, ChoiceTile.Role.ONE_OF).apply {
        room(tight = true)
        // A tap on the one that's picked doesn't undo what was picked in it, but counts as one: it's an answer after a failure.
        onTap = { take(if (pick.choice == c) pick else RadioAnswers.choose(c, offers, now)) }
        accessibilityDelegate = object : View.AccessibilityDelegate() {
            override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                super.onInitializeAccessibilityNodeInfo(host, info)
                place(c, info)
            }
        }
    }

    private fun icon(c: Choice) = when (c) {
        Choice.JOIN -> LineIcon.THREAD
        Choice.CONNECT -> LineIcon.PLUS
        Choice.OFF -> LineIcon.CLOCK
    }

    private fun words(c: Choice): Pair<String, String> = when (c) {
        Choice.JOIN -> radioText("radio.setup.join") to radioText("radio.setup.join.detail")
        Choice.CONNECT -> radioText("radio.setup.new") to radioText("radio.setup.new.detail")
        Choice.OFF -> radioText("radio.setup.off") to radioText("radio.setup.off.detail")
    }

    private fun take(p: Pick) {
        if (!isEnabled) return
        pick = p
        rebind()
        brings = true
        requestLayout()
        onPick()
    }

    /** What opens under a tap may end below the edge of a small screen: the next layout scrolls it into sight. */
    private var brings = false

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        if (!brings) return
        brings = false
        val tile = tiles[pick.choice] ?: return
        // Once the scroll around it is laid out too, and at once: nothing moves for it.
        post { tile.requestRectangleOnScreen(Rect(0, 0, tile.width, tile.height), true) }
    }

    override fun setEnabled(enabled: Boolean) {
        super.setEnabled(enabled)
        tiles.values.forEach { it.isEnabled = enabled }
        techs.isEnabled = enabled
    }

    /** In the panel's language now. */
    private fun rebind() {
        // First out of the tile it was in: a view has one place.
        for (c in tiles.keys) if (c != pick.choice || c == Choice.OFF) under(c, null)
        offers.firstOrNull { it.choice == pick.choice && it.techs.isNotEmpty() }?.let { o ->
            techs.show(o, pick.tech)
            under(o.choice, techs)
        }
        for ((c, t) in tiles) {
            val both = offers.any { it.choice == c && it.techs.size > 1 }
            t.also = if (c != pick.choice || c == Choice.OFF) null else listOfNotNull(pick.tech?.takeIf { both }?.let(RadioTechChoice::name), techs.says).joinToString(", ")
            val (name, line) = words(c)
            t.say(name, line)
            (c == pick.choice).let { if (t.on != it) t.on = it }
        }
    }

    /** The tiles with something under their line. */
    private val open = HashSet<Choice>()

    /** The icon stays by the name when there's something under it. Set only on a change: each one lays everything out. */
    private fun under(c: Choice, v: View?) = tiles.getValue(c).run {
        under(v, -3f) // into the room for the tails of the line over it: Zigbee and Thread look smaller than they are
        if (if (v == null) open.remove(c) else open.add(c)) gravity = if (v == null) Gravity.CENTER_VERTICAL else Gravity.TOP
    }

    /** One of a group. */
    @Suppress("DEPRECATION") // the replacement is Android 11's
    private fun place(c: Choice, info: AccessibilityNodeInfo) {
        info.setCollectionItemInfo(AccessibilityNodeInfo.CollectionItemInfo.obtain(offers.indexOfFirst { it.choice == c }.coerceAtLeast(0), 1, 0, 1, false, c == pick.choice))
    }

    @Suppress("DEPRECATION") // the replacement is Android 11's
    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.className = "android.widget.RadioGroup"
        info.setCollectionInfo(AccessibilityNodeInfo.CollectionInfo.obtain(offers.size, 1, false, AccessibilityNodeInfo.CollectionInfo.SELECTION_MODE_SINGLE))
    }
}
