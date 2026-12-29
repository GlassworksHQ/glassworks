/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.pocket.setup

import android.content.Context
import dev.glassworks.KioskPrefs
import dev.glassworks.auth.HaAuth
import dev.glassworks.auth.HaSocket
import dev.glassworks.auth.HttpPoster
import dev.glassworks.web.HaPageData
import dev.glassworks.web.finishPageWrites
import org.json.JSONObject
import org.junit.Assert.assertTrue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** One connection to a made-up Home Assistant: answers each request by its type, as Home Assistant does. What isn't in [answers] is refused. */
internal class HaAnswers(private val answers: Map<String, Any?>, private val auth: String = "auth_ok") : HaSocket {
    val asked = ArrayList<JSONObject>()
    private val out = ArrayDeque(listOf("""{"type":"auth_required"}"""))
    var closed = false

    override fun send(text: String) {
        val m = JSONObject(text)
        if (m.optString("type") == "auth") { out += """{"type":"$auth"}"""; return }
        asked += m
        val key = listOfNotNull(m.optString("type"), (m.opt("key") ?: m.opt("url_path"))?.takeIf { it != JSONObject.NULL }).joinToString(" ")
        out += """{"id":7000,"type":"event","event":{}}""" // something else in between
        val a = answers[key]
        out += JSONObject().put("id", m.getInt("id")).put("type", "result").put("success", a != null).put("result", a ?: JSONObject.NULL).toString()
    }

    override fun receive(): String? = out.removeFirstOrNull()
    override fun close() { closed = true }
}

/**
 * [HaAuth] for one test, with [app]'s settings and nobody to ask but [http]. It lives as long as the process: without [end],
 * what this test still had to ask would go out during another one, with that one's sign-in.
 */
internal class HaAuthForATest(private val app: Context, http: HttpPoster = Nobody) {
    private val http0 = HaAuth.http
    private val dashboards0 = HaAuth.dashboardClient
    private val facts0 = HaAuth.homeFactsClient

    init {
        HaAuth.init(app)
        HaAuth::class.java.getDeclaredField("prefs").apply { isAccessible = true }.set(HaAuth, KioskPrefs(app)) // kept for the process
        HaAuth.init(app)
        HaAuth.http = http
        HaAuth.dashboardClient = { _, _ -> null }
        HaAuth.homeFactsClient = { _, _ -> null }
    }

    fun end() {
        KioskPrefs(app).auth = null
        val idle = CountDownLatch(1)
        HaAuth.accessToken(force = false) { idle.countDown() } // behind all that's still waiting there
        assertTrue("HaAuth is still busy", idle.await(20, TimeUnit.SECONDS))
        finishPageWrites()
        HaAuth.http = http0
        HaAuth.dashboardClient = dashboards0
        HaAuth.homeFactsClient = facts0
        HaPageData.space = ""
        app.getSharedPreferences("kiosk", 0).edit().remove("pocket").commit() // the next test's app is a wall panel again, and HaAuth still reads this one
    }

    object Nobody : HttpPoster {
        override fun postForm(url: String, body: String) = -1 to ""
        override fun get(url: String, maxBytes: Int) = -1 to ""
    }
}
