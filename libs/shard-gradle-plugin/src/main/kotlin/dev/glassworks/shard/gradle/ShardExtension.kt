/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.gradle

import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.Property

/**
 * The `shard { }` block: what goes in the shard's manifest, where its icon and words are, and which key signs it.
 *
 * ```kotlin
 * shard {
 *     id = "hello"
 *     name = "Hello"
 *     version = "1.0.0"
 *     publisher = "Example"
 *     main = "com.example.hello.HelloShard"
 * }
 * ```
 *
 * `minSdk` comes from the module's `android.defaultConfig.minSdk` (26 or later), and `abis` from the native libraries
 * the module and its dependencies ship.
 */
public abstract class ShardExtension {
    /** The shard's id: 2 to 32 lowercase letters and digits, starting with a letter. Never change it. */
    public abstract val id: Property<String>

    /** Its name on the Shards list, 1 to 40 characters. */
    public abstract val name: Property<String>

    /** Its version, `MAJOR.MINOR.PATCH`. Each update must be higher. */
    public abstract val version: Property<String>

    /** Who publishes it, as the install screen shows beside the key. */
    public abstract val publisher: Property<String>

    /** The class that implements `dev.glassworks.shard.Shard`, with a public no-argument constructor. */
    public abstract val main: Property<String>

    /** The SDK `apiVersion` it needs. By default the newest this plugin knows; lower it to run on older panels. */
    public abstract val apiVersion: Property<Int>

    /** The oldest Glassworks it runs on, `MAJOR.MINOR.PATCH`. By default 1.2.0, the first with shards. */
    public abstract val minApp: Property<String>

    /** What it uses, any of `network`, `microphone`, `speaker` and `camera`. The install screen lists them. */
    public abstract val uses: ListProperty<String>

    /**
     * The hardware it's useless without, any of `microphone`, `speaker` and `camera`: `checkShard` and the marketplace
     * then say which panels can't run it. Leave out what it can do without, even when it [uses] it. Not in the manifest.
     */
    public abstract val requires: ListProperty<String>

    /**
     * Rules of `checkShard` whose findings you've looked at and that don't apply, by id: `own-camera` for a video library
     * that could open a camera and never does here. They stay in the report, for whoever reviews a submission, and stop
     * nothing. By default none. Not in the manifest.
     */
    public abstract val accept: ListProperty<String>

    /** Its icon, an SVG. By default `src/main/shard/icon.svg`. */
    public abstract val icon: RegularFileProperty

    /** The folder of its words, `<lang>.json` each, `en.json` required. By default `src/main/shard/words`. */
    public abstract val words: DirectoryProperty

    /**
     * The folder of files it reads at run time (`ShardContext.assets`), packed as the package's `assets/`, up to 16 MB in
     * all. By default `src/main/shard/assets`; optional.
     */
    public abstract val assets: DirectoryProperty

    /**
     * The key file that signs it. By default the Gradle property `glassworks.shard.key`, else the environment variable
     * `GLASSWORKS_SHARD_KEY`, else `~/.gradle/glassworks/shard-signing.key` (in the Gradle user home), which the
     * plugin makes on first use. Keep it out of every repository, and back it up: updates must be signed with the
     * same key.
     */
    public abstract val signingKey: RegularFileProperty
}
