/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.studio

import android.icu.text.MessageFormat
import android.icu.util.ULocale
import dev.glassworks.shard.Words
import dev.glassworks.shard.format.ShardWords
import java.io.File

/** The shard's words from its own folder, formatted as a panel formats them, English standing in for what's missing. */
internal class StudioWords(dir: File, private val log: (String) -> Unit) : Words {
    private val catalogs: Map<String, Map<String, String>> = dir.listFiles { f -> f.name.endsWith(".json") }.orEmpty().sortedBy { it.name }
        .associate { f -> f.name.removeSuffix(".json").let { it to ShardWords.parse(it, f.readText()) } }.also { ShardWords.checkAll(it) }

    val languages: List<String> get() = catalogs.keys.toList()

    /** The panel's language. A language the shard lacks reads as English. */
    var chosen: String = ShardWords.SOURCE
    override val language: String get() = chosen.takeIf { it in catalogs } ?: ShardWords.SOURCE

    override fun invoke(key: String, vararg args: Pair<String, Any?>): String {
        val own = catalogs[language]?.get(key)
        val message = own ?: catalogs[ShardWords.SOURCE]?.get(key)
        if (message == null) {
            log("words/en.json has no \"$key\"")
            return key
        }
        // Glassworks' messages are a subset of ICU's, so ICU reads every one.
        val format = MessageFormat(message, ULocale.forLanguageTag(if (own != null) language else ShardWords.SOURCE))
        return format.format(args.associate { (name, value) -> name to (value ?: "{$name}") })
    }
}
