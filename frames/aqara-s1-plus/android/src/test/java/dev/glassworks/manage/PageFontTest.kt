package dev.glassworks.manage

import dev.glassworks.testing.RepoFiles
import dev.glassworks.web.PageShell
import java.security.MessageDigest
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Inter on the panel's own pages ([PageShell.FONT]): served without a sign-in, kept by the browser, and all the app's texts in it. */
@RunWith(RobolectricTestRunner::class)
class PageFontTest {
    private val font = RepoFiles.file("core/src/main/assets/manage/inter.woff2").readBytes()

    @Test fun anyoneOnThePanelsAddressGetsItAndKeepsIt() {
        val r = ManageFixture().Browser().get(PageShell.FONT)
        assertEquals(200, r.status)
        assertEquals("font/woff2", r.headers["Content-Type"])
        assertEquals("public,max-age=31536000,immutable", r.headers["Cache-Control"])
        assertArrayEquals(font, r.body)
    }

    /** Browsers keep the file for a year, so another font needs another address. */
    @Test fun itsAddressNamesTheFile() {
        val hash = MessageDigest.getInstance("SHA-256").digest(font).joinToString("") { "%02x".format(it) }
        assertEquals("/manage/font/inter-${hash.take(8)}.woff2", PageShell.FONT)
    }

    @Test fun everyPageLoadsItAndOnlyFromThePanel() {
        val b = ManageFixture().apply { remoteAllowed = true }.Browser()
        val signIn = b.get("/")
        b.signInWithHa()
        for (r in listOf(signIn) + listOf("/", "/log", "/security", ManagePages.PANELS, ManageRemote.PATH).map { b.get(it) }) {
            assertTrue(r.text().take(200), r.text().contains("src:url(${PageShell.FONT})"))
            val csp = r.headers.getValue("Content-Security-Policy")
            assertTrue(csp, csp.contains("; font-src 'self'; "))
        }
    }

    /** A letter outside the font's range would stand out in the browser's own font. */
    @Test fun itHasEveryLetterOfTheAppsTexts() {
        val has = PageShell.FONT_RANGE.split(',').map { r ->
            val ends = r.removePrefix("U+").split('-').map { it.toInt(16) }
            ends.first()..ends.last()
        }
        // The pages' own texts, what the panes put on them, and the sign-in's and Thread's.
        val catalogs = listOf("core", "pane-api", "panes", "frames").flatMap { top ->
            RepoFiles.file(top).walkTopDown().onEnter { it.name != "build" && it.name != "node_modules" }
                .filter { it.extension == "json" && "/src/main/resources/dev/glassworks/i18n/" in it.invariantSeparatorsPath }
                // Not languages.json beside them: how each language writes numbers, no texts.
                .filter { it.parentFile!!.name != "i18n" }.toList()
        }
        val names = catalogs.map { it.parentFile!!.name }.toSet()
        assertTrue(names.toString(), names.containsAll(listOf("manage", "settings", "auth", "pane", "assist", "radio")))
        for (file in catalogs) {
            val texts = JSONObject(file.readText())
            for (key in texts.keys()) for (c in texts.get(key).toString()) {
                assertTrue("${file.parentFile!!.name}/${file.name} $key: U+%04X".format(c.code), c == '\n' || c == NOT_IN_INTER || has.any { c.code in it })
            }
        }
    }

    private companion object {
        /** Home Assistant's own info button, as the Thread steps name it: Inter has none, so it's always the browser's. */
        const val NOT_IN_INTER = '\u24D8'
    }
}
