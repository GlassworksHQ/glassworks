/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.assist

import dev.glassworks.assist.VoiceTexts.assistText
import dev.glassworks.voice.CustomFailure
import dev.glassworks.voice.CustomProblem
import dev.glassworks.voice.CustomProgress
import dev.glassworks.voice.CustomWord
import dev.glassworks.voice.ManifestProblem
import dev.glassworks.voice.ModelFailure
import java.net.URL
import java.util.Locale

/**
 * The custom wake word in words: what its page says while the model downloads, once it is on the panel, and
 * when adding it failed. Pure.
 */
object CustomWordStatus {
    /** The status line: where the download is, why the last try failed, else what is on the panel. */
    fun line(word: CustomWord?, progress: CustomProgress?, problem: CustomProblem?): String = when {
        progress != null -> progress(progress)
        problem != null -> assistText("assist.custom.failed", "why" to why(problem)) +
            (word?.let { " " + assistText("assist.custom.kept", "word" to it.model.phrase) } ?: "")
        word != null -> assistText(
            "assist.custom.ready", "word" to word.model.phrase,
            "cutoff" to String.format(Locale.ROOT, "%.2f", word.model.cutoff), "window" to word.model.window,
        )
        else -> assistText("assist.custom.none")
    }

    /** Where the download is: the manifest, the model with its size so far, or the check. */
    fun progress(p: CustomProgress): String = when (p.stage) {
        CustomProgress.Stage.Manifest -> assistText("assist.custom.manifest")
        CustomProgress.Stage.Checking -> assistText("assist.custom.checking")
        CustomProgress.Stage.Model -> {
            val f = p.fraction
            if (f == null || p.total == null) assistText("assist.custom.modelUnknown", "done" to size(p.done))
            else assistText("assist.custom.model", "percent" to (f * 100).toInt(), "done" to size(p.done), "total" to size(p.total!!))
        }
    }

    /** Why the last try failed, for a person. */
    fun why(p: CustomProblem): String {
        val host = runCatching { URL(p.url).host }.getOrNull()?.takeIf { it.isNotEmpty() } ?: p.url
        return when (val f = p.failure) {
            is CustomFailure.Manifest -> when (f.problem) {
                ManifestProblem.Address -> assistText("assist.custom.problem.address")
                ManifestProblem.Credentials -> assistText("assist.custom.problem.credentials")
                ManifestProblem.NotJson -> assistText("assist.custom.problem.notJson")
                ManifestProblem.WrongType -> assistText("assist.custom.problem.wrongType")
                ManifestProblem.Unsupported -> assistText("assist.custom.problem.unsupported")
                ManifestProblem.NoPhrase -> assistText("assist.custom.problem.noPhrase")
                ManifestProblem.NoModel -> assistText("assist.custom.problem.noModel")
                ManifestProblem.Cutoff -> assistText("assist.custom.problem.cutoff")
                ManifestProblem.Window -> assistText("assist.custom.problem.window")
            }
            CustomFailure.NotAModel -> assistText("assist.custom.problem.notAModel")
            is CustomFailure.Download -> when (val d = f.failure) {
                ModelFailure.Certificate -> assistText("assist.custom.problem.certificate", "host" to host)
                ModelFailure.SecureConnection -> assistText("assist.custom.problem.secureConnection", "host" to host)
                is ModelFailure.Http -> assistText("assist.custom.problem.http", "host" to host, "status" to d.status)
                ModelFailure.CheckFailed -> assistText("assist.custom.problem.checkFailed")
                ModelFailure.Storage -> assistText("assist.custom.problem.storage")
                ModelFailure.Offline, ModelFailure.Missing -> assistText("assist.custom.problem.offline", "host" to host)
            }
        }
    }

    /** `64 kB`, `1.2 MB`. */
    fun size(bytes: Long): String =
        if (bytes < 1024 * 1024) assistText("assist.custom.kb", "size" to ((bytes + 512) / 1024))
        else assistText("assist.custom.mb", "size" to String.format(Locale.ROOT, "%.1f", bytes / (1024.0 * 1024.0)))
}
