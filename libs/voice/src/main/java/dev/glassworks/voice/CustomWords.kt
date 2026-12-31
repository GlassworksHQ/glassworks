package dev.glassworks.voice

import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.MalformedURLException
import java.net.URL
import java.util.UUID
import java.util.concurrent.CancellationException
import java.util.concurrent.atomic.AtomicInteger

/**
 * A microWakeWord model somebody added from a manifest URL, the format ESPHome's `micro_wake_word` takes: a
 * `.json` that names the model file and carries its `probability_cutoff` and `sliding_window_size`.
 *
 * @property url       The manifest's address, as it was added.
 * @property model     The word: its id ([CustomWords.idFor]), phrase, the model's SHA-256 as downloaded, and the
 *                     cutoff and window the manifest asks for.
 * @property languages The manifest's `trained_languages`, as language codes.
 */
public data class CustomWord(
    public val url: String,
    public val model: MicroModel,
    public val languages: List<String> = listOf("en"),
) {
    /** The stored form: what [fromJson] reads back. */
    public fun toJson(): String = JSONObject()
        .put("url", url).put("id", model.id).put("phrase", model.phrase).put("sha256", model.sha256)
        .put("cutoff", model.cutoff.toDouble()).put("window", model.window).put("languages", JSONArray(languages))
        .toString()

    /** Helpers to read a stored word. */
    public companion object {
        /** The word [toJson] wrote, or null for anything else (a damaged or older value). */
        public fun fromJson(json: String?): CustomWord? {
            if (json.isNullOrBlank()) return null
            return try {
                val o = JSONObject(json)
                val languages = o.optJSONArray("languages")?.let { a -> (0 until a.length()).mapNotNull { a.optString(it).ifEmpty { null } } }
                    .orEmpty().ifEmpty { listOf("en") }
                CustomWord(
                    url = o.getString("url"),
                    model = MicroModel(o.getString("id"), o.getString("phrase"), o.getString("sha256"), o.getDouble("cutoff").toFloat(), o.getInt("window")),
                    languages = languages,
                // Only the id its phrase makes: it names the model file, so a damaged one can't point outside `custom/`.
                // The bounds a manifest is held to: a damaged window would size the detector's buffer.
                ).takeIf { it.model.id == CustomWords.idFor(it.model.phrase) && it.model.window in 1..CustomWords.MAX_WINDOW && it.model.cutoff > 0f && it.model.cutoff <= 1f }
            } catch (_: JSONException) {
                null
            }
        }
    }
}

/** Where a custom word's download is. */
public data class CustomProgress(
    /** What it is doing. */
    public val stage: Stage,
    /** The manifest's address. */
    public val url: String,
    /** Bytes of the model received so far; 0 before it starts. */
    public val done: Long,
    /** The model's size when the server said it, else null. */
    public val total: Long?,
) {
    /** The steps of adding a word, in order. */
    public enum class Stage {
        /** Reading the manifest. */
        Manifest,

        /** Downloading the model. */
        Model,

        /** Checking the model: its hash is taken and TensorFlow Lite loads it once. */
        Checking,
    }

    /** How far the model download is, 0 to 1, or null while the size is unknown or the model hasn't started. */
    public val fraction: Float? get() = if (stage != Stage.Model || total == null || total <= 0) null else (done.toFloat() / total).coerceIn(0f, 1f)
}

/** Why a manifest wasn't taken. */
public enum class ManifestProblem {
    /** The address isn't an `http://` or `https://` one. */
    Address,

    /**
     * The address has a user name or password in it, or a token in its query over plain `http://`, where anyone on the
     * network could read it. A plain `http://` address on the home network is fine.
     */
    Credentials,

    /** The page isn't JSON. */
    NotJson,

    /** `type` is there and isn't `micro`: not a microWakeWord manifest. */
    WrongType,

    /** A version or setting this panel can't run: `version` other than 2, or a `feature_step_size` other than 10. */
    Unsupported,

    /** There's no `wake_word`. */
    NoPhrase,

    /** There's no `model`, or it isn't an `http://` or `https://` address. */
    NoModel,

    /** `probability_cutoff` isn't a number above 0 and up to 1. */
    Cutoff,

    /** `sliding_window_size` isn't a whole number from 1 to 50. */
    Window,
}

/** What went wrong adding a word ([CustomWords.problem]). */
public sealed interface CustomFailure {
    /** The manifest or the model couldn't be downloaded or saved. */
    public data class Download(
        /** Why. */
        val failure: ModelFailure,
    ) : CustomFailure

    /** The manifest isn't one this panel takes. */
    public data class Manifest(
        /** Why. */
        val problem: ManifestProblem,
    ) : CustomFailure

    /** The download isn't a microWakeWord model: TensorFlow Lite refused it, or it isn't the shape microWakeWord has. */
    public data object NotAModel : CustomFailure
}

/** The last try that failed. Its [message] is for the log; show people [failure]. */
public data class CustomProblem(
    /** The address that was tried. */
    public val url: String,
    /** Why it failed. */
    public val failure: CustomFailure,
    /** What happened, in English, for the log. */
    public val message: String,
)

/**
 * One try's connection, so stopping the try lets go of it at once: while it connects, between redirects, and as it
 * reads. The try gives it each connection as it opens one ([hold]).
 */
internal class Attempt {
    private var stopped = false
    private var release: (() -> Unit)? = null

    /** Holds [next] as the connection to let go of. If the try is stopped already, lets go of it now and ends the try. */
    fun hold(next: () -> Unit) {
        val now = synchronized(this) { release = next; stopped }
        if (now) {
            next()
            throw CancellationException()
        }
    }

    /** Stops the try: lets go of the connection it holds, and of any it opens from now on. */
    fun stop() {
        val r = synchronized(this) { stopped = true; release }
        r?.invoke()
    }
}

/** The values of a manifest that [CustomWords] uses, with the model's address. */
internal class ParsedManifest(val model: URL, val phrase: String, val cutoff: Float, val window: Int, val languages: List<String>) {
    companion object
}

/** A manifest that isn't one this panel takes. */
internal class ManifestException(val problem: ManifestProblem, message: String) : Exception(message)

/**
 * An open download: its bytes, their number when the server said it (-1 otherwise), the address it came from after any
 * redirects, and how to let go of its connection. [close] can come from another thread, to stop a read that is waiting.
 */
internal class Fetch(val stream: InputStream, val length: Long, val url: URL, private val release: () -> Unit = {}) : Closeable {
    override fun close() {
        try { stream.close() } catch (_: IOException) { } finally { release() }
    }
}

/**
 * The one custom wake word a panel can have: a microWakeWord model added by the address of its manifest (the `.json`
 * ESPHome's `micro_wake_word` takes), so a German or self-trained word works without `adb`.
 *
 * [add] works in the background: it reads the manifest, downloads the model it names (next to the manifest, or at a full
 * address), checks it, and only then replaces the word it had. A try that fails leaves that word as it was and says why
 * in [problem]. While it runs, [progress] says where it is. [onChanged] hears every change, on the downloading thread.
 *
 * The word's record is in [prefs] ([KEY]); the model is `<id>.tflite` in [dir]. The model's SHA-256 is taken at the
 * download and kept: [VoiceEngine] loads the file only while it still matches, so a file changed on the panel afterwards
 * isn't used. Nothing downloaded again changes it unless [add] is called, so a model changed at its address doesn't
 * replace the one the person confirmed. The id is `custom_` and the phrase, so it never clashes with an official word.
 *
 * Only microWakeWord v2 models (`version: 2`, 10 ms features) run; others are refused with [ManifestProblem.Unsupported].
 */
public class CustomWords internal constructor(
    private val dir: File,
    private val prefs: SharedPreferences,
    private val fetch: (URL, Attempt) -> Fetch,
    private val validate: (File, MicroModel) -> Unit,
    private val rename: (File, File) -> Boolean = { from, to -> from.renameTo(to) },
    private val hash: (File) -> String = { ModelFetcher.sha256(it) },
) {
    /** The word's record in [prefs] and its model in [dir] (`custom/` in the models directory). */
    public constructor(dir: File, prefs: SharedPreferences) : this(dir, prefs, { url, attempt -> httpFetch(url, attempt) }, { file, model -> loadOnce(file, model) })

    /**
     * Called after a change: the progress moved, a try failed, or the word changed. `wordChanged`: the word is
     * another one than before, or gone, so Home Assistant should read the wake words again. Any thread.
     */
    @Volatile public var onChanged: ((wordChanged: Boolean) -> Unit)? = null

    private val lock = Any()
    private val generation = AtomicInteger()
    @Volatile private var working: CustomProgress? = null
    @Volatile private var failed: CustomProblem? = null
    private var attempt = Attempt()
    private var cachedJson: String? = null
    private var cachedWord: CustomWord? = null
    private var lastTick = 0L

    /** The word that is added now, or null. */
    public val word: CustomWord?
        get() = synchronized(lock) {
            val json = prefs.getString(KEY, null)
            if (json != cachedJson) { cachedJson = json; cachedWord = CustomWord.fromJson(json) }
            cachedWord
        }

    /** Where a word's add has got to, or null when none is running. */
    public val progress: CustomProgress? get() = working

    /** The last add that failed, until the next one starts or the word is removed. */
    public val problem: CustomProblem? get() = failed

    /** The manifest address to show: the one being added, else the one that failed, else the word's own, else "". */
    public val requestedUrl: String get() = working?.url ?: failed?.url ?: word?.url.orEmpty()

    /** The model file of [w]. It may be missing or changed: [VoiceEngine] checks it against [MicroModel.sha256]. */
    public fun modelFile(w: CustomWord): File = File(dir, "${w.model.id}.tflite")

    /**
     * Adds the word whose manifest is at [address]: in the background, replacing the word it has once it is
     * downloaded and checked. A new [add] or [remove] stops one that is running. An empty [address] removes the word.
     */
    public fun add(address: String) {
        val text = address.trim()
        if (text.isEmpty()) return remove()
        val next = Attempt()
        val (mine, stopped) = synchronized(lock) {
            failed = null
            working = CustomProgress(CustomProgress.Stage.Manifest, text, 0, null)
            generation.incrementAndGet() to attempt.also { attempt = next }
        }
        stopped.stop()
        notifyChanged(false)
        Thread({ run(mine, next, text) }, "custom-wake-word").apply { isDaemon = true; start() }
    }

    /** Removes the word and its model, and stops an add that is running. */
    public fun remove() {
        val (had, stopped) = synchronized(lock) {
            generation.incrementAndGet()
            working = null
            failed = null
            val w = word
            prefs.edit().remove(KEY).apply()
            cachedJson = null
            cachedWord = null
            // Under the lock, as [commit] writes: an add of the same phrase can't have its new model deleted here.
            if (w != null) modelFile(w).delete()
            w to attempt.also { attempt = Attempt() }
        }
        stopped.stop()
        notifyChanged(had != null)
    }

    private fun notifyChanged(wordChanged: Boolean) {
        try { onChanged?.invoke(wordChanged) } catch (e: Exception) { VoiceLog.w("custom wake word listener failed", e) }
    }

    /** Whether this run is still the current one. */
    private fun current(mine: Int) = generation.get() == mine

    private fun ensureCurrent(mine: Int) { if (!current(mine)) throw CancellationException() }

    private fun run(mine: Int, a: Attempt, text: String) {
        ModelFetcher.sweep(dir)
        recover()
        val part = File(dir, "${UUID.randomUUID()}.part")
        var problem: CustomProblem? = null
        try {
            val manifestUrl = address(text)
            val (manifestText, manifestAt) = readManifest(mine, a, manifestUrl)
            val manifest = ParsedManifest.of(manifestAt, manifestText)
            val id = idFor(manifest.phrase)
            val sha = download(mine, a, text, manifest.model, part)
            update(mine, CustomProgress(CustomProgress.Stage.Checking, text, part.length(), part.length()), force = true)
            val model = MicroModel(id, manifest.phrase, sha, manifest.cutoff, manifest.window)
            try { validate(part, model) } catch (e: Throwable) {
                throw NotAModelException("${hostOf(manifest.model.toString())} sent a file that isn't a microWakeWord model: ${e.message}", e)
            }
            commit(mine, part, CustomWord(text, model, manifest.languages))
            VoiceLog.i("Custom wake word '$id' ('${manifest.phrase}') added from ${hostOf(text)}; SHA-256 $sha")
        } catch (_: CancellationException) {
            return
        } catch (e: ManifestException) {
            problem = CustomProblem(text, CustomFailure.Manifest(e.problem), e.message ?: e.problem.name)
        } catch (e: NotAModelException) {
            problem = CustomProblem(text, CustomFailure.NotAModel, e.message ?: "not a model")
        } catch (e: IOException) {
            problem = CustomProblem(text, CustomFailure.Download(modelFailureOf(e)), e.message ?: e.toString())
        } catch (e: Throwable) {
            // Anything else, errors included (a method an old Android lacks): the try ends, so the page stops waiting for it.
            problem = CustomProblem(text, CustomFailure.Download(ModelFailure.Storage), e.message ?: e.toString())
        } finally {
            part.delete()
        }
        if (problem != null) {
            val shown = problem.copy(message = redact(problem.message))
            synchronized(lock) {
                if (!current(mine)) return
                working = null
                failed = shown
            }
            VoiceLog.w("Custom wake word from ${hostOf(text)} failed (${kindOf(shown.failure)}): ${shown.message}")
            notifyChanged(false)
        }
    }

    /**
     * Opens [url] for this run's try [a], and hands it to [read]. An [add] or [remove] that stops the run lets go of the
     * connection at once ([Attempt.stop]): while it connects, between redirects, and as it reads.
     */
    private fun <T> opened(mine: Int, a: Attempt, url: URL, read: (Fetch) -> T): T {
        ensureCurrent(mine)
        val got = try { fetch(url, a) } catch (e: IOException) { throw e as? ModelDownloadException ?: ModelDownloadException(e.message ?: e.toString(), modelFailureOf(e), e) }
        try {
            a.hold { got.close() }
            return read(got)
        } finally {
            got.close()
        }
    }

    /** The manifest's text, and the address it came from after any redirects. */
    private fun readManifest(mine: Int, a: Attempt, url: URL): Pair<String, URL> = opened(mine, a, url) { got ->
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(8 * 1024)
        while (true) {
            val n = try { got.stream.read(buf) } catch (e: IOException) { throw ModelDownloadException(e.message ?: e.toString(), modelFailureOf(e), e) }
            ensureCurrent(mine)
            if (n < 0) break
            out.write(buf, 0, n)
            if (out.size() > MAX_MANIFEST_BYTES) throw ManifestException(ManifestProblem.NotJson, "the manifest is larger than $MAX_MANIFEST_BYTES bytes")
        }
        out.toString("UTF-8") to got.url
    }

    /** Downloads [model] into [part] with progress, and returns its SHA-256. */
    private fun download(mine: Int, a: Attempt, text: String, model: URL, part: File): String {
        if (!dir.isDirectory && !dir.mkdirs()) throw ModelDownloadException("cannot create $dir", ModelFailure.Storage)
        update(mine, CustomProgress(CustomProgress.Stage.Model, text, 0, null), force = true)
        opened(mine, a, model) { got ->
            val total = got.length.takeIf { it > 0 }
            if (total != null && total > ModelFetcher.MAX_BYTES) throw ModelDownloadException("${hostOf(model.toString())} sent a model larger than expected", ModelFailure.CheckFailed)
            update(mine, CustomProgress(CustomProgress.Stage.Model, text, 0, total), force = true)
            val out = try { part.outputStream() } catch (e: IOException) { throw ModelDownloadException(e.message ?: e.toString(), ModelFailure.Storage, e) }
            out.use {
                val buf = ByteArray(16 * 1024)
                var done = 0L
                while (true) {
                    val n = try { got.stream.read(buf) } catch (e: IOException) { throw ModelDownloadException(e.message ?: e.toString(), modelFailureOf(e), e) }
                    ensureCurrent(mine)
                    if (n < 0) break
                    done += n
                    // Counted, not taken from the header: a server can say less than it sends, or nothing.
                    if (done > ModelFetcher.MAX_BYTES) throw ModelDownloadException("${hostOf(model.toString())} sent a model larger than expected", ModelFailure.CheckFailed)
                    try { out.write(buf, 0, n) } catch (e: IOException) { throw ModelDownloadException(e.message ?: e.toString(), ModelFailure.Storage, e) }
                    update(mine, CustomProgress(CustomProgress.Stage.Model, text, done, total), force = false)
                }
            }
        }
        if (part.length() < 8) throw ModelDownloadException("${hostOf(model.toString())} sent an empty model", ModelFailure.CheckFailed)
        return ModelFetcher.sha256(part)
    }

    /** Publishes [next] while this run is current. Progress ticks come at most every 250 ms; a stage change always does. */
    private fun update(mine: Int, next: CustomProgress, force: Boolean) {
        val now = System.nanoTime() / 1_000_000
        synchronized(lock) {
            ensureCurrent(mine)
            if (!force && now - lastTick < 250) { working = next; return }
            lastTick = now
            working = next
        }
        notifyChanged(false)
    }

    /**
     * Moves the checked model to its place and records the word, unless another add or a remove came first. A model of the
     * same id (the same phrase) is moved aside first and only deleted once the word is saved: if a step fails, it is put
     * back, so the record and the file still match.
     */
    private fun commit(mine: Int, part: File, w: CustomWord) {
        val before: CustomWord?
        synchronized(lock) {
            ensureCurrent(mine)
            before = word
            val beforeJson = prefs.getString(KEY, null)
            val target = modelFile(w)
            val aside = if (target.exists()) File(dir, "${UUID.randomUUID()}.old") else null
            if (aside != null && !rename(target, aside)) throw ModelDownloadException("cannot move ${target.name} aside", ModelFailure.Storage)
            if (!rename(part, target)) {
                putBack(aside, target)
                throw ModelDownloadException("cannot rename ${part.name}", ModelFailure.Storage)
            }
            if (!prefs.edit().putString(KEY, w.toJson()).commit()) {
                // A failed commit has changed the value in memory already: the old record goes back with its model.
                val restore = prefs.edit()
                if (beforeJson == null) restore.remove(KEY) else restore.putString(KEY, beforeJson)
                if (!restore.commit()) VoiceLog.w("Custom wake word: the old record couldn't be saved back either; the engine checks the model by its hash")
                // The old model back over the new one, which isn't deleted first; with no old one, the new one goes.
                if (aside != null) putBack(aside, target)
                else if (!target.delete()) VoiceLog.w("Custom wake word: the new model couldn't be deleted after its record failed to save")
                throw ModelDownloadException("cannot save the word", ModelFailure.Storage)
            }
            if (aside != null && !aside.delete()) VoiceLog.w("Custom wake word: the replaced model ${aside.name} is left; the next add or load tidies it (recover)")
            cachedJson = null
            cachedWord = null
            working = null
            failed = null
            if (before != null && before.model.id != w.model.id) modelFile(before).delete()
        }
        notifyChanged(before != w)
    }

    /**
     * Tidies the models moved aside (`.old`) that an add killed or failed mid-[commit] left: the one the record still names
     * (its hash) goes back in place when its file is missing or isn't it, so the word runs again; one that is verifiably
     * another goes. Never by age: a model moved aside keeps its own, and it can be the only copy of the confirmed word; and
     * never one that couldn't be read, which may be that copy. At each add, and before the engine loads the word
     * ([VoiceEngine]).
     *
     * With nothing aside it only lists the folder. The files set aside are hashed outside [lock] (up to 8 MB each), so
     * [word], [add] and [remove] don't wait on it. What it found is acted on under the lock only if the record is still
     * the one hashed against, and only on the files hashed that still exist. The model itself is hashed again under the
     * lock before a copy of it is deleted, since a same-phrase commit that failed changes it and puts the same record
     * back. A commit or a remove in between wins, and the next call sees the rest.
     */
    internal fun recover() {
        val asides = dir.listFiles { f -> f.name.endsWith(".old") }
        if (asides.isNullOrEmpty()) return
        val w = word
        val target = w?.let { modelFile(it) }
        val hashes = asides.map { it to runCatching { hash(it) }.getOrNull() }
        val targetWasGood = w != null && target != null && target.isFile && runCatching { hash(target) }.getOrNull() == w.model.sha256
        synchronized(lock) {
            if (word != w) return
            // The model again, under the lock, before a copy of it is deleted: a same-phrase commit that failed puts the same
            // record back, so the record alone doesn't say the model is still the one hashed (#3217 review).
            val targetGood by lazy(LazyThreadSafetyMode.NONE) {
                targetWasGood && target != null && runCatching { hash(target) }.getOrNull() == w?.model?.sha256
            }
            for ((old, sha) in hashes) {
                if (!old.exists()) continue
                when {
                    sha == null -> VoiceLog.w("Custom wake word: ${old.name} couldn't be read; kept, as it may be the word's model")
                    w == null || sha != w.model.sha256 || targetGood -> if (!old.delete()) VoiceLog.w("Custom wake word: ${old.name} couldn't be deleted")
                    // Over the file in place, which isn't deleted first: if the rename fails, what's there stays.
                    target != null && rename(old, target) -> VoiceLog.w("Custom wake word: put its model back from ${old.name}")
                    else -> VoiceLog.w("Custom wake word: its model is ${old.name} and couldn't be put back yet")
                }
            }
        }
    }

    /**
     * Puts the model moved [aside] back as [target], after a step of [commit] failed: renamed over it, never deleting it
     * first. If it can't be, the record still names the old model, whose file is now missing or another's: the engine
     * refuses it (its hash, [VoiceEngine]), so nothing unchecked runs, the log says what was left, and [recover] puts it
     * back at the next add or load.
     */
    private fun putBack(aside: File?, target: File) {
        if (aside == null || rename(aside, target)) return
        VoiceLog.w("Custom wake word: the previous model couldn't be put back; it is ${aside.name}, and ${target.name} " +
            (if (target.exists()) "is the new download" else "is missing") + ", so the engine won't load the word until it's put back")
    }

    /** Where it is saved, and how one is named. */
    public companion object {
        /** The preference that holds the word's record, [CustomWord.toJson]. */
        public const val KEY: String = "custom_word"

        /** The wake word id for [phrase]: `custom_` and its letters and digits, lowercase, joined by `_` (`Hey Computer` is `custom_hey_computer`). */
        public fun idFor(phrase: String): String {
            val slug = phrase.lowercase().map { if (it.isLetterOrDigit()) it else ' ' }.joinToString("")
                .trim().split(' ').filter { it.isNotEmpty() }.joinToString("_").take(40).trim('_')
            return "custom_" + slug.ifEmpty { "word" }
        }

        internal const val MAX_MANIFEST_BYTES = 64 * 1024

        /** The largest `sliding_window_size` taken, in a manifest or a stored word. */
        internal const val MAX_WINDOW = 50

        /** Only the host of [address], for the log: an address can carry a token in its path or query. */
        internal fun hostOf(address: String): String = runCatching { URL(address).host }.getOrNull()?.takeIf { it.isNotEmpty() } ?: "(not an address)"

        /** [text] with every address in it cut to its host: an exception's message can carry a token in a path or query. */
        internal fun redact(text: String): String = ADDRESS_IN_TEXT.replace(text) { "<${hostOf(it.value)}>" }

        private val ADDRESS_IN_TEXT = Regex("""[A-Za-z][A-Za-z0-9+.-]*://[^\s'"<>]+""")

        /**
         * The words of a query name that make it a secret: `access_token`, `X-Amz-Signature`, `apiKey`, `session_id`,
         * `authorization`. Whole words only, so `author` or `monkey` isn't one.
         */
        private val SECRET_WORDS = setOf(
            "token", "key", "apikey", "secret", "password", "passwd", "pwd", "passphrase", "sig", "signature", "jwt", "credential",
            "credentials", "auth", "authorization", "authentication", "oauth", "bearer", "session", "sessionid",
        )

        private val CAMEL = Regex("([a-z0-9])([A-Z])")

        /** Whether the query name [raw] names a secret: decoded, split into words at `_`, `-`, `.` and camel case. */
        private fun namesSecret(raw: String): Boolean {
            val name = try { java.net.URLDecoder.decode(raw, "UTF-8") } catch (_: IllegalArgumentException) { raw }
            return name.replace(CAMEL, "\$1 \$2").split(' ', '_', '-', '.')
                .any { it.lowercase() in SECRET_WORDS }
        }

        /**
         * Whether [url] would hand over a secret: a user name or password (never sent, and it would be shown and stored),
         * or a query that names a token, a key or a password over plain `http://`, which anyone on the network can read.
         */
        internal fun leaksSecret(url: URL): Boolean = !url.userInfo.isNullOrEmpty() ||
            url.protocol == "http" && url.query.orEmpty().split('&').any { namesSecret(it.substringBefore('=')) }

        /** Whether [url] is an `http://` or `https://` address with a host. */
        internal fun isWeb(url: URL): Boolean = (url.protocol == "http" || url.protocol == "https") && !url.host.isNullOrEmpty()

        /** [text] as an address the panel may download from, or a [ManifestException] that says why not. */
        internal fun address(text: String): URL {
            val url = try { URL(text) } catch (e: MalformedURLException) { throw ManifestException(ManifestProblem.Address, "not an address") }
            if (!isWeb(url)) throw ManifestException(ManifestProblem.Address, "not an http(s) address")
            if (leaksSecret(url)) throw ManifestException(ManifestProblem.Credentials, "the address has a password or a token in it")
            return url
        }

        internal const val MAX_REDIRECTS = 5
        private val REDIRECTS = setOf(301, 302, 303, 307, 308)

        /**
         * Opens [url], following up to [MAX_REDIRECTS] redirects itself, so each address it goes to is checked as the first
         * was: `http://` or `https://` with a host, and never from `https://` down to `http://`. The [Fetch] says where it ended,
         * which a manifest's relative `model` is resolved against.
         */
        internal fun httpFetch(url: URL, attempt: Attempt = Attempt(), open: (URL) -> HttpURLConnection = { it.openConnection() as HttpURLConnection }): Fetch {
            var at = url
            var last = 0
            repeat(MAX_REDIRECTS + 1) {
                val c = open(at)
                // Held before it connects: a stopped try lets go of it while it connects, too.
                attempt.hold { c.disconnect() }
                val location = try {
                    c.connectTimeout = 15_000
                    c.readTimeout = 30_000
                    c.instanceFollowRedirects = false
                    c.connect()
                    // And held again: disconnecting does nothing until the client has a connection, so a stop before that was lost.
                    attempt.hold { c.disconnect() }
                    last = c.responseCode
                    if (last !in REDIRECTS) {
                        if (last != 200) throw HttpStatusException(last)
                        // The header itself: getContentLengthLong is API 24, and the library runs from 23.
                        val length = c.getHeaderField("Content-Length")?.trim()?.toLongOrNull() ?: -1L
                        return Fetch(c.inputStream, length, at) { c.disconnect() }
                    }
                    c.getHeaderField("Location")
                } catch (e: Throwable) {
                    c.disconnect()
                    throw e
                }
                c.disconnect()
                val next = location?.let { runCatching { URL(at, it) }.getOrNull() }
                if (next == null || !isWeb(next) || at.protocol == "https" && next.protocol == "http" || leaksSecret(next)) {
                    throw ModelDownloadException("${hostOf(at.toString())} redirected to an address this panel doesn't follow", ModelFailure.Http(last))
                }
                at = next
            }
            throw ModelDownloadException("${hostOf(url.toString())} redirected more than $MAX_REDIRECTS times", ModelFailure.Http(last))
        }

        /** What kind of failure [f] is, for the log: no address or message in it. */
        internal fun kindOf(f: CustomFailure): String = when (f) {
            is CustomFailure.Download -> f.failure.toString()
            is CustomFailure.Manifest -> "manifest: ${f.problem}"
            CustomFailure.NotAModel -> "not a model"
        }

        /** Loads [file] as [model] once, to see that TensorFlow Lite takes it as a microWakeWord model. */
        internal fun loadOnce(file: File, model: MicroModel) = MicroWakeWord.load(file, model).close()
    }
}

private class NotAModelException(message: String, cause: Throwable) : Exception(message, cause)

/** The manifest's values, checked as ESPHome's `micro_wake_word` does for a v2 model. */
internal fun ParsedManifest.Companion.of(manifest: URL, text: String): ParsedManifest {
    val o = try { JSONObject(text) } catch (e: JSONException) { throw ManifestException(ManifestProblem.NotJson, "the manifest isn't JSON") }
    if (o.has("type") && o.optString("type") != "micro") throw ManifestException(ManifestProblem.WrongType, "type is '${o.opt("type")}', not 'micro'")
    if (o.optDouble("version", Double.NaN) != 2.0) throw ManifestException(ManifestProblem.Unsupported, "version is ${o.opt("version")}; only microWakeWord v2 runs here")
    val micro = o.optJSONObject("micro") ?: JSONObject()
    if (micro.has("feature_step_size") && micro.optDouble("feature_step_size", Double.NaN) != 10.0) {
        throw ManifestException(ManifestProblem.Unsupported, "feature_step_size is ${micro.opt("feature_step_size")}; only 10 runs here")
    }
    val phrase = o.optString("wake_word").trim()
    if (phrase.isEmpty()) throw ManifestException(ManifestProblem.NoPhrase, "no wake_word")
    val file = o.optString("model").trim()
    if (file.isEmpty()) throw ManifestException(ManifestProblem.NoModel, "no model")
    // Next to the manifest, as ESPHome resolves it, or a full address.
    val modelUrl = try { URL(manifest, file) } catch (e: MalformedURLException) { throw ManifestException(ManifestProblem.NoModel, "model isn't an address") }
    if (CustomWords.isWeb(modelUrl) && CustomWords.leaksSecret(modelUrl)) {
        throw ManifestException(ManifestProblem.Credentials, "the model's address has a password or a token in it")
    }
    if (!CustomWords.isWeb(modelUrl)) throw ManifestException(ManifestProblem.NoModel, "model isn't an http(s) address")
    val cutoff = micro.optDouble("probability_cutoff", Double.NaN)
    if (cutoff.isNaN() || cutoff <= 0.0 || cutoff > 1.0) throw ManifestException(ManifestProblem.Cutoff, "probability_cutoff is ${micro.opt("probability_cutoff")}")
    val size = micro.optDouble("sliding_window_size", Double.NaN)
    val window = size.toInt()
    if (size != window.toDouble() || window !in 1..CustomWords.MAX_WINDOW) {
        throw ManifestException(ManifestProblem.Window, "sliding_window_size is ${micro.opt("sliding_window_size")}")
    }
    val languages = o.optJSONArray("trained_languages")?.let { a -> (0 until a.length()).mapNotNull { a.optString(it).trim().ifEmpty { null } } }.orEmpty().ifEmpty { listOf("en") }
    return ParsedManifest(modelUrl, phrase, cutoff.toFloat(), window, languages)
}
