/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.assist

import dev.glassworks.assist.VoiceTexts.assistText
import dev.glassworks.voice.CustomWord
import dev.glassworks.voice.ModelFailure
import dev.glassworks.voice.VoiceReadiness

/**
 * Whether voice is ready, in words (#458): the `voice_status` entity's state, and the line on the Assist
 * page (the panel's and the Manage page's), which also says what to do and when it tries again. Pure.
 */
object VoiceStatus {
    /** Home Assistant's state: short and stable, so an automation can match it. Null while voice is off. */
    fun entity(r: VoiceReadiness?): String? = when (r) {
        null -> null
        VoiceReadiness.Starting -> "Getting ready"
        VoiceReadiness.Ready -> "Ready"
        is VoiceReadiness.ModelFailed -> when (r.failure) {
            ModelFailure.CheckFailed -> "Model check failed"
            ModelFailure.Storage -> "Model not saved"
            ModelFailure.Missing -> "Model missing"
            else -> "Download failed"
        }
        is VoiceReadiness.EngineFailed -> "Engine failed"
        VoiceReadiness.MicrophoneNotAllowed -> "Microphone not allowed"
        VoiceReadiness.MicrophoneUnavailable -> "Microphone unavailable"
    }

    /** Mirrors the satellite state for the panel only. */
    fun satellite(state: String): String = when (state) {
        "Listening" -> assistText("assist.listen")
        "Processing" -> assistText("assist.processing")
        "Responding" -> assistText("assist.responding")
        "Idle" -> assistText("assist.idle")
        else -> state
    }

    fun display(r: VoiceReadiness?): String? = when (r) {
        null -> null
        VoiceReadiness.Starting -> assistText("assist.gettingReady")
        VoiceReadiness.Ready -> assistText("assist.ready")
        is VoiceReadiness.ModelFailed -> when (r.failure) {
            ModelFailure.CheckFailed -> assistText("assist.checkFailed")
            ModelFailure.Storage -> assistText("assist.notSaved")
            ModelFailure.Missing -> assistText("assist.missing")
            else -> assistText("assist.download")
        }
        is VoiceReadiness.EngineFailed -> assistText("assist.engine")
        VoiceReadiness.MicrophoneNotAllowed -> assistText("assist.notAllowed")
        VoiceReadiness.MicrophoneUnavailable -> assistText("assist.unavailable")
    }

    /** Something keeps voice from working that the page should show in rose. */
    fun problem(r: VoiceReadiness?): Boolean = r != null && r != VoiceReadiness.Starting && r != VoiceReadiness.Ready

    /** A failure the engine retries on its own, so "Try again" can hurry it. */
    fun retries(r: VoiceReadiness?): Boolean = r is VoiceReadiness.ModelFailed || r is VoiceReadiness.EngineFailed

    /**
     * The line under the Assist page's heading: why voice can't get ready and what to do, else what it
     * listens for ([AssistDefinition.status]). [nowMs] is on the same clock as the retry times.
     */
    fun line(r: VoiceReadiness?, muted: Boolean, wakeWord: String, nowMs: Long, custom: CustomWord? = null, second: String = ""): String = when (r) {
        is VoiceReadiness.ModelFailed -> assistText("assist.modelFailure", "message" to model(r.failure), "retry" to retry(r.retryAtMs, nowMs))
        is VoiceReadiness.EngineFailed -> assistText("assist.engineFailure", "retry" to retry(r.retryAtMs, nowMs))
        VoiceReadiness.MicrophoneNotAllowed -> assistText("assist.permission")
        VoiceReadiness.MicrophoneUnavailable -> assistText("assist.micUnavailable")
        VoiceReadiness.Starting -> {
            val words = AssistDefinition.phrases(wakeWord, second, custom)
            when {
                muted || words.isEmpty() -> AssistDefinition.status(muted, wakeWord, custom, second)
                words.size == 1 -> assistText("assist.preparing", "word" to words[0])
                else -> assistText("assist.preparingTwo", "first" to words[0], "second" to words[1])
            }
        }
        VoiceReadiness.Ready, null -> AssistDefinition.status(muted, wakeWord, custom, second)
    }

    /** The Try again row's line: what failed and when it tries on its own. */
    fun retryLine(r: VoiceReadiness?, nowMs: Long): String = when (r) {
        is VoiceReadiness.ModelFailed -> "${display(r)}. ${retry(r.retryAtMs, nowMs)}"
        is VoiceReadiness.EngineFailed -> "${display(r)}. ${retry(r.retryAtMs, nowMs)}"
        else -> assistText("assist.ready")
    }

    private fun model(f: ModelFailure): String = when (f) {
        ModelFailure.Offline -> assistText("assist.offline")
        ModelFailure.Certificate -> assistText("assist.certificate")
        ModelFailure.SecureConnection -> assistText("assist.secureConnection")
        is ModelFailure.Http -> assistText("assist.http", "status" to f.status)
        ModelFailure.CheckFailed -> assistText("assist.invalid")
        ModelFailure.Storage -> assistText("assist.storage")
        ModelFailure.Missing -> assistText("assist.missingModel")
    }

    /** `Trying again in 4 min.`, `in 20 s.`, or `now.` when its time has come. */
    fun retry(atMs: Long, nowMs: Long): String {
        val s = (atMs - nowMs + 999) / 1000
        return when {
            s <= 0 -> assistText("assist.retryNow")
            s < 60 -> assistText("assist.seconds", "s" to s)
            else -> assistText("assist.minutes", "minutes" to (s + 59) / 60)
        }
    }
}
