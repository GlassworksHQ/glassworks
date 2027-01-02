/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.platform

/**
 * What a denial of Android's for one permission was. It says "denied" for all three, and only
 * `shouldShowRequestPermissionRationale` before and after, and the time it took, tell them apart.
 */
enum class PermissionAnswer {
    /** Somebody said no. */
    NO,

    /**
     * The question was closed without an answer. A newer Android's goes with Back or a tap beside it, and that comes back as a
     * denial too (GrantPermissionsActivity's CANCELED, in Android 12 and 14), with nothing recorded.
     */
    CLOSED,

    /** Android showed no question, as it doesn't after a no for good: asking again changes nothing. */
    NOT_SHOWN;

    companion object {
        /**
         * [before] and [after]: whether Android said that a reason would help, which it only does after the first real no. The
         * second it takes for good and says so no more; where it still does, the question was closed
         * ([PlatformApi.secondNoIsForGood]). On Android 6 to 9 Back is a no to Android as well. Without either, nothing was
         * recorded: closed, or not even shown, and then the answer is there before anybody could have given it, [tookMs].
         */
        fun of(before: Boolean, after: Boolean, tookMs: Long, platform: PlatformApi = Platform): PermissionAnswer = when {
            before -> if (!after || !platform.secondNoIsForGood) NO else CLOSED
            after -> NO
            tookMs < SHOWN_MS -> NOT_SHOWN
            else -> CLOSED
        }

        /** Less than it takes Android to draw its question and somebody to close it. */
        const val SHOWN_MS = 500L
    }
}
