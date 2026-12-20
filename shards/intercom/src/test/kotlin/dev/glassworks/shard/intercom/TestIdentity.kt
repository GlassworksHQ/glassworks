/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.intercom

import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec

/** A software P-256 identity for tests: what KeystoreIdentity keeps in the Android Keystore on a panel. */
class TestIdentity(override val id: String = Identity.newId()) : PanelIdentity {
    private val pair = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
    override val publicKey: ByteArray = pair.public.encoded
    override fun sign(data: ByteArray): ByteArray = Signature.getInstance("SHA256withECDSA").run {
        initSign(pair.private)
        update(data)
        sign()
    }
}
