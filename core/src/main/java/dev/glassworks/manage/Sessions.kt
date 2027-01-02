/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.manage

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

/**
 * Writes [bytes] to [file] so that a power cut leaves the old file or the new one, never half of one: another file first, on the
 * flash before it takes [file]'s name. False, with the old one still there, when that didn't work. Not for the main thread while
 * the app starts: it waits for the flash.
 */
internal fun writeSynced(file: File, bytes: ByteArray): Boolean {
    val tmp = File(file.parentFile, file.name + ".tmp")
    val done = runCatching {
        file.parentFile?.mkdirs()
        tmp.outputStream().use { out ->
            out.write(bytes)
            out.fd.sync()
        }
        tmp.renameTo(file)
    }.getOrDefault(false)
    if (!done) runCatching { if (tmp.isFile) tmp.delete() } else runCatching {
        // The new name too, where Android lets an app do that for its folder.
        val folder = android.system.Os.open(file.parentFile!!.path, android.system.OsConstants.O_RDONLY, 0)
        try { android.system.Os.fsync(folder) } finally { android.system.Os.close(folder) }
    }
    return done
}

/** Who is signed in to the Manage page, in the files folder. It is there only once somebody has been. */
internal const val SESSIONS_FILE = "manage/sessions.json"

/** How a browser signed in to the Manage page. */
enum class SignedInWith { HOME_ASSISTANT, PANEL_CODE }

/**
 * One signed-in browser. The cookie holds a random token; the panel keeps only its SHA-256 ([key]),
 * so the file never holds a usable cookie. [id] is a short public name for the Security list.
 */
data class Session(
    val key: String,
    val id: String,
    /** The HA user's name, or null for a code sign-in. */
    val user: String?,
    val with: SignedInWith,
    /** Which browser, in words ("Safari on Mac"), from the User-Agent at sign-in. */
    val browser: String,
    val createdMs: Long,
    val lastUsedMs: Long,
    val expiresMs: Long,
    /** "Remember this browser for 30 days": the cookie outlives the browser session. */
    val remember: Boolean,
    /** Sent with every form, checked on every POST (CSRF). Not secret from this browser, secret from others. */
    val csrf: String,
    /** The HA address the panel used at sign-in. A session dies when the panel's address changes. */
    val haBase: String?,
    /** Signed in with the panel's code: the PIN it gave as well ([dev.glassworks.settings.PinLock.id]), null when none was set. */
    val pin: String? = null,
    /** The Home Assistant sign-in 1.3.0-beta.2 left on disk for a remembered browser ([KeptSeal]), until that browser comes back. */
    val sealed: String? = null,
    /** When Home Assistant last said this person is an administrator; null for never, or after a no. */
    val yes: Yes? = null,
) {
    /** [atMs] on the panel's clock since it started, and which start that was: the clock begins anew with each. */
    data class Yes(val atMs: Long, val boot: Int)


    /** Neither the form token nor a sealed sign-in: this may reach a log. */
    override fun toString() = "session-$id"
}

/**
 * The Manage page's signed-in browsers. Sessions live [rememberMs] (30 days) when remembered, else
 * [shortMs] (12 h, and the cookie dies with the browser). Every session ends when the panel's HA address
 * changes: the first [lookup] or [list] that sees another address removes every session made for the old
 * one, so they don't come back if the address does. A session signed in with the panel's code also ends when a PIN is
 * set that it didn't give ([pin]); one signed in with Home Assistant doesn't. Persisted to [file] so a remembered browser survives
 * an app restart or a reboot. Thread-safe.
 */
class SessionStore(
    private val file: File?,
    private val clock: () -> Long = System::currentTimeMillis,
    private val random: SecureRandom = SecureRandom(),
    private val rememberMs: Long = 30L * 24 * 3600 * 1000,
    private val shortMs: Long = 12L * 3600 * 1000,
    /** The most browsers at once; the least recently used one goes first. */
    private val max: Int = 20,
    /** The PIN set now ([dev.glassworks.settings.PinLock.id]), or null. */
    private val pin: () -> String? = { null },
) {
    private val sessions = LinkedHashMap<String, Session>()

    init { load() }

    /** A new session (never one the browser brought: no fixation). Returns the cookie's token and the session. */
    @Synchronized
    fun create(user: String?, with: SignedInWith, browser: String, remember: Boolean, haBase: String?, pin: String? = null): Pair<String, Session> {
        val token = randomToken(32)
        val now = clock()
        val s = Session(
            key = hash(token), id = randomToken(6), user = user, with = with, browser = browser, createdMs = now, lastUsedMs = now,
            expiresMs = now + if (remember) rememberMs else shortMs, remember = remember, csrf = randomToken(24), haBase = haBase, pin = pin,
        )
        sessions[s.key] = s
        while (sessions.size > max) sessions.remove(sessions.values.minByOrNull { it.lastUsedMs }!!.key)
        save()
        return token to s
    }

    /** The session for the cookie [token], if it is valid now and was made for [haBase]. Marks it used. */
    @Synchronized
    fun lookup(token: String?, haBase: String?): Session? {
        endOthers(haBase)
        if (token.isNullOrEmpty() || token.length > 100) return null
        val k = hash(token)
        val s = sessions[k] ?: return null
        val now = clock()
        if (now >= s.expiresMs) {
            sessions.remove(k); save(); return null
        }
        val used = s.copy(lastUsedMs = now)
        sessions[k] = used
        // Writing on every request would wear the flash; once an hour is enough for "last used".
        if (now - s.lastUsedMs > 3600_000L) save()
        return used
    }

    /** The browsers signed in for [haBase] now, last used first. */
    @Synchronized
    fun list(haBase: String?): List<Session> {
        endOthers(haBase)
        val now = clock()
        return sessions.values.filter { now < it.expiresMs }.sortedByDescending { it.lastUsedMs }
    }

    /**
     * The panel has another Home Assistant, at [haBase]: ends every session made for another address, or [all] of them, on
     * disk too. Gives the ids of those with a sign-in of their own ([seal]), which only their browser could open.
     */
    @Synchronized
    fun endFor(haBase: String?, all: Boolean): Set<String> {
        val gone = sessions.values.filter { all || it.haBase != haBase }
        if (gone.isEmpty()) return emptySet()
        sessions.values.removeAll(gone.toSet())
        saveOrDelete()
        return gone.filter { it.sealed != null }.mapTo(HashSet()) { it.id }
    }

    /** The ids of the sessions not run out, for every HA address, ending none: the sweep reads, it doesn't prune. */
    @Synchronized
    fun liveIds(): Set<String> {
        val now = clock()
        val pin = pin()
        return sessions.values.filter { now < it.expiresMs && gave(it, pin) }.mapTo(HashSet()) { it.id }
    }

    /** The browser [id] just gave or set the PIN [pin]: its session goes on with it. */
    @Synchronized
    fun gavePin(id: String, pin: String?) {
        val s = sessions.values.firstOrNull { it.id == id } ?: return
        sessions[s.key] = s.copy(pin = pin)
        save()
    }

    /**
     * The sign-in 1.3.0-beta.2 left on disk for the browser with the cookie [token]. Opened or not, it's off the disk
     * after this, so it's given once.
     */
    @Synchronized
    fun takeSealed(token: String): HaSignIn.Kept? {
        val s = sessions[hash(token)]?.takeIf { clock() < it.expiresMs } ?: return null
        val sealed = s.sealed ?: return null
        sessions[s.key] = s.copy(sealed = null)
        saveOrDelete()
        return KeptSeal.open(sealed, token, s.id)
    }

    /** Home Assistant's last yes about [id]'s person ([Session.yes]), for a start of the app soon after; null once it said no. */
    @Synchronized
    fun saidYes(id: String, yes: Session.Yes?) {
        val s = sessions.values.firstOrNull { it.id == id && it.yes != yes } ?: return
        sessions[s.key] = s.copy(yes = yes)
        // Only a remembered browser is in the file. A no that can't be written mustn't leave the yes there.
        if (!s.remember) return
        if (yes == null) saveOrDelete() else save()
    }

    /** The session [id] as it is now, or null when there's none (any more). */
    @Synchronized
    fun find(id: String): Session? = sessions.values.firstOrNull { it.id == id && clock() < it.expiresMs }

    /** Sessions that had run out when the file was read are still in it: [dropExpired] takes them out, off the main thread. */
    private var expiredOnDisk = false

    /** Removes the sessions that ran out, on disk too, with what 1.3.0-beta.2 left there for them. */
    @Synchronized
    fun dropExpired() {
        val now = clock()
        if (!sessions.values.removeAll { now >= it.expiresMs } && !expiredOnDisk) return
        expiredOnDisk = false
        saveOrDelete()
    }

    private fun gave(s: Session, pin: String?) = pin == null || s.with != SignedInWith.PANEL_CODE || s.pin == pin

    /** What [revoke] did. */
    enum class Revoked { NONE, DONE, NOT_SAVED }

    /**
     * Signs out the browser with the public [id]: at once in memory, and on disk. When the file can't be
     * written it is deleted, which signs every remembered browser out at the next start (the safe side).
     * [Revoked.NOT_SAVED]: not even that worked, so a remembered session can come back after a restart.
     */
    @Synchronized
    fun revoke(id: String): Revoked {
        val k = sessions.values.firstOrNull { it.id == id }?.key ?: return Revoked.NONE
        sessions.remove(k)
        return if (saveOrDelete()) Revoked.DONE else Revoked.NOT_SAVED
    }

    /**
     * Signs out every browser (a factory reset, #33): the ids of those that were signed in, and whether the file
     * reflects it, as [revoke] says.
     */
    @Synchronized
    fun revokeAll(): Pair<Set<String>, Revoked> {
        val ids = sessions.values.mapTo(HashSet()) { it.id }
        sessions.clear()
        return ids to if (saveOrDelete()) Revoked.DONE else Revoked.NOT_SAVED
    }

    /**
     * Ends every session made for another HA address than [haBase], or without the PIN set now, on disk too, so none
     * comes back after a restart ([saveOrDelete]).
     */
    private fun endOthers(haBase: String?) {
        val pin = pin()
        if (!sessions.values.removeAll { it.haBase != haBase || !gave(it, pin) }) return
        saveOrDelete()
    }

    /**
     * Writes the file after a session ended. When it can't be written it is deleted, which signs every remembered
     * browser out at the next start (the safe side). False: not even that worked.
     */
    private fun saveOrDelete(): Boolean {
        if (save()) return true
        val f = file ?: return true
        return runCatching { !f.exists() || f.delete() }.getOrDefault(false)
    }

    private fun load() {
        val f = file ?: return
        // One that was being written when the app went: never read, and it may hold what the file does.
        runCatching { tmp(f).delete() }
        if (!f.exists()) return
        try {
            val arr = JSONArray(f.readText())
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val s = Session(
                    key = o.getString("key"), id = o.getString("id"), user = o.optString("user").ifEmpty { null },
                    with = SignedInWith.valueOf(o.getString("with")), browser = o.optString("browser"),
                    createdMs = o.getLong("created"), lastUsedMs = o.getLong("used"), expiresMs = o.getLong("expires"),
                    remember = o.optBoolean("remember"), csrf = o.getString("csrf"), haBase = o.optString("ha").ifEmpty { null },
                    pin = o.optString("pin").ifEmpty { null }, sealed = o.optString("sealed").ifEmpty { null },
                    yes = if (o.has("yes") && o.has("boot")) Session.Yes(o.getLong("yes"), o.getInt("boot")) else null,
                )
                sessions[s.key] = s
            }
            val now = clock()
            expiredOnDisk = sessions.values.removeAll { now >= it.expiresMs }
        } catch (_: Exception) {
            // A damaged file signs everyone out; that is safe. It goes from the disk too, with what 1.3.0-beta.2 kept in it.
            sessions.clear()
            runCatching { f.delete() }
        }
    }

    /** Writes the remembered sessions; false when the file couldn't be written. */
    private fun save(): Boolean {
        val f = file ?: return true
        val arr = JSONArray()
        // A session that dies with the browser needn't survive a restart either.
        for (s in sessions.values.filter { it.remember }) arr.put(
            JSONObject().put("key", s.key).put("id", s.id).put("user", s.user ?: "").put("with", s.with.name)
                .put("browser", s.browser).put("created", s.createdMs).put("used", s.lastUsedMs).put("expires", s.expiresMs)
                .put("remember", s.remember).put("csrf", s.csrf).put("ha", s.haBase ?: "").put("pin", s.pin ?: "")
                .also { o -> s.sealed?.let { o.put("sealed", it) } }
                .also { o -> s.yes?.let { o.put("yes", it.atMs).put("boot", it.boot) } },
        )
        return writeSynced(f, arr.toString().toByteArray())
    }

    private fun tmp(f: File) = File(f.parentFile, f.name + ".tmp")

    private fun randomToken(bytes: Int): String {
        val b = ByteArray(bytes)
        random.nextBytes(b)
        return Base64.getUrlEncoder().withoutPadding().encodeToString(b)
    }

    companion object {
        fun hash(token: String): String =
            Base64.getUrlEncoder().withoutPadding().encodeToString(MessageDigest.getInstance("SHA-256").digest(token.toByteArray(Charsets.UTF_8)))

        /** "Safari on Mac", "Chrome on Windows", … from a User-Agent; "A browser" when it says nothing useful. */
        fun browserName(userAgent: String?): String {
            val ua = userAgent.orEmpty()
            val browser = when {
                "Edg/" in ua -> "Edge"
                "Firefox/" in ua -> "Firefox"
                "Chrome/" in ua || "CriOS/" in ua -> "Chrome"
                "Safari/" in ua -> "Safari"
                else -> null
            }
            val os = when {
                "iPhone" in ua -> "iPhone"
                "iPad" in ua -> "iPad"
                "Android" in ua -> "Android"
                "Mac OS X" in ua || "Macintosh" in ua -> "Mac"
                "Windows" in ua -> "Windows"
                "Linux" in ua -> "Linux"
                else -> null
            }
            return when {
                browser != null && os != null -> "$browser on $os"
                browser != null -> browser
                os != null -> "A browser on $os"
                else -> "A browser"
            }
        }
    }
}
