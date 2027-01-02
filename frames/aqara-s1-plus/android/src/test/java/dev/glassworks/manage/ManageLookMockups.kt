/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.manage

import dev.glassworks.i18n.Catalog
import dev.glassworks.i18n.Language
import dev.glassworks.web.HttpResponse
import org.junit.After
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.io.File

/** Manage's pages with what fits least: many categories, a long name, German, and a token's form in each of its states. */
class ManageLookMockups {
    private val words = Catalog("manage")
    private val out by lazy { File(System.getProperty("s1.mockupDir")!!, "look").apply { mkdirs() } }

    @Before fun only() = assumeTrue("set -Ps1MockupDir=<dir> to write the mock-ups", System.getProperty("s1.mockupDir") != null)

    @After fun english() { Language.setProfile("en") }

    private fun save(name: String, r: HttpResponse) {
        File(out, "$name.html").writeBytes(r.body)
        File(out, "$name.csp").writeText(r.headers["Content-Security-Policy"].orEmpty())
    }

    @Test fun pages() {
        for (language in listOf("en", "de", "pl")) {
            Language.setProfile(language)
            val f = ManageFixture()
            val b = f.Browser().also { it.signInWithHa() }
            save("security-$language", b.get("/security"))
            val form = mapOf("csrf" to b.csrf(), "service" to "manage-api", "name" to "Backup script")
            save("token-refused-$language", b.post("/security/clients/create", form))
            val made = b.post("/security/clients/create", form + ("scope.diagnostics" to "1"))
            save("token-made-$language", if (made.status == 303) b.follow(made) else made)
            save("panels-$language", b.get(ManagePages.PANELS))
            File(out, "secret-$language.html").writeText(ManagePages().section(f.status, ManagePages.Viewer("Alex", "x"), "/shard_mcp", "MCP Server", null, null,
                cards = ManagePages().addToHomeAssistant("http://192.0.2.40:8100/mcp", "home-assistant", "made-up-secret-".repeat(4))))
            // A made-up long name, in one word as German ones can be.
            f.status = f.status.copy(name = "Erdgeschosswohnzimmerfensterpanel")
            save("long-name-$language", b.get("/"))
            File(out, "shards-$language.html").writeText(shards(f))
        }
    }

    /** The Shards page's catalog with all its categories, from the page's own markup. */
    private fun shards(f: ManageFixture): String {
        val parts = javaClass.getResource("/dev/glassworks/manage/shards.html")!!.readText().lines()
        fun fill(name: String, vararg values: Pair<String, String>) = values.fold(parts.first { it.startsWith("<!--@$name-->") }.substringAfter("-->")) { t, (k, v) -> t.replace("{{$k}}", v) }
        val labels = listOf(words("manage.shards.market.all")) + listOf("screensaver", "doorbell", "notifications", "audio", "camera", "controls", "information", "other").map { words("manage.shards.market.cat.$it") }
        val cats = labels.mapIndexed { i, l -> fill("mcat", "to" to "/shards", "on_html" to if (i == 0) " aria-current=\"true\"" else "", "name" to l) }.joinToString("")
        val find = words("manage.shards.market.search")
        val title = words("manage.shards.market.title")
        val item = fill("mitem", "name" to "Hello", "version" to "1.0.0", "category" to labels[4], "description" to "An example.", "by" to "Example Labs", "meta" to "Apache-2.0", "source" to "https://example.com",
            "sourceLabel" to "Source", "catalog_html" to "", "unreviewed" to "", "action_html" to "")
        val card = fill("market", "title" to title, "refresh_html" to "", "intro" to words("manage.shards.market.intro"), "rows_html" to item,
            "filters_html" to fill("mfilters", "title" to title, "cats_html" to cats, "keep_html" to "", "search" to "", "find" to find, "findlabel" to find))
        return ManagePages().section(f.status, ManagePages.Viewer("Alex", "x"), "/shards", "Shards", null, null, cards = card + fill("style"))
    }
}
