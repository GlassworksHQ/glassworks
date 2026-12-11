/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.data

import org.json.JSONObject

/** A lost reply says nothing about whether HA acted on a service request. */
enum class ServiceCallOutcome { ACCEPTED, REFUSED, UNKNOWN }

/**
 * What HA's frontend tells when a service call fails (`hass.callService` with `notifyOnError`, `connection-mixin.ts`,
 * frontend 20261125.1): a toast for 10 s ([TOAST_MS]) with the integration's own translated words for the error when
 * it names them, else "Failed to perform the action light/turn_on." and HA's message after it ("connection lost" when
 * the connection went, "unknown error" when HA gave none).
 */
object ServiceCallFailure {
    /** `hass-notification`'s `duration` for a failed call. */
    const val TOAST_MS = 10_000L

    /**
     * The toast's text for [domain].[service]. [error] is HA's error object (`code`, `message`,
     * `translation_placeholders`), or null when the connection was lost; [translated] is the integration's
     * `exceptions` string for it, when HA named one and has it.
     */
    fun message(domain: String, service: String, error: JSONObject?, translated: String?): String {
        if (!translated.isNullOrEmpty()) return HaText.format(translated, placeholders(error))
        val reason = when {
            error == null -> "connection lost"
            else -> error.optString("message", "").ifEmpty { "unknown error" }
        }
        return HaText.ui("ui.notification_toast.action_failed", "service" to "$domain/$service") + " " + reason
    }

    /** The key HA's `localize` reads an integration's translated exception under. */
    fun exceptionKey(integration: String, key: String): String = "component.$integration.exceptions.$key.message"

    /**
     * HA's `serviceCallWillDisconnect`: a call that ends the connection itself (a restart, a stop, a core or OS update),
     * which HA's frontend counts as done when the connection drops under it.
     */
    fun willDisconnect(domain: String, service: String, data: JSONObject?): Boolean =
        (domain == "homeassistant" && service in setOf("restart", "stop")) ||
            (domain == "update" && service == "install" && data?.opt("entity_id") in CORE_UPDATES)

    private val CORE_UPDATES = setOf("update.home_assistant_core_update", "update.home_assistant_operating_system_update")

    private fun placeholders(error: JSONObject?): Map<String, Any?> {
        val p = error?.optJSONObject("translation_placeholders") ?: return emptyMap()
        return p.keys().asSequence().associateWith { p.opt(it) }
    }
}
