/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.pane

import dev.glassworks.i18n.Catalog
import java.util.Locale
import kotlin.math.roundToInt

private val T = Catalog("pane")

/**
 * Changing a setting, the same on every settings surface (#242). The panel's menu and the Manage page
 * both change an item through [change]: it checks the value as the panel's control limits it (a number
 * in the slider's range, one of the duration's choices, an option's id) and then calls the item's own
 * `save`. So the checks live here once, and a browser can't send what the panel wouldn't take.
 */
object SettingsChange {

    /** The key of a section's on/off ([SettingsSection.master]). */
    const val MASTER = "on"

    /**
     * The items of [section] a person can change, in page order, each with its key: [MASTER] for its
     * on/off, else the titles from the section down, `/`-joined ("Who may connect/IP addresses …").
     * The titles are the panel's language; [keyed] also gives each item a path that isn't.
     */
    fun changeable(section: SettingsSection): List<Pair<String, SettingsItem>> = keyed(section).map { it.path to it.item }

    /**
     * One item a person can change: [key], its name on every panel whatever the language (each step's
     * [copyKey], else what the caller's fallback makes of its title), and [path], its titles in the panel's
     * language ([changeable]'s key). They are the same for a page that keys nothing.
     */
    class Keyed(val key: String, val path: String, val item: SettingsItem)

    /**
     * The items of [section] a person can change, in page order, as [changeable] lists them, each also with
     * a [Keyed.key]: [MASTER] for its on/off, else each step from the section down, `/`-joined, as the item's
     * [copyKey] when it has one, else [fallback] of its title (the core maps its own sections' titles to the
     * English they had before catalogs). The Manage page copies settings between panels by this key.
     */
    fun keyed(section: SettingsSection, fallback: (String) -> String = { it }): List<Keyed> {
        fun step(i: SettingsItem, title: String) = i.copyKey ?: fallback(title)
        fun walk(items: List<SettingsItem>, keyPrefix: String, pathPrefix: String): List<Keyed> = items.flatMap { i ->
            when {
                i is SettingsItem.Group -> walk(i.items, keyPrefix + step(i, i.title) + "/", pathPrefix + i.title + "/")
                // A native view's typed twin: its items as if they sat here (#269).
                i is SettingsItem.Native -> walk(twinOf(i), keyPrefix, pathPrefix)
                i is SettingsItem.Link -> walk(twinOf(i), keyPrefix + step(i, i.title) + "/", pathPrefix + i.title + "/")
                canChange(i) -> titleOf(i).let { t -> listOf(Keyed(keyPrefix + step(i, t), pathPrefix + t, i)) }
                else -> emptyList()
            }
        }
        return listOfNotNull(section.master?.let { Keyed(MASTER, MASTER, it) }) + walk(section.items, "", "")
    }

    /**
     * The item at [key] in [section], or null when the page has no such item now. [key] is its [Keyed.key], with
     * [fallback] as [keyed] takes it: the same on every panel and in every language, so a page made before a change of
     * language still finds the item it showed. An item without a copy key is at its title path, as before keys.
     */
    fun find(section: SettingsSection, key: String, fallback: (String) -> String = { it }): SettingsItem? =
        keyed(section, fallback).firstOrNull { it.key == key }?.item

    /**
     * The item at title path [path] in [section] ([Keyed.path], the titles in the panel's language), or null. A
     * different space from [find]'s keys: a title path never finds the item another item's key names.
     */
    fun findByPath(section: SettingsSection, path: String): SettingsItem? = keyed(section).firstOrNull { it.path == path }?.item

    /** [n]'s typed twin as it is now, or none when reading it fails. */
    fun twinOf(n: SettingsItem.Native): List<SettingsItem> = runCatching { n.twin() }.getOrDefault(emptyList())

    /** [l]'s typed twin as it is now, or none when reading it fails. */
    fun twinOf(l: SettingsItem.Link): List<SettingsItem> = runCatching { l.twin() }.getOrDefault(emptyList())

    /** A kind of item a person changes (a Text only while [SettingsItem.Text.enabled]). */
    fun canChange(i: SettingsItem): Boolean = when (i) {
        is SettingsItem.Text -> runCatching { i.enabled() }.getOrDefault(false)
        is SettingsItem.Switch, is SettingsItem.Slider, is SettingsItem.Duration, is SettingsItem.TimeRange, is SettingsItem.Choice,
        is SettingsItem.SignIn, is SettingsItem.Action, is SettingsItem.Wifi -> true
        else -> false
    }

    fun titleOf(i: SettingsItem): String = when (i) {
        is SettingsItem.Text -> i.title
        is SettingsItem.Switch -> i.title
        is SettingsItem.Slider -> i.title
        is SettingsItem.Duration -> i.title
        is SettingsItem.TimeRange -> i.title
        is SettingsItem.Choice -> i.title
        is SettingsItem.SignIn -> i.title
        is SettingsItem.Action -> i.title
        is SettingsItem.Wifi -> i.title
        is SettingsItem.Link -> i.title
        is SettingsItem.Group -> i.title
        is SettingsItem.States -> i.title
        is SettingsItem.Info -> runCatching { i.title() }.getOrDefault("")
        is SettingsItem.Native -> i.key
        is SettingsItem.Blueprints -> BLUEPRINTS
        is SettingsItem.Note, is SettingsItem.Status, is SettingsItem.Tiles -> ""
    }

    /** Outcome of validating [raw] against [item] without mutating panel state. */
    sealed class Validation {
        /** Value is valid for [item]; [normalized] is the canonical wire representation and [shown] is its display text. */
        class Ok(val normalized: String, val shown: String) : Validation()

        /** Value is invalid for [item]; [code] is a stable machine-readable reason code, [problem] is localized text. */
        class Invalid(val code: String, val problem: String) : Validation()
    }

    /**
     * Checks [raw] against [item]'s limits without saving, returning a [Validation] with canonical normalization and
     * machine-readable reason codes. Both [change] and the Manage API's preview endpoint share this logic.
     */
    fun validate(item: SettingsItem, raw: String): Validation {
        // "1,25" is how half of Europe writes it.
        val v = raw.trim().let { if ((item as? SettingsItem.Text)?.kind == SettingsItem.TextKind.DECIMAL) it.replace(',', '.') else it }
        if (v.length > MAX_LENGTH) return Validation.Invalid("too_long", T("pane.change.too_long"))
        if (v.any { it.code < 0x20 }) return Validation.Invalid("invalid_characters", T("pane.change.bad_characters"))
        return when (item) {
            is SettingsItem.Text -> {
                if (!canChange(item)) return Validation.Invalid("not_available", CANT_NOW)
                val ok = when (item.kind) {
                    SettingsItem.TextKind.NUMBER -> v.all(Char::isDigit)
                    SettingsItem.TextKind.DECIMAL -> v.isEmpty() || DECIMAL.matches(v)
                    SettingsItem.TextKind.COLOR -> COLOR.matches(v)
                    else -> true
                }
                if (!ok) {
                    val (code, msg) = when (item.kind) {
                        SettingsItem.TextKind.NUMBER -> "invalid_number" to T("pane.change.digits")
                        SettingsItem.TextKind.COLOR -> "invalid_color" to T("pane.change.color")
                        else -> "invalid_decimal" to T("pane.change.decimal")
                    }
                    return Validation.Invalid(code, msg)
                }
                item.problem(v)?.let { return Validation.Invalid("out_of_range", it) }
                val normalized = if (item.kind == SettingsItem.TextKind.COLOR) "#" + v.removePrefix("#").lowercase() else item.saves(v)
                val display = runCatching { if (normalized.isBlank()) item.shown(normalized).ifBlank { item.hint } else item.shown(normalized) }.getOrDefault(normalized)
                Validation.Ok(normalized, display)
            }
            is SettingsItem.Switch -> when (v) {
                "on" -> Validation.Ok("on", "on")
                "off" -> Validation.Ok("off", "off")
                else -> Validation.Invalid("invalid_boolean", T("pane.change.not_on_off"))
            }
            is SettingsItem.Slider -> {
                val f = v.toFloatOrNull()?.takeIf { it.isFinite() } ?: return Validation.Invalid("invalid_number", T("pane.change.not_number"))
                if (f < item.min - EPS || f > item.max + EPS) {
                    return Validation.Invalid("out_of_range", outOfRange(item.min, item.max))
                }
                val snapped = snap(f, item.min, item.max, item.step)
                Validation.Ok(plain(snapped), runCatching { item.shown(snapped) }.getOrDefault(plain(snapped)))
            }
            is SettingsItem.Duration -> {
                val s = v.toIntOrNull()
                if (s == null || (!takes(item, s) && s != runCatching { item.value() }.getOrNull())) {
                    return Validation.Invalid("invalid_option", PICK)
                }
                Validation.Ok(s.toString(), runCatching { item.shown(s) }.getOrDefault(s.toString()))
            }
            is SettingsItem.TimeRange -> {
                if (v.isNotEmpty() && parseRange(v) == null) return Validation.Invalid("invalid_time_range", T("pane.change.time_range"))
                fun step(m: Int) = if (item.stepMin <= 0) m else Math.floorMod(((m + item.stepMin / 2) / item.stepMin) * item.stepMin, 24 * 60)
                val normalized = parseRange(v)?.let { (a, b) -> "${hhmm(step(a))}-${hhmm(step(b))}" }.orEmpty()
                Validation.Ok(normalized, runCatching { item.shown(normalized) }.getOrDefault(normalized))
            }
            is SettingsItem.Choice -> {
                val opts = runCatching { item.options() }.getOrElse { return Validation.Invalid("not_available", CANT_NOW) }
                val match = opts.firstOrNull { it.first == v } ?: return Validation.Invalid("invalid_option", PICK)
                val display = runCatching { item.line?.invoke(v) ?: match.second }.getOrDefault(match.second)
                Validation.Ok(v, display)
            }
            is SettingsItem.Action -> {
                if (v != SettingsItem.Action.RUN) return Validation.Invalid("unsupported_item", CANT_HERE)
                Validation.Ok(v, item.label)
            }
            else -> Validation.Invalid("unsupported_item", CANT_HERE)
        }
    }

    /** Whether [item] can be [seconds] long: one of its choices, or what it takes from elsewhere ([SettingsItem.Duration.takes]). */
    fun takes(item: SettingsItem.Duration, seconds: Int): Boolean = seconds in item.choices || item.takes?.contains(seconds) == true

    /**
     * Applies [raw], the value as text, to [item]: checked, then the item's `save`. [done] gets null when
     * it saved, else what went wrong, in words for the person. A switch takes `on` or `off`; a time range
     * `HH:MM-HH:MM` or empty for none; an action `run` ([SettingsItem.Action.RUN]). A save that throws is an answer too (#63 F8).
     */
    fun change(item: SettingsItem, raw: String, done: (String?) -> Unit) {
        val checked = when (val r = validate(item, raw)) {
            is Validation.Invalid -> return done(r.problem)
            is Validation.Ok -> r.normalized
        }
        try {
            when (item) {
                is SettingsItem.Text -> item.save(checked, done)
                is SettingsItem.Switch -> item.save(checked == "on", done)
                is SettingsItem.Slider -> item.save(checked.toFloat(), done)
                is SettingsItem.Duration -> item.save(checked.toInt(), done)
                is SettingsItem.TimeRange -> item.save(checked, done)
                is SettingsItem.Choice -> item.save(checked, done)
                is SettingsItem.Action -> item.run(done)
                else -> done(CANT_HERE)
            }
        } catch (e: Throwable) {
            done(couldNot(e))
        }
    }

    /**
     * Saves a sign-in's [user] and [password] after the checks a stream's sign-in needs (RTSP and ONVIF
     * put them in `user:password`): a name with no colon or spaces, a password, both within their length.
     * An empty [password] keeps the one stored, so the name can change alone; with none stored it is
     * refused. The password is never in what [done] says.
     */
    fun signIn(item: SettingsItem.SignIn, user: String, password: String, done: (String?) -> Unit) {
        // A secret alone has no user name: whatever a surface sends for one is dropped.
        val u = if (item.askUser) user.trim() else ""
        val problem = when {
            !item.askUser -> null
            u.isEmpty() -> T("pane.change.username_empty")
            u.length > USER_MAX -> T("pane.change.username_long", "max" to USER_MAX)
            u.any { it == ':' || it.isWhitespace() || it.code < 0x20 } -> T("pane.change.username_characters")
            else -> null
        } ?: when {
            password.isEmpty() && !runCatching { item.isSet() }.getOrDefault(false) -> TYPE_PASSWORD
            password.length > PASSWORD_MAX -> T("pane.change.password_long", "max" to PASSWORD_MAX)
            password.any { it.code < 0x20 || it.code == 0x7f } -> T("pane.change.password_characters")
            else -> null
        }
        if (problem != null) return done(problem)
        try { item.save(u to password.ifEmpty { null }, done) } catch (e: Throwable) { done(COULD_NOT_SIGN_IN) }
    }

    /**
     * Joins the Wi-Fi network [network] with [password] ([SettingsItem.Wifi]) after the checks every surface makes: a
     * name of 1 to 32 bytes (Wi-Fi's limit), a password of at most [WIFI_PASSWORD_MAX] characters (empty for an open
     * network), neither with control characters. Whether the password fits the network's security is the join's to
     * say. The password is never in what [done] says, nor in a thrown exception's text.
     */
    fun wifi(item: SettingsItem.Wifi, network: String, password: String, done: (String?) -> Unit) {
        // The name goes to the join exactly as picked or typed: Android matches a network by its exact bytes, and a
        // name may really start or end with a space. A stray space typed by mistake fails the join, which goes back.
        wifiProblem(item, network, password)?.let { return done(it) }
        runCatching { item.join(network, password, done) }.onFailure { done(COULD_NOT_JOIN) }
    }

    /** What [wifi] refuses before it joins, or null: a surface checks this before asking for the panel's code. */
    fun wifiProblem(item: SettingsItem.Wifi, network: String, password: String): String? = when {
        !runCatching { item.open() }.getOrDefault(false) -> WIFI_BUSY
        network.isBlank() -> T("pane.wifi.pick")
        network.toByteArray(Charsets.UTF_8).size > WIFI_NAME_MAX -> T("pane.wifi.name_long", "max" to WIFI_NAME_MAX)
        network.any { it.code < 0x20 || it.code == 0x7f } -> T("pane.wifi.name_characters")
        password.length > WIFI_PASSWORD_MAX -> T("pane.wifi.password_long", "max" to WIFI_PASSWORD_MAX)
        password.any { it.code < 0x20 || it.code == 0x7f } -> T("pane.wifi.password_characters")
        else -> null
    }

    /** Clear: the sign-in is removed. */
    fun clear(item: SettingsItem.SignIn, done: (String?) -> Unit) {
        try { item.save(null, done) } catch (e: Throwable) { done(COULD_NOT_SIGN_IN) }
    }

    /** A typed value as its row shows it: [SettingsItem.Text.shown], else its hint while it's empty. */
    fun shown(i: SettingsItem.Text): String {
        val v = i.value()
        return if (v.isBlank()) i.shown(v).ifBlank { i.hint } else i.shown(v)
    }

    /** The row's line for the picked option: its [SettingsItem.Choice.line], else its name, or its id when it has none. */
    fun shown(i: SettingsItem.Choice): String {
        val v = i.value()
        i.line?.let { return it(v) }
        return i.options().firstOrNull { it.first == v }?.second ?: v
    }

    /** The slider's value on its steps, as the panel's slider snaps it. */
    fun snap(v: Float, min: Float, max: Float, step: Float): Float {
        if (step <= 0f) return v.coerceIn(min, max)
        val n = ((v.coerceIn(min, max) - min) / step).roundToInt()
        // In the numbers as they're written: in floats, 13 steps of 0.1 are 1.3000001, another value than the 1.3 someone else has.
        return (exact(min) + n * exact(step)).toFloat().coerceIn(min, max)
    }

    private fun exact(f: Float): Double = f.toString().toDouble()

    /** "Pick from 0.5 to 3." */
    fun outOfRange(min: Float, max: Float): String = T("pane.change.range", "min" to plain(min), "max" to plain(max))

    /** [i] as a field to type it in, for a slider with too many steps to slide ([SettingsItem.Slider.typed]). It takes what the slider does. */
    fun typed(i: SettingsItem.Slider): SettingsItem.Text {
        val whole = i.min >= 0f && i.min % 1f == 0f && i.step % 1f == 0f
        return SettingsItem.Text(
            i.title, outOfRange(i.min, i.max), if (whole) SettingsItem.TextKind.NUMBER else SettingsItem.TextKind.PLAIN,
            value = { plain(i.value()) }, shown = { v -> v.toFloatOrNull()?.let(i.shown) ?: v },
        ) { v, done -> change(i, v, done) }
    }

    /** 2.5, 0.1, 100: as typed. */
    fun plain(f: Float): String = java.math.BigDecimal(f.toString()).stripTrailingZeros().toPlainString()

    /** What a save that threw says. */
    fun couldNot(e: Throwable): String = T("pane.change.not_saved", "why" to (e.message ?: e.javaClass.simpleName))

    fun hhmm(min: Int): String = String.format(Locale.ROOT, "%02d:%02d", min / 60, min % 60)

    /** `22:00-07:00` as minutes after midnight, or null. */
    fun parseRange(w: String): Pair<Int, Int>? {
        val m = Regex("""^\s*(\d{1,2}):(\d{2})\s*-\s*(\d{1,2}):(\d{2})\s*$""").find(w) ?: return null
        val (h1, m1, h2, m2) = m.destructured
        if (m1.toInt() > 59 || m2.toInt() > 59) return null
        val a = h1.toInt() * 60 + m1.toInt(); val b = h2.toInt() * 60 + m2.toInt()
        return if (a < 24 * 60 && b < 24 * 60) a to b else null
    }

    /** A change that takes effect when the app starts again ([SettingsItem.Text.restartsApp]): the banner's words on both surfaces. */
    val RESTART_TEXT: String get() = T("pane.change.restart")

    /** Under "In Home Assistant", when a row is dimmed. */
    val OFF_BY_DEFAULT: String get() = T("pane.change.off_by_default")

    /** Whether a saved change waits for the app to start again. */
    fun restarts(i: SettingsItem): Boolean = (i as? SettingsItem.Text)?.restartsApp == true || (i as? SettingsItem.Switch)?.restartsApp == true

    const val USER_MAX = 64
    const val PASSWORD_MAX = 128

    /** A sign-in's save that threw: no exception text, which could hold what was typed. */
    val COULD_NOT_SIGN_IN: String get() = T("pane.change.sign_in_not_saved")
    val TYPE_PASSWORD: String get() = T("pane.change.password_empty")
    /** A set sign-in's password field: the stored one never shows, so it takes a new one. */
    val NEW_PASSWORD: String get() = T("pane.change.password_new")

    /** A Wi-Fi network's name: 32 bytes ([wifi]). */
    const val WIFI_NAME_MAX = 32
    /** A WPA passphrase is 8 to 63 characters, a raw key 64 hex digits ([wifi]). */
    const val WIFI_PASSWORD_MAX = 64
    /** The Wi-Fi sheet's fields and its button, on both surfaces. */
    val WIFI_NAME: String get() = T("pane.wifi.name")
    val WIFI_PASSWORD: String get() = T("pane.wifi.password")
    val WIFI_JOIN: String get() = T("pane.wifi.join")
    val WIFI_BUSY: String get() = T("pane.wifi.busy")
    /** A Wi-Fi join that threw: no exception text, which could hold what was typed. */
    val COULD_NOT_JOIN: String get() = T("pane.wifi.not_started")

    val CANT_NOW: String get() = T("pane.change.cant_now")
    val CANT_HERE: String get() = T("pane.change.cant_here")
    val PICK: String get() = T("pane.change.pick")

    private const val MAX_LENGTH = 2000
    private const val EPS = 1e-4f
    private val DECIMAL = Regex("""^\d+(\.\d+)?$""")
    private val COLOR = Regex("""^#?[0-9a-fA-F]{6}$""")
}
