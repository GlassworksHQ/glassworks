/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.testing

import dev.glassworks.esphome.ButtonEntity
import dev.glassworks.esphome.ProtoMessage
import dev.glassworks.shard.Claim
import dev.glassworks.shard.Setting
import dev.glassworks.shard.Shard
import dev.glassworks.shard.ShardEvent

/**
 * Starts [shard] on this context, runs [block], stops it, and checks it let go of what it took, as the panel expects: the
 * speaker, the microphone and the camera released, no overlay or full screen still up, no media player still followed, and
 * its screensaver hidden. Fails with an [AssertionError]
 * naming what it kept. [block] runs whatever the test does with the running shard.
 */
@Suppress("TooGenericExceptionCaught") // every failure is kept and the first rethrown, with the rest suppressed under it
public fun <S : Shard> FakeShardContext.runShard(shard: S, block: (S) -> Unit = {}) {
    // As the panel does: a start that throws partway still gets its stop, and a screensaver that fails to hide doesn't
    // skip it. The first failure is the one the test sees.
    val failures = ArrayList<Throwable>()
    fun attempt(step: () -> Unit) = try { step() } catch (t: Throwable) { failures += t }
    attempt {
        shard.start(this)
        block(shard)
    }
    attempt { screensaver.hide() }
    attempt { shard.stop() }
    failures.firstOrNull()?.let { first ->
        failures.drop(1).forEach(first::addSuppressed)
        throw first
    }
    val kept = buildList {
        if (speaker.isHeld) add("the speaker")
        if (microphone.isHeld) add("the microphone")
        if (camera.isHeld) add("the camera")
        overlays.current?.let { add("an overlay (${it.title ?: "a view"})") }
        if (fullScreen.isShowing) add("the full screen")
        mediaPlayers.followed.forEach { add("the media player ${it.entityId}") }
    }
    if (kept.isNotEmpty()) throw AssertionError("after stop, the shard still held ${kept.joinToString()}")
}

/** Sends [event] to [shard], as the panel does. */
public fun FakeShardContext.send(shard: Shard, event: ShardEvent) {
    shard.onEvent(event)
}

/** Sets the panel's language to [language] and tells [shard], as the panel does when it changes. */
public fun FakeShardContext.languageChanged(shard: Shard, language: String) {
    words.language = language
    shard.onEvent(ShardEvent.LanguageChanged(language))
}

/**
 * Sets [key] in the shard's preferences, as the settings page does when the owner changes it, and tells [shard]. [value]
 * is a String, Boolean, Int, Long or Float, as a setting of that kind writes; null removes it.
 */
public fun FakeShardContext.settingChanged(shard: Shard, key: String, value: Any?) {
    val edit = prefs.edit()
    when (value) {
        null -> edit.remove(key)
        is String -> edit.putString(key, value)
        is Boolean -> edit.putBoolean(key, value)
        is Int -> edit.putInt(key, value)
        is Long -> edit.putLong(key, value)
        is Float -> edit.putFloat(key, value)
        // A list, saved as the panel saves an EntityPicker's or a TextList's: a JSON array, read with Setting.list.
        is List<*> -> edit.putString(key, jsonArray(value.map { it as? String ?: throw IllegalArgumentException("a list setting holds Strings: $value") }))
        else -> throw IllegalArgumentException("a setting's value is a String, Boolean, Int, Long, Float or List<String>: $value")
    }
    edit.commit()
    shard.onEvent(ShardEvent.SettingChanged(key))
}

/**
 * Something else holds the panel's [claim] now, or let it go: tells [shard], as the panel does. The microphone and the
 * camera then refuse [Claim.take]. The speaker doesn't, on a panel either: a shard that plays anyway plays over a call.
 */
public fun FakeShardContext.claimHeld(shard: Shard, claim: Claim.Kind, held: Boolean) {
    when (claim) {
        Claim.Kind.SPEAKER -> {}
        Claim.Kind.MICROPHONE -> microphone.available = !held
        Claim.Kind.CAMERA -> camera.available = !held
    }
    shard.onEvent(ShardEvent.ClaimHeld(claim, held))
}

/** The panel's volume changed: sets [FakePanelVolume.level] and tells [shard], with [gain] for the media stream. */
public fun FakeShardContext.volumeChanged(shard: Shard, level: Float, gain: Float = 1f) {
    volume.level = level.coerceIn(0f, 1f)
    shard.onEvent(ShardEvent.VolumeGain(gain, level))
}

/** The panel's connection to Home Assistant came up, [authenticated] or not: tells [shard], as the panel does. */
public fun FakeShardContext.homeAssistantConnected(shard: Shard, authenticated: Boolean = true) {
    shard.onEvent(ShardEvent.HomeAssistantConnected(authenticated))
}

/** Home Assistant presses [button], one of the shard's entities, as it does from the device's page or an automation. */
public fun FakeShardContext.press(button: ButtonEntity) {
    button.command(ProtoMessage(ByteArray(0)))
}

/**
 * The owner presses the settings button [key] ([dev.glassworks.shard.Setting.Button]) on the panel or the Manage page:
 * tells [shard], as the panel does. Fails if the section showing now has no button with that key.
 */
public fun FakeShardContext.pressSettingsButton(shard: Shard, key: String) {
    if (settings.current.none { it is Setting.Button && it.key == key }) {
        throw AssertionError("no settings button \"$key\" in the section showing now")
    }
    shard.onEvent(ShardEvent.ButtonPressed(key))
}

/** [items] as a JSON array of strings, as the panel saves a list setting. */
internal fun jsonArray(items: List<String>): String = items.joinToString(",", "[", "]") { s ->
    buildString {
        append('"')
        for (c in s) when {
            c == '"' -> append("\\\"")
            c == '\\' -> append("\\\\")
            c < ' ' -> append("\\u%04x".format(c.code))
            else -> append(c)
        }
        append('"')
    }
}
