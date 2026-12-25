/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.welcome

/**
 * What the welcome runs on the graphics chip (OpenGL ES 3.0), from the files beside the texts' catalogs. The looks are the
 * mock-up's (#1878).
 */
internal object WelcomeShaders {
    /** Without its license lines: a driver may want the version first. */
    private fun read(name: String) = checkNotNull(WelcomeShaders::class.java.getResourceAsStream("/dev/glassworks/welcome/$name")) { name }
        .bufferedReader().use { it.readText() }.substringAfter("*/\n")

    private fun program(name: String, vararg defines: String) =
        read("head.glsl") + defines.joinToString("") { "#define" + ' ' + it + '\n' } + read("grad.glsl") + read(name)

    fun pieceVertex() = program("piece.vert")
    fun piece() = program("piece.frag")
    fun wholeVertex() = program("whole.vert")
    fun blur() = program("blur.frag")

    /** The last pass. Without [burst], for the calm moments, none of what costs. */
    fun light(burst: Boolean, split: Boolean = false) = program("light.frag", *listOfNotNull("BURST".takeIf { burst }, "SPLIT".takeIf { burst && split }).toTypedArray())

    /** What's soft, all in one small picture. */
    fun glow() = program("glow.frag")
}
