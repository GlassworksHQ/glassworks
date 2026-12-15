/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard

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
}

private val KEY = Regex("^[a-z][a-z0-9_]{0,31}$")

private fun checkKey(key: String) = require(KEY.matches(key)) { "a setting key is 1 to 32 lowercase letters, digits and underscores, starting with a letter: $key" }
