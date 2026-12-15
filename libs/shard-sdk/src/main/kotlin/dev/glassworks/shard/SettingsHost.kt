/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard

import android.content.SharedPreferences

/**
 * The shard's section in the panel's settings, which the Manage page shows too. The panel and shard-sdk-testing implement it; later SDKs may add members, abstract ones included.
 *
 * A section is data, not views, so a browser can draw it: a list of [Setting]s. The panel draws them, saves each
 * value in [ShardContext.prefs] under its key (a Boolean, String or Float), and sends [ShardEvent.SettingChanged]. A
 * setting may also be a `CONFIG` entity in Home Assistant ([SettingEntity]), which the panel makes and keeps in step.
 */
public interface SettingsHost {
    /** Sets the section to [items], in order, replacing what it showed. Any thread. */
    public fun show(items: List<Setting>)

    /**
     * How far the work a [Setting.Button] started has got, shown on its row until [finished]: [fraction] from 0 to 1,
     * or null when there's no telling ("Working…"). [key] is the button's. Any thread. The panel shows it; a host that
     * doesn't ignores it.
     */
    public fun progress(key: String, fraction: Float?) {}

    /**
     * The work a [Setting.Button] started is done: [result] is one line on its row saying how it went, in the shard's
     * own words, [ok] false when it failed (the row shows it as a problem). It stays until the button is pressed again
     * or the section is shown again without it. Any thread.
     */
    public fun finished(key: String, result: String, ok: Boolean) {}
}

/**
 * Whether a setting is also an entity in Home Assistant, under the device's Configuration, with the object id
 * `shard_<id>_<key>`. Panes follow the same rule: a setting is an entity disabled by default unless it's worth
 * automating.
 */
public enum class SettingEntity {
    /** Only on the settings page. */
    NONE,

    /** Also a `CONFIG` entity, which Home Assistant adds disabled; the owner can enable it. */
    DISABLED_BY_DEFAULT,

    /** Also a `CONFIG` entity, enabled: for a setting people will want in automations. */
    ENABLED,
}

/**
 * One item of a shard's settings section ([SettingsHost.show]). Each one with a [key][Switch.key] holds a value in
 * [ShardContext.prefs] under that key; until the owner sets it, read it with its default.
 *
 * A key is 1 to 32 lowercase letters, digits and underscores, starting with a letter, and unique in the section.
 *
 * Each kind's constructor keeps its parameters, in their order, for good: a later SDK adds a parameter only at the end,
 * in a new constructor, and keeps this one as an explicit secondary constructor (the SDK's README, API versions).
 */
public abstract class Setting internal constructor() {
    /**
     * An on/off switch. Its value is a Boolean.
     *
     * @property key Its key in [ShardContext.prefs].
     * @property title What it's called.
     * @property detail One line under the title, or "".
     * @property default Its value until the owner sets it.
     * @property entity Whether it's also a Home Assistant entity.
     */
    public class Switch(
        public val key: String,
        public val title: String,
        public val detail: String,
        public val default: Boolean,
        public val entity: SettingEntity,
    ) : Setting() {
        init { checkKey(key) }
    }

    /**
     * A line of text. Its value is a String.
     *
     * @property key Its key in [ShardContext.prefs].
     * @property title What it's called.
     * @property detail One line under the title, or "".
     * @property default Its value until the owner sets it.
     * @property entity Whether it's also a Home Assistant entity.
     */
    public class Text(
        public val key: String,
        public val title: String,
        public val detail: String,
        public val default: String,
        public val entity: SettingEntity,
    ) : Setting() {
        init { checkKey(key) }
    }

    /**
     * One of a list of options. Its value is the chosen [Option.value], a String.
     *
     * @property key Its key in [ShardContext.prefs].
     * @property title What it's called.
     * @property detail One line under the title, or "".
     * @property options The options, in order; at least two, each value once.
     * @property default The value chosen until the owner chooses, one of [options].
     * @property entity Whether it's also a Home Assistant entity.
     */
    public class Choice(
        public val key: String,
        public val title: String,
        public val detail: String,
        public val options: List<Option>,
        public val default: String,
        public val entity: SettingEntity,
    ) : Setting() {
        init {
            checkKey(key)
            require(options.size >= 2) { "a choice has at least two options" }
            require(options.map { it.value }.toSet().size == options.size) { "each option's value once" }
            require(options.any { it.value == default }) { "the default is one of the options" }
        }
    }

    /**
     * One option of a [Choice].
     *
     * @property value What's saved when it's chosen. Stable: keep it when the label changes.
     * @property label What the owner sees.
     */
    public class Option(public val value: String, public val label: String)

    /**
     * A number from [min] to [max] in steps of [step], shown with [unit]. Its value is a Float.
     *
     * @property key Its key in [ShardContext.prefs].
     * @property title What it's called.
     * @property detail One line under the title, or "".
     * @property min The lowest value.
     * @property max The highest value.
     * @property step The step between values.
     * @property unit The unit shown after the value, like `s` or `%`, or "".
     * @property default Its value until the owner sets it.
     * @property entity Whether it's also a Home Assistant entity.
     */
    public class Number(
        public val key: String,
        public val title: String,
        public val detail: String,
        public val min: Float,
        public val max: Float,
        public val step: Float,
        public val unit: String,
        public val default: Float,
        public val entity: SettingEntity,
    ) : Setting() {
        init {
            checkKey(key)
            require(min < max && step > 0f) { "min below max, and a step above 0" }
            require(default in min..max) { "the default is from min to max" }
        }
    }

    /**
     * A sign-in: a user name and a password, saved together (a SIP account's, a server's). The user name is a String in
     * [ShardContext.prefs] under [key]; the password is in [ShardContext.secrets] under [key], never in the prefs.
     *
     * The password is write-only: the panel and the Manage page say only whether one is set, and take a new one to
     * change it. No surface shows it again, and it's never an entity, in the diagnostics or in a log. Manage's API
     * can't change it either: only the panel's own settings and its Manage page can. Clearing the sign-in removes both.
     *
     * @property key Its key in [ShardContext.prefs] (the user name) and [ShardContext.secrets] (the password).
     * @property title What it's called.
     */
    public class SignIn(
        public val key: String,
        public val title: String,
    ) : Setting() {
        init { checkKey(key) }
    }

    /**
     * A secret on its own, with no user name: an API key, a token. It's saved in [ShardContext.secrets] under [key],
     * never in the prefs, and is write-only, as [SignIn]'s password is: the panel and the Manage page say only whether
     * one is set, and take a new one to change it. No surface shows it again, and it's never an entity, in the
     * diagnostics or in a log. Manage's API can't change it. Clearing it removes it.
     *
     * @property key Its key in [ShardContext.secrets].
     * @property title What it's called.
     */
    public class Password(
        public val key: String,
        public val title: String,
    ) : Setting() {
        init { checkKey(key) }
    }

    /**
     * A row with a button: a command, not a value. Pressing it sends [ShardEvent.ButtonPressed] with [key]; nothing
     * is saved, and it's never an entity. On the Manage page it runs only for a browser signed in with Home Assistant
     * (administrators), since a button may act on the panel; the panel's own menu doesn't ask.
     *
     * @property key Which button, in [ShardEvent.ButtonPressed]; unique in the section like any key.
     * @property title What the row is.
     * @property detail One line under the title, or "".
     * @property label The button's word, short: "Call", "Remove".
     */
    public class Button(
        public val key: String,
        public val title: String,
        public val detail: String,
        public val label: String,
    ) : Setting() {
        init { checkKey(key) }
    }

    /**
     * A line of text with no value: an explanation, or a status.
     *
     * @property text What it says.
     */
    public class Note(public val text: String) : Setting()

    /**
     * One or more of Home Assistant's entities, picked from a list the panel reads from Home Assistant. With [multiple]
     * false its value is one entity id, a String; with [multiple] true it's a list of them, read with [list]. Until the
     * owner picks, there's none.
     *
     * @property key Its key in [ShardContext.prefs].
     * @property title What it's called.
     * @property detail One line under the title, or "".
     * @property domains The domains to offer, like `light` or `media_player`; empty for every entity.
     * @property multiple Whether the owner may pick more than one.
     */
    public class EntityPicker(
        public val key: String,
        public val title: String,
        public val detail: String,
        public val domains: List<String>,
        public val multiple: Boolean,
    ) : Setting() {
        init {
            checkKey(key)
            require(domains.all { DOMAIN.matches(it) }) { "a domain is lowercase letters, digits and underscores: $domains" }
        }
    }

    /**
     * A list of short texts the owner adds to and removes from: names, addresses, words. Its value is a list, read with
     * [list]; the owner can't add the same text twice, or an empty one.
     *
     * @property key Its key in [ShardContext.prefs].
     * @property title What it's called.
     * @property detail One line under the title, or "".
     * @property default The list until the owner changes it.
     * @property maxItems The most it may hold, from 1 to 100.
     */
    public class TextList(
        public val key: String,
        public val title: String,
        public val detail: String,
        public val default: List<String>,
        public val maxItems: Int,
    ) : Setting() {
        init {
            checkKey(key)
            require(maxItems in 1..100) { "maxItems is from 1 to 100" }
            require(default.size <= maxItems) { "the default holds at most maxItems" }
        }
    }

    /**
     * A color, picked or typed as `#rrggbb`. Its value is an Int, `0xRRGGBB` (no alpha).
     *
     * @property key Its key in [ShardContext.prefs].
     * @property title What it's called.
     * @property detail One line under the title, or "".
     * @property default Its value until the owner sets it, `0xRRGGBB`.
     */
    public class Color(
        public val key: String,
        public val title: String,
        public val detail: String,
        public val default: Int,
    ) : Setting() {
        init {
            checkKey(key)
            require(default in 0..0xFFFFFF) { "a color is 0xRRGGBB, with no alpha" }
        }
    }

    /**
     * A time of day, picked in 15-minute steps. Its value is an Int, minutes after midnight, from 0 to 1439.
     *
     * @property key Its key in [ShardContext.prefs].
     * @property title What it's called.
     * @property detail One line under the title, or "".
     * @property default Its value until the owner sets it, in minutes after midnight.
     */
    public class TimeOfDay(
        public val key: String,
        public val title: String,
        public val detail: String,
        public val default: Int,
    ) : Setting() {
        init {
            checkKey(key)
            require(default in 0 until 24 * 60) { "a time of day is 0 to 1439 minutes after midnight" }
        }
    }

    /**
     * [settings], shown only while the setting under [key] has one of [values]: a [Switch]'s `"true"` or `"false"`, a
     * [Choice]'s option value, a [Text]'s text. Hidden, they keep their values. They're part of the section, so their keys
     * are unique in it with the rest; [key] is an earlier setting's.
     *
     * @property key The key of the setting it follows.
     * @property values The values that show [settings].
     * @property settings What it shows; no [ShownWhen] among them.
     */
    public class ShownWhen(
        public val key: String,
        public val values: List<String>,
        public val settings: List<Setting>,
    ) : Setting() {
        init {
            checkKey(key)
            require(values.isNotEmpty()) { "at least one value shows the settings" }
            require(settings.none { it is ShownWhen }) { "a ShownWhen holds no other ShownWhen" }
        }
    }

    /** Reading list values. */
    public companion object {
        /**
         * The list under [key] in [prefs], as an [EntityPicker] with `multiple` or a [TextList] saves it: a JSON array of
         * strings. Empty when there's none, or when what's there isn't such an array; it never throws. A [TextList]'s
         * default isn't saved: use it when [prefs] has no [key].
         */
        @JvmStatic
        public fun list(prefs: SharedPreferences, key: String): List<String> {
            val raw = try {
                prefs.getString(key, null)
            } catch (e: ClassCastException) {
                null
            } ?: return emptyList()
            return StringArray.parse(raw).orEmpty()
        }
    }
}

private val KEY = Regex("^[a-z][a-z0-9_]{0,31}$")
private val DOMAIN = Regex("^[a-z0-9_]{1,64}$")

private fun checkKey(key: String) = require(KEY.matches(key)) { "a setting key is 1 to 32 lowercase letters, digits and underscores, starting with a letter: $key" }
