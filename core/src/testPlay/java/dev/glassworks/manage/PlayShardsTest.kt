/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.manage

import dev.glassworks.Glassworks
import dev.glassworks.i18n.Language
import dev.glassworks.panelExtensions
import dev.glassworks.settings.shardsNotice
import dev.glassworks.web.HttpRequest
import dev.glassworks.web.HttpServer
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.lang.reflect.Proxy

class PlayShardsTest {
    @get:Rule val files = TemporaryFolder()
    private val requests = SettingsRequests { listOf(shardsNotice()) }
    private val sessions = SessionStore(null)
    private val server by lazy {
        ManageServer(
            requests.host, { requests.base }, { true }, sessions, PanelCode(), HaSignIn(requests.gateway),
            ManageLog(files.newFolder()), emptySet(), { error("unexpected QR sign-in") }, { setOf("192.0.2.1") },
            sweepMs = 0,
        )
    }

    @After fun reset() { Language.reset() }

    @Test fun theBuiltInShardsAndTheirHostButNoLoaderStoreOrLinks() {
        val runtime = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(Glassworks::class.java)) { _, _, _ ->
            error("Play must never consult the runtime for extensions")
        } as Glassworks
        // #2483: the official shards run compiled in, in the host, against the SDK. Nothing that loads or installs code.
        assertNotNull(panelExtensions(runtime))
        for (name in listOf("shards.BuiltInShards", "shards.ShardPane", "shards.ShardEntities", "shard.Shard")) Class.forName("dev.glassworks.$name")
        for (name in listOf("shards.ShardHost", "shards.ShardLoader", "shards.ShardParentLoader", "shards.ShardStore", "shards.ShardLinks",
            "shards.ShardUpdates", "shards.HostedCatalog", "shards.CommunityCatalogs", "shards.ShardIndex", "manage.ManageShards",
            "manage.ManageMarketplace")) {
            assertThrows(name, ClassNotFoundException::class.java) { Class.forName("dev.glassworks.$name") }
        }
    }

    @Test fun refuseBeforeReadingAnUploadAndExplainInThePanelLanguage() {
        Language.setProfile("de")
        val expected = "In der Google Play-Version von Glassworks kannst du keine Shards installieren."
        for (path in listOf("/shards/upload", "/shards/link", "/shards/update", "/shards/install", "/shards/cancel", "/manage/api/shards/upload")) {
            val head = "POST $path HTTP/1.1\r\nHost: 192.0.2.1\r\nContent-Length: 1048576\r\n\r\n"
            val input = ByteArrayInputStream((head + "unread").toByteArray())
            val request = HttpServer.read(input, streamed = server::streams)!!
            val response = server.handle(request)
            assertEquals(path, 403, response.status)
            assertEquals(path, "unread", input.readBytes().decodeToString())
            assertTrue(response.body.decodeToString().contains(expected))
        }
        val reply = requests.post("shards", "install", "ignored")
        assertEquals(403, reply.status)
        assertEquals(expected, JSONObject(reply.body.decodeToString()).getString("problem"))
    }
}
