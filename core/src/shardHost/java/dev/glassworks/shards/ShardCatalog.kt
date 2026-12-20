/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.shards

import dev.glassworks.esphome.EspHomeLog
import dev.glassworks.i18n.Language
import dev.glassworks.i18n.Message
import dev.glassworks.i18n.MessageError
import dev.glassworks.shard.Words
import dev.glassworks.shard.format.ShardWords
import java.io.File

/**
 * A shard's words ([Words]), from the `words/<lang>.json` it ships, with the panel's own rules (`Catalog`): the
 * panel's language if the shard has it, else Android's, else English; a key that language lacks, or whose text
 * doesn't parse, is English's; a key English lacks too is logged and shown as the key. Formatted by pane-api's
 * [Message], so a shard's plurals and numbers read as the panel's do.
 */
class ShardCatalog(
    private val id: String,
    /** Each language's catalog, English among them. */
    private val catalogs: Map<String, Map<String, String>>,
    /** The panel's language now. */
    private val current: () -> String = { Language.current },
    private val androidTag: () -> String = { Language.androidTag },
) : Words {
    override val language: String
        get() {
            val want = current()
            if (want in catalogs) return want
            return Language.pick(listOf(want, androidTag()), catalogs.keys, fallback = ShardWords.SOURCE)
        }

    override fun invoke(key: String, vararg args: Pair<String, Any?>): String {
        val map = if (args.isEmpty()) emptyMap() else args.toMap()
        val lang = language
        if (lang != ShardWords.SOURCE) {
            catalogs[lang]?.get(key)?.let { own ->
                try {
                    return Message.parse(own).format(map, lang)
                } catch (e: MessageError) {
                    EspHomeLog.w("shard $id: words/$lang.json: $key doesn't parse; English instead")
                }
            }
        }
        val english = catalogs[ShardWords.SOURCE]?.get(key)
        if (english == null) {
            EspHomeLog.w("shard $id has no English text for \"$key\"")
            return key
        }
        return try {
            Message.parse(english).format(map, ShardWords.SOURCE)
        } catch (e: MessageError) {
            EspHomeLog.w("shard $id: words/en.json: $key doesn't parse")
            key
        }
    }

    companion object {
        /** The catalogs in an installed shard's `words/` folder, [dir]. A file that doesn't read is left out, and logged. */
        fun load(id: String, dir: File): ShardCatalog {
            val catalogs = dir.listFiles { f -> f.isFile && f.name.endsWith(".json") }.orEmpty().mapNotNull { f ->
                val lang = f.name.removeSuffix(".json")
                runCatching { lang to ShardWords.parse(lang, f.readText()) }
                    .onFailure { EspHomeLog.w("shard $id: ${f.name} left out: ${it.message}") }.getOrNull()
            }.toMap()
            return ShardCatalog(id, catalogs)
        }

        /**
         * The catalogs of a shard compiled into the app (#2483), from its resources under [base]: `index.txt` lists its
         * languages, one per line, and `<lang>.json` each one's words. One that doesn't read is left out, and logged.
         */
        fun resources(id: String, base: String, loader: ClassLoader = ShardCatalog::class.java.classLoader!!): ShardCatalog {
            fun read(path: String) = loader.getResourceAsStream(path)?.use { it.readBytes().toString(Charsets.UTF_8) }
            val langs = read(base + "/index.txt")?.lines()?.map { it.trim() }?.filter { it.isNotEmpty() }.orEmpty()
            if (langs.isEmpty()) EspHomeLog.w("shard $id: no words in the app ($base)")
            val catalogs = langs.mapNotNull { lang ->
                runCatching { lang to ShardWords.parse(lang, read(base + "/" + lang + ".json") ?: error("missing")) }
                    .onFailure { EspHomeLog.w("shard $id: $lang.json left out: ${it.message}") }.getOrNull()
            }.toMap()
            return ShardCatalog(id, catalogs)
        }
    }
}
