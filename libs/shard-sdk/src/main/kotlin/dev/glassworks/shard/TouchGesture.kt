/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard

/**
 * A deliberate touch gesture someone made on the panel's screen ([ShardEvent.GestureMade]). The panel recognizes it and
 * says which one it was, never where else the screen was touched. It only watches: the dashboard gets every touch too,
 * so what's under the fingers reacts as always.
 *
 * Later SDKs may add kinds: keep an `else` branch in every `when` over them.
 */
public abstract class TouchGesture internal constructor() {
    /**
     * Quick taps in one corner, [count] of them, at least two. Sent once the run of taps is over, a short pause after
     * the last one, so three taps are never two taps first. Never for [ScreenCorner.TOP_LEFT]: taps there open the
     * panel's settings.
     */
    public class CornerTaps(
        /** Which corner. */
        public val corner: ScreenCorner,
        /** How many taps, 2 or more. */
        public val count: Int,
    ) : TouchGesture() {
        /** A short description, for logs. */
        override fun toString(): String = "CornerTaps($corner, $count)"
    }

    /** One finger pressed and held in a corner for about a second. Sent while it's still down. */
    public class CornerHold(
        /** Which corner. */
        public val corner: ScreenCorner,
    ) : TouchGesture() {
        /** A short description, for logs. */
        override fun toString(): String = "CornerHold($corner)"
    }

    /**
     * Different corners tapped one after another. Sent at each tap from the second on, with the corners so far, oldest
     * first, at most the last eight: compare the last ones with the order you wait for. A tap in the same corner as the
     * one before, a touch anywhere else or a pause of over a second starts again.
     */
    public class CornerSequence(
        /** The corners, oldest first; each differs from the one before it. */
        public val corners: List<ScreenCorner>,
    ) : TouchGesture() {
        /** A short description, for logs. */
        override fun toString(): String = "CornerSequence($corners)"
    }

    /** Two or three fingers put down together, anywhere, and held still for about a second. Sent while they're down. */
    public class FingerHold(
        /** How many fingers, 2 or 3. */
        public val fingers: Int,
    ) : TouchGesture() {
        /** A short description, for logs. */
        override fun toString(): String = "FingerHold($fingers)"
    }

    /** Two fingers swiped quickly the same way, side by side: not a pinch, a turn or a slow drag. */
    public class TwoFingerSwipe(
        /** Which way the fingers went. */
        public val direction: SwipeDirection,
    ) : TouchGesture() {
        /** A short description, for logs. */
        override fun toString(): String = "TwoFingerSwipe($direction)"
    }
}

/** A corner of the panel's screen, as the person sees it ([TouchGesture]). The same in every language. */
public enum class ScreenCorner {
    /** Top left. Five taps here open the panel's settings, so it has no [TouchGesture.CornerTaps]. */
    TOP_LEFT,

    /** Top right. */
    TOP_RIGHT,

    /** Bottom left. */
    BOTTOM_LEFT,

    /** Bottom right. */
    BOTTOM_RIGHT,
}

/** Which way fingers moved ([TouchGesture.TwoFingerSwipe]). */
public enum class SwipeDirection {
    /** To the left. */
    LEFT,

    /** To the right. */
    RIGHT,

    /** Up. */
    UP,

    /** Down. */
    DOWN,
}
