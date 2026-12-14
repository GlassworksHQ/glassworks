/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.shards

import dalvik.system.DexClassLoader
import dev.glassworks.shard.Shard
import java.io.File
import java.io.IOException

/**
 * What a shard's code sees of the panel (docs/design/shards/README.md, "Loading"): the SDK's package, esphome-api's
 * and Kotlin's standard library, which are the whole contract between them, and nothing else of the app. Bouncy
 * Castle, the core, the panes and every other library stay private to the panel, so changing one never breaks a shard;
 * a shard that needs one packs its own copy. `java.*` and Android's own classes come from [boot].
 *
 * Only the SDK's own package is visible, not the packages under it: the core's package-format reader
 * (`dev.glassworks.shard.format`) is the panel's. esphome-api's Android helpers (`dev.glassworks.esphome.android`)
 * are the panel's too.
 */
class ShardParentLoader(
    /** The app's class loader, which has the SDK, esphome-api and Kotlin's standard library. */
    private val app: ClassLoader,
    /** The platform's classes: Android's boot class loader on a panel. */
    boot: ClassLoader?,
) : ClassLoader(boot) {
    override fun findClass(name: String): Class<*> {
        if (!visible(name)) throw ClassNotFoundException("$name isn't part of the shard SDK")
        return app.loadClass(name)
    }

    companion object {
        /** The packages a shard sees, exactly; Kotlin's are by prefix. */
        private val PACKAGES = setOf("dev.glassworks.shard", "dev.glassworks.esphome")

        /** Whether a shard may load class [name] from the panel. */
        fun visible(name: String): Boolean = name.startsWith("kotlin.") || name.substringBeforeLast('.', "") in PACKAGES
    }
}

/**
 * Loads an installed shard ([ShardStore.Installed]): one [DexClassLoader] per shard, over its dex files, with its native
 * libraries from `lib/<abi>`, [abi] being the app's process's, and [ShardParentLoader] as its parent. Makes the
 * manifest's `main` with its no-argument constructor.
 */
class ShardLoader(private val parent: ClassLoader, private val abi: String) {
    /** A loaded shard: the instance and the class loader its code runs in, which crash reports trace back to it. */
    class Loaded(val id: String, val shard: Shard, val loader: ClassLoader, val nativeDir: File?, val name: String = id, val uses: List<String> = emptyList())

    /** Why a shard didn't load: its dex, its `main` class, or that class's constructor. */
    class LoadError(message: String, cause: Throwable? = null) : IOException(message, cause)

    /**
     * Loads [installed]. [beforeMain] gets the shard's class loader before any of its code runs (its main class's static
     * initialiser, its constructor), so a crash there can be traced to it. Throws [LoadError].
     */
    fun load(installed: ShardStore.Installed, beforeMain: (ClassLoader) -> Unit = {}): Loaded {
        val m = installed.manifest
        val dexes = installed.dir.listFiles { f -> f.isFile && f.name.matches(DEX) }.orEmpty().sortedBy { it.name }
        if (dexes.isEmpty()) throw LoadError("${m.id} has no classes.dex")
        for (d in dexes) if (d.canWrite()) throw LoadError("${m.id}'s ${d.name} is writable: Android 14 won't load it")
        val nativeDir = File(installed.dir, "lib/$abi").takeIf { it.isDirectory }
        // Where ART keeps the optimised dex: Android 8.0 still makes a File of this argument, so null throws there; 8.1
        // and later ignore it. Beside the shard's version folders, in its app-private storage.
        val optimized = File(installed.dir.parentFile, OAT)
        if (!optimized.isDirectory && !optimized.mkdirs()) throw LoadError("${m.id}: cannot create ${optimized.name}")
        // Opening the dex runs none of the shard's code; its classes load, and its code runs, below.
        val loader = DexClassLoader(dexes.joinToString(File.pathSeparator) { it.path }, optimized.path, nativeDir?.path, parent)
        beforeMain(loader)
        val shard = try {
            val cls = loader.loadClass(m.main)
            if (!Shard::class.java.isAssignableFrom(cls)) throw LoadError("${m.id}'s main, ${m.main}, isn't a Shard")
            cls.getDeclaredConstructor().newInstance() as Shard
        } catch (e: ReflectiveOperationException) {
            // No such class or constructor, or a constructor that threw (InvocationTargetException wraps whatever it was).
            throw LoadError("${m.id}'s main, ${m.main}, didn't load: ${e.javaClass.simpleName}: ${(e.cause ?: e).message}", e)
        } catch (e: LinkageError) {
            // A class that doesn't link against this SDK, or a static initialiser that throws. Fatal VM errors
            // (OutOfMemoryError and the like) aren't caught: they're the panel's, not the shard's.
            throw LoadError("${m.id}'s main, ${m.main}, didn't load: ${e.javaClass.simpleName}: ${e.message}", e)
        }
        return Loaded(m.id, shard, loader, nativeDir, m.name, m.uses)
    }

    private companion object {
        val DEX = Regex("^classes([2-9]|[1-9][0-9])?\\.dex$")

        /** The optimised-dex folder beside each shard's version folders (which start with a digit, so never clash). */
        const val OAT = "oat"
    }
}
