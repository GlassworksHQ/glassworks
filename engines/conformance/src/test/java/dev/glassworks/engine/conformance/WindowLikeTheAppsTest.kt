/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.conformance

import dev.glassworks.testing.RepoFiles
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * The window a page opens in on the emulator is the apps' (#4204): whether it's full screen, and what it does for the
 * on-screen keyboard, decides what a page hears of that keyboard. A test in another window says nothing about a panel.
 */
class WindowLikeTheAppsTest {
    private fun all(file: File, tag: String): List<Element> {
        val nodes = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file).getElementsByTagName(tag)
        return (0 until nodes.length).map { nodes.item(it) as Element }
    }

    @Test fun theTestsWindowIsEveryFramesWindow() {
        val host = all(File(RepoFiles.root, "engines/conformance/src/androidTest/AndroidManifest.xml"), "activity").single()
        val theme = host.getAttribute("android:theme")
        val frames = File(RepoFiles.root, "frames").listFiles().orEmpty().map { File(it, "android/src/main") }.filter { File(it, "res/values/themes.xml").isFile }
        assertTrue("the frames' apps: ${frames.size}", frames.size >= 6)
        for (app in frames) {
            val manifest = File(app, "AndroidManifest.xml")
            assertEquals("$app", "@style/Theme.Kiosk", all(manifest, "application").single().getAttribute("android:theme"))
            val main = all(manifest, "activity").single { it.getAttribute("android:name").endsWith(".MainActivity") }
            assertEquals("$app: MainActivity has the app's theme", "", main.getAttribute("android:theme"))
            assertEquals("$app", main.getAttribute("android:windowSoftInputMode"), host.getAttribute("android:windowSoftInputMode"))
            val base = all(File(app, "res/values/themes.xml"), "style").single { it.getAttribute("name") == "Base.Theme.Kiosk" }
            assertEquals("$app", "@" + base.getAttribute("parent").replace("android:", "android:style/"), theme)
        }
    }
}
