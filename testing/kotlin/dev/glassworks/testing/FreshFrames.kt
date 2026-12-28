/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.testing

import android.view.animation.AnimationUtils
import org.junit.rules.ExternalResource
import org.robolectric.shadows.ShadowChoreographer

/**
 * Android remembers the last time it gave an animation, and never gives an earlier one. Robolectric sets the clock back for
 * every test and leaves that as it is: after a test that ran for 11 seconds, the next one's animations get second 11 at every
 * frame, stand still and never end. On a panel the clock doesn't go back. Frames that a test held back run again too.
 */
class FreshFrames : ExternalResource() {
    public override fun before() = forget()
    public override fun after() { forget(); ShadowChoreographer.setPaused(false) }

    private fun forget() {
        if (android.os.Build.VERSION.SDK_INT < 24) return
        (AnimationUtils::class.java.getDeclaredField("sAnimationState").apply { isAccessible = true }.get(null) as ThreadLocal<*>).remove()
    }
}
