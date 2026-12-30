/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.manage

import dev.glassworks.pane.SettingsChange
import dev.glassworks.pane.SettingsItem
import dev.glassworks.pane.SettingsSection
import dev.glassworks.web.HttpRequest
import dev.glassworks.web.HttpResponse
import dev.glassworks.web.HttpServer

/** Run Manage requests in memory. The host rebuilds the panel's sections on every request. */
internal class SettingsRequests(apiRows: () -> Map<String, List<SettingsItem>> = { emptyMap() }, sections: () -> List<SettingsSection>) {
    val base = "http://homeassistant.local:8123"
    val host = object : ManageHost {
        override val name = "Glassworks Panel"
        override val actions: PanelActions get() = error("Unexpected panel action")
        override fun diagnostics() = error("Unexpected diagnostics request")
        override fun status() = PanelStatus(name, "Android", "1.2", 0L, base, emptyList(), emptyList(), sections(), emptyList(), apiRows = apiRows())
    }
    val gateway = object : HaGateway {
        override fun currentUser(haBase: String, accessToken: String) = HaUser("Alex", isAdmin = true)
        override fun exchangeCode(haBase: String, clientId: String, code: String, codeVerifier: String) = error("Unexpected sign-in")
        override fun revoke(haBase: String, clientId: String, refreshToken: String) = error("Unexpected sign-out")
    }
    private val api = ManageApi(
        host, HaTokenCheck(gateway, { base }, { true }), { base },
        apply = { item, raw ->
            var result: String? = "pending"
            SettingsChange.change(item, raw) { result = it }
            result
        },
        pending = "pending", event = {},
        ask = { _, _, _, _ -> error("Unexpected confirmation") },
        answered = { _, _, _, _, _ -> false },
    )

    private val headers = mapOf("authorization" to "Bearer test")

    fun get(): HttpResponse = api.handle(HttpRequest("GET", ManageApi.SETTINGS, emptyMap(), headers))

    fun post(section: String, key: String, value: String): HttpResponse {
        val form = "section=${HttpServer.enc(section)}&key=${HttpServer.enc(key)}&value=${HttpServer.enc(value)}"
        val formHeaders = headers + ("content-type" to "application/x-www-form-urlencoded")
        return api.handle(HttpRequest("POST", ManageApi.SETTINGS, emptyMap(), formHeaders, form.toByteArray()))
    }
}
