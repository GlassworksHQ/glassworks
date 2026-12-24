/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.auth

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

class HaPhotosTest {
    @Test fun onlyBrowseTheRequestedFolderAndReturnImageIds() {
        val folder = "media-source://media_source/local/Trips"
        val calls = mutableListOf<JSONObject>()
        val answers = ArrayDeque(listOf(
            """{"type":"auth_required"}""", """{"type":"auth_ok"}""",
            """{"type":"result","id":1,"success":true,"result":{"children":[
                {"media_class":"image","title":"Sunset","media_content_id":"$folder/sunset.jpg"},
                {"media_class":"video","media_content_id":"$folder/movie.mp4"},
                {"media_class":"directory","media_content_id":"$folder/older"}
            ]}}""",
        ))
        val gateway = HaGatewayClient(HaTokenClient(UrlConnectionPoster())) {
            object : HaSocket {
                override fun send(text: String) { calls += JSONObject(text) }
                override fun receive() = answers.removeFirstOrNull()
                override fun close() {}
            }
        }
        assertEquals(listOf("$folder/sunset.jpg" to "Sunset"), gateway.photos("http://homeassistant.local:8123", "test", folder))
        assertEquals(listOf("auth", "media_source/browse_media"), calls.map { it.getString("type") })
        assertEquals(folder, calls.last().getString("media_content_id"))

        fun resolve(mime: String): String? {
            answers.addAll(listOf(
                """{"type":"auth_required"}""", """{"type":"auth_ok"}""",
                """{"type":"result","id":1,"success":true,"result":{"mime_type":"$mime","url":"/media/sunset.jpg"}}""",
            ))
            return gateway.resolvePhoto("http://homeassistant.local:8123", "test", "$folder/sunset.jpg")
        }
        assertEquals("/media/sunset.jpg", resolve("image/jpeg"))
        assertEquals("media_source/resolve_media", calls.last().getString("type"))
        assertEquals("$folder/sunset.jpg", calls.last().getString("media_content_id"))
        assertEquals(null, resolve("video/mp4"))
    }
}
