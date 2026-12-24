/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.studio

import android.app.Application
import org.junit.Test
import org.junit.runner.JUnitCore
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode
import java.io.File
import kotlin.system.exitProcess

/** Starts Studio for the shard the `shard.studio.config` file describes. The Gradle plugin runs it (`shardStudio`). */
public fun main() {
    val result = JUnitCore.runClasses(StudioHost::class.java)
    result.failures.forEach { System.err.println(it.trace) }
    exitProcess(if (result.wasSuccessful()) 0 else 1)
}

/** Robolectric gives Android to JUnit tests only, so Studio is one that doesn't end. Not for your own tests. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, shadows = [StudioAudioTrack::class])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
public class StudioHost {
    /** Runs until the process ends. */
    @Test public fun studio() {
        Studio(StudioConfig.read(File(System.getProperty(StudioConfig.FILE) ?: error("run it with ./gradlew shardStudio")))).run { url ->
            println("\n  Shard Studio: $url\n  Save a file and the shard reloads. Ctrl+C ends it.\n")
        }
    }
}
