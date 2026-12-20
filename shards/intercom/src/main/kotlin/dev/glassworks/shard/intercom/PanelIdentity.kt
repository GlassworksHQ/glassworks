/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.intercom

import java.security.KeyFactory
import java.security.MessageDigest
import java.security.PublicKey
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.util.Base64

/**
 * This panel as other panels know it (#2289): a random [id] made once, and an identity key whose public half other
 * panels pin. The private half never leaves the key store ([KeystoreIdentity]); a reinstall makes a new id and key.
 */
interface PanelIdentity {
    /** 16 lowercase hex characters, random, kept in the shard's prefs. Never derived from the device. */
    val id: String

    /** The public key, X.509 (SubjectPublicKeyInfo) encoded: what pairing exchanges. */
    val publicKey: ByteArray

    /** ECDSA P-256 with SHA-256 over [data]. */
    fun sign(data: ByteArray): ByteArray

    /** The fingerprint other panels pin: [Identity.fingerprint] of [publicKey]. */
    val fingerprint: String get() = Identity.fingerprint(publicKey)
}

/** What every panel computes the same way about identities. */
object Identity {
    /** A public key's fingerprint: SHA-256 of its X.509 encoding, base64url without padding (43 characters). */
    fun fingerprint(publicKey: ByteArray): String =
        b64(MessageDigest.getInstance("SHA-256").digest(publicKey))

    /** Whether [signature] is [publicKey]'s ECDSA P-256 / SHA-256 signature over [data]. False for anything malformed. */
    fun verify(publicKey: ByteArray, data: ByteArray, signature: ByteArray): Boolean = try {
        val key: PublicKey = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(publicKey))
        Signature.getInstance("SHA256withECDSA").run {
            initVerify(key)
            update(data)
            verify(signature)
        }
    } catch (e: java.security.GeneralSecurityException) {
        false // a key or signature that doesn't parse or doesn't verify
    } catch (e: IllegalArgumentException) {
        false
    } catch (e: java.security.ProviderException) {
        false // some providers throw this for a malformed signature
    }

    /** A random panel id: 8 random bytes as 16 lowercase hex characters. */
    fun newId(random: java.security.SecureRandom = java.security.SecureRandom()): String =
        ByteArray(8).also(random::nextBytes).joinToString("") { "%02x".format(it) }

    val ID = Regex("^[0-9a-f]{16}$")

    fun b64(bytes: ByteArray): String = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)

    fun unb64(text: String): ByteArray? = try { Base64.getUrlDecoder().decode(text) } catch (e: IllegalArgumentException) { null }
}
