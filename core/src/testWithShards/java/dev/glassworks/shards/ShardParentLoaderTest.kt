/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.shards

import org.junit.Assert.assertSame
import org.junit.Assert.fail
import org.junit.Test

/** What a shard's class loader sees of the panel: the SDK, esphome-api and Kotlin, and nothing else of the app. */
class ShardParentLoaderTest {
    private val loader = ShardParentLoader(javaClass.classLoader!!, null) // null: the JVM's boot loader, as Android's is on a panel

    @Test fun `the SDK, esphome-api and Kotlin are the panel's own classes`() {
        for (c in listOf(
            dev.glassworks.shard.Shard::class.java,
            dev.glassworks.shard.Setting.Switch::class.java,
            dev.glassworks.shard.ShardEvent.VolumeGain::class.java,
            dev.glassworks.esphome.ApiEntity::class.java,
            dev.glassworks.esphome.ButtonEntity::class.java,
            Unit::class.java,
            kotlin.jvm.functions.Function0::class.java,
            Pair::class.java,
        )) {
            assertSame(c.name, c, loader.loadClass(c.name))
        }
        // The platform's own come from the boot side.
        assertSame(String::class.java, loader.loadClass("java.lang.String"))
    }

    @Test fun `everything else of the app is hidden, Bouncy Castle included`() {
        for (name in listOf(
            "org.bouncycastle.crypto.signers.Ed25519Signer",
            "dev.glassworks.shard.format.ShardPackage",
            "dev.glassworks.esphome.android.EspHomeMdns",
            "dev.glassworks.shards.ShardStore",
            "dev.glassworks.pane.Pane",
            "dev.glassworks.platform.Platform",
            "kotlinx.coroutines.CoroutineScope",
        )) {
            try {
                loader.loadClass(name)
                fail("$name is visible to shards")
            } catch (_: ClassNotFoundException) {
            }
        }
    }
}
