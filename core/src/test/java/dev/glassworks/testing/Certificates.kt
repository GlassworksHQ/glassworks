/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.testing

import java.math.BigInteger
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.cert.X509Certificate
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.Date
import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.asn1.x509.BasicConstraints
import org.bouncycastle.asn1.x509.Extension
import org.bouncycastle.asn1.x509.GeneralName
import org.bouncycastle.asn1.x509.GeneralNames
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder

/** Made-up certificates, for TLS servers in tests. */
object Certificates {
    fun keys(): KeyPair = KeyPairGenerator.getInstance("EC").apply { initialize(256) }.generateKeyPair()

    /** A certificate for [name], signed by [by] with [theirs], good from [from] to [to] days from now. */
    fun certificate(name: String, keys: KeyPair, by: String, theirs: KeyPair, from: Long, to: Long, ca: Boolean = false): X509Certificate {
        fun day(n: Long) = Date.from(Instant.now().plus(n, ChronoUnit.DAYS))
        val b = JcaX509v3CertificateBuilder(X500Name("CN=$by"), BigInteger.valueOf(System.nanoTime()), day(from), day(to), X500Name("CN=$name"), keys.public)
        b.addExtension(Extension.basicConstraints, true, BasicConstraints(ca))
        if (!ca) b.addExtension(Extension.subjectAlternativeName, false, GeneralNames(GeneralName(GeneralName.dNSName, name)))
        return JcaX509CertificateConverter().getCertificate(b.build(JcaContentSignerBuilder("SHA256withECDSA").build(theirs.private)))
    }
}
