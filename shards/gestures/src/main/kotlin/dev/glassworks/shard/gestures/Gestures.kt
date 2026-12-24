/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.gestures

import android.content.SharedPreferences
import dev.glassworks.shard.ScreenCorner
import dev.glassworks.shard.SwipeDirection
import dev.glassworks.shard.TouchGesture

/**
 * The gestures the shard offers, by id. An id is the gesture's event type in Home Assistant and its setting's key, so
 * it never changes.
 */
internal object Gestures {
    const val SEQUENCE = "corner_sequence"

    /** The most fingers at once each needs, above one. */
    private val SWIPES = SwipeDirection.entries.map { "two_finger_swipe_" + it.id }
    private const val TWO_HELD = "two_finger_hold"
    private const val THREE_HELD = "three_finger_hold"

    /** Taps in the top-left corner are the panel's own: five there open its settings. */
    private val CORNERS = listOf(ScreenCorner.TOP_RIGHT, ScreenCorner.BOTTOM_LEFT, ScreenCorner.BOTTOM_RIGHT)
        .flatMap { listOf(it.id + "_double_tap", it.id + "_triple_tap", it.id + "_hold") } + (ScreenCorner.TOP_LEFT.id + "_hold")

    /** Every gesture a touchscreen that follows [fingers] fingers can report, in the settings' order, the sequence last. */
    fun offered(fingers: Int): List<String> = buildList {
        if (fingers >= 2) { addAll(SWIPES); add(TWO_HELD) }
        if (fingers >= 3) add(THREE_HELD)
        addAll(CORNERS)
        add(SEQUENCE)
    }

    /** [gesture]'s id; null for one the shard doesn't offer, or corners that aren't [sequence]. */
    fun idOf(gesture: TouchGesture, sequence: List<ScreenCorner>?): String? = when (gesture) {
        is TouchGesture.TwoFingerSwipe -> "two_finger_swipe_" + gesture.direction.id
        is TouchGesture.FingerHold -> when (gesture.fingers) { 2 -> TWO_HELD; 3 -> THREE_HELD; else -> null }
        is TouchGesture.CornerHold -> gesture.corner.id + "_hold"
        is TouchGesture.CornerTaps -> when (gesture.count) { 2 -> gesture.corner.id + "_double_tap"; 3 -> gesture.corner.id + "_triple_tap"; else -> null }
        // The last corners, so a stray tap before the first one doesn't spoil it.
        is TouchGesture.CornerSequence -> SEQUENCE.takeIf { sequence != null && gesture.corners.takeLast(sequence.size) == sequence }
        else -> null
    }
}

internal val Enum<*>.id: String get() = name.lowercase(java.util.Locale.ROOT)

/** What a gesture does on the panel, besides its event. [value] is what's saved. */
internal enum class Does(val value: String) {
    EVENT("event"),
    NEXT("next"),
    PREVIOUS("previous"),
    VIEW("view"),
    ASSIST("assist"),
    AWAKE("awake");

    companion object {
        fun of(value: String?): Does = entries.firstOrNull { it.value == value } ?: EVENT
    }
}

/** The owner's choices, as the settings save them. */
internal class Choices(private val prefs: SharedPreferences) {
    fun does(id: String): Does = Does.of(prefs.getString(id, null))

    /** The view [id] shows, for [Does.VIEW]; "" until the owner says. */
    fun view(id: String): String = Views.path(prefs.getString(viewKey(id), "").orEmpty())

    /** The views to flip through, each once: two ways to write one path would keep a flip from getting past it. */
    fun views(): List<String> = dev.glassworks.shard.Setting.list(prefs, VIEWS).map(Views::path).filter { it.isNotEmpty() }.distinct()

    val sequenceOn: Boolean get() = prefs.getBoolean(SEQUENCE_ON, false)

    /** The corners of the sequence. Each differs from the one before, as the panel reports them: a saved one that doesn't gives way. */
    fun sequence(): List<ScreenCorner> {
        val corners = ArrayList<ScreenCorner>(DEFAULT_SEQUENCE.size)
        for (n in DEFAULT_SEQUENCE.indices) {
            val saved = prefs.getString(cornerKey(n), null)
            val left = cornersAfter(corners.lastOrNull())
            corners += left.firstOrNull { it.id == saved } ?: DEFAULT_SEQUENCE[n].takeIf { it in left } ?: left.first()
        }
        return corners
    }

    /** Saves the sequence as it reads now, so each corner's row shows one it offers. */
    fun settleSequence() {
        val edit = prefs.edit()
        sequence().forEachIndexed { n, corner -> edit.putString(cornerKey(n), corner.id) }
        edit.apply()
    }

    companion object {
        const val VIEWS = "views"
        const val SEQUENCE_ON = "sequence"
        val DEFAULT_SEQUENCE = listOf(ScreenCorner.TOP_LEFT, ScreenCorner.BOTTOM_RIGHT, ScreenCorner.TOP_RIGHT, ScreenCorner.BOTTOM_LEFT)

        fun viewKey(id: String) = "view_$id"
        fun cornerKey(n: Int) = "corner_${n + 1}"
        fun cornersAfter(corner: ScreenCorner?): List<ScreenCorner> = ScreenCorner.entries - setOfNotNull(corner)
    }
}
