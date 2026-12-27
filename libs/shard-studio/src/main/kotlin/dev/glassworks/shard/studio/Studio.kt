/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.studio

import android.os.Looper
import dev.glassworks.esphome.ActionArgType
import dev.glassworks.esphome.ActionCall
import dev.glassworks.esphome.ApiAction
import dev.glassworks.shard.Claim
import dev.glassworks.shard.KeyPress
import dev.glassworks.shard.PanelEventKind
import dev.glassworks.shard.PlaybackState
import dev.glassworks.shard.Setting
import dev.glassworks.shard.ShardEvent
import dev.glassworks.shard.VoiceState
import dev.glassworks.shard.testing.FakeCameraFrame
import dev.glassworks.shard.testing.FakeCameraPlane
import dev.glassworks.shard.testing.settingChanged
import org.json.JSONArray
import org.json.JSONObject
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowAudioTrack
import org.robolectric.shadows.ShadowLog
import java.io.File
import java.io.OutputStream
import java.io.PrintStream
import java.nio.ByteBuffer
import java.time.Duration
import java.time.LocalTime
import java.time.temporal.ChronoUnit
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentLinkedDeque
import java.util.concurrent.ExecutionException
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/**
 * The simulated panel: one shard, one screen, one page in the browser. Everything that touches Android's views happens on
 * [run]'s thread, the panel's main thread, which is also what the shard's `start` and overlays are promised.
 */
internal class Studio(private val config: StudioConfig) {
    private val jobs = LinkedBlockingQueue<Runnable>()
    private val kept = Kept(File(config.work, "files"))
    private val lines = ConcurrentLinkedDeque<String>()
    private val server = Server(config.port, ::handle)
    private var session: Session? = null
    private var screen = StudioScreen(PanelShape.ALL.first(), config.name, ::log)

    /** What stands between the author and a running shard, or none. */
    private var trouble: JSONObject? = null
    private var reloads = 0
    private var lastReloadMs = 0L
    private var building = true
    private var near = false
    private var heldByOthers = HashSet<String>()

    /** The shard changed something the page shows, on whatever thread. */
    private val stale = AtomicBoolean()

    /** Runs until the process ends, or [until] says so. */
    fun run(until: () -> Boolean = { false }, opened: (String) -> Unit = {}) {
        ShadowLog.stream = PrintStream(object : OutputStream() {
            private val line = java.io.ByteArrayOutputStream()
            override fun write(b: Int) = synchronized(line) {
                if (b != '\n'.code) return line.write(b)
                val said = line.toString().trimEnd()
                line.reset()
                // Robolectric's own notes on its activity, which no shard's author asked for.
                if ("/LifecycleMonitor:" !in said) log(said)
            }
        }, true)
        // Robolectric's AudioTrack takes an hour of sound in a moment. A panel's plays it, and makes the writer wait.
        val pace = ShadowAudioTrack.OnAudioDataWrittenListener { _, data, format ->
            Thread.sleep(data.size * 1000L / (format.sampleRate * format.frameSizeInBytes).coerceAtLeast(1))
        }
        ShadowAudioTrack.addAudioDataListener(pace)
        server.start()
        opened(server.url)
        thread(name = "studio-build", isDaemon = true) { build(until) }
        var last = System.nanoTime()
        var drawn = 0L
        var pause = STILL_MS
        var told = 0L
        while (!until()) {
            jobs.poll(8, TimeUnit.MILLISECONDS)?.run()
            val now = System.nanoTime()
            // What the shard published or showed since, a few times a second at most: the page asks for it all each time.
            if ((now - told) / 1_000_000 >= STILL_MS && stale.getAndSet(false)) { told = now; changed() }
            // Android's clock here stands still unless it's moved: move it as far as the real one went.
            val passed = (now - last) / 1_000_000
            if (passed > 0) { last += passed * 1_000_000; pass(passed) }
            if ((server.watched || drawn == 0L) && (now - drawn) / 1_000_000 >= pause) {
                drawn = now
                val changed = guarded("drawing") { screen.draw() } == true
                pause = if (changed) MOVING_MS else STILL_MS
                if (changed) server.tell("frame")
            }
        }
        session?.let { s -> guarded("stop()") { s.stop() } }
        ShadowAudioTrack.removeAudioDataListener(pace)
        server.close()
    }

    private fun pass(ms: Long) { guarded("a posted callback") { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms)) } }

    /** Compiles at the start and whenever the sources change, and hands the classes to the main thread. Goes on whatever happens: the next save may mend it. */
    @Suppress("TooGenericExceptionCaught") // a compiler that breaks, a file that goes away while it's read, a shard that keeps the panel busy
    private fun build(until: () -> Boolean) {
        val compiler = Compiler(config)
        var classes: File? = null
        var code: Any? = null
        var rest: Any? = null
        while (!until()) {
            val codeNow = stamp(config.sources)
            val restNow = stamp(listOf(config.words, config.assets, config.icon))
            if (codeNow != code || restNow != rest) try {
                val sourcesChanged = codeNow != code
                code = codeNow
                rest = restNow
                val began = System.nanoTime()
                building = true
                changed()
                var problem: JSONObject? = null
                if (sourcesChanged) {
                    val result = try {
                        compiler.compile()
                    } catch (e: ReflectiveOperationException) {
                        Compiler.Result(null, listOf(Compiler.Problem(true, "", 0, "The Kotlin compiler failed: ${e.cause ?: e}")))
                    }
                    classes = result.classes
                    if (classes == null) problem = compileTrouble(result.problems)
                }
                val ready = classes
                onMain {
                    building = false
                    // A build that failed leaves the last good shard running behind the message.
                    if (problem != null) {
                        trouble = problem
                    } else if (ready != null) {
                        reload(ready, began)
                        compiler.forget(ready)
                    }
                    changed()
                }
            } catch (e: Exception) {
                building = false
                log("Studio couldn't reload: ${e.message ?: e}")
                changed()
            }
            Thread.sleep(POLL_MS)
        }
    }

    private fun compileTrouble(problems: List<Compiler.Problem>) = JSONObject().put("title", "It doesn't compile").put("lines",
        JSONArray(problems.filter { it.error }.map { JSONObject().put("where", if (it.file.isEmpty()) "" else "${it.file}:${it.line}").put("text", it.message) }))

    /** Every file under [roots] with its time and size. */
    private fun stamp(roots: List<File>): List<String> =
        roots.flatMap { r -> r.walkTopDown().filter { it.isFile }.map { "${it.path} ${it.lastModified()} ${it.length()}" } }

    private fun reload(classes: File, began: Long) {
        val saver = session?.screensaverShowing == true
        session?.let { s -> guarded("stop()") { s.stop() } }
        session = null
        trouble = null
        start(classes)
        if (saver) session?.let { s -> guarded("the screensaver") { s.showScreensaver() } }
        reloads++
        lastReloadMs = (System.nanoTime() - began) / 1_000_000
        log("${config.name} ${if (reloads == 1) "started" else "reloaded"} in $lastReloadMs ms")
    }

    private var classes: File? = null

    private fun start(from: File) {
        classes = from
        screen.wake = { setLit(true) }
        val made = failing("It didn't load") { Session(config, from, kept, screen, ::log) { stale.set(true) } } ?: return
        session = made
        failing("start() failed") { made.start() }
        for (claim in heldByOthers) hold(made, claim, true)
    }

    /** [block], a call into the shard. What it throws goes on the page, as a panel would log it. */
    @Suppress("TooGenericExceptionCaught") // the boundary around a shard's code: whatever it throws is its author's to see
    private fun <T> failing(title: String, block: () -> T): T? = try {
        block()
    } catch (e: Throwable) {
        if (fatal(e)) throw e
        val cause = generateSequence(e) { it.cause }.last()
        trouble = JSONObject().put("title", title).put("lines", JSONArray(
            listOf(JSONObject().put("where", "").put("text", cause.toString())) + cause.stackTrace.filter { it.className.startsWith(config.main.substringBeforeLast('.')) }.take(6)
                .map { JSONObject().put("where", "${it.fileName}:${it.lineNumber}").put("text", it.methodName) },
        ))
        log("$title: $cause")
        null
    }

    @Suppress("TooGenericExceptionCaught") // as failing: a callback that throws is logged, and the panel goes on
    private fun <T> guarded(what: String, block: () -> T): T? = try {
        block()
    } catch (e: Throwable) {
        if (fatal(e)) throw e
        val at = e.stackTrace.firstOrNull { it.className.startsWith(config.main.substringBeforeLast('.')) }
        log("The shard threw in $what: $e${at?.let { " (${it.fileName}:${it.lineNumber})" }.orEmpty()}")
        null
    }

    /** Whether the process itself is in trouble. A shard that calls itself forever isn't that: the stack is free again. */
    private fun fatal(e: Throwable) = e is VirtualMachineError && e !is StackOverflowError

    private fun log(text: String) {
        if (text.isBlank()) return
        val line = "${LocalTime.now().truncatedTo(ChronoUnit.SECONDS)}  $text"
        println(line)
        lines += line
        while (lines.size > MAX_LINES) lines.poll()
        server.tell("log", JSONObject.quote(line))
    }

    private fun changed() = server.tell("state")

    /** Runs [block] on the panel's main thread and waits for it. */
    private fun <T> onMain(block: () -> T): T {
        val done = CompletableFuture<T>()
        jobs += Runnable {
            @Suppress("TooGenericExceptionCaught") // handed to the caller's thread, whatever it is
            try { done.complete(block()) } catch (e: Throwable) { done.completeExceptionally(e) }
        }
        return try {
            done.get(30, TimeUnit.SECONDS)
        } catch (e: ExecutionException) {
            throw e.cause ?: e
        } catch (e: TimeoutException) {
            throw IllegalArgumentException("The shard has kept the panel's main thread busy for 30 seconds.", e)
        }
    }

    // ---- the page ----

    private fun handle(r: Server.Request): Server.Response = when {
        r.path == "/" -> Server.Response("text/html; charset=utf-8", PAGE)
        r.path == "/screen.png" -> Server.Response("image/png", onMain { screen.draw(); screen.picture })
        r.path == "/icon.svg" -> Server.Response("image/svg+xml", config.icon.takeIf { it.isFile }?.readBytes() ?: ByteArray(0))
        r.path == "/state" -> Server.Response(onMain(::state))
        r.path == "/log" -> Server.Response(JSONArray(lines.toList()))
        r.method != "POST" -> Server.Response("text/plain", "Not found\n".toByteArray(), "404 Not Found")
        r.path == "/frame" -> { onMain { camera(r) }; Server.Response(JSONObject()) }
        else -> {
            val body = if (r.body.isEmpty()) JSONObject() else JSONObject(r.body.toString(Charsets.UTF_8))
            onMain { act(r.path.removePrefix("/"), body) }
            // What a tap or a press posted runs before the answer, so a script can look right after.
            onMain { pass(1) }
            changed()
            Server.Response(onMain(::state))
        }
    }

    private fun state(): JSONObject {
        val o = JSONObject().put("id", config.id).put("name", config.name).put("version", config.version).put("uses", JSONArray(config.uses))
            .put("building", building).put("reloads", reloads).put("reloadMs", lastReloadMs).put("trouble", trouble ?: JSONObject.NULL)
            .put("shape", screen.shape.id).put("width", screen.shape.width).put("height", screen.shape.height)
            .put("shapes", JSONArray(PanelShape.ALL.map { JSONObject().put("id", it.id).put("name", it.name) }))
            .put("lit", screen.lit).put("quiet", screen.quiet).put("near", near).put("view", screen.view).put("language", kept.language).put("held", JSONArray(heldByOthers))
        val s = session ?: return o.put("running", false)
        return o.put("running", true).put("languages", JSONArray(s.words.languages))
            .put("entities", JSONArray(s.entities.map(StateJson::entity)))
            .put("settings", JSONArray(s.settings().mapNotNull { StateJson.setting(it, s) }))
            .put("status", s.fake.status.current?.let { JSONObject().put("text", it.text).put("state", it.state.name.lowercase()) } ?: JSONObject.NULL)
            .put("volume", s.fake.volume.level).put("listening", JSONArray(s.fake.panel.listening.map { it.name.lowercase() }))
            .put("claims", JSONArray(listOfNotNull("speaker".takeIf { s.fake.speaker.isHeld }, "microphone".takeIf { s.fake.microphone.isHeld }, "camera".takeIf { s.fake.camera.isHeld })))
            .put("screensaver", if (s.fake.screensaver.registered == null) "none" else if (s.screensaverShowing) "showing" else "ready")
            .put("overlay", screen.overlayShowing)
    }

    /** What the page, or a script, asks for. */
    private fun act(what: String, body: JSONObject) {
        val s = session
        when (what) {
            "shape" -> reshape(body.getString("id"))
            "touch" -> touch(body.getString("kind"), body.getDouble("x").toFloat(), body.getDouble("y").toFloat())
            "tap" -> for (kind in listOf("down", "up")) touch(kind, body.getDouble("x").toFloat(), body.getDouble("y").toFloat())
            "skip" -> pass(body.getLong("ms").coerceIn(0, 3_600_000))
            "restart" -> classes?.let { reload(it, System.nanoTime()) }
            "reset" -> classes?.let { c ->
                s?.let { guarded("stop()") { it.stop() } }
                session = null
                kept.prefs.clear(); kept.secrets.clear(); kept.files.deleteRecursively()
                reload(c, System.nanoTime())
            }
            else -> act(what, body, requireNotNull(s) { "The shard isn't running." })
        }
    }

    private fun act(what: String, body: JSONObject, s: Session) {
        when (what) {
            "entity" -> {
                val e = requireNotNull(s.entities.firstOrNull { it.objectId == body.getString("id") }) { "No entity ${body.getString("id")}." }
                guarded(e.objectId) { if (e is ApiAction) call(e, body.optJSONObject("args") ?: JSONObject()) else e.command(StateJson.command(e, body.optString("value"))) }
            }
            "setting" -> setting(s, body)
            "screensaver" -> guarded("the screensaver") { if (body.getBoolean("on")) s.showScreensaver() else s.hideScreensaver() }
            "language" -> {
                kept.language = body.getString("value")
                s.words.chosen = kept.language
                event(s, ShardEvent.LanguageChanged(kept.language))
            }
            "volume" -> {
                val level = body.getDouble("value").toFloat().coerceIn(0f, 1f)
                s.fake.volume.set(level)
                event(s, ShardEvent.VolumeGain(1f, level))
            }
            "quiet" -> screen.quiet = body.getBoolean("on")
            "held" -> hold(s, body.getString("claim"), body.getBoolean("on"))
            "screen" -> setLit(body.getBoolean("on"))
            "presence" -> { near = body.getBoolean("on"); listened(s, PanelEventKind.PRESENCE, ShardEvent.PresenceChanged(near)) }
            "voice" -> listened(s, PanelEventKind.VOICE, ShardEvent.VoiceChanged(VoiceState.valueOf(body.getString("value").uppercase())))
            "key" -> listened(s, PanelEventKind.KEYS, ShardEvent.KeyPressed(body.getString("key"), KeyPress.valueOf(body.optString("press", "single").uppercase())))
            "view" -> { screen.view = body.getString("path"); listened(s, PanelEventKind.VIEW, ShardEvent.ViewChanged(screen.view)) }
            "playing" -> listened(s, PanelEventKind.NOW_PLAYING, ShardEvent.NowPlaying(
                PlaybackState.valueOf(body.getString("state").uppercase()), body.optString("title").ifEmpty { null }, body.optString("artist").ifEmpty { null }, null,
            ))
            else -> throw IllegalArgumentException("Studio has no \"$what\".")
        }
    }

    private fun event(s: Session, event: ShardEvent) { guarded("onEvent") { s.send(event) } }

    /** One of the panel's own events: a panel sends it only to a shard that listens for its kind. */
    private fun listened(s: Session, kind: PanelEventKind, event: ShardEvent) {
        if (kind in s.fake.panel.listening) event(s, event)
        else log("Not sent: the shard doesn't listen for $kind (context.panel.listen).")
    }

    private fun setLit(on: Boolean) {
        if (screen.lit == on) return
        screen.lit = on
        session?.let { if (PanelEventKind.SCREEN in it.fake.panel.listening) event(it, ShardEvent.ScreenChanged(on)) }
    }

    private fun hold(s: Session, claim: String, on: Boolean) {
        val kind = Claim.Kind.valueOf(claim.uppercase())
        if (on) heldByOthers += claim else heldByOthers -= claim
        when (kind) {
            Claim.Kind.SPEAKER -> {} // a panel gives it all the same, and the event is all a shard gets
            Claim.Kind.MICROPHONE -> s.fake.microphone.available = !on
            else -> s.fake.camera.available = !on
        }
        event(s, ShardEvent.ClaimHeld(kind, on))
    }

    /** The first touch on a dark screen lights it, and on the screensaver ends it: neither reaches what's behind. */
    private var swallowed = false
    private fun touch(kind: String, x: Float, y: Float) {
        if (kind == "down") {
            swallowed = !screen.lit || session?.screensaverShowing == true
            if (!screen.lit) setLit(true) else if (swallowed) session?.let { s -> guarded("onHidden()") { s.hideScreensaver() } }
        }
        if (!swallowed) guarded("a touch") { screen.touch(kind, x, y) }
    }

    private fun reshape(id: String) {
        val shape = requireNotNull(PanelShape.ALL.firstOrNull { it.id == id }) { "No panel $id: it's one of ${PanelShape.ALL.joinToString { it.id }}." }
        val saver = session?.screensaverShowing == true
        session?.let { s -> guarded("stop()") { s.stop() } }
        session = null
        val old = screen
        screen = StudioScreen(shape, config.name, ::log).also { it.view = old.view; it.quiet = old.quiet; it.lit = old.lit }
        trouble = null
        classes?.let(::start)
        if (saver) session?.let { s -> guarded("the screensaver") { s.showScreensaver() } }
    }

    private fun call(action: ApiAction, given: JSONObject) {
        val args = action.args.associate { a ->
            require(given.has(a.name)) { "${action.objectId} needs ${a.name}: Home Assistant makes every argument required." }
            val raw = given.get(a.name)
            fun items() = (raw as? JSONArray)?.let { l -> List(l.length()) { l.get(it).toString() } } ?: raw.toString().split(',').map { it.trim() }.filter { it.isNotEmpty() }
            a.name to when (a.type) {
                ActionArgType.BOOL -> raw.toString().toBooleanStrict()
                ActionArgType.INT -> raw.toString().toInt()
                ActionArgType.FLOAT -> raw.toString().toFloat()
                ActionArgType.STRING -> raw.toString()
                ActionArgType.BOOL_ARRAY -> items().map { it.toBooleanStrict() }
                ActionArgType.INT_ARRAY -> items().map { it.toInt() }
                ActionArgType.FLOAT_ARRAY -> items().map { it.toFloat() }
                ActionArgType.STRING_ARRAY -> items()
            }
        }
        log("${action.objectId} answered ${action.invoke(ActionCall(action, args, true)) ?: "nothing"}")
    }

    private fun setting(s: Session, body: JSONObject) {
        val key = body.getString("key")
        val item = requireNotNull(s.settings().firstOrNull { StateJson.key(it) == key }) { "No setting $key showing." }
        guarded("onEvent") {
            when (item) {
                is Setting.Button -> s.send(ShardEvent.ButtonPressed(key))
                is Setting.Password -> { s.fake.secrets.put(key, body.getString("value")); s.send(ShardEvent.SettingChanged(key)) }
                is Setting.SignIn -> {
                    if (body.has("password")) s.fake.secrets.put(key, body.getString("password"))
                    s.fake.settingChanged(s.shard, key, body.getString("value"))
                }
                else -> s.fake.settingChanged(s.shard, key, StateJson.saved(item, body.get("value")))
            }
        }
    }

    /** A picture from the computer's camera: `w` × `h` bytes of brightness, then the shard's analyzer sees it. */
    private fun camera(r: Server.Request) {
        val w = requireNotNull(r.query["w"]?.toIntOrNull()) { "w and h say the frame's size." }
        val h = requireNotNull(r.query["h"]?.toIntOrNull()) { "w and h say the frame's size." }
        require(w in 2..1920 && h in 2..1920 && r.body.size == w * h) { "The body is w × h bytes of brightness." }
        val grey = ByteArray(((w + 1) / 2) * ((h + 1) / 2)) { 0x80.toByte() }
        val planes = listOf(FakeCameraPlane(ByteBuffer.wrap(r.body), w, 1), FakeCameraPlane(ByteBuffer.wrap(grey), (w + 1) / 2, 1), FakeCameraPlane(ByteBuffer.wrap(grey), (w + 1) / 2, 1))
        session?.let { s -> guarded("analyze()") { s.fake.camera.push(FakeCameraFrame(w, h, planes = planes)) } }
    }

    private companion object {
        const val POLL_MS = 250L
        const val MOVING_MS = 60L
        const val STILL_MS = 200L
        const val MAX_LINES = 500
        val PAGE: ByteArray by lazy { checkNotNull(Studio::class.java.getResourceAsStream("/dev/glassworks/shard/studio/studio.html")).use { it.readBytes() } }
    }
}
