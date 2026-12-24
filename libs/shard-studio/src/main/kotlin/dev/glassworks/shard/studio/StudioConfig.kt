/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.studio

import java.io.File
import java.util.Properties

/** What the Gradle plugin tells Studio about the shard, from the properties file it writes (`shardStudio`). */
internal class StudioConfig(
    val id: String,
    val name: String,
    val version: String,
    val main: String,
    val uses: List<String>,
    /** The module's folder. */
    val project: File,
    /** Kotlin and Java source folders. */
    val sources: List<File>,
    val words: File,
    val assets: File,
    val icon: File,
    /** The shard's own libraries: what its package would carry. */
    val libraries: List<File>,
    /** What its code compiles against: Android, the SDK and its libraries. */
    val classpath: List<File>,
    /** The Kotlin compiler. */
    val compiler: List<File>,
    /** Studio's own folder, under the module's build folder. */
    val work: File,
    val port: Int,
) {
    companion object {
        /** The system property that names the file. */
        const val FILE = "shard.studio.config"

        fun read(file: File): StudioConfig {
            val p = Properties().apply { file.inputStream().use { load(it) } }
            fun str(k: String) = p.getProperty(k) ?: error("${file.path} has no $k")
            fun files(k: String) = str(k).split(File.pathSeparator).filter { it.isNotEmpty() }.map(::File)
            return StudioConfig(
                id = str("id"), name = str("name"), version = str("version"), main = str("main"),
                uses = str("uses").split(',').filter { it.isNotEmpty() }, project = File(str("project")), sources = files("sources"),
                words = File(str("words")), assets = File(str("assets")), icon = File(str("icon")), libraries = files("libraries"),
                classpath = files("classpath"), compiler = files("compiler"), work = File(str("work")), port = str("port").toInt(),
            )
        }
    }
}
