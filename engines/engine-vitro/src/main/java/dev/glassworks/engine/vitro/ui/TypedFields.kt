/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.annotation.SuppressLint
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import dev.glassworks.engine.TypingField
import dev.glassworks.engine.vitro.R
import dev.glassworks.engine.vitro.cards.IslandCard
import dev.glassworks.engine.vitro.model.CardConfig

/** Somebody typed in the focused field in the last [ms]. A field can keep the focus for days with nobody there. */
internal fun VitroView.typedWithin(ms: Long): Boolean {
    val at = (findFocus() as? TypingField)?.typedAt ?: return false
    return at > 0 && SystemClock.uptimeMillis() - at < ms
}

/** A view in a card with a field somebody types in: what's in it goes over to the same card built again ([TypedFields]). */
internal interface TypedField {
    /** Which of its card's fields it is: its entity, say. */
    val typedName: String

    /** What was typed and hasn't been sent, and where the cursor is; null with neither text nor focus. */
    fun typed(): Typed?

    /**
     * Its text goes to another field: the focus it's about to lose is nobody leaving it, so it sends nothing for that.
     * Only for [TypedFields.note], right before the field is dropped: one that stays would miss its next real leaving.
     */
    fun handOver() = Unit

    /** Shows [typed] as if it had been typed here. It sends nothing. */
    fun putBack(typed: Typed)
}

/**
 * What somebody typed in a field: [texts], one for each of its inputs and then what else it holds (a time's half of the
 * day), or null when nothing in it is unsent; which input has the focus ([focused], or -1); and its selection, and when somebody last typed [at] it. A [secret] is a code. No data class: a `toString` would tell the text.
 */
class Typed(val texts: List<String>?, val secret: Boolean = false, val focused: Int = -1, private val from: Int = 0, private val to: Int = 0, private val at: Long = 0L) {
    /** Into [inputs], each text by [set], then the focus and the cursor. */
    fun putIn(inputs: List<EditText>, set: (EditText, String) -> Unit) {
        texts?.takeIf { it.size >= inputs.size }?.let { all -> inputs.zip(all).forEach { (input, text) -> set(input, text) } }
        val input = inputs.getOrNull(focused) ?: return
        if (!input.requestFocus()) return
        val end = input.length()
        input.setSelection(from.coerceIn(0, end), to.coerceIn(0, end))
        (input as? TypingField)?.typedAt = at
    }

    /** The same but for its [texts]. */
    fun with(texts: List<String>?) = Typed(texts, secret, focused, from, to, at)

    /** Without the focus: its keyboard has closed by now. */
    fun textOnly(): Typed? = if (secret || texts == null) null else Typed(texts)

    companion object {
        /**
         * What [inputs] hold, [unsent] or only with the cursor in one. A word the keyboard is still composing (a Japanese
         * reading, a swiped word) can't go on in another field: it stays as it reads now, with the cursor after it.
         */
        fun of(inputs: List<EditText>, unsent: Boolean, secret: Boolean = false): Typed? {
            val focused = inputs.indexOfFirst { it.isFocused }
            if (!unsent && focused < 0) return null
            val input = inputs.getOrNull(focused)
            val composed = input?.text?.let(BaseInputConnection::getComposingSpanEnd) ?: -1
            return Typed(
                if (unsent) inputs.map { it.text.toString() } else null, secret, focused,
                from = if (composed >= 0) composed else input?.selectionStart ?: 0,
                to = if (composed >= 0) composed else input?.selectionEnd ?: 0,
                at = (input as? TypingField)?.typedAt ?: 0L,
            )
        }
    }
}

/**
 * Holds the on-screen keyboard open between a field that goes and the one that takes its place: Android closes it when
 * the field it serves leaves the page. To the keyboard this is a field of the [same] kind, so its keys stay as they are;
 * what it's given goes nowhere.
 */
@SuppressLint("ViewConstructor")
private class KeyboardHold(same: EditText) : View(same.context) {
    private val kind = EditorInfo().also(same::onCreateInputConnection)

    init {
        isFocusable = true
        isFocusableInTouchMode = true
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    override fun onCheckIsTextEditor() = true

    override fun onCreateInputConnection(info: EditorInfo): InputConnection {
        info.inputType = kind.inputType
        info.imeOptions = kind.imeOptions
        return BaseInputConnection(this, false)
    }
}

/**
 * Android serves the view in focus only a message later. A field that goes before that takes the keyboard along, whatever
 * has the focus by then, so it's told at once: `isActive` looks at the focus before it answers.
 */
private fun View.takesKeyboard() {
    context.getSystemService(InputMethodManager::class.java)?.isActive(this)
}

/** The same card of the dashboard, maybe built from another answer to an `@media` in it. */
private infix fun CardConfig.isAgain(other: CardConfig) = source === other.source

/**
 * Home Assistant's page keeps a card's elements, and what's typed in them, as states, the theme or the width change.
 * Vitro builds the view on screen again for some of those: what was typed goes over to the new cards (#4061), with the
 * cursor and the focus. The keyboard stays open: [KeyboardHold] has the focus until the new field takes it.
 *
 * A text goes to the same card's same field: the card of the same map in the dashboard (an `@media` in it gives it another
 * config for each answer, [ViewMedia]), or, in a dashboard read again, the only one with an equal one. A card that's gone or
 * changed takes its text along. So does another dashboard, server or sign-in ([ViewCache.forgetViewState]). A code goes over within one turn of the main thread or not at all.
 * A pop-up is made again on its own, in one go, once its view is whole ([across]). Main thread.
 */
internal class TypedFields(private val owner: VitroView) {
    private class Found(val card: CardConfig, val name: String, val field: TypedField) {
        val json by lazy(LazyThreadSafetyMode.NONE) { card.source.toString() }
        fun equal(other: Found) = name == other.name && json == other.json
        fun same(other: Found) = name == other.name && card isAgain other.card
    }

    /** [only]: its view was whole, and no other field in it was like it. */
    private class Kept(val at: Found, val only: Boolean, val typed: Typed)

    private var kept = emptyList<Kept>()
    private var view: String? = null

    /** The key of the view on screen ([ViewCache.viewKey]): a new dashboard is set before the old one's views go. */
    private var current: String? = null

    /** All of the view on screen is built. */
    private var whole = false

    private var hold: KeyboardHold? = null

    private val turnOver = Runnable { letGo(); kept = kept.mapNotNull { k -> k.typed.textOnly()?.let { Kept(k.at, k.only, it) } } }

    /** A field with the focus waits for its card. */
    private val waiting: Boolean get() = kept.any { it.typed.focused >= 0 }

    /** View [index] is the one on screen from now on: all of it once it's [finished]. */
    fun shown(index: Int) {
        whole = false
        current = keyOf(index)
        owner.viewCache.textsGo = false
    }

    /** All of view [index] is there, from the cache or just [built]: what's left goes back, or goes. */
    fun finished(index: Int, built: Boolean) {
        whole = true
        if (!built) return
        // A theme change keeps the texts of every view, this one's too: a text that's back here, and maybe sent since, isn't
        // put back a second time.
        if (view != null && keyOf(index) == view) owner.viewCache.droppedDrafts.remove(view)
        putBack(index, all = true)
        forget()
    }

    /** The view on screen goes, to be built again: what's typed in it waits for that. */
    fun note() {
        if (owner.viewCache.textsGo) return forget()
        val found = fieldsIn(owner.currentViewIndex)
        val noted = found.mapNotNull { f -> f.field.typed()?.let { Kept(f, only = whole && found.count(f::equal) == 1, typed = it) } }
        noted.forEach { if (it.typed.focused >= 0) it.at.field.handOver() }
        // A build cut short by the next one: what it hadn't come to yet still waits.
        kept = noted + if (view == current) kept.filter { k -> found.none(k.at::same) } else emptyList()
        view = current
        if (hold == null) (owner.findFocus() as? EditText)?.takeIf { waiting }?.let { field ->
            hold = KeyboardHold(field).also { owner.addView(it, 1, 1); if (it.requestFocus()) it.takesKeyboard() }
        }
        owner.mainHandler.removeCallbacks(turnOver)
        if (kept.isNotEmpty()) owner.mainHandler.post(turnOver)
    }

    /** Puts back what view [index] has the cards for by now; with [all] of them there, the rest goes. */
    fun putBack(index: Int, all: Boolean = false) {
        if (kept.isEmpty()) return
        if (keyOf(index) != view) return forget()
        val found = fieldsIn(index)
        val rest = kept.filter { k ->
            val to = found.firstOrNull(k.at::same)
                ?: if (all && k.only) found.filter(k.at::equal).singleOrNull() else null
            to?.field?.putBack(k.typed)
            to == null
        }
        if (all) return forget()
        kept = rest
        if (!waiting) letGo()
    }

    /** [old]'s cards are built again at once, by [make]: what's typed in them goes over to the ones it gives. */
    fun across(old: View, make: () -> View?) {
        val from = fieldsIn(old)
        val typed = from.mapNotNull { f -> f.field.typed()?.let { Kept(f, only = from.count(f::equal) == 1, typed = it) } }
        val focused = typed.filter { it.typed.focused >= 0 }
        focused.forEach { it.at.field.handOver() }
        val keyboard = if (focused.isEmpty()) null else (owner.findFocus() as? EditText)?.let(::KeyboardHold)
        keyboard?.let { owner.addView(it, 1, 1); if (it.requestFocus()) it.takesKeyboard() }
        try {
            val to = fieldsIn(make())
            for (k in typed) (to.firstOrNull(k.at::same) ?: if (k.only) to.filter(k.at::equal).singleOrNull() else null)?.field?.putBack(k.typed)
        } finally {
            if (keyboard != null) {
                owner.findFocus()?.takeIf { it !== keyboard }?.takesKeyboard()
                owner.removeView(keyboard)
            }
        }
    }

    /** Whether a card still to come is, or has in it, the one the focus waits for: a dashboard read again has none. */
    fun awaits(cards: List<CardConfig>): Boolean {
        val card = kept.firstOrNull { it.typed.focused >= 0 }?.at?.card ?: return false
        fun has(c: CardConfig): Boolean = c isAgain card || c.childCards.any(::has)
        return cards.any(::has)
    }

    /** Whether [made], a card just built, is the one the focus waits for. */
    fun isAwaited(made: View): Boolean {
        val found = fieldsIn(made)
        return kept.any { k -> k.typed.focused >= 0 && found.any(k.at::same) }
    }

    fun forget() {
        kept = emptyList()
        view = null
        owner.mainHandler.removeCallbacks(turnOver)
        letGo()
    }

    private fun letGo() {
        val old = hold ?: return
        hold = null
        owner.findFocus()?.takeIf { it !== old }?.takesKeyboard()
        owner.removeView(old)
    }

    private fun keyOf(index: Int): String? = owner.dashboard?.views?.getOrNull(index)?.let(owner.viewCache::viewKey)

    /** In view [index]: its cards and the pinned ones. */
    private fun fieldsIn(index: Int): List<Found> = fieldsIn(owner.viewCache[index]) + fieldsIn(owner.viewCache.overlayFrames[index])

    private fun fieldsIn(root: View?): List<Found> {
        val found = ArrayList<Found>()
        val names = HashMap<Pair<CardConfig, String>, Int>()
        fun look(v: View, within: CardConfig?) {
            if (v is IslandCard) return
            val card = v.getTag(R.id.vitro_card_config) as? CardConfig ?: within
            if (v is TypedField && card != null) {
                val nth = names[card to v.typedName] ?: 0
                names[card to v.typedName] = nth + 1
                found += Found(card, "$nth ${v.typedName}", v)
            }
            if (v is ViewGroup) for (i in 0 until v.childCount) look(v.getChildAt(i), card)
        }
        root?.let { look(it, null) }
        return found
    }
}
