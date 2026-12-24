/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.check

import com.android.tools.r8.D8
import com.android.tools.r8.D8Command
import com.android.tools.r8.OutputMode
import dev.glassworks.shard.format.ShardManifest
import dev.glassworks.shard.format.ShardPackageWriter
import dev.glassworks.shard.format.ShardSigningKey
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import kotlin.reflect.KClass

/** Real packages from the fixture classes: dexed by D8, signed, and opened again by the check. */
internal object Packages {
    private val key by lazy { ShardSigningKey.generate() }

    fun report(
        main: KClass<*>, vararg more: KClass<*>, uses: List<String> = emptyList(), requires: List<String> = emptyList(), accept: List<String> = emptyList(),
        minSdk: Int = 26, apiVersion: Int = 1, files: Map<String, ByteArray> = emptyMap(),
    ): Report {
        val dir = Files.createTempDirectory("shard-check").toFile()
        try {
            val classes = (listOf(main) + more).map { c ->
                val url = checkNotNull(c.java.getResource("/" + c.java.name.replace('.', '/') + ".class")) { "no class file for $c" }
                File(dir, c.java.name + ".class").apply { writeBytes(url.readBytes()) }
            }
            D8.run(
                D8Command.builder().addProgramFiles(classes.map { it.toPath() }).setMinApiLevel(26).setDisableDesugaring(true)
                    .setOutput(dir.toPath(), OutputMode.DexIndexed).build(),
            )
            val content = mapOf("icon.svg" to "<svg/>".toByteArray(), "words/en.json" to "{}".toByteArray()) + files
            val packed = LinkedHashMap<String, File>()
            packed["classes.dex"] = File(dir, "classes.dex")
            for ((path, bytes) in content) packed[path] = File(dir, "f${packed.size}").apply { writeBytes(bytes) }
            val abis = files.keys.filter { it.startsWith("lib/") }.map { it.split('/')[1] }.distinct()
            val manifest = ShardManifest("test", "Test", "1.0.0", "Example", main.java.name, apiVersion, "1.2.0", minSdk, abis, uses)
            val gwp = File(dir, "test.gwp")
            ShardPackageWriter.write(gwp, manifest, packed, key)
            return ShardCheck.check(gwp, requires, accept)
        } finally {
            dir.deleteRecursively()
        }
    }

    /** The smallest 64-bit library with one segment aligned to [align], built for [machine], that imports [imports]. */
    fun elf(align: Long = 16_384, machine: Int = 183, imports: List<String> = emptyList()): ByteArray {
        val names = ByteArray(1) + imports.flatMap { (it + "\u0000").toByteArray().toList() }.toByteArray()
        val symbols = 64 + 56
        val strings = symbols + 24 * (imports.size + 1)
        val sections = strings + names.size
        val b = ByteBuffer.allocate(sections + 2 * 64).order(ByteOrder.LITTLE_ENDIAN)
        b.putInt(0, 0x464C457F).put(4, 2).put(5, 1).putShort(18, machine.toShort())
        b.putLong(32, 64).putLong(40, sections.toLong())
        b.putShort(54, 56).putShort(56, 1).putShort(58, 64).putShort(60, 2)
        b.putInt(64, 1).putLong(64 + 48, align)
        var name = 1
        imports.forEachIndexed { n, s -> b.putInt(symbols + 24 * (n + 1), name); name += s.length + 1 }
        names.forEachIndexed { n, c -> b.put(strings + n, c) }
        b.putInt(sections + 4, 11).putLong(sections + 24, symbols.toLong()).putLong(sections + 32, 24L * (imports.size + 1)).putInt(sections + 40, 1)
        b.putLong(sections + 64 + 24, strings.toLong()).putLong(sections + 64 + 32, names.size.toLong())
        return b.array()
    }
}
