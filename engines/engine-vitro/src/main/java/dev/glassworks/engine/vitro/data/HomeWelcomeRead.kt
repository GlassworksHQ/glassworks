/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.data

import org.json.JSONObject

/** What Home's one-time welcome asks Home Assistant ([dev.glassworks.engine.vitro.ui.HomeWelcome]). */
object HomeWelcomeRead {
    sealed class Answer {
        /** The settings, empty when nobody saved any. */
        class Settings(val value: JSONObject) : Answer()
        object Refused : Answer()
        /** The connection went: nobody answered. */
        object Lost : Answer()
    }

    /** `frontend/get_system_data` for [key]: `home`'s settings, or `core`'s, which name the version the home was set up with. */
    fun command(key: String): JSONObject = JSONObject().put("type", "frontend/get_system_data").put("key", key)

    fun ask(key: String, callWs: (JSONObject, (Boolean, Any?, JSONObject?) -> Unit) -> Unit, done: (Answer) -> Unit) =
        callWs(command(key)) { ok, result, error -> done(answer(ok, result, error)) }

    /** [res]: the whole answer, null for none. */
    fun answer(res: JSONObject?): Answer = answer(res?.optBoolean("success") == true, res?.opt("result"), res?.optJSONObject("error"))

    private fun answer(ok: Boolean, result: Any?, error: JSONObject?): Answer = when {
        ok -> Answer.Settings((result as? JSONObject)?.optJSONObject("value") ?: JSONObject())
        error == null || HaDashboardClient.isTransportError(JSONObject().put("error", error)) -> Answer.Lost
        else -> Answer.Refused
    }

    /** Whether [home]'s settings say that somebody dismissed the welcome. */
    fun dismissed(home: JSONObject?): Boolean = home?.opt(DISMISSED).let { it != null && it != false && it != JSONObject.NULL }

    const val DISMISSED = "welcome_banner_dismissed"

    /** Both texts are in: they're in Home Assistant's own file for its Home page. */
    fun hasWords() = listOf("welcome_message", "learn_more").all { HaText.ui("ui.panel.home.banner.$it").isNotBlank() }

    /** `atLeastVersion(onboardedVersion, 2026, 2)` turned around, with JavaScript's `Number`. None or an empty one is an old home. */
    fun setUpBefore20262(version: Any?): Boolean {
        val parts = when (version) {
            null, JSONObject.NULL, "" -> return true
            is String -> version.split(".").map(HaFormat::jsNumberOrNaN)
            else -> return false // Home Assistant's page can't read it either
        }
        return !(parts[0] > 2026 || parts[0] == 2026.0 && parts.getOrElse(1) { Double.NaN } >= 2)
    }
}
