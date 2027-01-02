/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.auth

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.security.MessageDigest

/**
 * Non-secret recovery record persisted BEFORE each mutating Home Assistant call so an app crash
 * or panel power cut can clean up a half-made user or retry proving the old administrator sign-in ended.
 *
 * NEVER holds a password, refresh token, or access token.
 */
data class PanelAccountRecovery(
    val step: Step,
    val haBase: String,
    /** 8-byte hex SHA-256 prefix of the admin refresh token; identifies the sign-in without storing it. */
    val adminMark: String,
    val displayName: String,
    val username: String,
    val userId: String? = null,
    /** User IDs that existed in HA before `config/auth/create` was sent (cleanup never touches these). */
    val knownUserIds: Set<String> = emptySet(),
    /** True only if this attempt sent `config/auth_provider/homeassistant/create` and it succeeded or lost its reply. */
    val loginOwned: Boolean = false,
    /** 8-byte hex SHA-256 prefix of the created panel account's refresh token (set on `REVOKING_ADMIN`). */
    val newTokenMark: String? = null,
) {
    enum class Step {
        CREATING_USER,
        CREATING_LOGIN,
        SIGNING_IN,
        REVOKING_ADMIN,
    }

    fun encode(): String = JSONObject()
        .put("v", VERSION)
        .put("step", step.name)
        .put("ha_base", haBase)
        .put("admin_mark", adminMark)
        .put("display_name", displayName)
        .put("username", username)
        .put("user_id", userId ?: JSONObject.NULL)
        .put("known_ids", JSONArray(knownUserIds.sorted()))
        .put("login_owned", loginOwned)
        .put("new_token_mark", newTokenMark ?: JSONObject.NULL)
        .toString()

    companion object {
        private const val VERSION = 1

        fun decode(raw: String?): PanelAccountRecovery? {
            if (raw.isNullOrBlank()) return null
            return try {
                val o = JSONObject(raw)
                if (o.optInt("v", 0) != VERSION) return null
                val step = Step.entries.firstOrNull { it.name == o.optString("step") } ?: return null
                val haBase = o.optString("ha_base").ifEmpty { return null }
                val adminMark = o.optString("admin_mark").ifEmpty { return null }
                val displayName = o.optString("display_name").ifEmpty { return null }
                val username = o.optString("username").ifEmpty { return null }
                val userId = if (o.isNull("user_id")) null else o.optString("user_id").ifEmpty { null }
                val newTokenMark = if (o.isNull("new_token_mark")) null else o.optString("new_token_mark").ifEmpty { null }
                val knownArr = o.optJSONArray("known_ids")
                val known = LinkedHashSet<String>()
                if (knownArr != null) {
                    for (i in 0 until knownArr.length()) {
                        knownArr.optString(i).takeIf { it.isNotEmpty() }?.let { known += it }
                    }
                }
                PanelAccountRecovery(
                    step = step,
                    haBase = haBase,
                    adminMark = adminMark,
                    displayName = displayName,
                    username = username,
                    userId = userId,
                    knownUserIds = known,
                    loginOwned = o.optBoolean("login_owned", false),
                    newTokenMark = newTokenMark,
                )
            } catch (_: JSONException) {
                null
            }
        }

        /** Short non-reversible fingerprint of a refresh token (matches `KioskPrefs.markOf`). */
        fun tokenMark(token: String): String =
            MessageDigest.getInstance("SHA-256").digest(token.toByteArray(Charsets.UTF_8))
                .take(8).joinToString("") { "%02x".format(it) }
    }
}

/** Three-state read of the active sign-in so Keystore outages are never mistaken for signed-out. */
sealed interface CurrentSignIn {
    data class Present(val auth: StoredAuth, val epoch: Long) : CurrentSignIn
    data object Absent : CurrentSignIn
    data object Unavailable : CurrentSignIn
}

/** Three-state read of the sealed ending sign-in so Keystore outages are never mistaken for absence. */
sealed interface EndingRead {
    data class Present(val auth: StoredAuth) : EndingRead
    data object Absent : EndingRead
    data object Unavailable : EndingRead
}

/**
 * Persistence seam for [PanelAccountWorkflow].
 * - Recovery record lives in plain `setup.xml` (no secrets).
 * - The ending administrator sign-in lives SEALED in `auth.xml` (`ending_signins`).
 * - Passwords are NEVER passed to or stored by this interface.
 */
interface PanelAccountStore {
    fun readRecovery(): PanelAccountRecovery?
    /** Writes or clears the recovery record durably; returns false if persistence failed. */
    fun writeRecovery(recovery: PanelAccountRecovery?): Boolean
    fun readPendingAdminRevoke(adminMark: String, claim: Boolean = false): EndingRead
    /**
     * Completes or pauses the active revoke attempt for [auth]. When [confirmed] is true, removes it
     * from `ending_signins` (returns false if Keystore couldn't remove it). When [confirmed] is false
     * and [keepClaimed] is true, keeps it claimed while the unconfirmed screen is visible; otherwise
     * releases it to `HaAuth.finishSignOuts` and resets retry count.
     */
    fun finishPendingAdminRevoke(auth: StoredAuth, confirmed: Boolean, keepClaimed: Boolean = false): Boolean
    /** Releases any claimed panel ending sign-in and wakes `HaAuth.finishSignOuts` with a fresh retry count. */
    fun wakeFinishSignOuts()
}

/**
 * Minimal seam between [PanelAccountWorkflow] and [HaAuth].
 */
interface PanelAccountAuthBridge {
    sealed interface SwapResult {
        data object Swapped : SwapResult
        data object SignInChanged : SwapResult
        data object Moved : SwapResult
        data object StoreFailed : SwapResult
    }

    /** Current active wall-panel sign-in in three states (present, absent, or Keystore unavailable). */
    fun currentSignIn(): CurrentSignIn

    /** True if the panel has moved away from [haBase] or its place ended. */
    fun isMoved(haBase: String): Boolean

    /** Returns an access token for the current sign-in only while [expectedEpoch] and [haBase] still hold. */
    fun accessToken(expectedEpoch: Long, haBase: String): String?

    /**
     * Atomically checks [expectedEpoch] and [oldAdmin], stores [newAuth] with [first] cached,
     * records [oldAdmin] as an ordinary `EndingSignIn` in the same write, retires the old browser
     * context, and notifies listeners. Never restores [oldAdmin] afterward.
     */
    fun swapToPanelAccount(
        expectedEpoch: Long,
        oldAdmin: StoredAuth,
        newAuth: StoredAuth,
        first: TokenResult.Ok,
    ): SwapResult
}
