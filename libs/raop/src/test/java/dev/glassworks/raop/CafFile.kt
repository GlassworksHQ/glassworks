package dev.glassworks.raop

import java.nio.ByteBuffer

/** Just enough of Apple's CAF to get ALAC packets out: the `kuki` cookie and the `pakt` packet sizes. */
internal class CafFile(val cookie: ByteArray, val data: ByteArray, val packets: List<Pair<Int, Int>>) {
    companion object {
        fun read(b: ByteArray): CafFile {
            val buf = ByteBuffer.wrap(b)
            var o = 8
            var cookie = ByteArray(0)
            var dataOff = 0
            var dataLen = 0
            var sizes = listOf<Int>()
            while (o < b.size) {
                val type = String(b, o, 4, Charsets.US_ASCII)
                var size = buf.getLong(o + 4)
                val body = o + 12
                if (size < 0) size = (b.size - body).toLong()
                when (type) {
                    "kuki" -> cookie = b.copyOfRange(body, body + size.toInt())
                    "data" -> { dataOff = body + 4; dataLen = size.toInt() - 4 } // 4-byte edit count first
                    "pakt" -> {
                        val count = buf.getLong(body).toInt()
                        var p = body + 24
                        sizes = List(count) {
                            var v = 0
                            do { val x = b[p++].toInt() and 0xFF; v = (v shl 7) or (x and 0x7F) } while (x and 0x80 != 0)
                            v
                        }
                    }
                }
                o = body + size.toInt()
            }
            var at = 0
            val packets = sizes.map { s -> (at to s).also { at += s } }
            check(at == dataLen) { "packet sizes $at != data $dataLen" }
            return CafFile(cookie, b.copyOfRange(dataOff, dataOff + dataLen), packets)
        }
    }
}
