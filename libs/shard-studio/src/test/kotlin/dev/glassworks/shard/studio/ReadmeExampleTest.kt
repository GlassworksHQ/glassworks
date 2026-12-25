/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.studio

/** The README's example, which the root build checks line for line (`readmeSnippets`). Compiled, never run: it doesn't end. */
@Suppress("unused")
private fun startStudio() {
    System.setProperty("shard.studio.config", "build/shard-studio/studio.properties")
    dev.glassworks.shard.studio.main()
}
