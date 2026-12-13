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
                {"media_class":"image","media_content_id":"$folder/sunset.jpg"},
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
        assertEquals(listOf("$folder/sunset.jpg"), gateway.photos("http://homeassistant.local:8123", "test", folder))
        assertEquals(listOf("auth", "media_source/browse_media"), calls.map { it.getString("type") })
        assertEquals(folder, calls.last().getString("media_content_id"))
    }
}
