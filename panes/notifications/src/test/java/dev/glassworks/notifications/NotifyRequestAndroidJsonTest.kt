/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.notifications

import android.app.Application
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Android's `org.json.JSONObject.optString(key, "")` returns the literal string `"null"` for JSON `null`
 * (unlike the pure-JVM `org.json` on the plain unit-test classpath). Home Assistant templates using
 * `| to_json` emit `null` for unset optional fields; [NotifyRequest] must treat them as absent on Android.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class NotifyRequestAndroidJsonTest {
    private val ha = "http://homeassistant.local:8123"

    private fun post(data: String) =
        (NotifyRequest.parse("Someone is at the door", "Doorbell", data, ha) as NotifyCommand.Post).notification

    @Test
    fun jsonNullOptionalFieldsFallBackToDefaultsOnAndroid() {
        val n = post(
            """{"tag":null,"priority":null,"sound":null,"image":null,"url":null,"size":null,"timeout":null,"actions":null,"sticky":null}""",
        )
        assertNull(n.tag)
        assertEquals(Priority.NORMAL, n.priority)
        assertEquals(Sound.CHIME, n.sound)
        assertNull(n.image)
        assertNull(n.url)
        assertEquals(ViewSize.FULL, n.size)
        assertNull(n.timeoutS)
        assertTrue(n.actions.isEmpty())
    }

    @Test
    fun jsonNullPushInterruptionLevelFallsBackToNormalOnAndroid() {
        val n = post("""{"priority":null,"push":{"interruption-level":null}}""")
        assertEquals(Priority.NORMAL, n.priority)
        assertEquals(Sound.CHIME, n.sound)
    }

    @Test
    fun jsonNullActionIdOrTitleIsRejectedOnAndroid() {
        for (bad in listOf(
            """{"actions":[{"action":null,"title":"Open"}]}""",
            """{"actions":[{"action":"open","title":null}]}""",
            """{"actions":[{"action":null,"title":null}]}""",
        )) {
            val e = assertThrows(IllegalArgumentException::class.java) { post(bad) }
            assertTrue(e.message.orEmpty(), e.message.orEmpty().contains("action and a title"))
        }
    }
}
