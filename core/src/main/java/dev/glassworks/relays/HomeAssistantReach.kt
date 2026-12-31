/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.relays

import dev.glassworks.discovery.HaUrls
import dev.glassworks.net.HttpClient
import java.io.IOException
import javax.net.ssl.SSLException

/**
 * Whether Home Assistant has been out of reach long enough to say so: at least [FAILURES] checks in a row failed, over
 * at least [GRACE_MS], or one did after the dashboard itself failed to load ([pageFailed]). One answer clears it. Pure;
 * one thread.
 *
 * It asks Home Assistant itself rather than reading the ESPHome connection or the page: a dashboard stays on screen
 * after its connection drops, a panel may not be added to ESPHome at all, and a server that lost power leaves a dead
 * connection open for minutes.
 */
class HomeAssistantReach(private val clock: () -> Long) {
    private var failures = 0
    private var failedAt = 0L
    private var checkedAt: Long? = null
    private var pageFailed = false
    private var recoveryHint = false

    val unreachable: Boolean get() = gone || (pageFailed && failures > 0)

    /** The checks alone say so, whatever the dashboard did: for what acts in Home Assistant's place, and mustn't on one missed answer. */
    val gone: Boolean get() = failures >= FAILURES && clock() - failedAt >= GRACE_MS

    /** How long the checks have failed in a row, or null while they don't, or only one did. */
    val goneForMs: Long? get() = if (failures >= FAILURES) clock() - failedAt else null

    /** How long ago the first check of those that failed was, or null while they don't. */
    val failingForMs: Long? get() = if (failures > 0) clock() - failedAt else null

    /**
     * Keep checking often through a typical restart. Only panels without local relays ([patient]) slow down
     * after five minutes. With relays, keep asking promptly so a switch can return to Home Assistant at once.
     */
    fun due(screenOn: Boolean, patient: Boolean = false): Boolean {
        val last = checkedAt ?: return true
        val every = when {
            !screenOn -> ASLEEP_MS
            patient && recoveryHint -> 0L
            patient && (goneForMs ?: 0L) >= LONG_OUTAGE_MS -> PATIENT_ANSWERING_MS
            failures > 0 -> if (patient) PATIENT_FAILING_MS else FAILING_MS
            else -> if (patient) PATIENT_ANSWERING_MS else ANSWERING_MS
        }
        return clock() - last >= every
    }

    fun checked(answered: Boolean) {
        val now = clock()
        checkedAt = now
        recoveryHint = false
        if (answered) { failures = 0; pageFailed = false; return }
        if (failures++ == 0) failedAt = now
    }

    /** The dashboard didn't load: check now, and one failed check is enough. */
    fun pageFailed() {
        pageFailed = true
        checkedAt = null
    }

    /** The dashboard loaded after all: back to the full grace. */
    fun pageLoaded() {
        pageFailed = false
        recoverySignal()
    }

    /** Ask on the next awake tick after a sign of recovery. Only an answer ends the outage. */
    fun recoverySignal() { if (gone) recoveryHint = true }

    /** Another Home Assistant, or none to ask: start over. */
    fun reset() {
        failures = 0
        recoveryHint = false
        checkedAt = null
        pageFailed = false
    }

    /** A blocked public request still counts as an answer for the relays. */
    enum class Answer(val online: Boolean) { OFFLINE(false), ONLINE(true), FORBIDDEN(true), MANIFEST(true) }

    companion object {
        const val FAILURES = 2
        const val GRACE_MS = 10_000L
        const val ANSWERING_MS = 10_000L
        const val FAILING_MS = 2_000L
        const val ASLEEP_MS = 60_000L
        const val PATIENT_ANSWERING_MS = 30_000L
        const val PATIENT_FAILING_MS = 5_000L
        private const val LONG_OUTAGE_MS = 5 * 60_000L
        private const val TIMEOUT_MS = 4_000

        /**
         * Home Assistant at [base] answers. Asks for its web manifest, which needs no sign-in. A 5xx is a proxy whose
         * Home Assistant is down. A certificate this client refuses still means something answered. Blocking.
         */
        fun check(base: String, readManifest: Boolean): Answer = try {
            val http = HttpClient(connectTimeoutMs = TIMEOUT_MS, readTimeoutMs = TIMEOUT_MS)
            val reply = http.request("GET", base.trimEnd('/') + "/manifest.json", maxBytes = 32 * 1024,
                bodyIf = { readManifest && it == 200 }, withinMs = if (readManifest) TIMEOUT_MS else 0)
            when {
                reply.status >= 500 -> Answer.OFFLINE
                reply.status == 403 -> Answer.FORBIDDEN
                readManifest && !reply.tooLarge && HaUrls.looksLikeHaManifest(reply.status, reply.body.toString(Charsets.UTF_8)) -> Answer.MANIFEST
                else -> Answer.ONLINE
            }
        } catch (e: SSLException) {
            Answer.ONLINE
        } catch (e: IOException) {
            Answer.OFFLINE
        }
    }
}
