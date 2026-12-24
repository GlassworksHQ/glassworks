/* SPDX-License-Identifier: Apache-2.0
 *
 * A Kotlin port of Apple's ALAC decoder (codec/ALACDecoder.cpp, ag_dec.c, dp_dec.c, matrix_dec.c and
 * ALACBitUtilities.c; Copyright (c) 2011 Apple Inc., Apache-2.0), from
 * https://github.com/macosforge/alac at c38887c5c5e64a4b31108733bd79ca9b2496d987. Changes: rewritten
 * in Kotlin for 16-bit output only (what AirPlay sends), with one bit reader that reads past the end as
 * zeros instead of the C code's unchecked 32-bit loads, and C's unsigned and 16-bit wrapping arithmetic
 * spelled out. The licence text is in LICENSES/Apache-2.0.txt and THIRD-PARTY-NOTICES.md. */

package dev.glassworks.raop

/** An ALAC stream's settings: Apple's `ALACSpecificConfig`, or the numbers in AirPlay's `a=fmtp:96` line. */
internal data class AlacConfig(
    val frameLength: Int,
    val bitDepth: Int,
    val pb: Int,
    val mb: Int,
    val kb: Int,
    val channels: Int,
    val maxRun: Int,
    val sampleRate: Int,
) {
    companion object {
        /**
         * AirPlay's `a=fmtp:96 352 0 16 40 10 14 2 255 0 0 44100`: payload type, then the cookie's fields in
         * order (frame length, compatible version, bit depth, pb, mb, kb, channels, max run, max frame bytes,
         * average bit rate, sample rate). Null when it isn't one.
         */
        fun fromFmtp(fmtp: String): AlacConfig? {
            // Each field in its place, checked against what the cookie can hold before it's narrowed.
            val t = fmtp.trim().split(Regex("\\s+"))
            if (t.size < 12 || t.take(12).any { it.toLongOrNull() == null }) return null
            fun field(i: Int, max: Long): Int? = t[i].toLongOrNull()?.takeIf { it in 0..max }?.toInt()
            return AlacConfig(
                frameLength = field(1, 0xFFFFFFFFL / 2) ?: return null,
                bitDepth = field(3, 0xFF) ?: return null, pb = field(4, 0xFF) ?: return null,
                mb = field(5, 0xFF) ?: return null, kb = field(6, 0xFF) ?: return null,
                channels = field(7, 0xFF) ?: return null, maxRun = field(8, 0xFFFF) ?: return null,
                sampleRate = field(11, Int.MAX_VALUE.toLong()) ?: return null,
            )
        }

        /** Apple's 24-byte magic cookie (as in a CAF `kuki` chunk), with or without the `frma`/`alac` atoms before it. */
        fun fromCookie(cookie: ByteArray): AlacConfig? {
            var o = 0
            fun atom(name: String) = cookie.size >= o + 8 && String(cookie, o + 4, 4, Charsets.US_ASCII) == name
            if (atom("frma")) o += 12
            if (atom("alac")) o += 12
            if (cookie.size - o < 24) return null
            fun u8(i: Int) = cookie[o + i].toInt() and 0xFF
            fun u16(i: Int) = (u8(i) shl 8) or u8(i + 1)
            fun u32(i: Int) = (u16(i) shl 16) or u16(i + 2)
            return AlacConfig(
                frameLength = u32(0), bitDepth = u8(5), pb = u8(6), mb = u8(7), kb = u8(8),
                channels = u8(9), maxRun = u16(10), sampleRate = u32(20),
            )
        }
    }
}

/** Thrown for a frame the decoder can't read; the caller drops that frame. */
internal class AlacException(message: String) : Exception(message)

/**
 * Decodes ALAC frames to interleaved signed 16-bit PCM. 16-bit streams only (AirPlay's), mono or stereo.
 * One instance per stream, not thread-safe: it keeps its work buffers between frames.
 */
internal class AlacDecoder(val config: AlacConfig) {
    init {
        require(config.bitDepth == 16) { "only 16-bit ALAC is supported, got ${config.bitDepth}" }
        require(config.channels in 1..2) { "only mono or stereo ALAC is supported, got ${config.channels}" }
        require(config.frameLength in 1..65536) { "bad ALAC frame length ${config.frameLength}" }
    }

    private val n = config.frameLength
    private val mixU = IntArray(n)
    private val mixV = IntArray(n)
    private val predictor = IntArray(n)
    private val coefsU = IntArray(32)
    private val coefsV = IntArray(32)

    /**
     * Decodes one frame from [data] (from [offset], [length] bytes) into [out] as interleaved samples, and
     * returns the number of frames (samples per channel). [out] needs `frameLength * channels` room.
     */
    fun decode(data: ByteArray, offset: Int, length: Int, out: ShortArray): Int {
        val ch = config.channels
        require(out.size >= n * ch) { "output too small" }
        val bits = BitReader(data, offset, length)
        var channel = 0
        var samples = n
        while (true) {
            if (bits.atEnd()) throw AlacException("ran off the end of the frame")
            when (bits.read(3)) {
                ID_SCE, ID_LFE -> {
                    bits.read(4) // element instance tag
                    if (bits.read(12) != 0) throw AlacException("bad element header")
                    val header = bits.read(4)
                    val partial = header ushr 3
                    val shifted = (header ushr 1) and 3
                    if (shifted == 3) throw AlacException("bad shift")
                    val escape = header and 1
                    val chanBits = config.bitDepth - shifted * 8
                    if (partial != 0) samples = checkSamples(bits.read(32))
                    if (escape == 0) {
                        bits.read(8); bits.read(8) // mix bits and res: no mixing for one channel
                        val (modeU, denShiftU) = bits.read(8).let { it ushr 4 to (it and 0xF) }
                        val (pbFactorU, numU) = bits.read(8).let { it ushr 5 to (it and 0x1F) }
                        for (i in 0 until numU) coefsU[i] = bits.read(16).toShort().toInt()
                        if (shifted != 0) bits.skip(shifted * 8 * samples)
                        decompress(bits, samples, chanBits, pbFactorU)
                        predict(modeU, mixU, samples, coefsU, numU, chanBits, denShiftU)
                    } else {
                        readVerbatim(bits, samples, chanBits, mixU, null)
                    }
                    if (channel < ch) {
                        var j = channel
                        for (i in 0 until samples) { out[j] = mixU[i].toShort(); j += ch }
                    }
                    channel += 1
                }
                ID_CPE -> {
                    if (channel + 2 > ch) break
                    bits.read(4)
                    if (bits.read(12) != 0) throw AlacException("bad element header")
                    val header = bits.read(4)
                    val partial = header ushr 3
                    val shifted = (header ushr 1) and 3
                    if (shifted == 3) throw AlacException("bad shift")
                    val escape = header and 1
                    val chanBits = config.bitDepth - shifted * 8 + 1
                    if (partial != 0) samples = checkSamples(bits.read(32))
                    var mixBits = 0
                    var mixRes = 0
                    if (escape == 0) {
                        mixBits = bits.read(8)
                        mixRes = bits.read(8).toByte().toInt()
                        val (modeU, denShiftU) = bits.read(8).let { it ushr 4 to (it and 0xF) }
                        val (pbFactorU, numU) = bits.read(8).let { it ushr 5 to (it and 0x1F) }
                        for (i in 0 until numU) coefsU[i] = bits.read(16).toShort().toInt()
                        val (modeV, denShiftV) = bits.read(8).let { it ushr 4 to (it and 0xF) }
                        val (pbFactorV, numV) = bits.read(8).let { it ushr 5 to (it and 0x1F) }
                        for (i in 0 until numV) coefsV[i] = bits.read(16).toShort().toInt()
                        if (shifted != 0) bits.skip(shifted * 8 * 2 * samples)
                        decompress(bits, samples, chanBits, pbFactorU)
                        predict(modeU, mixU, samples, coefsU, numU, chanBits, denShiftU)
                        decompress(bits, samples, chanBits, pbFactorV)
                        predict(modeV, mixV, samples, coefsV, numV, chanBits, denShiftV)
                    } else {
                        readVerbatim(bits, samples, config.bitDepth, mixU, mixV)
                    }
                    unmix16(samples, mixBits, mixRes, out, channel, ch)
                    channel += 2
                }
                ID_CCE, ID_PCE -> throw AlacException("unsupported element")
                ID_DSE -> {
                    bits.read(4)
                    val align = bits.read(1)
                    var count = bits.read(8)
                    if (count == 255) count += bits.read(8)
                    if (align != 0) bits.byteAlign()
                    bits.skip(count * 8)
                }
                ID_FIL -> {
                    var count = bits.read(4)
                    if (count == 15) count += bits.read(8) - 1
                    bits.skip(count * 8)
                }
                ID_END -> { bits.byteAlign(); break }
            }
            if (bits.overrun()) throw AlacException("ran off the end of the frame")
            if (channel >= ch) break
        }
        // Channels the frame didn't carry are silent.
        for (c in channel until ch) { var j = c; for (i in 0 until samples) { out[j] = 0; j += ch } }
        return samples
    }

    private fun checkSamples(s: Int): Int {
        if (s <= 0 || s > n) throw AlacException("bad partial frame length $s")
        return s
    }

    private fun readVerbatim(bits: BitReader, samples: Int, chanBits: Int, u: IntArray, v: IntArray?) {
        val shift = 32 - chanBits
        for (i in 0 until samples) {
            u[i] = (bits.read(chanBits) shl shift) shr shift
            if (v != null) v[i] = (bits.read(chanBits) shl shift) shr shift
        }
    }

    /** `dyn_decomp`: the adaptive Golomb residuals into [predictor]. */
    private fun decompress(bits: BitReader, samples: Int, maxSize: Int, pbFactor: Int) {
        val pb = (config.pb * pbFactor) / 4
        val kb = config.kb
        val wb = (1 shl kb) - 1
        var mb = config.mb.toLong()
        var zmode = 0L
        var c = 0
        while (c < samples) {
            if (bits.atEnd()) throw AlacException("residuals ran off the end")
            var k = lg3a((mb ushr QBSHIFT).toInt())
            if (k > kb) k = kb
            val m = (1 shl k) - 1
            val nn = readResidual(bits, m, k, maxSize).toLong()
            val ndecode = (nn + zmode) and 0xFFFFFFFFL
            val del = ((ndecode + 1) ushr 1) * (if (ndecode and 1L != 0L) -1 else 1)
            predictor[c++] = del.toInt()
            mb = (pb * (nn + zmode) + mb - (((pb * mb) and 0xFFFFFFFFL) ushr QBSHIFT)) and 0xFFFFFFFFL
            if (nn > N_MAX_MEAN_CLAMP) mb = N_MEAN_CLAMP_VAL
            zmode = 0
            if (((mb shl MMULSHIFT) and 0xFFFFFFFFL) < QB && c < samples) {
                zmode = 1
                val kz = Integer.numberOfLeadingZeros(mb.toInt()) - BITOFF + ((mb + MOFF) ushr MDENSHIFT).toInt()
                val mz = ((1 shl kz) - 1) and wb
                val run = readRun(bits, mz, kz)
                if (c + run > samples) throw AlacException("zero run past the frame")
                for (j in 0 until run) predictor[c++] = 0
                if (run >= 65535) zmode = 0
                mb = 0
            }
        }
    }

    /** `dyn_get_32bit`. */
    private fun readResidual(bits: BitReader, m: Int, k: Int, maxBits: Int): Int {
        val prefix = bits.countOnes(MAX_PREFIX_32)
        if (prefix >= MAX_PREFIX_32) return bits.read(maxBits)
        bits.skip(1)
        if (k == 1) return prefix
        val v = bits.peek(k)
        bits.skip(k - 1)
        var result = prefix * m
        if (v >= 2) { result += v - 1; bits.skip(1) }
        return result
    }

    /** `dyn_get`: the length of a run of zeros. */
    private fun readRun(bits: BitReader, m: Int, k: Int): Int {
        val prefix = bits.countOnes(MAX_PREFIX_16)
        if (prefix >= MAX_PREFIX_16) return bits.read(MAX_DATATYPE_BITS_16)
        bits.skip(1)
        val v = bits.peek(k)
        bits.skip(k)
        return if (v < 2) { bits.unskip(1); prefix * m } else prefix * m + v - 1
    }

    /** `unpc_block`, run once or (mode != 0) twice as the C code does. */
    private fun predict(mode: Int, out: IntArray, samples: Int, coefs: IntArray, num: Int, chanBits: Int, denShift: Int) {
        if (mode != 0) unpc(predictor, predictor, samples, coefs, 31, chanBits, 0)
        unpc(predictor, out, samples, coefs, num, chanBits, denShift)
    }

    private fun unmix16(samples: Int, mixBits: Int, mixRes: Int, out: ShortArray, channel: Int, stride: Int) {
        var j = channel
        if (mixRes != 0) {
            for (i in 0 until samples) {
                val l = mixU[i] + mixV[i] - ((mixRes * mixV[i]) shr mixBits)
                out[j] = l.toShort(); out[j + 1] = (l - mixV[i]).toShort(); j += stride
            }
        } else {
            for (i in 0 until samples) { out[j] = mixU[i].toShort(); out[j + 1] = mixV[i].toShort(); j += stride }
        }
    }

    internal companion object {
        const val ID_SCE = 0; const val ID_CPE = 1; const val ID_CCE = 2; const val ID_LFE = 3
        const val ID_DSE = 4; const val ID_PCE = 5; const val ID_FIL = 6; const val ID_END = 7

        private const val QBSHIFT = 9
        private const val QB = 1L shl QBSHIFT
        private const val MMULSHIFT = 2
        private const val MDENSHIFT = QBSHIFT - MMULSHIFT - 1
        private const val MOFF = 1L shl (MDENSHIFT - 2)
        private const val BITOFF = 24
        private const val MAX_PREFIX_16 = 9
        private const val MAX_PREFIX_32 = 9
        private const val MAX_DATATYPE_BITS_16 = 16
        private const val N_MAX_MEAN_CLAMP = 0xFFFFL
        private const val N_MEAN_CLAMP_VAL = 0xFFFFL

        private fun lg3a(x: Int): Int = 31 - Integer.numberOfLeadingZeros(x + 3)

        private fun signOf(i: Int): Int = ((-i) ushr 31) or (i shr 31)

        /** `unpc_block`: the adaptive FIR predictor. [coefs] are int16 values and wrap like them. */
        fun unpc(pc: IntArray, out: IntArray, num: Int, coefs: IntArray, numActive: Int, chanBits: Int, denShift: Int) {
            val chanShift = 32 - chanBits
            out[0] = pc[0]
            if (numActive == 0) {
                if (num > 1 && pc !== out) System.arraycopy(pc, 1, out, 1, num - 1)
                return
            }
            if (numActive == 31) {
                var prev = out[0]
                for (j in 1 until num) { prev = ((pc[j] + prev) shl chanShift) shr chanShift; out[j] = prev }
                return
            }
            val denHalf = if (denShift == 0) 0 else 1 shl (denShift - 1)
            for (j in 1..minOf(numActive, num - 1)) out[j] = ((pc[j] + out[j - 1]) shl chanShift) shr chanShift
            val lim = numActive + 1
            for (j in lim until num) {
                var sum = 0
                val p = j - 1
                val top = out[j - lim]
                for (k in 0 until numActive) sum += coefs[k] * (out[p - k] - top)
                var del = pc[j]
                var del0 = del
                val sg = signOf(del)
                del += top + ((sum + denHalf) shr denShift)
                out[j] = (del shl chanShift) shr chanShift
                if (sg > 0) {
                    for (k in numActive - 1 downTo 0) {
                        val dd = top - out[p - k]
                        val sgn = signOf(dd)
                        coefs[k] = (coefs[k] - sgn).toShort().toInt()
                        del0 -= (numActive - k) * ((sgn * dd) shr denShift)
                        if (del0 <= 0) break
                    }
                } else if (sg < 0) {
                    for (k in numActive - 1 downTo 0) {
                        val dd = top - out[p - k]
                        val sgn = -signOf(dd)
                        coefs[k] = (coefs[k] - sgn).toShort().toInt()
                        del0 -= (numActive - k) * ((sgn * dd) shr denShift)
                        if (del0 >= 0) break
                    }
                }
            }
        }
    }
}

/** MSB-first bit reader over a byte range. Reads past the end return zeros; [overrun] tells. */
internal class BitReader(private val data: ByteArray, private val start: Int, private val length: Int) {
    private var pos = 0L // bits from start
    private val endBits = length.toLong() * 8

    fun atEnd() = pos >= endBits
    fun overrun() = pos > endBits

    private fun bit(at: Long): Int {
        if (at >= endBits) return 0
        val b = data[start + (at ushr 3).toInt()].toInt()
        return (b ushr (7 - (at and 7).toInt())) and 1
    }

    /** The next [n] bits (0..32) without moving. */
    fun peek(n: Int): Int {
        var v = 0L
        var at = pos
        var left = n
        // Whole bytes where aligned, bits elsewhere.
        while (left > 0) {
            if ((at and 7) == 0L && left >= 8 && at + 8 <= endBits) {
                v = (v shl 8) or (data[start + (at ushr 3).toInt()].toLong() and 0xFF)
                at += 8; left -= 8
            } else {
                v = (v shl 1) or bit(at).toLong()
                at++; left--
            }
        }
        return v.toInt()
    }

    fun read(n: Int): Int { val v = peek(n); pos += n; return v }

    fun skip(n: Int) { pos += n }

    fun unskip(n: Int) { pos -= n }

    fun byteAlign() { pos = (pos + 7) and 7L.inv() }

    /** Counts leading one bits, up to [max]; moves past them. */
    fun countOnes(max: Int): Int {
        var c = 0
        while (c < max && bit(pos) == 1) { c++; pos++ }
        return c
    }
}
