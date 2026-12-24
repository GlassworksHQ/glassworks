package dev.glassworks.raop

import java.math.BigInteger
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * An SRP-6a group: the safe prime [n], the generator [g] and the hash, by its `MessageDigest` name.
 *
 * @property n the prime modulus.
 * @property g the generator.
 * @property hash the hash function's JCA name, for example `SHA-512`.
 */
internal class SrpGroup(val n: BigInteger, val g: BigInteger, val hash: String) {
    /** Bytes in [n]: every padded value is this long. */
    val length: Int = (n.bitLength() + 7) / 8

    /** The multiplier, `k = H(N | PAD(g))` (RFC 5054). */
    val k: BigInteger = int(digest(bytes(n), pad(g)))

    /** `H(N) xor H(g)`, the first term of the client's proof. */
    internal val hnXorHg: ByteArray = bytes(int(digest(bytes(n))).xor(int(digest(bytes(g)))))

    /** [v] as [length] big-endian bytes. */
    fun pad(v: BigInteger): ByteArray {
        val b = bytes(v)
        require(b.size <= length) { "value wider than N" }
        return ByteArray(length - b.size) + b
    }

    /** The hash of [parts], one after another. */
    fun digest(vararg parts: ByteArray): ByteArray =
        MessageDigest.getInstance(hash).run { parts.forEach { update(it) }; digest() }

    companion object {
        /** RFC 5054's 1024-bit group with SHA-1: the group its test vectors use. */
        val RFC5054_1024_SHA1 = SrpGroup(
            BigInteger(
                "EEAF0AB9ADB38DD69C33F80AFA8FC5E86072618775FF3C0B9EA2314C9C256576D674DF7496EA81D3383B4813D692C6E0E0D5D8E2" +
                    "50B98BE48E495C1D6089DAD15DC7D7B46154D6B6CE8EF4AD69B15D4982559B297BCF1885C529F566660E57EC68EDBC3C" +
                    "05726CC02FD4CBF4976EAA9AFD5138FE8376435B9FC61D2FC0EB06E3",
                16,
            ),
            BigInteger.valueOf(2),
            "SHA-1",
        )

        /** RFC 5054's 3072-bit group with SHA-512: HomeKit's pair-setup group. */
        val RFC5054_3072_SHA512 = SrpGroup(
            BigInteger(
                "FFFFFFFFFFFFFFFFC90FDAA22168C234C4C6628B80DC1CD129024E088A67CC74020BBEA63B139B22514A08798E3404DDEF9519B3" +
                    "CD3A431B302B0A6DF25F14374FE1356D6D51C245E485B576625E7EC6F44C42E9A637ED6B0BFF5CB6F406B7EDEE386BFB5A" +
                    "899FA5AE9F24117C4B1FE649286651ECE45B3DC2007CB8A163BF0598DA48361C55D39A69163FA8FD24CF5F83655D23DCA3" +
                    "AD961C62F356208552BB9ED529077096966D670C354E4ABC9804F1746C08CA18217C32905E462E36CE3BE39E772C180E86" +
                    "039B2783A2EC07A28FB5C55DF06F4C52C9DE2BCBF6955817183995497CEA956AE515D2261898FA051015728E5A8AAAC42D" +
                    "AD33170D04507A33A85521ABDF1CBA64ECFB850458DBEF0A8AEA71575D060C7DB3970F85A6E1E4C7ABF5AE8CDB0933D71E" +
                    "8C94E04A25619DCEE3D2261AD2EE6BF12FFA06D98A0864D87602733EC86A64521F2B18177B200CBBE117577A615D6C7709" +
                    "88C0BAD946E208E24FA074E5AB3143DB5BFCE0FD108E4B82D120A93AD2CAFFFFFFFFFFFFFFFF",
                16,
            ),
            BigInteger.valueOf(5),
            "SHA-512",
        )

        /** [v]'s big-endian bytes, without the sign byte [BigInteger.toByteArray] can add. */
        fun bytes(v: BigInteger): ByteArray {
            val b = v.toByteArray()
            return if (b.size > 1 && b[0] == 0.toByte()) b.copyOfRange(1, b.size) else b
        }

        /** [b] as an unsigned big-endian integer. */
        fun int(b: ByteArray): BigInteger = BigInteger(1, b)
    }
}

/**
 * The server half of SRP-6a (RFC 2945, RFC 5054), as HomeKit pair-setup uses it.
 *
 * The client's proof is `M1 = H(H(N) xor H(g) | H(I) | s | A | B | K)`, and the server's `M2 = H(A | M1 | K)`, with
 * `K = H(S)`. `A`, `B`, `S` and the two first terms go in without padding; the salt goes in as sent. `k` and `u` pad
 * to the length of N. That's what HomeKit accessories, Apple's receivers, pair_ap and pyatv's srptools agree on.
 * Bouncy Castle's `SRP6Server` computes M1 differently, so this is written on [BigInteger].
 *
 * @param group the group and hash.
 * @param username the SRP identity, `Pair-Setup` for HomeKit.
 * @param password the PIN or password.
 * @param salt the salt sent to the client.
 * @param privateKey the server's secret `b`.
 */
internal class SrpServer(
    private val group: SrpGroup,
    private val username: String,
    password: String,
    val salt: ByteArray,
    private val privateKey: BigInteger,
) {
    /** The password verifier, `v = g^x` with `x = H(s | H(I | ":" | P))`. */
    internal val verifier: BigInteger

    /** The server's public value, `B = k*v + g^b mod N`. */
    internal val serverPublic: BigInteger

    /** The session key `K = H(S)`, once [verifyClient] has accepted the client's proof. */
    var sessionKey: ByteArray? = null
        private set

    init {
        val inner = group.digest("$username:$password".toByteArray(Charsets.UTF_8))
        val x = SrpGroup.int(group.digest(salt, inner))
        verifier = group.g.modPow(x, group.n)
        serverPublic = group.k.multiply(verifier).add(group.g.modPow(privateKey, group.n)).mod(group.n)
    }

    /** [serverPublic] padded to the length of N, as HomeKit sends it. */
    val publicKey: ByteArray get() = group.pad(serverPublic)

    /** The scrambling parameter, `u = H(PAD(A) | PAD(B))`. */
    internal fun scrambler(clientPublic: BigInteger): BigInteger =
        SrpGroup.int(group.digest(group.pad(clientPublic), group.pad(serverPublic)))

    /** The shared secret, `S = (A * v^u)^b mod N`. */
    internal fun premasterSecret(clientPublic: BigInteger): BigInteger {
        val u = scrambler(clientPublic)
        return clientPublic.multiply(verifier.modPow(u, group.n)).mod(group.n).modPow(privateKey, group.n)
    }

    /**
     * Checks the client's public value [clientPublic] (`A`) and proof [clientProof] (`M1`). Returns the server's proof
     * (`M2`) and sets [sessionKey] when they verify; null when they don't, or when `A` is unsafe (0 mod N, or u = 0).
     */
    fun verifyClient(clientPublic: ByteArray, clientProof: ByteArray): ByteArray? {
        if (clientPublic.isEmpty() || clientPublic.size > group.length) return null
        val a = SrpGroup.int(clientPublic)
        if (a.signum() == 0 || a >= group.n) return null // A mod N = 0 would make S known to anyone
        if (scrambler(a).signum() == 0) return null
        val key = group.digest(SrpGroup.bytes(premasterSecret(a)))
        val hi = SrpGroup.bytes(SrpGroup.int(group.digest(username.toByteArray(Charsets.UTF_8))))
        val expected = group.digest(group.hnXorHg, hi, salt, SrpGroup.bytes(a), SrpGroup.bytes(serverPublic), key)
        if (!MessageDigest.isEqual(expected, clientProof)) return null
        sessionKey = key
        return group.digest(SrpGroup.bytes(a), expected, key)
    }

    companion object {
        /** A server with a fresh 16-byte salt and a 512-bit secret from [random]. */
        fun create(group: SrpGroup, username: String, password: String, random: SecureRandom): SrpServer {
            val salt = ByteArray(16).also { random.nextBytes(it) }
            val b = BigInteger(1, ByteArray(64).also { random.nextBytes(it) })
            return SrpServer(group, username, password, salt, b)
        }
    }
}
