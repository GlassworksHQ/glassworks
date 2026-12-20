/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.shards

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** A class some shard's own loader defined. Copied into [ShardOwnerTest]'s loader as the shard's code. */
class ShardOwnerProbe

/** A crashing frame is traced to the shard whose class loader defined its class, not to the SDK or the panel. */
class ShardOwnerTest {
    /** A loader that defines [ShardOwnerProbe] itself, as a shard's DexClassLoader defines the shard's classes. */
    private class ShardLikeLoader : ClassLoader(ShardOwnerTest::class.java.classLoader) {
        override fun loadClass(name: String, resolve: Boolean): Class<*> {
            if (name != ShardOwnerProbe::class.java.name) return super.loadClass(name, resolve)
            synchronized(this) {
                findLoadedClass(name)?.let { return it }
                val bytes = ShardOwnerTest::class.java.classLoader!!.getResourceAsStream(name.replace('.', '/') + ".class")!!.readBytes()
                return defineClass(name, bytes, 0, bytes.size)
            }
        }
    }

    @Test fun `the shard whose loader defined the class owns it`() {
        val a = ShardLikeLoader()
        val b = ShardLikeLoader()
        val owner = ShardSentinel.ownerByLoaders(mapOf(a to "a", b to "b"))
        // Each loader defines its own copy: a frame of that class doesn't say whose ran, so it names neither.
        assertNull(owner(ShardOwnerProbe::class.java.name))
        assertEquals("b", ShardSentinel.ownerByLoaders(mapOf(b to "b"))(ShardOwnerProbe::class.java.name))
        assertEquals("a", ShardSentinel.ownerByLoaders(mapOf(a to "a"))(ShardOwnerProbe::class.java.name))
        // A class from the parent (the app's) is no shard's, nor the SDK's, Kotlin's or the platform's.
        assertNull(owner(ShardOwnerTest::class.java.name))
        assertNull(owner("dev.glassworks.shard.Shard"))
        assertNull(owner("kotlin.Unit"))
        assertNull(owner("java.lang.String"))
        assertNull(owner("com.example.NotAnywhere"))
    }
}
