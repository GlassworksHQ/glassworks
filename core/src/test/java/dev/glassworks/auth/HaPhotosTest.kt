/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.auth

import dev.glassworks.shards.HaPhotos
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

    /** As people type a folder, and as cameras and people name their files. */
    @Test fun foldersAndFilesInTheWaysPeopleNameThem() {
        val trips = HaPhotos.ROOT + "/Trips"
        for (typed in listOf("Trips", "/Trips", "Trips/", "/Trips/", " Trips ", "$trips/")) assertEquals(typed, trips, HaPhotos.folderId(typed))
        assertEquals("$trips/2026", HaPhotos.folderId("/Trips/2026/"))
        assertEquals("$trips/50% off #1", HaPhotos.folderId("Trips/50% off #1"))
        for (typed in listOf("", "/", " ")) assertEquals("\"$typed\"", HaPhotos.ROOT, HaPhotos.folderId(typed))
        for (typed in listOf("../secret", "Trips/..", "Trips/./x", "Trips\\x", "Trips/\u0000", "Trips//2026", "http://192.0.2.10/x", "%2E%2e", "Trips%2f..", "x?token=made-up")) assertEquals(typed, null, HaPhotos.folderId(typed))
        val files = listOf("2026-08-14 10:30.jpg", "Party #1.jpg", "50% off?.jpg", "a=b.jpg")
        val (photos, ids) = HaPhotos.handles(trips, files.map { "$trips/$it" to it } + ("$trips/../x.jpg" to "x") + ("$trips/a/b.jpg" to "b"), 1)
        assertEquals(files, photos.map { it.title })
        assertEquals(files.map { "$trips/$it" }, ids.values.toList())
        // A source's word for a picture is shown only when it's a name.
        assertEquals("x.jpg", HaPhotos.handles(trips, listOf("$trips/x.jpg" to "http://192.0.2.10/x.jpg?token=made-up"), 1).first.single().title)
    }
}
