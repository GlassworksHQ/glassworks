/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.check

import java.io.IOException

/** A method a dex file names: [owner] and [descriptor] in JVM form, `Ljava/net/URL;` and `(I)V`. */
internal data class MethodRef(val owner: String, val name: String, val descriptor: String)

/** A field a dex file names: [owner] in JVM form. */
internal data class FieldRef(val owner: String, val name: String)

/** A class a dex file defines. */
internal class DexClass(
    val name: String,
    val superclass: String?,
    val interfaces: List<String>,
    /** Whether another class can make one without arguments: it's public, not abstract, and so is a constructor that takes none. */
    val canBeMade: Boolean,
)

/**
 * What a `classes.dex` defines and names, from its tables alone: the classes it has, and every type, method, field and string
 * its code can mention. Nothing in it is run. A file that points outside itself throws [IOException], and so does one whose
 * tables point at the same bytes again and again, which would take more memory than it's worth.
 */
internal class DexFile(private val dex: ByteArray) {
    val strings: List<String>
    val types: List<String>
    val fields: List<FieldRef>
    val methods: List<MethodRef>
    val classes: List<DexClass>

    /** What's left of the bytes its strings and class data may take: each has its own, so not more than the file. */
    private var bytes = dex.size

    /** What's left of the characters and entries its lists of types may take, which many methods share. */
    private var listed = MAX_LISTED

    init {
        try {
            if (dex.size < HEADER || String(dex, 0, 4, Charsets.ISO_8859_1) != "dex\n") throw IOException("not a dex file")
            if (u32(0x20) != dex.size) throw IOException("a dex file that isn't the length it says")
            strings = table(0x38, 4) { string(u32(it)) }
            types = table(0x40, 4) { strings[u32(it)] }
            val protos = table(0x48, 12) { at ->
                val takes = typeList(u32(at + 8))
                val gives = types[u32(at + 4)]
                spend(takes.sumOf { it.length.toLong() } + gives.length)
                "(${takes.joinToString("")})$gives"
            }
            fields = table(0x50, 8) { at -> FieldRef(types[u16(at)], strings[u32(at + 4)]) }
            methods = table(0x58, 8) { at -> MethodRef(types[u16(at)], strings[u32(at + 4)], protos[u16(at + 2)]) }
            classes = table(0x60, 32) { at ->
                val name = types[u32(at)]
                DexClass(name, u32(at + 8).takeIf { it != NO_INDEX }?.let { types[it] }, typeList(u32(at + 12)), u32(at + 4) and (PUBLIC or INTERFACE or ABSTRACT) == PUBLIC && publicConstructor(u32(at + 24)))
            }
        } catch (e: IndexOutOfBoundsException) {
            throw IOException("a dex file that points outside itself", e)
        }
    }

    private fun u8(at: Int) = dex[at].toInt() and 0xFF
    private fun u16(at: Int) = u8(at) or (u8(at + 1) shl 8)
    private fun u32(at: Int) = u16(at) or (u16(at + 2) shl 16)

    /** The table whose size and offset are at [header], its rows [width] bytes each. */
    private fun <T> table(header: Int, width: Int, row: (Int) -> T): List<T> {
        val size = u32(header)
        val from = u32(header + 4)
        if (size < 0 || from < 0 || size.toLong() * width + from > dex.size) throw IOException("a dex file that points outside itself")
        return List(size) { row(from + it * width) }
    }

    private fun typeList(at: Int): List<String> = 
        if (at == 0) emptyList() else List(count(u32(at)).also { spend(it.toLong()) }) { types[u16(at + 4 + 2 * it)] }

    private fun spend(n: Long) { if (n > listed) throw IOException("a dex file that repeats itself") else listed -= n }
    private fun read(n: Int) { if (n > bytes) throw IOException("a dex file that repeats itself") else bytes -= n }

    private fun count(n: Int) = if (n in 0..0xFFFF) n else throw IOException("a dex file that points outside itself")

    /** Modified UTF-8, after its length: close enough to UTF-8 for names, and for the ASCII the checks look for. */
    private fun string(at: Int): String {
        var from = at
        while (u8(from) and 0x80 != 0) from++
        from++
        var end = from
        while (dex[end].toInt() != 0) end++
        read(end - at)
        return String(dex, from, end - from, Charsets.UTF_8)
    }

    /** Whether the class_data at [data] has a public `<init>()`. */
    private fun publicConstructor(data: Int): Boolean {
        if (data == 0) return false
        var at = data
        fun leb(): Int {
            var value = 0
            var shift = 0
            while (true) {
                read(1)
                val b = u8(at++)
                value = value or ((b and 0x7F) shl shift)
                if (b and 0x80 == 0) return value
                shift += 7
                if (shift > 28) throw IOException("a dex file with a broken number")
            }
        }
        val fields = leb() + leb()
        val direct = leb()
        leb() // virtual methods, after the direct ones
        repeat(fields) { leb(); leb() }
        var index = 0
        repeat(direct) {
            index += leb()
            val access = leb()
            leb()
            val m = methods[index]
            if (m.name == "<init>" && m.descriptor == "()V" && access and PUBLIC != 0) return true
        }
        return false
    }

    private companion object {
        const val HEADER = 0x70
        const val NO_INDEX = -1
        const val PUBLIC = 1
        const val INTERFACE = 0x200
        const val ABSTRACT = 0x400
        const val MAX_LISTED = 1L shl 26
    }
}
