/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard

/**
 * A shard's words in the panel's language, from its `words/<lang>.json` catalogs (the format every Glassworks catalog
 * uses, docs/i18n.md). The panel implements it, with the same formatter its panes use.
 *
 * ```kotlin
 * words("hello.waves", "count" to 3)    // "3 waves" in English, "3-mal gewinkt" in German
 * ```
 *
 * A key the language lacks falls back to English; a key English lacks comes back as the key itself.
 * The panel and shard-sdk-testing implement it; later SDKs may add members, abstract ones included.
 */
public interface Words {
    /** The language the words are in now, like `en` or `pt-BR`. */
    public val language: String

    /** The message for [key], with [args] filled in: `{name}`, `{n, number}`, plurals and selects. Any thread. */
    public operator fun invoke(key: String, vararg args: Pair<String, Any?>): String
}
