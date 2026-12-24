/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.assist

import dev.glassworks.voice.CustomFailure
import dev.glassworks.voice.CustomProblem
import dev.glassworks.voice.CustomProgress
import dev.glassworks.voice.CustomProgress.Stage
import dev.glassworks.voice.CustomWord
import dev.glassworks.voice.ManifestProblem
import dev.glassworks.voice.MicroModel
import dev.glassworks.voice.ModelFailure
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What the custom wake word's page says (#2528). */
class CustomWordStatusTest {
    private val url = "http://homeassistant.local:8123/local/hey_computer.json"
    private val word = CustomWord(url, MicroModel("custom_hey_computer", "Hey Computer", "ab".repeat(32), 0.93f, 7))

    @Test fun nothingAddedSaysHowToAddOne() {
        val line = CustomWordStatus.line(null, null, null)
        assertTrue(line, line.startsWith("None added. Paste the address of a microWakeWord manifest"))
        assertTrue(line, line.endsWith("Then pick the word under Wake word."))
    }

    @Test fun anAddedWordSaysItsPhraseAndTheManifestsValues() {
        assertEquals("“Hey Computer” is on the panel · cutoff 0.93, window 7", CustomWordStatus.line(word, null, null))
    }

    @Test fun theDownloadSaysWhereItIs() {
        assertEquals("Reading the manifest…", CustomWordStatus.line(null, CustomProgress(Stage.Manifest, url, 0, null), null))
        assertEquals("Checking the model…", CustomWordStatus.line(null, CustomProgress(Stage.Checking, url, 64_000, 64_000), null))
        assertEquals(
            "Downloading the model · 50% (32 kB of 64 kB)",
            CustomWordStatus.line(null, CustomProgress(Stage.Model, url, 32_768, 65_536), null),
        )
        assertEquals(
            "Downloading the model · 12 kB",
            CustomWordStatus.line(null, CustomProgress(Stage.Model, url, 12_000, null), null),
        )
        assertEquals(
            "Downloading the model · 100% (1.5 MB of 1.5 MB)",
            CustomWordStatus.line(null, CustomProgress(Stage.Model, url, 1_572_864, 1_572_864), null),
        )
    }

    @Test fun theDownloadWinsOverAnOlderFailureAndTheOldWord() {
        val progress = CustomProgress(Stage.Manifest, url, 0, null)
        val problem = CustomProblem(url, CustomFailure.NotAModel, "x")
        assertEquals("Reading the manifest…", CustomWordStatus.line(word, progress, problem))
    }

    @Test fun aFailureSaysWhyAndThatTheOldWordStays() {
        val offline = CustomProblem(url, CustomFailure.Download(ModelFailure.Offline), "x")
        assertEquals(
            "Not added. The panel couldn't reach homeassistant.local. Check the address and that the panel can reach it.",
            CustomWordStatus.line(null, null, offline),
        )
        assertEquals(
            "Not added. The panel couldn't reach homeassistant.local. Check the address and that the panel can reach it. “Hey Computer” stays on the panel.",
            CustomWordStatus.line(word, null, offline),
        )
    }

    @Test fun everyFailureHasItsOwnWords() {
        val all = listOf(
            CustomFailure.Download(ModelFailure.Offline), CustomFailure.Download(ModelFailure.Certificate),
            CustomFailure.Download(ModelFailure.SecureConnection), CustomFailure.Download(ModelFailure.Http(404)),
            CustomFailure.Download(ModelFailure.CheckFailed), CustomFailure.Download(ModelFailure.Storage),
            CustomFailure.NotAModel,
        ) + ManifestProblem.entries.map { CustomFailure.Manifest(it) }
        val said = all.map { CustomWordStatus.why(CustomProblem(url, it, "x")) }
        assertEquals("each says something", said.size, said.count { it.isNotBlank() && !it.startsWith("assist.") })
        assertEquals("no two say the same", said.size, said.toSet().size)
        assertTrue(said[3], said[3] == "homeassistant.local answered HTTP 404.")
    }

    @Test fun anAddressWithNoHostIsShownAsTyped() {
        val p = CustomProblem("not a url", CustomFailure.Download(ModelFailure.Offline), "x")
        assertTrue(CustomWordStatus.why(p), CustomWordStatus.why(p).contains("not a url"))
    }

    @Test fun sizesAreRounded() {
        assertEquals("0 kB", CustomWordStatus.size(0))
        assertEquals("64 kB", CustomWordStatus.size(65_536))
        assertEquals("1.0 MB", CustomWordStatus.size(1_048_576))
        assertNull(CustomProgress(Stage.Model, url, 1, null).fraction)
        assertNull(CustomProgress(Stage.Manifest, url, 0, 100).fraction)
    }
}
