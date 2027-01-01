/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks

import dev.glassworks.testing.RepoFiles
import org.junit.Assert.assertEquals
import org.junit.Test

class PanelLaunchGuardTest {
    @Test fun onlyPanelLaunchAndTheSettingsNotificationTargetThePanelExplicitly() {
        // Include the S1 subclass, setClassName and starts built on multiple lines. Installer shell commands stay valid.
        val direct = Regex("""(?:\b(?:Intent|ComponentName|setClass|setClassName)\s*\(|\.component\s*=)(?:[^();{}]|\((?:[^()]|\([^()]*\))*\))*?\b(?:mainActivity|MainActivity)\b""")
        // The two restart paths take their target as an argument, including a frame-specific subclass.
        val restart = Regex("""(?:\bIntent|\.setClassName)\s*\(\s*this\s*,\s*activity\s*\)""")
        val bad = RepoFiles.code(500).filter { file ->
            if (RepoFiles.rel(file) == "core/src/main/java/dev/glassworks/PanelLaunch.kt") return@filter false
            // KioskService opens settings over the current page. HOME would navigate away from it.
            val code = if (RepoFiles.rel(file) == "core/src/main/java/dev/glassworks/KioskService.kt") {
                file.readText().replaceFirst("Intent(this, glassworks.components.mainActivity)", "")
            } else file.readText()
            direct.containsMatchIn(code) || (file.name in setOf("MainActivity.kt", "RestartActivity.kt") && restart.containsMatchIn(code))
        }
        assertEquals("Route panel starts through PanelLaunch", emptyList<String>(), bad.map(RepoFiles::rel))
    }
}
