package dev.glassworks.setup

import android.graphics.Rect
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.ScrollView
import android.widget.TextView
import dev.glassworks.ui.ChoiceTile
import dev.glassworks.ui.Mockup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue

/** What someone in front of the setup screen sees and taps, for its tests. */
internal object SetupEyes {
    fun views(v: View): Sequence<View> = sequence {
        yield(v)
        if (v is ViewGroup) for (i in 0 until v.childCount) yieldAll(views(v.getChildAt(i)))
    }

    fun shown(s: View) = views(s).filterIsInstance<TextView>().filter { it.isShown && it.text.isNotBlank() }
    fun texts(s: View) = shown(s).map { it.text.toString() }.toList()
    fun sees(s: View, text: String) = text in texts(s)

    /** What a finger on [text] presses: it, or the row or tile it's in. Back has no text: its description is. */
    fun button(s: View, text: String): View {
        val at = shown(s).filter { it.text.toString() == text }.firstOrNull { t -> up(t).any { it.isClickable && it !== s } }
            ?: views(s).first { it.isShown && it.isClickable && it.contentDescription == text }
        return up(at).first { it.isClickable }
    }

    fun can(s: View, text: String) = shown(s).filter { it.text.toString() == text }.any { t -> up(t).any { it.isClickable && it !== s } }

    fun tap(s: View, text: String) {
        assertTrue("\"$text\" takes a tap: ${texts(s)}", button(s, text).performClick())
        Mockup.idle()
    }

    fun up(v: View) = generateSequence(v) { it.parent as? View }
    fun tile(s: View, name: String): ChoiceTile = up(Mockup.label(s, name)).filterIsInstance<ChoiceTile>().first()
    fun tiles(s: View) = views(s).filterIsInstance<ChoiceTile>().filter { it.isShown }.toList()

    /** Where [v] is on the setup screen [s], as far as its scroll shows it. The test's window is smaller than the screen. */
    fun seen(s: View, v: View): Rect {
        fun box(x: View) = box(s, x)
        val r = box(v)
        for (p in up(v).drop(1).takeWhile { it !== s }.filterIsInstance<ScrollView>()) if (!r.intersect(box(p))) return Rect()
        return if (r.intersect(0, 0, s.width, s.height)) r else Rect()
    }

    fun whole(s: View, v: View) = seen(s, v) == box(s, v)

    /** Where [v] is on [s]: the words are a little larger or smaller on some screens ([SetupWords.size]). */
    fun box(s: View, v: View): Rect {
        val at = IntArray(2).also(v::getLocationInWindow)
        val o = IntArray(2).also(s::getLocationInWindow)
        val k = size(v)
        return Rect(at[0] - o[0], at[1] - o[1], at[0] - o[0] + Math.round(v.width * k), at[1] - o[1] + Math.round(v.height * k))
    }

    /** Setup's own views aren't this module's to see. */
    private fun named(v: View, name: String) = v.javaClass.simpleName == name

    /** The one white button. */
    fun go(s: View): TextView? = shown(s).firstOrNull { named(it, "SetupGo") }

    fun size(v: View) = up(v).fold(1f) { k, x -> k * x.scaleX }

    fun stage(s: View): SetupStage = views(s).filterIsInstance<SetupStage>().single()

    /** The code the stack holds up to be scanned; none while a phone has it. */
    fun code(s: View): SetupStage.Held.Code? = stage(s).takeIf { it.isShown }?.let { it.holding as? SetupStage.Held.Code }?.takeIf { !it.opened }

    /** Where that is, or the phone, or the dashboard. */
    fun held(s: View): Rect? = stage(s).heldAt?.let { r -> Rect().also(r::roundOut) }

    /** Every step scrolls in the one scroll there is, over its buttons. */
    fun scroll(s: View): ScrollView = views(s).filterIsInstance<ScrollView>().first { it.isShown }

    /** No words are under the back arrow, or in a finger's way to it. */
    fun arrowIsClear(at: String, s: View) {
        val arrow = views(s).firstOrNull { it.isShown && it.contentDescription == dev.glassworks.i18n.Catalog("onboarding")("onboarding.back") }?.let { box(s, it) } ?: return
        for (t in shown(s)) {
            val b = seen(s, t).apply { if (!isEmpty) left += (t.totalPaddingLeft * size(t)).toInt() }
            assertTrue("$at: '${t.text}' ($b) is on the back arrow ($arrow)", b.isEmpty || !Rect.intersects(b, arrow))
        }
    }

    /**
     * Nothing on screen is cut: every text has room for its lines and stays inside [w]; what's over the buttons is on the
     * screen, or in reach of its scroll; and no two things to tap lie over each other.
     */
    fun assertWhole(at: String, s: View, w: Int, h: Int) {
        fun box(v: View) = box(s, v)
        held(s)?.takeIf { views(s).none { v -> v.isShown && named(v, "SetupMore") } }?.let { r ->
            assertTrue("$at: what the stack holds is off the screen ($r)", r.left >= 0 && r.top >= 0 && r.right <= w && r.bottom <= h)
            for (t in shown(s)) seen(s, t).let { b -> assertTrue("$at: what the stack holds ($r) is over '${t.text}' ($b)", b.isEmpty || !Rect.intersects(b, r)) }
        }
        arrowIsClear(at, s)
        for (t in shown(s)) {
            if (t.layoutParams.height == 0) continue // gave its place to the rest ([SetupColumn.spare])
            val r = box(t)
            val need = (t.layout?.height ?: 0) + t.totalPaddingTop + t.totalPaddingBottom
            assertTrue("$at: '${t.text}' is squeezed (${t.height} < $need)", t.height + 1 >= need)
            assertTrue("$at: '${t.text}' is past the sides ($r of $w)", r.left >= 0 && r.right <= w)
            val scroll = up(t).drop(1).filterIsInstance<ScrollView>().firstOrNull()
            if (scroll != null) {
                val inside = Rect().also { t.getDrawingRect(it); scroll.offsetDescendantRectToMyCoords(t, it) }
                assertTrue("$at: '${t.text}' is past the scroll's end", inside.top >= -1 && inside.bottom <= scroll.getChildAt(0).height + 1)
            } else assertTrue("$at: '${t.text}' is off the screen ($r of $h)", r.top >= 0 && r.bottom <= h)
            val lines = t.layout ?: continue
            if (t !is EditText) for (i in 0 until lines.lineCount) assertEquals("$at: '${t.text}' ends in …", 0, lines.getEllipsisCount(i))
            val word = t.text.toString().split(Regex("\\s+")).maxOf { t.paint.measureText(it) }
            assertTrue("$at: '${t.text}' breaks inside a word", t is EditText || word <= t.width - t.totalPaddingLeft - t.totalPaddingRight + 1 || Regex("[a-z]:[/0-9]|[a-z]\\.local\\b").containsMatchIn(t.text)) // an address
        }
        // Under the card behind "More" nothing takes a tap, and beside it a tap closes it.
        val over = views(s).firstOrNull { it.isShown && named(it, "SetupMore") }
        val taps = views(over ?: s).filter { it !== s && it !== over && it.isShown && it.isClickable }.toList()
        for ((i, a) in taps.withIndex()) for (b in taps.drop(i + 1)) {
            if (up(a).any { it === b } || up(b).any { it === a }) continue
            val ra = seen(s, a); val rb = seen(s, b)
            assertTrue("$at: two things to tap overlap, $ra and $rb", ra.isEmpty || rb.isEmpty || !Rect.intersects(ra, rb))
        }
    }
}
