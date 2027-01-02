/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.update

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
 * Android's `org.json.JSONObject.optString` returns literal `"null"` for JSON `null` values
 * (unlike the pure-JVM `org.json` used by plain JUnit tests). [Releases.parse] must never turn
 * null GitHub Release fields into `"null"` strings or phantom assets on a real panel.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ReleasesAndroidJsonTest {

    @Test
    fun jsonNullReleaseMetadataNeverBecomesLiteralNullOnAndroid() {
        val raw = """{
            "tag_name": "aqara-s1-plus-v1.3.0",
            "name": null,
            "body": null,
            "html_url": null,
            "draft": false,
            "prerelease": false,
            "assets": [
                {"name": null, "browser_download_url": "https://github.com/GlassworksHQ/glassworks/releases/download/aqara-s1-plus-v1.3.0/x.apk", "size": 100},
                {"name": "s1-kiosk-1.3.0.apk", "browser_download_url": null, "size": 100},
                {"name": "s1-kiosk-1.3.0.apk", "browser_download_url": "https://github.com/GlassworksHQ/glassworks/releases/download/aqara-s1-plus-v1.3.0/s1-kiosk-1.3.0.apk", "size": 1000, "digest": null}
            ]
        }"""
        val r = Releases.parse(raw)
        assertEquals("", r.name)
        assertEquals("", r.body)
        assertEquals("", r.htmlUrl)
        assertEquals(1, r.assets.size)
        assertEquals("s1-kiosk-1.3.0.apk", r.assets.single().name)
        assertNull(r.assets.single().digest)
    }

    @Test
    fun jsonNullTagNameIsRejectedOnAndroid() {
        val e = assertThrows(ReleaseFormatException::class.java) {
            Releases.parse("""{"tag_name": null, "assets": []}""")
        }
        assertTrue(e.message.orEmpty(), e.message.orEmpty().contains("tag_name"))
    }
}
