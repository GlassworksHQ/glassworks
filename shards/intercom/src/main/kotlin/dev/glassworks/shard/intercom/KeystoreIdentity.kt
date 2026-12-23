/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.intercom

import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.Signature
import java.security.spec.ECGenParameterSpec

/**
 * This panel's identity on a device (#2289): an EC P-256 key made once in the Android Keystore, which never lets the
 * private half out, and a random [id] kept in the shard's prefs. Removing the shard or the app makes new ones. Both
 * are made on first use, off the main thread.
 */
class KeystoreIdentity(private val prefs: SharedPreferences) : PanelIdentity {
    override val id: String by lazy {
        prefs.getString(ID, null)?.takeIf(Identity.ID::matches)
            ?: Identity.newId().also { prefs.edit().putString(ID, it).commit() }
    }

    private val store: KeyStore by lazy { KeyStore.getInstance(PROVIDER).apply { load(null) } }

    private val privateKey: PrivateKey by lazy {
        (store.getKey(ALIAS, null) as? PrivateKey) ?: run {
            KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, PROVIDER).apply {
                initialize(
                    KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY)
                        .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
                        .setDigests(KeyProperties.DIGEST_SHA256)
                        .build(),
                )
            }.generateKeyPair().private
        }
    }

    override val publicKey: ByteArray by lazy {
        privateKey // made first if it isn't there
        store.getCertificate(ALIAS).publicKey.encoded
    }

    override fun sign(data: ByteArray): ByteArray = Signature.getInstance("SHA256withECDSA").run {
        initSign(privateKey)
        update(data)
        sign()
    }

    /** Forgets this panel's identity: the shard's removal does it for the prefs; this drops the key too. */
    fun forget() {
        runCatching { store.deleteEntry(ALIAS) }
        prefs.edit().remove(ID).commit()
    }

    private companion object {
        const val PROVIDER = "AndroidKeyStore"
        const val ALIAS = "glassworks.shard.intercom.identity"
        const val ID = "panel_id"
    }
}
