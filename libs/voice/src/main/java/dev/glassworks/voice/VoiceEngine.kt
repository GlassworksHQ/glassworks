package dev.glassworks.voice

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.SystemClock
import dev.glassworks.esphome.WakeWordInfo
import java.io.File
import java.io.InputStream
import java.net.URL
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/**
 * Microphone + on-device wake word, feeding the ESPHome voice assistant ([controller]). Needs the
 * `RECORD_AUDIO` permission, which the app asks for.
 *
 * The microphone has one consumer: this engine. Every 80 ms frame goes through the wake word model
 * (so its buffers never hold stale audio), and while a pipeline run is starting/streaming the same
 * frame is handed to the controller, which sends it to Home Assistant. Detections only count while
 * the controller is idle and after the refractory period.
 *
 * Also the [WakeWordCatalog] behind Home Assistant's wake word select: the microWakeWord models
 * ([WakeWords.MICRO], fetched on first use into `micro/`), the word added by URL ([VoiceConfig.customWords]), then, as a legacy fallback for one
 * release, every openWakeWord `*.tflite` already in the models dir except the shared
 * melspectrogram/embedding models. The active word ids are persisted by the caller through
 * [onActiveWordsChanged].
 *
 * With [VoiceConfig.maxActiveWords] 2 it listens for up to two words, each with a model of its own. The microWakeWord
 * models share one [MicroFeatures], and the second model is loaded only while a second word is picked. When both hear
 * their word in the same frame, the higher score wins: one run.
 *
 * A detection reports the word of the detector that fired. While a new word loads, the one it replaces keeps
 * listening as itself. If the new word fails to load, the old detector is closed (a word HA didn't
 * pick must not answer), the error is reported, and loading is retried after 30 s, then less often
 * ([retryDelayMs]); the other word listens on. [readiness] says which of these it is in, and why it can't listen.
 *
 * [retryDelay] gives the wait after the nth failure in a row. [loadDetector] loads a word's model; null
 * loads the real ones (tests pass a fake for both).
 */
public class VoiceEngine internal constructor(
    context: Context,
    private val config: VoiceConfig,
    initialWords: List<String>,
    private val onActiveWordsChanged: (List<String>) -> Unit,
    private val retryDelay: (Int) -> Long = ::retryDelayMs,
    private val download: (URL) -> InputStream = ModelFetcher::httpGet,
    private val launchMicrophone: (Microphone) -> Unit = Microphone::start,
    /** How a stop waits for the microphone's reader ([Microphone]'s own by default); tests make it a signal (#3256). */
    private val awaitMicReader: (Thread) -> Unit = { it.join(Microphone.STOP_WAIT_MS) },
    loadDetector: ((WakeWord) -> WakeDetector)?,
) : ShareableVoiceInput, VoiceInput.Releasable {
    /**
     * An engine with the models in [config]'s directory, listening for [initialWord] (a wake word id from
     * [available], or empty for none). [onActiveWordChanged] stores the word Home Assistant picks, so the
     * app can pass it back as [initialWord] next time. For one word; two have their own constructor.
     */
    public constructor(context: Context, config: VoiceConfig, initialWord: String, onActiveWordChanged: (String) -> Unit) :
        this(context, config, initialWord, onActiveWordChanged, loadDetector = null)

    /**
     * As above, for up to [VoiceConfig.maxActiveWords] words: the first and the second, "" for none. [onActiveWordsChanged]
     * gets the same two places when Home Assistant picks. Store both as they are, also with a limit of one word: the same
     * id twice is one word that Home Assistant may have in either of its selects, and it has to be told so at each connect.
     */
    public constructor(context: Context, config: VoiceConfig, initialWords: List<String>, onActiveWordsChanged: (List<String>) -> Unit) :
        this(context, config, initialWords, onActiveWordsChanged, loadDetector = null)

    /** One word, for the tests of what one word does. */
    internal constructor(
        context: Context,
        config: VoiceConfig,
        initialWord: String,
        onActiveWordChanged: (String) -> Unit,
        retryDelay: (Int) -> Long = ::retryDelayMs,
        download: (URL) -> InputStream = ModelFetcher::httpGet,
        launchMicrophone: (Microphone) -> Unit = Microphone::start,
        awaitMicReader: (Thread) -> Unit = { it.join(Microphone.STOP_WAIT_MS) },
        loadDetector: ((WakeWord) -> WakeDetector)?,
    ) : this(
        context, config, listOf(initialWord), OneWord(initialWord, onActiveWordChanged), retryDelay, download, launchMicrophone, awaitMicReader, loadDetector,
    )

    /**
     * A loaded model and the word it detects, by its [name] in Home Assistant ([offeredName]). [checkable]: an official one, which
     * Home Assistant may check a second time. [cutoff]: its own threshold, for the second word.
     */
    private class Loaded(
        val id: String, val name: String, val detector: WakeDetector, val version: String, val checkable: Boolean, val cutoff: Float,
    )

    /** The first word's place or the second's: its model, and how loading it goes. */
    private class Place(val index: Int) {
        @Volatile var loaded: Loaded? = null // written under wwLock

        /** Its side of [readiness]: Starting, Ready, or why its model didn't load. */
        @Volatile var model: VoiceReadiness = VoiceReadiness.Starting

        // Executor thread: failed loads in a row, the next try, and what was last reported.
        var failures = 0
        var retry: ScheduledFuture<*>? = null
        var lastError: String? = null
    }

    @Volatile override var controller: VoiceAssistantController? = null
        set(value) {
            field = value
            value?.microphoneMuted = { muted }
        }
    @Volatile override var threshold: Float = config.threshold

    private val appContext: Context = context.applicationContext
    private val modelsDir: File = config.resolveModelsDir(appContext)
    private val microDir = File(modelsDir, "micro")
    internal val exec: ScheduledExecutorService =
        Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "voice-main").apply { isDaemon = true } }

    private val load: (WakeWord) -> WakeDetector = loadDetector ?: { word ->
        when (word) {
            is WakeWord.Micro -> loadMicro(word.model)
            is WakeWord.Custom -> loadCustom(word.word)
            is WakeWord.Legacy -> loadLegacy("${word.id}.tflite")
        }
    }
    private val wwLock = Any()
    // Only detections and a camera handover meet here. Finish an admitted wake (including its
    // WakeDetected event) before the pane cancels it. Once muted, no later frame can start a run.
    private val wakeAdmission = Any()
    private val places = List(config.maxActiveWords) { Place(it) }

    /** Which of Home Assistant's selects has which word. Under itself: it is asked and told on several threads. */
    private val picks = SelectPicks(initialWords, config.maxActiveWords)

    /** The word of each of [places], "" for none. */
    @Volatile private var active: List<String> = wordsOf(picks.places)

    /** For every microWakeWord model, while there is one. Under wwLock. */
    private var features: MicroFeatures? = null

    /** Another one whenever a model comes or goes: what [wakeAudio] holds belongs to one set of words. Under wwLock. */
    private var models = Any()
    /**
     * Opened on the executor, closed by [stop] on the caller's thread too: both happen under [micLock], with
     * [running] checked inside it, so a microphone that opens while the engine stops is closed, not left recording.
     */
    private val micLock = Any()
    private var lent = false
    @Volatile private var mic: Microphone? = null // written under micLock
    internal val hasMicrophone: Boolean get() = mic != null
    @Volatile private var gain = config.micGain
    // Mic thread only: level stats for the current pipeline run.
    private var runPeak = 0
    private var runSumSq = 0.0
    private var runSamples = 0L
    @Volatile private var muted = false
    internal val wakeAudio = WakeWordAudio()
    @Volatile private var running = false
    @Volatile private var receivedAudio = false
    override val microphoneReady: Boolean get() = running && !muted && receivedAudio
    private var refractoryUntil = Long.MIN_VALUE
    private var slowFrames = 0

    /** The microphone's side of [readiness]: null while it opens (or is closed on purpose). */
    @Volatile private var micProblem: VoiceReadiness? = null

    /** Mic thread: failed reads since the last frame, or since the microphone opened ([closeMic]). */
    private var micReadFailures = 0

    private val readyLock = Any()
    private var published: VoiceReadiness? = null // under readyLock

    /** What is wrong with either word comes first, then one that still loads. */
    override val readiness: VoiceReadiness get() {
        micProblem?.let { return it }
        val states = places.map { it.model }
        return states.firstOrNull { it != VoiceReadiness.Ready && it != VoiceReadiness.Starting }
            ?: states.firstOrNull { it == VoiceReadiness.Starting } ?: VoiceReadiness.Ready
    }
    @Volatile override var onReadiness: ((VoiceReadiness) -> Unit)? = null

    /** Errors for the UI (models missing, mic failure). Background thread. */
    @Volatile override var onError: ((String) -> Unit)? = null
    @Volatile override var onMicLevel: ((Float) -> Unit)? = null

    override fun start(muted: Boolean) {
        running = true
        this.muted = muted
        exec.execute { loadAfresh() }
        if (!muted) exec.execute { startMic() }
    }

    override fun stop() {
        running = false
        exec.shutdownNow()
        closeMic()
        wakeAudio.free()
        for (place in places) {
            clear(place)
            // Stopped, it reads Starting again, as before start; a new start reports afresh.
            place.model = VoiceReadiness.Starting
        }
        synchronized(readyLock) { published = null }
    }

    /** A person's tap means "I fixed it": the backoff starts over. */
    override fun retryNow() {
        if (!running) return
        later { loadAfresh() }
    }

    override fun setMuted(m: Boolean) {
        if (m == muted || !running) return
        muted = m
        if (m) {
            receivedAudio = false
            // [muted] is set first: a frame on its way either sees it and wipes too, or is wiped here.
            wakeAudio.wipe()
            controller?.onMuted()
        }
        VoiceLog.i("Microphone ${if (m) "muted (released)" else "unmuted"}")
        later { if (m) stopMic() else startMic() }
    }

    /**
     * Mute and report from the voice executor when another recorder can start. A blocked read or a concurrent
     * unmute produces false. Stopping the engine may cancel this callback. Resume with [setMuted] when done.
     */
    override fun muteAndAwaitRelease(onReleased: (Boolean) -> Unit) {
        synchronized(wakeAdmission) { setMuted(true) }
        later { onReleased(running && muted && VoiceInput.microphoneReleased) }
    }

    override fun setGain(g: Float) {
        gain = g
        mic?.gain = g
    }

    // ------------------------------------------------------------------ WakeWordCatalog

    override fun available(): List<WakeWordInfo> {
        val custom = config.customWords?.word
        return WakeWords.MICRO.map { WakeWordInfo(it.id, it.phrase) } +
            listOfNotNull(custom?.let { WakeWordInfo(it.model.id, it.model.phrase, it.languages) }) +
            legacyFiles().map { WakeWord.Legacy(TfliteWakeWord.modelName(it.name)) }
                .filter { it.id != custom?.model?.id }
                .map { WakeWordInfo(it.id, it.offeredName) }
    }

    override val maxActive: Int get() = config.maxActiveWords

    /**
     * One word that may be the second select's is listed twice. Home Assistant's first select takes over a word that is the
     * only active one (esphome/select.py async_satellite_config_updated), and the word would change its assistant. Listed
     * twice, both selects stay as the person left them. Home Assistant 2026.10.4, 2026.12.4 and 2027.1's dev branch take the
     * repeat, and send one themselves for the same word in both selects: run with their own code,
     * docs/research/two-wake-words.md.
     *
     * One that is surely the first select's, picked on the panel, or a new panel's is listed once, so a Home Assistant that
     * doesn't know the panel yet shows it. After a repeat it would show no word in either select until somebody picks.
     */
    override fun activeIds(): List<String> {
        val (first, second) = synchronized(picks) { picks.places }
        return listOf(first.ifEmpty { second }, second).filter { it.isNotEmpty() }
    }

    override fun setActive(ids: List<String>) {
        val known = available().mapTo(HashSet()) { it.id }
        val (offered, unknown) = ids.filter { it.isNotEmpty() }.partition { it in known }
        for (id in unknown) VoiceLog.w("Unknown wake word '$id'; ignoring")
        if (offered.isEmpty() && unknown.isNotEmpty()) return
        val places = synchronized(picks) {
            val before = picks.places
            // An app with one word may send back what it stored after Home Assistant's pick. That isn't another pick.
            if (onActiveWordsChanged is OneWord && before == listOf(offered.singleOrNull(), "")) return
            picks.accept(offered.take(2)) // it has two selects
            picks.places.takeIf { it != before }
        } ?: return
        val changed = take(places)
        onActiveWordsChanged(places)
        if (changed && running) later { loadAfresh() }
    }

    override fun setWords(words: List<String>) {
        val places = synchronized(picks) {
            // What it stored after Home Assistant's pick comes back here: nothing new, and the order of the list stays known.
            if (picks.places == listOf(words.getOrElse(0) { "" }, words.getOrElse(1) { "" })) return
            picks.set(words)
            picks.places
        }
        if (take(places) && running) later { loadAfresh() }
    }

    /** Whether that changes what it listens for. */
    private fun take(picked: List<String>): Boolean {
        val next = wordsOf(picked)
        return (next != active).also { active = next }
    }

    /** The words to listen for: one that is in both places once. */
    private fun wordsOf(picked: List<String>): List<String> = picked.distinct().let { words -> places.map { words.getOrElse(it.index) { "" } } }

    /** openWakeWord models already on the panel (0.4 and earlier fetched them). */
    private fun legacyFiles(): List<File> =
        modelsDir.listFiles { f ->
            f.isFile && f.name.endsWith(".tflite") &&
                f.name != TfliteWakeWord.MELSPEC_FILE && f.name != TfliteWakeWord.EMBEDDING_FILE
        }.orEmpty().sortedBy { it.name }

    // ------------------------------------------------------------------ internals

    private fun error(msg: String) {
        VoiceLog.w(msg)
        try { onError?.invoke(msg) } catch (_: Exception) {}
    }

    /** Runs [block] on the executor, unless the engine stopped (its executor is shut down). */
    private fun later(block: () -> Unit) {
        try { exec.execute(block) } catch (_: RejectedExecutionException) {}
    }

    /** Tells [onReadiness] when [readiness] changed. Any thread. */
    private fun publish() {
        // Read and delivered under the lock: a thread that read an older state can't deliver it after a newer one.
        synchronized(readyLock) {
            val now = readiness
            if (published == now) return
            published = now
            try { onReadiness?.invoke(now) } catch (e: Exception) { VoiceLog.w("readiness listener failed", e) }
        }
    }

    private fun setModel(place: Place, r: VoiceReadiness) {
        place.model = r
        publish()
    }

    /** Executor thread. A new word, or the engine starting: no failures yet, so it shows Starting. */
    private fun loadAfresh() {
        for (place in places) {
            place.failures = 0
            place.retry?.cancel(false)
            place.retry = null
        }
        // A word that moved to the other place takes its model along.
        val words = active
        synchronized(wwLock) {
            val moved = places.any { p -> p.loaded?.let { l -> l.id != words[p.index] && l.id in words } == true }
            if (moved) places.map { it.loaded }.reversed().forEachIndexed { i, l -> places[i].loaded = l }
        }
        // A place without a word first: it is done at once, and the other's load may take a while.
        for (place in places.sortedBy { words[it.index].isNotEmpty() }) loadModel(place, showStarting = true)
        if (words.all { it.isEmpty() }) VoiceLog.i("No wake word selected; wake word detection off")
    }

    private fun clear(place: Place) {
        synchronized(wwLock) { place.loaded.also { if (it != null) { place.loaded = null; modelsChanged() } } }?.let(::closeQuietly)
    }

    /** Under [wwLock]. */
    private fun modelsChanged() {
        models = Any()
        if (places.none { it.loaded?.detector?.usesFeatures == true }) features = null
    }

    /**
     * Makes [next] the detector of [place], unless the engine stopped or HA picked another word while it
     * loaded. Checked under [wwLock], which [stop] also takes, so a model that finishes loading
     * after stop() is never left running.
     */
    private fun install(place: Place, next: Loaded): Boolean {
        val old = synchronized(wwLock) {
            if (!running || next.id != active[place.index]) return false
            place.loaded.also { place.loaded = next; modelsChanged() }
        }
        if (old != null) closeQuietly(old)
        return true
    }

    private fun closeQuietly(l: Loaded) {
        // A throw here would end the load and its retry, so it's logged and dropped.
        try { l.detector.close() } catch (e: Exception) { VoiceLog.w("Closing wake word '${l.id}' failed: $e") }
    }

    /**
     * Executor thread. Loads the word of [place], replacing its current one. After a failure it tries again later
     * ([retryDelay]); while it does, [readiness] keeps the failure, unless [showStarting] (a new word, Try again).
     */
    private fun loadModel(place: Place, showStarting: Boolean = false) {
        val id = active[place.index]
        val word = WakeWords.parse(id, config.customWords?.word)
        if (word == null) {
            clear(place)
            setModel(place, VoiceReadiness.Ready)
            return
        }
        // A custom word added again under the same id is another model: it loads afresh.
        if (place.loaded?.id == id && place.loaded?.version == versionOf(word)) {
            // Back to the word that still listens, while another was loading (it showed Starting).
            place.failures = 0
            setModel(place, VoiceReadiness.Ready)
            return
        }
        if (showStarting) setModel(place, VoiceReadiness.Starting)
        // Every load, even one that finds its model and downloads nothing.
        ModelFetcher.sweep(if (word is WakeWord.Micro) microDir else modelsDir)
        val failed: Pair<String, (Long) -> VoiceReadiness> = try {
            val next = Loaded(id, word.offeredName, load(word), versionOf(word), checkable = word is WakeWord.Micro, cutoff = word.defaultThreshold)
            if (!install(place, next)) { closeQuietly(next); return }
            place.lastError = null
            place.failures = 0
            setModel(place, VoiceReadiness.Ready)
            val engine = if (word is WakeWord.Legacy) "openWakeWord" else "microWakeWord"
            VoiceLog.i("Wake word '$id' ('${word.phrase}', $engine) loaded; threshold ${cutoffOf(place, next)}")
            return
        } catch (e: ModelsMissingException) {
            (e.message ?: "Wake word models missing") to { at: Long -> VoiceReadiness.ModelFailed(e.failure, at) }
        } catch (e: Throwable) {
            "Wake word init failed: ${e.message}" to { at: Long -> VoiceReadiness.EngineFailed(at) }
        }
        val (failure, state) = failed
        if (id != active[place.index] || !running) return
        place.loaded?.let { VoiceLog.w("Wake word '${it.id}' stopped: '$id' could not load") }
        clear(place)
        if (failure != place.lastError) error(failure) // don't spam on every retry
        place.lastError = failure
        val wait = retryDelay(++place.failures)
        place.retry = try { exec.schedule(Runnable { loadModel(place) }, wait, TimeUnit.MILLISECONDS) } catch (_: RejectedExecutionException) { return }
        setModel(place, state(SystemClock.elapsedRealtime() + wait))
    }

    /** The person's threshold is the first word's. */
    private fun cutoffOf(place: Place, word: Loaded): Float = if (place.index == 0) threshold else word.cutoff

    /**
     * The panel fetches the models itself (a web install, or a wiped app, has none yet): all four
     * at once when this one is missing or fails its hash, so switching words later works offline.
     */
    private fun loadMicro(model: MicroModel): WakeDetector {
        val file = "${model.id}.tflite"
        val fetcher = ModelFetcher.micro(download)
        if (file in fetcher.missing(microDir)) {
            try {
                fetcher.ensure(microDir)
            } catch (io: java.io.IOException) {
                throw ModelsMissingException("Downloading the wake word model $file failed: ${io.message}", modelFailureOf(io))
            }
        }
        return MicroWakeWord.load(File(microDir, file), model)
    }

    /** What tells one model of a word from another: a custom word's hash. */
    private fun versionOf(word: WakeWord): String = versionOfWord(word)

    /**
     * A word added by URL: its model is on the panel already, from when it was added, and loads only while it
     * still matches the hash taken then. There is nowhere to fetch it from again: the address may serve another
     * model by now, and the person confirmed this one.
     */
    private fun loadCustom(word: CustomWord): WakeDetector {
        val words = config.customWords ?: throw ModelsMissingException("Custom wake words are off")
        // A model a killed add left aside goes back first, if it's this word's.
        words.recover()
        val file = words.modelFile(word)
        // The hash is taken of the bytes TensorFlow Lite gets, so a file replaced after the check isn't loaded unchecked.
        return MicroWakeWord.load(file, word.model, sha256 = word.model.sha256)
    }

    private fun loadLegacy(file: String): WakeDetector = try {
        TfliteWakeWord.load(modelsDir, file)
    } catch (e: Exception) {
        // Missing: fetch the set. Refused by TFLite: maybe a corrupt file, so fetch this word's files that fail
        // their hash; if that download fails too, the engine's error stands.
        if (e !is ModelsMissingException && e !is WakeEngineException) throw e
        val fetcher = if (e is WakeEngineException) {
            ModelFetcher(files = ModelFetcher.FILES.filterKeys { it == file || it == TfliteWakeWord.MELSPEC_FILE || it == TfliteWakeWord.EMBEDDING_FILE }, open = download)
        } else ModelFetcher(open = download)
        // TFLite refused files that pass their hash: the engine's error stands, nothing to repair.
        if (e is WakeEngineException && fetcher.missing(modelsDir).isEmpty()) throw e
        val fetched = try { fetcher.ensure(modelsDir) } catch (io: java.io.IOException) {
            throw ModelsMissingException("${e.message}; downloading them failed: ${io.message}", modelFailureOf(io))
        }
        if (fetched.isEmpty()) throw e
        TfliteWakeWord.load(modelsDir, file)
    }

    override val microphoneReleased: Boolean get() = mic?.released != false

    override fun yieldMicrophone(): Boolean {
        if (controller?.lendMicrophone() == false) return false
        synchronized(micLock) { lent = true }
        var released = false
        try {
            released = closeMic()
            return released
        } finally {
            if (!released) resumeMicrophone()
        }
    }

    override fun resumeMicrophone() {
        synchronized(micLock) { lent = false }
        controller?.returnMicrophone()
        later { startMic() }
    }

    private fun startMic() {
        synchronized(micLock) {
            if (!running || muted || lent) return
            if (mic != null) {
                // A slow device read may outlive the bounded join. It can't be lent or reopened until
                // that reader's finally has released AudioRecord.
                if (mic?.stopping != true) return
                if (mic?.stop() == false) {
                    if (running) exec.schedule({ startMic() }, 1, TimeUnit.SECONDS)
                    return
                }
            }
            // onMicFrame copies what it keeps (toPcm for HA, [wakeAudio], the detectors' own buffers) before it returns: one frame array.
            val m = Microphone(
                gain = gain, allowed = ::micAllowed, onError = ::error, onFrame = ::onMicFrame,
                onOpenFailed = ::micOpenFailed, onReadFailed = ::micReadFailed, reuseFrame = true, awaitReader = awaitMicReader,
            )
            mic = m
            launchMicrophone(m)
        }
    }

    private fun stopMic() {
        closeMic()
        publish()
    }

    /**
     * Closes the microphone (its thread is joined) and forgets its failures: the next one starts its count over.
     * Then reports the level down, as no frame will.
     */
    private fun closeMic(): Boolean {
        // Serialize a claim with an in-flight mute. The reader never takes micLock.
        val stopped = synchronized(micLock) {
            (mic?.stop() ?: true).also { if (it) mic = null }
        }
        receivedAudio = false
        wakeAudio.wipe()
        micProblem = null
        micReadFailures = 0
        onMicLevel?.invoke(0f)
        return stopped
    }

    /**
     * Mic thread: a read failed, and the microphone opens again 1 s later. One failure can pass; [MIC_READ_FAILURES]
     * in a row with no frame between (about 3 s) is a microphone that opens but doesn't work.
     */
    internal fun micReadFailed(code: Int) {
        receivedAudio = false
        wakeAudio.wipe() // the sound after a gap doesn't belong to the sound before it
        if (++micReadFailures < MIC_READ_FAILURES) { VoiceLog.w("Microphone read error $code"); return }
        val ended = controller?.onMicrophoneLost() == true
        if (micProblem == VoiceReadiness.MicrophoneUnavailable && !ended) return
        micProblem = VoiceReadiness.MicrophoneUnavailable
        error("The microphone opens but its reads fail (error $code, $micReadFailures in a row)")
        publish()
    }

    private fun micAllowed(): Boolean =
        appContext.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    /** Mic thread, every 5 s while no source opens, or it may not open one. Logged once per reason and run, not on every try. */
    internal fun micOpenFailed() {
        receivedAudio = false
        val allowed = micAllowed()
        val now = if (allowed) VoiceReadiness.MicrophoneUnavailable else VoiceReadiness.MicrophoneNotAllowed
        val ended = controller?.onMicrophoneLost() == true
        if (now == micProblem && !ended) return
        micProblem = now
        error(if (allowed) "Cannot open the microphone (none, or another app holds it)" else "Cannot open the microphone: RECORD_AUDIO isn't granted")
        publish()
    }

    /** Mic thread. */
    internal fun onMicFrame(frame: ShortArray, beforeWake: (() -> Unit)? = null) {
        receivedAudio = !muted && running
        micReadFailures = 0
        if (micProblem != null) { micProblem = null; publish() }
        val c = controller
        val state = c?.currentState
        val streaming = state == VoiceAssistantController.State.STARTING || state == VoiceAssistantController.State.STREAMING
        if (streaming && !muted) {
            // A mute arriving at the exact instant a frame is being written to the socket cannot recall that frame;
            // checking [muted] right after stops the run and wipes any buffered audio so nothing further goes out.
            c?.onMicAudio(frame.toPcm())
            if (muted) c?.onMuted() // just now: nothing stays behind
            // For an orb or a meter (after micGain, i.e. what Home Assistant receives).
            if (c?.checking != true) onMicLevel?.invoke(MicLevel.fromRms(MicLevel.rms(frame)))
            for (v in frame) {
                val a = kotlin.math.abs(v.toInt())
                if (a > runPeak) runPeak = a
                runSumSq += a.toDouble() * a
            }
            runSamples += frame.size
        } else if (runSamples > 0) {
            onMicLevel?.invoke(0f)
            // Level of the audio HA received for the last run (helps tune mic gain).
            val rms = kotlin.math.sqrt(runSumSq / runSamples) / 32768.0
            VoiceLog.i(String.format(java.util.Locale.ROOT, "Run audio: %.1f s, peak %.3f, rms %.4f (gain %.1f)",
                runSamples / 16000.0, runPeak / 32768.0, rms, gain))
            runPeak = 0; runSumSq = 0.0; runSamples = 0
        }
        val t0 = nowMs()
        var heard: Loaded? = null
        var score = 0f
        var cutoff = 0f
        var scoredAt = 0
        var checkable = false
        val set: Any
        synchronized(wwLock) {
            var ran = false
            val words = active
            if (places.any { it.loaded?.detector?.usesFeatures == true }) (features ?: MicroFeatures().also { features = it }).accept(frame)
            for (place in places) {
                val word = place.loaded ?: continue
                // Taken away, and its model not closed yet.
                if (words[place.index].isEmpty()) continue
                val got = try {
                    features?.let { word.detector.process(frame, it) } ?: word.detector.process(frame)
                } catch (e: Exception) {
                    VoiceLog.w("wake word inference failed", e)
                    continue
                }
                ran = true
                if (word.checkable) checkable = true
                val needed = cutoffOf(place, word)
                if (got >= needed && (heard == null || got > score)) {
                    heard = word
                    score = got
                    cutoff = needed
                    scoredAt = word.detector.scoredAt
                }
            }
            set = models
            if (!ran) { wakeAudio.wipe(); return }
        }
        val now = nowMs()
        if (now - t0 > 60 && ++slowFrames % 50 == 1) VoiceLog.w("Wake word inference slow: ${now - t0} ms per ${frame.size / 16} ms frame")
        val word = heard?.takeIf { !muted && running && now >= refractoryUntil && state == VoiceAssistantController.State.IDLE }
        // The client that asked for the sound before a wake word, if a word here can be checked.
        val asker = if (checkable) c?.wakeWordAudioSubscription else null
        // The audio before the command ends where the word was recognized, inside this frame.
        val end = if (word != null) minOf(scoredAt, frame.size) else frame.size
        if (asker == null) wakeAudio.free()
        else if (state != VoiceAssistantController.State.IDLE) wakeAudio.wipe()
        else wakeAudio.add(frame, end, asker, set)
        if (muted || !running) wakeAudio.wipe()
        if (word != null) {
            beforeWake?.invoke()
            synchronized(wakeAdmission) {
                if (muted || !running) return
                refractoryUntil = now + config.refractoryMs
                VoiceLog.i(String.format(java.util.Locale.ROOT, "Wake word '%s' detected (score %.3f)", word.name, score))
                if (asker == null || !word.checkable) {
                    wakeAudio.wipe()
                    c?.onWakeWord(word.name)
                } else {
                    c?.onWakeWord(word.name, WakeWordMatch(asker, word.id, score, cutoff, wakeAudio.take(), frame.toPcm(end)))
                }
                if (muted || !running) c?.onMuted()
            }
        }
    }
}

/** Failed microphone reads in a row, with no frame between, that make it [VoiceReadiness.MicrophoneUnavailable]. */
private const val MIC_READ_FAILURES = 3

/**
 * What tells one model of a word from another: a custom word's hash, and the cutoff and window its detector runs with, so
 * a manifest that changes only those loads the word again (#3217 review).
 */
internal fun versionOfWord(word: WakeWord): String =
    (word as? WakeWord.Custom)?.word?.model?.let { "${it.sha256}:${it.cutoff}:${it.window}" }.orEmpty()

/** The callback for an app that stores one word: only when that one changes, not where Home Assistant has it. */
private class OneWord(private var word: String, private val changed: (String) -> Unit) : (List<String>) -> Unit {
    override fun invoke(places: List<String>) {
        if (places.first() == word) return
        word = places.first()
        changed(word)
    }
}
