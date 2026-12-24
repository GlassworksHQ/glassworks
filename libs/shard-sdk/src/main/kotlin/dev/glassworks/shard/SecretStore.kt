/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard

/**
 * The shard's secrets: passwords, tokens and keys, by key ([ShardContext.secrets]). The panel and shard-sdk-testing implement it; later SDKs may add members, abstract ones included.
 *
 * The panel seals each value with its Android Keystore key before it touches storage, so a copy of the panel's files
 * holds no secret, and it keeps them apart from [ShardContext.prefs]. They're removed with the shard. A
 * [Setting.SignIn]'s password lives here, under the setting's key.
 *
 * Never log a secret, never put one in an entity's state, and never show it again once it's typed: a password field
 * starts empty. Any thread.
 */
public interface SecretStore {
    /** The secret under [key], or null when there's none, or when the panel can't open it now. */
    public fun get(key: String): String?

    /**
     * Stores [value] under [key], replacing what was there. False when the panel can't seal it now (its key store is
     * out): nothing is stored then, and the old value, if any, stays.
     */
    public fun put(key: String, value: String): Boolean

    /** Removes the secret under [key]. Removing one that isn't there does nothing. */
    public fun remove(key: String)
}
