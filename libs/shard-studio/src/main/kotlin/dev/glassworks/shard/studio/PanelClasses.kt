/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.studio

import java.io.File
import java.net.URLClassLoader

/**
 * What a shard sees of a panel, and nothing else, so a class that wouldn't load on one doesn't load here either: the
 * SDK's package, esphome-api's, Kotlin's standard library, Java and Android.
 */
internal class PanelClasses(private val studio: ClassLoader) : ClassLoader(null) {
    override fun findClass(name: String): Class<*> {
        if (!visible(name)) throw ClassNotFoundException("$name isn't something a panel gives a shard. If it's a library's, declare it with implementation.")
        return studio.loadClass(name)
    }

    companion object {
        private val ANDROID = listOf("java.", "javax.", "android.", "dalvik.", "org.json.", "org.xml.", "org.w3c.", "org.xmlpull.")

        fun visible(name: String): Boolean = when {
            ANDROID.any { name.startsWith(it) } || name.startsWith("kotlin.") || name.startsWith("org.jetbrains.annotations.") -> true
            name.startsWith("dev.glassworks.esphome.") -> !name.startsWith("dev.glassworks.esphome.android.")
            // Only the SDK's own package: a shard may be named under it, as the template is.
            name.startsWith(SDK) -> '.' !in name.removePrefix(SDK)
            else -> false
        }

        private const val SDK = "dev.glassworks.shard."

        /** A loader for one version of the shard: its [classes] and its [libraries]. */
        fun shard(classes: File, libraries: List<File>, studio: ClassLoader): URLClassLoader =
            URLClassLoader((listOf(classes) + libraries).map { it.toURI().toURL() }.toTypedArray(), PanelClasses(studio))
    }
}
