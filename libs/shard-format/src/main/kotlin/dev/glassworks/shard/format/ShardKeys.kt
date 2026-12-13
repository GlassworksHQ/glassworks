/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.format

import org.bouncycastle.crypto.params.Ed25519PrivateKeyParameters
import org.bouncycastle.crypto.params.Ed25519PublicKeyParameters
import org.bouncycastle.crypto.signers.Ed25519Signer
import org.bouncycastle.pqc.crypto.slhdsa.SLHDSAKeyGenerationParameters
import org.bouncycastle.pqc.crypto.slhdsa.SLHDSAKeyPairGenerator
import org.bouncycastle.pqc.crypto.slhdsa.SLHDSAParameters
import org.bouncycastle.pqc.crypto.slhdsa.SLHDSAPrivateKeyParameters
import org.bouncycastle.pqc.crypto.slhdsa.SLHDSAPublicKeyParameters
import org.bouncycastle.pqc.crypto.slhdsa.SLHDSASigner
import java.io.File
import java.io.IOException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.PosixFilePermissions
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * A publisher's public key: an Ed25519 key and an SLH-DSA-SHA2-128s key (FIPS 205), the hybrid pair frame bundles are
 * signed with (#1430). A package verifies only when both signatures do. The panel pins a shard to the key of its
 * first install, so this is the publisher's identity.
 *
 * [toString] is the pair as frame bundle keyrings write it, `<ed25519 hex> <slh-dsa hex>`; [parse] reads it back.
 */
public class ShardKey(ed25519: ByteArray, slhDsa: ByteArray) {
    private val ed = ed25519.copyOf()
    private val pq = slhDsa.copyOf()

    init {
        if (ed.size != ED25519_KEY) throw IllegalArgumentException("an Ed25519 public key is $ED25519_KEY bytes")
        if (pq.size != SLH_KEY) throw IllegalArgumentException("an SLH-DSA-SHA2-128s public key is $SLH_KEY bytes")
    }

    /** The Ed25519 public key, 32 bytes. */
    public val ed25519: ByteArray get() = ed.copyOf()

    /** The SLH-DSA-SHA2-128s public key, 32 bytes. */
    public val slhDsa: ByteArray get() = pq.copyOf()

    /**
     * A short name for the pair to show people, so they can compare it with what the publisher posts: the first 16
     * bytes of SHA-256 over both keys, as 8 groups of 4 hex digits (`3f2a 91c0 …`).
     */
    public val fingerprint: String
        get() = hex(MessageDigest.getInstance("SHA-256").digest(ed + pq).copyOf(16)).chunked(4).joinToString(" ")

    /** Whether [ed25519Signature] and [slhDsaSignature] are both this pair's signatures of [message]. */
    public fun verify(message: ByteArray, ed25519Signature: ByteArray, slhDsaSignature: ByteArray): Boolean {
        if (ed25519Signature.size != ED25519_SIG || slhDsaSignature.size != SLH_SIG) return false
        // Both always run, so the time taken doesn't say which half failed.
        return verifyEd25519(ed, message, ed25519Signature) and verifySlhDsa(pq, message, slhDsaSignature)
    }

    /** Whether [other] is the same value. */
    override fun equals(other: Any?): Boolean = other is ShardKey && other.ed.contentEquals(ed) && other.pq.contentEquals(pq)

    /** A hash consistent with [equals]. */
    override fun hashCode(): Int = ed.contentHashCode() * 31 + pq.contentHashCode()

    /** The pair as a keyring line: `<ed25519 hex> <slh-dsa hex>`. */
    override fun toString(): String = "${hex(ed)} ${hex(pq)}"

    /** Sizes, and [parse]. */
    public companion object {
        /** An Ed25519 public key's size. */
        public const val ED25519_KEY: Int = 32

        /** An SLH-DSA-SHA2-128s public key's size. */
        public const val SLH_KEY: Int = 32

        /** An Ed25519 signature's size. */
        public const val ED25519_SIG: Int = 64

        /** An SLH-DSA-SHA2-128s signature's size (FIPS 205). */
        public const val SLH_SIG: Int = 7856

        private val LINE = Regex("^([0-9a-f]{64}) ([0-9a-f]{64})$")

        /** A keyring line, `<ed25519 hex> <slh-dsa hex>` in lowercase, as [toString] writes it; null when [line] isn't one. */
        public fun parse(line: String): ShardKey? = LINE.matchEntire(line)?.let { ShardKey(unhex(it.groupValues[1]), unhex(it.groupValues[2])) }
    }
}

/**
 * A publisher's private key pair, for signing packages ([ShardPackageWriter]). Keep it out of every repository: the
 * Gradle plugin keeps one in the Gradle user home. Lose it and you can't update your shards; leak it and anyone can.
 *
 * On disk it's a small text file ([write], [read]):
 *
 * ```
 * GLASSWORKS-SHARD-KEY 1
 * ed25519 <the 32-byte private key, hex>
 * slh-dsa-sha2-128s <the 64-byte private key, hex>
 * ```
 */
public class ShardSigningKey private constructor(
    private val ed: Ed25519PrivateKeyParameters,
    private val pq: SLHDSAPrivateKeyParameters,
) {
    /** The public half: what packages carry and panels pin. */
    public val publicKey: ShardKey = ShardKey(ed.generatePublicKey().encoded, pq.publicKey)

    /**
     * The Ed25519 and SLH-DSA-SHA2-128s signatures of [message]. Both are deterministic, so signing the same package
     * twice gives the same bytes.
     */
    internal fun sign(message: ByteArray): Pair<ByteArray, ByteArray> {
        val edSig = Ed25519Signer().run {
            init(true, ed)
            update(message, 0, message.size)
            generateSignature()
        }
        // No randomness given: FIPS 205's deterministic variant (opt_rand = PK.seed).
        val pqSig = SLHDSASigner().run {
            init(true, pq)
            generateSignature(message)
        }
        return edSig to pqSig
    }

    /** The key file's text. It holds the private key: write it only where no one else can read it. */
    public fun encode(): String = "$HEADER\ned25519 ${hex(ed.encoded)}\nslh-dsa-sha2-128s ${hex(pq.encoded)}\n"

    /**
     * Writes the key to [file], readable and writable by its owner only (on file systems with owners). The file is
     * created atomically and never replaced: if it's already there, or another build makes it first, this throws.
     */
    public fun write(file: File) {
        file.parentFile?.let { if (!it.isDirectory && !it.mkdirs() && !it.isDirectory) throw IOException("cannot create ${it.path}") }
        val path = file.toPath()
        try {
            if (path.fileSystem.supportedFileAttributeViews().contains("posix")) {
                Files.createFile(path, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")))
            } else {
                Files.createFile(path)
                file.setReadable(false, false); file.setReadable(true, true)
                file.setWritable(false, false); file.setWritable(true, true)
            }
        } catch (e: FileAlreadyExistsException) {
            throw IOException("${file.path} already exists: a signing key is never replaced")
        }
        try {
            Files.newOutputStream(path, StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING).use {
                it.write(encode().toByteArray(Charsets.US_ASCII))
            }
        } catch (e: IOException) {
            file.delete()
            throw e
        }
    }

    /** A short description, for logs. */
    override fun toString(): String = "ShardSigningKey(${publicKey.fingerprint})"

    /** [generate] a new pair, or read one. */
    public companion object {
        private const val HEADER = "GLASSWORKS-SHARD-KEY 1"
        private val ED = Regex("^ed25519 ([0-9a-f]{64})$")
        private val PQ = Regex("^slh-dsa-sha2-128s ([0-9a-f]{128})$")

        /** A new key pair, from [random]. */
        public fun generate(random: SecureRandom = SecureRandom()): ShardSigningKey {
            val seed = ByteArray(32).also(random::nextBytes)
            val gen = SLHDSAKeyPairGenerator().apply { init(SLHDSAKeyGenerationParameters(random, SLHDSAParameters.sha2_128s)) }
            val pq = gen.generateKeyPair().private as SLHDSAPrivateKeyParameters
            return ShardSigningKey(Ed25519PrivateKeyParameters(seed, 0), pq)
        }

        /** The key in [text], as [encode] writes it. Throws [IllegalArgumentException] when it isn't one. */
        public fun decode(text: String): ShardSigningKey {
            val lines = text.removeSuffix("\n").split('\n')
            require(lines.size == 3 && lines[0] == HEADER) { "not a Glassworks shard signing key (no $HEADER line)" }
            val ed = ED.matchEntire(lines[1])?.groupValues?.get(1) ?: throw IllegalArgumentException("no ed25519 line")
            val pq = PQ.matchEntire(lines[2])?.groupValues?.get(1) ?: throw IllegalArgumentException("no slh-dsa-sha2-128s line")
            return ShardSigningKey(Ed25519PrivateKeyParameters(unhex(ed), 0), SLHDSAPrivateKeyParameters(SLHDSAParameters.sha2_128s, unhex(pq)))
        }

        /** The key in [file]. */
        public fun read(file: File): ShardSigningKey = decode(file.readText())
    }
}

/** RFC 8032 Ed25519 (pure) of [message] under the 32-byte public key [pub]. */
internal fun verifyEd25519(pub: ByteArray, message: ByteArray, signature: ByteArray): Boolean = Ed25519Signer().run {
    init(false, Ed25519PublicKeyParameters(pub, 0))
    update(message, 0, message.size)
    verifySignature(signature)
}

/** FIPS 205 SLH-DSA-SHA2-128s, pure, empty context, of [message] under the 32-byte public key [pub]. */
internal fun verifySlhDsa(pub: ByteArray, message: ByteArray, signature: ByteArray): Boolean = SLHDSASigner().run {
    init(false, SLHDSAPublicKeyParameters(SLHDSAParameters.sha2_128s, pub))
    verifySignature(message, signature)
}

internal fun hex(b: ByteArray): String {
    val out = StringBuilder(b.size * 2)
    for (x in b) { val v = x.toInt() and 0xFF; out.append(HEX[v ushr 4]).append(HEX[v and 15]) }
    return out.toString()
}

internal fun unhex(s: String): ByteArray {
    require(s.length % 2 == 0) { "odd hex" }
    return ByteArray(s.length / 2) { i ->
        val hi = Character.digit(s[2 * i], 16)
        val lo = Character.digit(s[2 * i + 1], 16)
        require(hi >= 0 && lo >= 0) { "not hex" }
        ((hi shl 4) or lo).toByte()
    }
}

private const val HEX = "0123456789abcdef"
