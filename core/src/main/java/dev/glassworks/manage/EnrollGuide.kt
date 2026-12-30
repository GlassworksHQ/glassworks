/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.manage

import org.json.JSONObject

/**
 * How a client asks this panel's owner for a token (#5456), as a refused request and [ManageApi.HELLO] carry it.
 *
 * Most AI agents and scripts have only the panel's address, not this repo, so `enroll-guide.json` names everything
 * they need. It is the same on every panel and says nothing about this one. Its words are for programs, so they stay
 * in English, as the codes do.
 */
internal object EnrollGuide {
    private val text: String by lazy {
        EnrollGuide::class.java.getResourceAsStream("/dev/glassworks/manage/enroll-guide.json")!!.use { it.readBytes().toString(Charsets.UTF_8) }
    }

    fun json(): JSONObject = JSONObject(text)
}
