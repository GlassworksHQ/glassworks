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
        "AnalogClockParts.kt" to "a clock's face", "ClockWeatherCardParts.kt" to "a weather icon",
        "MushroomTitleCard.kt" to "one text of a title", "DataImageLoader.kt" to "an SVG picture",
        "QuietMotion.kt" to "only the departing shard card, without the page behind it, held in memory during the fade",
        "StudioScreen.kt" to "a shard's screen in the author's preview, not on a panel",
        "BoxShadows.kt" to "a card's shadow, not the card or a text on it", "ColorSliderCursor.kt" to "a slider's inner shadow alone",
        "CssBackgroundDrawable.kt" to "a background's colors, gradients and corners, without cards or text",
        "GlassPicture.kt" to "a dashboard's background alone, without cards or text; in memory only",
        "CardGlass.kt" to "a card's color on that blurred background; in memory only",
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

    /** Nobody goes past [PageCapture] to an engine's own picture. The hand-over's frontend is a page behind the one that was asked. */
    @Test fun anEnginesPictureIsAskedForInOnePlace() = assertEquals(callers, callersIn(sources()))

    /** The guard itself: a new file with a real call trips it, one that only speaks of it doesn't. */
    @Test fun aNewCallerTripsTheGuard() {
        fun with(text: String) = callersIn(sources() + ("NewScreen.kt" to text))
        for (call in listOf(
            "fun shot() = page.capture { show(it) }", "fun shot() { page?.capture(done) }", "val shot = Page::capture", "fun shot() { frontend.capture(done) }",
            "val type = \"image/*\"\nfun shot() { page.capture(done) }\n/** Later. */", "val at = \"https://a/b\"; val shot = page.capture(done)",
            "val quote = '\"' // one\nfun shot() { page.capture(done) } // \"two\"",
        )) assertEquals(call, callers + "NewScreen.kt", with(call))
        for (words in listOf("/** As [Page.capture] does. */\nval a = 1", "/*\n * page.capture(done)\n */", "val a = 1 // page.capture(done)")) assertEquals(words, callers, with(words))
    }

    private val callers = setOf("PageCapture.kt", "HandoffPicture.kt")

    private fun sources() = RepoFiles.modules.flatMap { m -> m.resolve("src/main").walkTopDown().filter { it.extension == "kt" } }.map { it.name to it.readText() }

    private fun callersIn(files: List<Pair<String, String>>): Set<String> =
        files.filter { (_, text) -> asks.containsMatchIn(comment.replace(text) { if (it.value.startsWith("/")) " " else it.value }) }.map { it.first }.toSet()

    private val asks = Regex("(?i)\\bpage(\\?|!!)?(\\.|::)capture\\b|\\bfrontend(\\?|!!)?\\.capture\\(")

    /** Texts first, so that what looks like a comment inside one isn't taken for it. */
    private val comment = Regex("\"\"\".*?\"\"\"|\"[^\"\\\\\n]*(?:\\\\.[^\"\\\\\n]*)*\"|'(?:\\\\.|[^'\\\\\n])'|/\\*.*?\\*/|//[^\n]*", RegexOption.DOT_MATCHES_ALL)
}
