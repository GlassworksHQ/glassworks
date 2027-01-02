/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.manage

import org.json.JSONObject
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Opens the Home Assistant sign-in that 1.3.0-beta.2 wrote to [SessionStore]'s file for a remembered browser. Nothing
 * writes one any more: it's opened once, when that browser comes back, and deleted there ([SessionStore.takeSealed]).
 *
 * The key is made from the browser's cookie, of which the panel stores only a hash ([Session.key]), so the file alone
 * opens nothing.
 */
internal object KeptSeal {
    private const val CIPHER = "AES/GCM/NoPadding"
    private const val IV_BYTES = 12
    private const val TAG_BITS = 128
    private const val PURPOSE = "glassworks.manage.kept-sign-in.v1"

    /** What beta.2 sealed for the browser with [cookie] and its session's [id], or null: another cookie or session, or a damaged file. */
    fun open(sealed: String, cookie: String, id: String): HaSignIn.Kept? = runCatching {
        val bytes = unhex(sealed)
        // The cookie is 32 random bytes ([SessionStore.create]), so a plain hash of it, apart from the stored one, is a key.
        val key = SecretKeySpec(MessageDigest.getInstance("SHA-256").digest("$PURPOSE:$cookie".toByteArray(Charsets.UTF_8)), "AES")
        val c = Cipher.getInstance(CIPHER) // nosemgrep
        c.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, bytes.copyOf(IV_BYTES))) // nosemgrep
        c.updateAAD(id.toByteArray(Charsets.UTF_8))
        val o = JSONObject(String(c.doFinal(bytes, IV_BYTES, bytes.size - IV_BYTES), Charsets.UTF_8))
        HaSignIn.Kept(o.getString("ha"), o.getString("client"), o.getString("refresh"))
    }.getOrNull()

    private fun unhex(s: String): ByteArray = ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
}
