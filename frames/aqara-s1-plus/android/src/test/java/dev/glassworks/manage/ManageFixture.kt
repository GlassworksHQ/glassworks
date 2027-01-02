/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.manage

import dev.glassworks.i18n.Language
import dev.glassworks.pane.PaneState
import dev.glassworks.pane.SettingsItem
import dev.glassworks.pane.SettingsSection
import dev.glassworks.ui.Mockup
import dev.glassworks.web.HttpRequest
import dev.glassworks.web.HttpResponse
import java.io.File
import java.net.InetAddress
import java.nio.file.Files
import java.util.Collections

/** A Manage server over fakes: a panel, Home Assistant and a browser. Illustrative values only. */
class ManageFixture(
    var haBase: String? = "http://192.0.2.10:8123",
    var setUp: Boolean = true,
    /** When set, the HA address the server reads, call by call (an address that changes mid-request). */
    var haBaseFn: (() -> String?)? = null,
    /** How long the server waits for a settings change to answer. */
    saveWaitMs: Long = 20_000,
    /** The QR pages; by default a stub that names the path. */
    private val qrPages: ((HttpRequest) -> HttpResponse)? = null,
    /** "Allow a new computer" (#435), on a panel whose app may answer adb; none by default. */
    usb: ManageUsbDebugging? = null,
    /** Installing shards on the Shards page (#940); none by default. */
    shards: ManageShards? = null,
    /** The settings PIN; none by default. */
    pin: dev.glassworks.settings.PinLock? = null,
    /** Where the panel keeps its files: another fixture's, for the panel after an app restart. */
    val dir: File = Files.createTempDirectory("manage").toFile(),
) {
    /** The pictures' language (-Ps1MockupLang): the pages a test saves are in it, like the panel's own screens. */
    init { Mockup.lang?.let { Language.setProfile(it) } }

    var now = 1_763_000_000_000L
    /** The panel's own addresses and names. */
    var hosts = setOf("192.0.2.40", "glassworks-panel.local", "fd00::40", "127.0.0.1")
    /** The server's monotonic clock, ms: tests move it past a question's five minutes. */
    var monoMs = 0L
    /** Which start of the panel [monoMs] counts from; null where Android doesn't say. */
    var boot: Int? = 7
    val log = ManageLog(File(dir, "log"), clock = { now })
    val sessions = SessionStore(File(dir, "sessions.json"), clock = { now }, pin = { pin?.id })
    val clients = ClientStore(File(dir, "clients.json"), clock = { now })
    val idempotency = ApiIdempotency(File(dir, "api-idempotency.json"), clock = { now })
    val code = PanelCode(clock = { now })
    val shown = Collections.synchronizedList(ArrayList<PanelCode.Shown?>())
    val ran = Collections.synchronizedList(ArrayList<String>())
    val qrSeen = Collections.synchronizedList(ArrayList<String>())

    // Fake Home Assistant.
    var user: HaUser? = HaUser("Alex", isAdmin = true)
    var tokens: HaGateway.Tokens = HaGateway.Tokens.Ok("ACCESS", "REFRESH")
    val exchanged = Collections.synchronizedList(ArrayList<String>())
    val revoked = Collections.synchronizedList(ArrayList<String>())
    /** The Home Assistant address each of [revoked] went to. */
    val revokedAt = Collections.synchronizedList(ArrayList<String>())
    /** Refresh tokens the panel renewed with, and what the fake HA answers. */
    val refreshed = Collections.synchronizedList(ArrayList<String>())
    var refreshAnswer: HaGateway.Tokens = HaGateway.Tokens.Ok("ACCESS-RENEWED", null, 1800)
    /** The HA address of each `auth/current_user` the panel asked. */
    val userChecks = Collections.synchronizedList(ArrayList<String>())
    /** When set, each `auth/current_user` waits for it: Home Assistant slow or down. */
    @Volatile var userGate: java.util.concurrent.CountDownLatch? = null
    /** Whether the fake HA answers at all, when asked before a browser is sent there; [answersAsked]: how often it was. */
    @Volatile var haAnswers = true
    var answersAsked = 0
    /** Tokens the fake HA doesn't know. */
    val refusedTokens = Collections.synchronizedSet(HashSet<String>())
    /** Each time the panel asked with one of those: Home Assistant counts it as a failed sign-in from there. */
    val turnedAway = Collections.synchronizedList(ArrayList<String>())
    val gateway = object : HaGateway {
        override fun exchangeCode(haBase: String, clientId: String, code: String, codeVerifier: String): HaGateway.Tokens {
            exchanged += "$haBase $clientId $code"
            return tokens
        }
        override fun currentUser(haBase: String, accessToken: String): HaUser? {
            userChecks += haBase
            userGate?.await()
            return if (accessToken in refusedTokens) null else user
        }
        override fun whoIs(haBase: String, accessToken: String): WhoIs =
            super.whoIs(haBase, accessToken).let { if (accessToken in refusedTokens) { turnedAway += accessToken; WhoIs.Refused } else it }
        override fun answers(haBase: String): Boolean { answersAsked++; return haAnswers }
        override fun revoke(haBase: String, clientId: String, refreshToken: String): Boolean {
            revoked += refreshToken
            revokedAt += haBase
            duringRevoke?.invoke()
            revokeStarted?.countDown()
            revokeGate?.let { if (!it.await(10, java.util.concurrent.TimeUnit.SECONDS)) revokeGateTimedOut = true }
            return revokeWorks
        }
        override fun createLongLived(haBase: String, accessToken: String, name: String, days: Int): String? {
            madeLongLived += Triple(accessToken, name, days)
            return longLivedAnswer
        }
        override fun endLongLived(haBase: String, token: String): Boolean {
            endedLongLived += token
            return endLongLivedWorks
        }
        override fun refresh(haBase: String, clientId: String, refreshToken: String): HaGateway.Tokens {
            refreshed += refreshToken
            duringRefresh?.invoke()
            return refreshAnswer
        }
    }
    /** Every name the panel looked up to decide whether Home Assistant is local. */
    val resolved = Collections.synchronizedList(ArrayList<String>())
    /** How long each of those lookups takes, on [monoMs]. */
    var lookupMs = 0L
    val signIn = HaSignIn(gateway, resolve = { resolved += it; monoMs += lookupMs; listOf(InetAddress.getByName(it)) }, clock = { now },
        local = { HaSignIn.isLocalAddress(it) || it.hostAddress.startsWith("192.0.2.") }, warn = { warnings += it },
        cleanup = { work -> deferred?.add(work) ?: work() })

    val warnings = Collections.synchronizedList(ArrayList<String>())
    val events = Collections.synchronizedList(ArrayList<String>())
    @Volatile var revokeWorks = true

    /** While set, a revoke waits for it, as when Home Assistant is slow to answer; [revokeStarted] says one began. */
    @Volatile var revokeGate: java.util.concurrent.CountDownLatch? = null
    @Volatile var revokeStarted: java.util.concurrent.CountDownLatch? = null
    /** A revoke waited 10 s for [revokeGate] and went on: the test that set it failed to release it. */
    @Volatile var revokeGateTimedOut = false

    /** While set, the server's background work waits here until the test runs it; else it runs at once. */
    @Volatile var deferred: MutableList<() -> Unit>? = null

    /** Long-lived tokens the panel had HA make (handed token, name, days) and end; what the fake HA answers. */
    val madeLongLived = Collections.synchronizedList(ArrayList<Triple<String, String, Int>>())
    val endedLongLived = Collections.synchronizedList(ArrayList<String>())
    @Volatile var longLivedAnswer: String? = "LONG-LIVED"
    @Volatile var endLongLivedWorks = true

    /** Runs while Home Assistant takes a revoke (an address that changes meanwhile). */
    @Volatile var duringRevoke: (() -> Unit)? = null

    /** Runs while Home Assistant renews a kept sign-in (an address that changes meanwhile). */
    @Volatile var duringRefresh: (() -> Unit)? = null
    var canReboot = true
    var canControlSetup = true
    /** Why Reload dashboard fails, in the panel's words. */
    var actionProblem: String? = null
    val actions = object : PanelActions {
        override fun reloadDashboard(): String? { ran += "reload"; return actionProblem }
        override fun restartApp(): String? { ran += "restart"; return null }
        override val canReboot get() = this@ManageFixture.canReboot
        override fun reboot(): String? { ran += "reboot"; return null }
        override fun checkForUpdates(): String? { ran += "update"; return null }
        override val canInstallUpdate get() = update?.version != null
        override fun installUpdate(): String? { ran += "install"; return null }
        override val canInstallFrameUpdate get() = frameUpdate?.version != null && frameUpdate?.installing == false
        override fun installFrameUpdate(): String? { ran += "install-frame"; return null }
        override val canControlSetup get() = this@ManageFixture.canControlSetup
        override fun openSetup(): String? { ran += "open-setup"; return null }
        override fun closeSetup(): String? { ran += "close-setup"; return null }
    }

    /** What the update service knows; null while it isn't running. */
    var update: PanelUpdate? = null
    var optimization: dev.glassworks.update.Optimization? = null
    var canOptimize = false
    var attempted = false
    var optimizationFailed = false
    var optimizeRequests = 0

    /** What the update service knows about a self-installing frame update; null when none applies. */
    var frameUpdate: PanelUpdate? = null

    /** What the panel answers when asked for a picture; never, while null. [asked]: the sizes asked for. */
    @Volatile var shot: PanelScreen.Shot? = PanelScreen.Shot.Picture(byteArrayOf(-1, -40, 7), 640, 320, asleep = false)
    val asked = Collections.synchronizedList(ArrayList<Int>())
    val identified = Collections.synchronizedList(ArrayList<String>())
    var identifyAnswer: String? = null

    /** Security's Remote control; who the panel says controls it, and its Stop; the touches and keys it got. */
    var remoteAllowed = false
    var banner: String? = null
    var bannerAnswer: String? = null
    /** Who the panel says is watching it. */
    var watcher: String? = null
    var stopAtPanel: () -> Unit = {}
    val touches = Collections.synchronizedList(ArrayList<ManageRemote.Gesture>())
    val pressed = Collections.synchronizedList(ArrayList<PanelScreen.Key>())
    var touchAnswer: String? = null
    var screen: PanelScreen? = object : PanelScreen {
        override fun picture(maxSide: Int, done: (PanelScreen.Shot) -> Unit) { asked += maxSide; shot?.let(done) }
        override fun identify(name: String): String? { identified += name; return identifyAnswer }
        override fun controlled(who: String?, stop: () -> Unit): String? {
            if (who != null) bannerAnswer?.let { return it }
            banner = who
            watcher = null
            stopAtPanel = stop
            return null
        }
        override fun watched(who: String, stop: () -> Unit): String? {
            bannerAnswer?.let { return it }
            watcher = who
            stopAtPanel = stop
            return null
        }
        override fun touch(gesture: ManageRemote.Gesture, done: (String?) -> Unit) { touches += gesture; done(touchAnswer) }
        override fun press(key: PanelScreen.Key, done: (String?) -> Unit) { pressed += key; done(touchAnswer) }
    }

    var status = PanelStatus(
        name = "Glassworks Panel", frame = "S1 Plus", version = "0.9.2", uptimeMs = 3 * 86_400_000L + 4 * 3_600_000L,
        haBase = "http://192.0.2.10:8123",
        tiles = listOf(
            Tile("Home Assistant", "Connected", "homeassistant.local", Tile.Tone.OK),
            Tile("Wi-Fi", "Example Wi-Fi", "−52 dBm · 192.0.2.40", Tile.Tone.OK),
            Tile("Engine", "GeckoView 159", "Version 159.0", Tile.Tone.OK),
            Tile("Memory", "1.1 of 2 GB", "Free 0.9 GB", null),
        ),
        panes = listOf(
            PaneRow("assist", "Voice", PaneState(PaneState.Kind.RUNNING, "Wake word “Okay Nabu” · Assist"), null),
            PaneRow("sendspin", "Music", PaneState(PaneState.Kind.RUNNING, "Sendspin · Music Assistant", "Playing"), null),
            PaneRow("radio", "Radio", PaneState(PaneState.Kind.RUNNING, "Zigbee coordinator (TCP) · ZHA connected"), "radio",
                links = listOf("Share Home Assistant's Thread network (start it on the panel first)" to "/thread")),
            PaneRow("wall-base", "Wall base", PaneState(PaneState.Kind.CANT_RUN, "Needs the wall base attached"), null),
        ),
        sections = listOf(
            SettingsSection("dashboard", "Home Assistant & dashboard", listOf(
                SettingsItem.Text("Dashboard URL", "auto (find Home Assistant)", SettingsItem.TextKind.ADDRESS, { "http://homeassistant.local:8123/lovelace/0" }) { _, d -> d(null) },
                SettingsItem.Switch("Hide Home Assistant's header & sidebar", "The dashboard fills the screen", { true }) { _, d -> d(null) },
            )),
            SettingsSection("screen", "Panel", listOf(
                SettingsItem.Switch("Screen follows presence", "Off when idle, on when someone comes close", { true }) { _, d -> d(null) },
                SettingsItem.Text("Screen off after idle (s, 0 = never)", "120", SettingsItem.TextKind.NUMBER, { "120" }) { _, d -> d(null) },
            )),
            SettingsSection("radio", "Radio", listOf(
                SettingsItem.Info({ "Zigbee coordinator (TCP)" }, { "socket://192.0.2.40:6638" }),
                SettingsItem.Native("radio-mode") { throw UnsupportedOperationException() },
            )),
        ),
        about = listOf("Glassworks Panel" to "Glassworks 0.9.2", "Frame" to "Aqara Panel Hub S1 Plus", "Android" to "10"),
    )

    /** When set, the status the server reads, page by page (a model that changes with each save). */
    var statusFn: (() -> PanelStatus)? = null

    /** Structured shard diagnostics exposed via [ManageHost.shardDiagnostics]. */
    var shardDiagnosticsList: List<ShardDiagnostic> = emptyList()

    /** Structured engine & Vitro diagnostics exposed via [ManageHost.engineDiagnostics]. */
    var engineDiagnostic: EngineDiagnostic? = null

    /** Settings changes the server ran through [ManageHost.onMain]. */
    var onMainCalls = 0

    val host = object : ManageHost {
        override val name = "Glassworks Panel"
        override val model = "Panel Hub S1 Plus (Glassworks)"
        override fun status() = statusFn?.invoke() ?: status
        override fun onMain(f: () -> Unit) { onMainCalls++; f() }
        override val actions = this@ManageFixture.actions
        override val screen get() = this@ManageFixture.screen
        override fun update() = this@ManageFixture.update
        override fun optimization() = this@ManageFixture.optimization?.let {
            dev.glassworks.update.OptimizationReport(it, canOptimize, attempted, optimizationFailed)
        }
        override fun optimize(): Boolean {
            if (optimization()?.canOptimize != true) return false
            optimizeRequests++
            return true
        }
        override fun frameUpdate() = this@ManageFixture.frameUpdate
        override val remoteControl = object : RemoteControl { override val allowed get() = remoteAllowed }
        override fun diagnostics(): String {
            val syntheticJwt = listOf("eyJhbGciOiJIUzI1NiJ9", "eyJzdWIiOiJ4In0", "c2lnbmF0dXJl").joinToString(".")
            return "Home Assistant: http://192.0.2.10:8123\naccess_token=$syntheticJwt\nnoise key: AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8="
        }
        override fun shardDiagnostics() = shardDiagnosticsList
        override fun engineDiagnostics() = engineDiagnostic
    }

    val server = ManageServer(
        host = host, address = { haBaseFn?.invoke() ?: haBase }, setUp = { setUp }, sessions = sessions, code = code, signIn = signIn, log = log,
        qrPaths = setOf("/signin", "/signin/continue", "/callback", "/signin/panel", "/thread", "/thread/continue", "/thread/callback"),
        qr = { req -> qrSeen += req.path; qrPages?.invoke(req) ?: HttpResponse.html(200, "<header>QR ${req.path}<!--gw-header-right--></header>") },
        pages = ManagePages(clock = { now }),
        event = { events += it },
        ownHosts = { hosts },
        saveWaitMs = saveWaitMs,
        monoMs = { monoMs },
        scripts = { name -> dev.glassworks.testing.RepoFiles.file("core/src/main/assets/manage/$name").readBytes() },
        sweepMs = 0,
        background = { work -> deferred?.add(work) ?: work() },
        usb = usb,
        shards = shards,
        pin = pin,
        clients = clients,
        idempotency = idempotency,
        oauthKey = OAuthKey(File(dir, "oauth.key")),
        wallClock = { now },
        boot = { boot },
    )

    init {
        code.display = { shown += it }
        code.canDisplay = { true }
    }

    // ------------------------------------------------------------------ a browser

    inner class Browser(
        val host: String = "192.0.2.40:8099", val remote: String = "192.0.2.77",
        val ua: String = "Mozilla/5.0 (Macintosh; Intel Mac OS X 14_0) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/17.0 Safari/605.1.15",
        /**
         * Sends `Sec-Fetch-Site` (`none`, a typed address, unless a test gives another). Browsers send it only to
         * https and loopback: false plays the panel's http:// address on the LAN.
         */
        val fetchMetadata: Boolean = true,
    ) {
        val cookies = LinkedHashMap<String, String>()

        fun get(path: String, headers: Map<String, String> = emptyMap()): HttpResponse = send("GET", path, emptyMap(), headers)

        fun post(path: String, form: Map<String, String>, headers: Map<String, String> = mapOf("origin" to "http://$host")): HttpResponse =
            send("POST", path, form, headers)

        fun postJson(target: String, body: String, headers: Map<String, String> = emptyMap()): HttpResponse =
            sendRaw("POST", target, body.toByteArray(Charsets.UTF_8), mapOf("content-type" to "application/json") + headers)

        fun delete(target: String, headers: Map<String, String> = emptyMap()): HttpResponse =
            sendRaw("DELETE", target, ByteArray(0), headers)

        fun sendRaw(method: String, target: String, body: ByteArray, headers: Map<String, String>): HttpResponse {
            val path = target.substringBefore('?')
            val query = dev.glassworks.web.HttpServer.parseQuery(target.substringAfter('?', ""))
            val h = HashMap<String, String>()
            h["host"] = host
            h["user-agent"] = ua
            if (cookies.isNotEmpty()) h["cookie"] = cookies.entries.joinToString("; ") { (k, v) -> "$k=$v" }
            h.putAll(headers)
            return server.handle(HttpRequest(method, path, query, h, body, remote))
        }

        fun send(method: String, target: String, form: Map<String, String>, headers: Map<String, String>): HttpResponse {
            val path = target.substringBefore('?')
            val query = dev.glassworks.web.HttpServer.parseQuery(target.substringAfter('?', ""))
            val body = form.entries.joinToString("&") { (k, v) -> dev.glassworks.web.HttpServer.enc(k) + "=" + dev.glassworks.web.HttpServer.enc(v) }
            val h = HashMap<String, String>()
            h["host"] = host
            h["user-agent"] = ua
            if (cookies.isNotEmpty()) h["cookie"] = cookies.entries.joinToString("; ") { (k, v) -> "$k=$v" }
            if (method == "POST") h["content-type"] = "application/x-www-form-urlencoded"
            if (fetchMetadata && method != "POST") h["sec-fetch-site"] = "none" // posts carry Origin, which the tests set
            h.putAll(headers)
            val r = server.handle(HttpRequest(method, path, query, h, body.toByteArray(), remote))
            r.headers["Set-Cookie"]?.split('\n')?.forEach { c ->
                val (k, v) = c.substringBefore(';').split('=', limit = 2)
                if (c.contains("Max-Age=0")) cookies.remove(k) else cookies[k] = v
            }
            return r
        }

        /** Signs in through the fake HA. Returns the callback's response. */
        fun signInWithHa(remember: Boolean = true, next: String = "/"): HttpResponse {
            get(next)
            val start = post("/manage/ha", mapOf("next" to next) + if (remember) mapOf("remember" to "1") else emptyMap())
            val state = dev.glassworks.web.HttpServer.parseQuery(start.headers["Location"]!!.substringAfter('?'))["state"]!!
            return get("/manage/callback?code=CODE&state=$state", mapOf("sec-fetch-site" to "cross-site"))
        }

        /**
         * An upload to [path] (a shard's, unless a test gives another), as a browser's form sends it: [body] as the request's stream, unread by the server, as
         * [dev.glassworks.web.HttpServer] hands over the requests [ManageServer.streams] names. [read] counts what was read; [onRead] runs before each read.
         */
        fun upload(body: ByteArray, contentType: String, csrf: String?, read: java.util.concurrent.atomic.AtomicLong = java.util.concurrent.atomic.AtomicLong(), path: String = ManageShards.UPLOAD, onRead: () -> Unit = {}): HttpResponse {
            val h = HashMap<String, String>()
            h["host"] = host
            h["user-agent"] = ua
            h["origin"] = "http://$host"
            h["content-type"] = contentType
            if (cookies.isNotEmpty()) h["cookie"] = cookies.entries.joinToString("; ") { (k, v) -> "$k=$v" }
            val stream = object : java.io.InputStream() {
                val inner = body.inputStream()
                override fun read(): Int {
                    onRead()
                    return inner.read().also { if (it >= 0) read.incrementAndGet() }
                }

                override fun read(b: ByteArray, off: Int, len: Int): Int {
                    onRead()
                    return inner.read(b, off, len).also { if (it > 0) read.addAndGet(it.toLong()) }
                }
            }
            val query = csrf?.let { mapOf("csrf" to it) } ?: emptyMap()
            val req = HttpRequest("POST", path, query, h, ByteArray(0), remote, null, stream, body.size.toLong())
            check(server.streams(req)) { "the server would read this body itself" }
            return server.handle(req)
        }

        /** The page a form's answer goes back to, loaded as the browser does. */
        fun follow(r: HttpResponse): HttpResponse {
            check(r.status == 303) { "not a way back: ${r.status}" }
            val (path, query) = r.headers.getValue("Location").let { it.substringBefore('?') to it.substringAfter('?', "") }
            return get(if (query.isEmpty()) path else "$path?$query")
        }

        fun csrf(): String = Regex("name=\"csrf\" value=\"([^\"]+)\"").find(get("/").text())!!.groupValues[1]
    }
}

fun HttpResponse.text() = String(body, Charsets.UTF_8)

/** The one-shot answer token in a question's dialog (#269), or null when the page asks nothing. */
fun HttpResponse.answer(): String? = Regex("name=\"answer\" value=\"([^\"]+)\"").find(text())?.groupValues?.get(1)
