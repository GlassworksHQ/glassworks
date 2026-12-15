/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.assist

import dev.glassworks.pane.CantRun
import dev.glassworks.pane.PaneDefinition
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertEquals
import org.junit.Test

class AssistLauncherTest {
    @Test fun aGrantThatNoLongerBelongsToThePageIsReturnedBeforeRefusal() {
        for (inline in listOf(true, false)) {
            val calls = mutableListOf<String>()
            lateinit var answer: (Boolean) -> Unit
            val release = AssistLauncher.acquireForCamera(
                acquire = { grant ->
                    answer = grant
                    if (inline) grant(true)
                    return@acquireForCamera { calls += "release" }
                },
                valid = { false },
                ready = { calls += "ready $it" },
            )
            if (!inline) answer(true)
            assertEquals(listOf("release", "ready false"), calls)
            release()
            assertEquals(2, calls.size)
        }
    }

    @Test fun aValidGrantStaysWithTheCameraUntilItStops() {
        val calls = mutableListOf<String>()
        val release = AssistLauncher.acquireForCamera(
            acquire = { grant -> grant(true); { calls += "release" } },
            valid = { true },
            ready = { calls += "ready $it" },
        )
        assertEquals(listOf("ready true"), calls)
        release()
        assertEquals(listOf("ready true", "release"), calls)
    }

    @Test fun missingInstanceOnlyAllowsTalkWhenAssistCannotStart() {
        val assist = object : PaneDefinition { override val id = "assist" }
        val other = object : PaneDefinition { override val id = "camera" }
        assertFalse(AssistLauncher.canTalkWithoutPane(listOf(other, assist)))
        assertTrue(AssistLauncher.canTalkWithoutPane(listOf(other)))
        assertTrue(AssistLauncher.canTalkWithoutPane(listOf(CantRun(assist))))
    }
}
