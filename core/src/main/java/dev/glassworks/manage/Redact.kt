/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.manage

/**
 * Removes secrets and device-unique values from text people may post in an issue: the log and the
 * diagnostics file. The panel's code already never logs them; this is the second net.
 *
 * Removed: HA tokens (JWTs, `Bearer …`), `Basic …` credentials, a user and password in a URL
 * (`http://user:pass@host`), every value in a URL's query (`?auth=…`), `key=value` pairs whose name says secret (token, password, psk,
 * passphrase, key, secret, dataset, tlv), base64 32-byte keys (the ESPHome API key), long hex (Thread datasets and
 * network keys, EUI64s, extended PAN ids, serials), and MAC addresses. An adb key's fingerprint after "adb key"
 * (the Manage page's own lines, #435) becomes `<fingerprint>`, except in the panel's own log ([text]'s keepAdbKeys).
 */
object Redact {
    private val rules: List<Pair<Regex, (MatchResult) -> String>> = listOf(
        Regex("eyJ[A-Za-z0-9_-]{4,}\\.[A-Za-z0-9_-]{4,}\\.[A-Za-z0-9_-]+") to { _ -> "<token>" },
        Regex("(?<![A-Za-z0-9_-])gw[cr]_[A-Za-z0-9_-]{16,}(?![A-Za-z0-9_-])") to { _ -> "<token>" },
        Regex("(?i)\\bBearer\\s+[A-Za-z0-9._~+/=-]+") to { _ -> "Bearer <token>" },
        Regex("(?i)\\bBasic\\s+[A-Za-z0-9+/=._~-]+") to { _ -> "Basic <removed>" },
        // http://user:pass@host: the whole user part goes, up to the last @ before the path, so a raw @ in
        // the password goes too.
        Regex("(?i)\\b([a-z][a-z0-9+.-]*://)[^/?#\\s]*@") to { m -> m.groupValues[1] + "<removed>@" },
        // Every value in a URL's query: a dashboard address can carry a secret under any name (`?auth=…`).
        Regex("(?i)(\\b[a-z][a-z0-9+.-]*://[^\\s?#]*\\?)([^\\s#]*)") to { m ->
            m.groupValues[1] + m.groupValues[2].split('&').joinToString("&") { p -> if ('=' in p) p.substringBefore('=') + "=<removed>" else p }
        },
        // A quoted value to its closing quote (an escaped quote, `\"`, doesn't close it); an unquoted one to the
        // end of the field (`&`, `;`, line end), so a Wi-Fi password with spaces or commas goes whole.
        Regex("(?i)\\b([a-z_]*(?:token|password|passwd|passphrase|psk|secret|api_?key|network_?key|noise_?key|key|dataset|tlv|code_verifier))(\"?\\s*[:=]\\s*)(\"(?:[^\"\\\\\\n]|\\\\.)*\"|'(?:[^'\\\\\\n]|\\\\.)*'|[^&;\\n]+)") to
            { m -> m.groupValues[1] + m.groupValues[2] + (if (m.groupValues[3].startsWith("\"")) "\"<removed>\"" else if (m.groupValues[3].startsWith("'")) "'<removed>'" else "<removed>") },
        Regex("(?<![A-Za-z0-9+/])[A-Za-z0-9+/]{43}=") to { _ -> "<key>" },
        Regex("\\b(?:[0-9A-Fa-f]{2}[:-]){7}[0-9A-Fa-f]{2}\\b") to { _ -> "<eui64>" },
        Regex("\\b(?:[0-9A-Fa-f]{2}[:-]){5}[0-9A-Fa-f]{2}\\b") to { _ -> "<mac>" },
        Regex("\\b[0-9A-Fa-f]{16,}\\b") to { _ -> "<hex>" },
    )

    private val adbKey = Regex("\\badb key (?:[0-9A-F]{2}:){15}[0-9A-F]{2}\\b")
    private val sensitiveKey = Regex(
        "(?i)(?:^|[._-])(?:token|password|passwd|passphrase|psk|secret|api_?key|network_?key|noise_?key|private_?key|key|dataset|tlv|auth|credential|bearer)(?:$|[._-])",
    )

    /** True when a structured diagnostic field name itself implies a secret or credential. */
    fun isSensitiveKey(key: String): Boolean = sensitiveKey.containsMatchIn(key)

    /**
     * [s] with the above removed. [keepAdbKeys]: an adb key's fingerprint after "adb key" stays whole, for the
     * Log page on the panel, which records who let which computer in; the diagnostics file, which people post,
     * drops it.
     */
    fun text(s: String, keepAdbKeys: Boolean = false): String {
        if (!keepAdbKeys) return all(adbKey.replace(s, "adb key <fingerprint>"))
        // Each fingerprint stands aside as a marker no rule matches, so a secret that contains one goes as a whole,
        // marker and all; the markers left are the fingerprints outside any secret. The marker's character is taken out
        // of the text first, so the text itself can't pose as a marker.
        val clean = s.replace(MARK, ' ')
        val kept = adbKey.findAll(clean).map { it.value }.toList()
        var i = 0
        val marked = adbKey.replace(clean) { "$MARK${i++}$MARK" }
        return Regex("$MARK(\\d{1,6})$MARK").replace(all(marked)) { m -> m.groupValues[1].toIntOrNull()?.let(kept::getOrNull) ?: "" }
    }

    private const val MARK = '\u0001'

    private fun all(s: String): String = rules.fold(s) { acc, (re, to) -> re.replace(acc, to) }
}
