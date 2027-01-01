/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.i18n

import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap

/**
 * A module's texts in every language it has: the Java resources `dev/glassworks/i18n/<module>/<lang>.json`, flat keys
 * to [Message] texts, English (`en.json`) the source. Java resources, as Vitro's locale tables are, so they load the
 * same on a panel and in a plain JVM test.
 *
 * ```kotlin
 * private val T = Catalog("timers")
 * T("timers.board.title", "count" to 4)   // "Timers · 4"
 * ```
 *
 * A text is in the module's language closest to [Language.current]: that one if the module has it, else the Android
 * language's, else English ([Language.pick]). A key that language lacks, or whose text doesn't parse, is English's,
 * with English's plural rules, so a half-done language still reads. A key English lacks too is a bug: off a panel (the
 * JVM tests) it throws; on one it is logged and the key itself is shown. tools/i18n/check.py keeps both from shipping.
 *
 * Each catalog file is read once, when first asked for. Safe on any thread.
 */
class Catalog(val module: String) {

    /** [key]'s text in the language in use, with [args] filled in. */
    operator fun invoke(key: String, vararg args: Pair<String, Any?>): String = text(key, if (args.isEmpty()) emptyMap() else args.toMap())

    /** [key]'s text in the language in use, with [args] filled in. */
    fun text(key: String, args: Map<String, Any?>): String {
        val language = language()
        if (language != "en") {
            table(language)?.get(key)?.let { own ->
                try {
                    return Message.parse(own).format(args, language)
                } catch (e: MessageError) {
                    warn("$module/$language.json: $key doesn't parse (${e.message}); English instead")
                }
            }
        }
        return english(key, args)
    }

    /** Stable English for Home Assistant, even when the panel changes language. */
    fun english(key: String, args: Map<String, Any?> = emptyMap()): String {
        val english = table("en")?.get(key)
        if (english == null) {
            onMissing(module, key)
            return key
        }
        return try {
            Message.parse(english).format(args, "en")
        } catch (e: MessageError) {
            onMissing(module, key)
            key
        }
    }

    /** The language this module speaks now: [Language.current] if it has a catalog for it, else as [Language.pick] says. */
    fun language(): String {
        val want = Language.current
        if (want == "en" || table(want) != null) return want
        return Language.pick(listOf(want, Language.androidTag), languages())
    }

    /** The languages this module has a catalog for, English among them. */
    fun languages(): List<String> = Languages.tags.filter { table(it) != null }

    private fun table(language: String): Map<String, String>? = load(module, language)

    companion object {
        private const val ROOT = "dev/glassworks/i18n"

        /** Android's runtime calls itself Dalvik (ART too); anything else is a JVM test, where a missing key fails it. */
        private val onPanel = System.getProperty("java.vm.name").orEmpty().contains("Dalvik", ignoreCase = true)

        /**
         * What a key with no English text does: throws in a JVM test, logs on a panel. Tests may replace it.
         */
        @Volatile var onMissing: (module: String, key: String) -> Unit = { module, key ->
            val msg = "i18n: $module has no English text for \"$key\" (dev/glassworks/i18n/$module/en.json)"
            if (onPanel) warn(msg) else throw IllegalStateException(msg)
        }

        /** Every loaded file, by "module/lang"; a file that isn't there is an empty marker, so it is looked for once. */
        private val loaded = ConcurrentHashMap<String, Map<String, String>>()
        private val NONE = emptyMap<String, String>()

        private fun load(module: String, language: String): Map<String, String>? {
            val id = "$module/$language"
            val t = loaded[id] ?: read("$ROOT/$id.json").also { loaded[id] = it }
            return t.takeIf { it !== NONE }
        }

        private fun read(path: String): Map<String, String> {
            val loader = Catalog::class.java.classLoader ?: ClassLoader.getSystemClassLoader()
            val text = loader.getResourceAsStream(path)?.use { it.readBytes().toString(Charsets.UTF_8) } ?: return NONE
            return try {
                val json = JSONObject(text)
                val out = HashMap<String, String>()
                for (k in json.keys()) {
                    val v = json.opt(k)
                    if (v is String) out[k] = v else warn("$path: $k isn't a string; left out")
                }
                out
            } catch (e: Exception) {
                // Any failure, on purpose: a bad catalog file must never crash a panel. Its texts fall back to
                // English (or the key), and the log names the module and language (the path) and the exception.
                warn("$path isn't a catalog; left out, so its texts fall back to English", e)
                NONE
            }
        }

        private fun warn(msg: String, e: Throwable? = null) {
            runCatching { android.util.Log.w("Glassworks.i18n", msg, e) }.onFailure { System.err.println(if (e == null) msg else "$msg: $e") }
        }

        /** Forgets every loaded file: tests that change what is on the class path. */
        internal fun forget() = loaded.clear()
    }
}
