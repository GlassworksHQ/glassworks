/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine

import dev.glassworks.testing.RepoFiles
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Whoever takes a picture of the page asks whether something private is on it ([ShowsPrivate]), or says here why it needn't. */
class PagePictureGuardTest {
    /** What takes none of the page: the file, and what it draws. */
    private val others = mapOf(
        "WindowPicture.kt" to "copies the window for ScreenPicture, which asks before and after",
        "GeckoEngine.kt" to "the browser's own page, asked for through PageCapture",
        "AnalogClockParts.kt" to "a clock's face", "ClockWeatherCardParts.kt" to "a weather icon", "HaChart.kt" to "a chart's labels",
        "MushroomTitleCard.kt" to "one text of a title", "DataImageLoader.kt" to "an SVG picture",
        "StudioScreen.kt" to "a shard's screen in the author's preview, not on a panel",
    )

    @Test fun whoeverTakesAPictureAsksFirst() {
        val copies = Regex("PixelCopy\\.|capturePixels\\(|drawToBitmap\\(|DrawingCache")
        val canvas = Regex("\\bCanvas\\([a-zA-Z]")
        val draws = Regex("\\w(\\?|!!)?\\.draw\\(")
        val found = RepoFiles.modules.flatMap { m -> m.resolve("src/main").walkTopDown().filter { it.extension == "kt" || it.extension == "java" } }
            .map { it to it.readText() }.filter { (_, t) -> copies.containsMatchIn(t) || canvas.containsMatchIn(t) && draws.containsMatchIn(t) }
        assertTrue("${found.size}", found.size >= 8)
        val asks = found.filter { (_, t) -> "ShowsPrivate.on(" in t }.map { it.first.name }.toSet()
        assertEquals(setOf("ScreenPicture.kt", "HandoffPicture.kt"), asks)
        val silent = found.map { it.first.name }.toSet() - asks
        assertEquals("ask ShowsPrivate, or say here what it draws", others.keys, silent)
        assertTrue("PageCapture asks for every engine", RepoFiles.root.resolve("core/src/main/java/dev/glassworks/engine/PageCapture.kt").readText().split("ShowsPrivate.on(").size == 3)
    }

    /** Nobody goes past [PageCapture] to an engine's own picture. */
    @Test fun anEnginesPictureIsAskedForInOnePlace() {
        val asks = RepoFiles.modules.flatMap { m -> m.resolve("src/main").walkTopDown().filter { it.extension == "kt" } }
            .filter { f -> Regex("(?i)\\bpage\\??\\.capture\\b|\\bfrontend\\.capture\\(").containsMatchIn(f.readLines().filterNot { it.trimStart().startsWith("*") || it.trimStart().startsWith("//") }.joinToString("\n")) }.map { it.name }.toSet()
        // The hand-over's frontend is a page behind the one that was asked.
        assertEquals(setOf("PageCapture.kt", "HandoffPicture.kt"), asks)
    }
}
