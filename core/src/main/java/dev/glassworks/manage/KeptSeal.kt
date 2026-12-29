/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.manage

import org.json.JSONObject
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * A remembered browser's Home Assistant sign-in ([HaSignIn.Kept]) as [SessionStore] writes it, so an app restart (every
 * shard install is one) doesn't send its administrator back to Home Assistant.
 *
 * The key is made from the browser's cookie, of which the panel stores only a hash ([Session.key]). The file alone
 * therefore opens nothing: the panel can use the sign-in again only once that browser asks for a page.
 */
internal object KeptSeal {
    private const val CIPHER = "AES/GCM/NoPadding"
    private const val IV_BYTES = 12
    private const val TAG_BITS = 128
    private const val PURPOSE = "glassworks.manage.kept-sign-in.v1"

    /** [k] for the browser with [cookie], bound to its session's [id]. Null when it couldn't be made. */
    fun seal(k: HaSignIn.Kept, cookie: String, id: String, random: SecureRandom): String? = runCatching {
        val iv = ByteArray(IV_BYTES).also(random::nextBytes)
        val plain = JSONObject().put("ha", k.haBase).put("client", k.clientId).put("refresh", k.refreshToken)
        val c = cipher(Cipher.ENCRYPT_MODE, cookie, id, iv)
        hex(iv + c.doFinal(plain.toString().toByteArray(Charsets.UTF_8)))
    }.getOrNull()

    /** What [seal] made, or null: another cookie or session, or a damaged file. */
    fun open(sealed: String, cookie: String, id: String): HaSignIn.Kept? = runCatching {
        val bytes = unhex(sealed)
        val c = cipher(Cipher.DECRYPT_MODE, cookie, id, bytes.copyOf(IV_BYTES))
        val o = JSONObject(String(c.doFinal(bytes, IV_BYTES, bytes.size - IV_BYTES), Charsets.UTF_8))
        HaSignIn.Kept(o.getString("ha"), o.getString("client"), o.getString("refresh"))
    }.getOrNull()

    private fun cipher(mode: Int, cookie: String, id: String, iv: ByteArray): Cipher {
        // The cookie is 32 random bytes ([SessionStore.create]), so a plain hash of it, apart from the stored one, is a key.
        val key = SecretKeySpec(MessageDigest.getInstance("SHA-256").digest("$PURPOSE:$cookie".toByteArray(Charsets.UTF_8)), "AES")
        // GCM needs a new iv for every message under a key: [seal] draws a random one each time.
        return Cipher.getInstance(CIPHER).apply { // nosemgrep
            init(mode, key, GCMParameterSpec(TAG_BITS, iv)) // nosemgrep
            updateAAD(id.toByteArray(Charsets.UTF_8))
        }
    }

    private fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }

    private fun unhex(s: String): ByteArray = ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
}
