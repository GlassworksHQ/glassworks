/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.shards

import android.content.SharedPreferences
import dev.glassworks.esphome.EspHomeLog
import dev.glassworks.secrets.SecretStore as Sealer
import dev.glassworks.shard.SecretStore

/**
 * Shard [id]'s secrets ([dev.glassworks.shard.ShardContext.secrets]) in their own preferences file [raw], each value
 * sealed by [sealer] for its file and key, so one copied to another key or another shard doesn't open. Nothing is
 * stored in the clear: when the key store is out, [put] stores nothing and says so (fail closed, as Core's own secrets
 * do). A value sealed with a key this panel no longer has reads as not set and is removed. Never logs a value.
 *
 * The file is removed with the shard ([ShardFiles.secretsName]).
 */
class ShardSecrets(
    private val id: String,
    private val raw: SharedPreferences,
    private val sealer: Sealer,
    private val warn: (String) -> Unit = { EspHomeLog.w(it) },
) : SecretStore {
    private fun scope(key: String) = "${ShardFiles.secretsName(id)}/$key"

    override fun get(key: String): String? {
        val sealed = raw.getString(key, null) ?: return null
        return when (val o = sealer.open(sealed, scope(key))) {
            is Sealer.Opened.Value -> o.text
            Sealer.Opened.Unavailable -> null
            Sealer.Opened.Lost -> {
                warn("Shard $id: its secret '$key' no longer opens; removed")
                synchronized(this) { if (raw.getString(key, null) == sealed) raw.edit().remove(key).commit() }
                null
            }
        }
    }

    override fun put(key: String, value: String): Boolean {
        val sealed = sealer.seal(value, scope(key)) ?: run {
            warn("Shard $id: its secret '$key' wasn't stored: the key store can't be reached")
            return false
        }
        return synchronized(this) { raw.edit().putString(key, sealed).commit() }
    }

    override fun remove(key: String) {
        removed(key)
    }

    /** Removes the secret under [key]; false when the file couldn't be written, so it may still be there. */
    fun removed(key: String): Boolean = synchronized(this) { raw.edit().remove(key).commit() }

    /**
     * Whether a secret is stored under [key]: a sign-in row's "Set". One that no longer opens reads as not set (and
     * goes, as [get] removes it); one that can't be opened now, with the key store out, is still set.
     */
    fun has(key: String): Boolean {
        val sealed = raw.getString(key, null) ?: return false
        return when (sealer.open(sealed, scope(key))) {
            is Sealer.Opened.Value, Sealer.Opened.Unavailable -> true
            Sealer.Opened.Lost -> { get(key); false }
        }
    }
}
