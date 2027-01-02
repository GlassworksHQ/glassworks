/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.gecko

import android.Manifest
import android.app.Activity
import android.app.ActivityManager
import android.app.Application
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.Gravity
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.widget.FrameLayout
import android.widget.TextView
import dev.glassworks.auth.OAuth
import dev.glassworks.engine.Engine
import dev.glassworks.engine.EngineSettings
import dev.glassworks.engine.Page
import dev.glassworks.engine.PageHost
import dev.glassworks.engine.PagePort
import dev.glassworks.web.WebContexts
import dev.glassworks.engine.onKeyboardCovers
import org.json.JSONObject
import org.mozilla.geckoview.AllowOrDeny
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoRuntimeSettings
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSession.PermissionDelegate
import org.mozilla.geckoview.GeckoSession.PermissionDelegate.ContentPermission
import org.mozilla.geckoview.GeckoSession.PermissionDelegate.MediaSource
import org.mozilla.geckoview.GeckoSessionSettings
import org.mozilla.geckoview.GeckoView
import org.mozilla.geckoview.StorageController
import org.mozilla.geckoview.WebExtension
import org.mozilla.geckoview.WebResponse
import java.io.File
import java.lang.ref.WeakReference
import java.util.concurrent.TimeoutException

/**
 * [Engine] on GeckoView. This package is the only code that imports GeckoView
 * (`EngineConfinementTest`).
 *
 * Gecko reads its prefs from a YAML file once per process, so [settings] is read at the first
 * [open]. GeckoView allows one GeckoRuntime per process; keep one engine per process.
 */
class GeckoEngine(
    /** Read once, at the first [open], with the application context. */
    private val settings: (Context) -> EngineSettings,
    private val extension: Extension,
    private val logTag: String,
    /** Named in the prefs file's first line. */
    private val generatedBy: String,
    /** Gecko prefs added after the app's own (a test's; the apps pass none). */
    private val extraPrefs: Map<String, Any> = emptyMap(),
    /** Where a page that opens now keeps its cookies and storage: read for every session. Null: in Gecko's own one place. */
    private val space: (Context) -> Space? = { null },
) : Engine {

    /** A built-in web extension the page gets, and the native app name its scripts connect to. */
    class Extension(val location: String, val id: String, val nativeApp: String)

    /**
     * Glassworks Pocket's homes each have cookies and page storage of their own, also two at one address. Gecko keeps what
     * a session with a [name] stores apart from every other's (its contextId). [gone]: names no session has any more, whose
     * storage Gecko clears now, and [cleared] hears of it.
     */
    class Space(val name: String?, val gone: List<String>, val cleared: (List<String>) -> Unit)

    @Volatile override var started: EngineSettings? = null
        private set

    private var runtime: GeckoRuntime? = null
    private val sessions = mutableSetOf<GeckoPage>()
    private val visibility = CaptureVisibility { activity, hidden ->
        for (page in sessions) page.activityHidden(activity, hidden)
    }

    /** Null in the current engine: pages load anything. The legacy engine's locks them to Home Assistant. */
    private val guard: PageGuard? = GeckoVariant.guard(logTag)
    private var helper: GeckoResult<BuiltIn>? = null

    private fun runtime(context: Context): GeckoRuntime {
        runtime?.let { return it }
        val app = context.applicationContext
        val s = settings(app)
        started = s
        guard?.start(s.dashboard, s.localOrigin)
        val config = writeConfig(app, s)
        val rs = GeckoRuntimeSettings.Builder()
            .configFilePath(config.absolutePath)
            .consoleOutput(true)
            .aboutConfigEnabled(true)
            .remoteDebuggingEnabled(s.remoteDebugging)
            .build()
        return GeckoRuntime.create(app, rs).also { gecko ->
            runtime = gecko
            (app as Application).registerActivityLifecycleCallbacks(visibility)
            WebContexts.attach(app) { old, hosts ->
                val storage = gecko.storageController
                sessions.filter { page -> page.browserId == old }.forEach { page -> page.release() }
                if (old.isNotEmpty()) storage.clearDataForSessionContext(old)
                else hosts.forEach { host -> storage.clearDataFromHost(host, StorageController.ClearFlags.SITE_DATA) }
            }
            guard?.attach(gecko)
            GeckoVariant.runtimeStarted(logTag)
            runCatching { GeckoVariant.secureHosts(logTag)?.clearSaved() }
        }
    }

    /** The last [readdress], while Gecko hasn't answered it. */
    private var readdressing: Any? = null

    override var addressOpen = false
        private set

    /**
     * The hosts Gecko treats as secure contexts change while it runs, and the prefs file with them, as a restart would
     * write it. A page keeps what it loaded with, so the app loads the dashboard after [done].
     */
    override fun readdress(context: Context, done: (Boolean) -> Unit) {
        val was = started
        if (runtime == null || was == null) return done(true) // the first page reads the settings as they are then
        val hosts = GeckoVariant.secureHosts(logTag)
        if (hosts == null || guard != null) return done(false)
        val app = context.applicationContext
        val s = settings(app).let { was.copy(secureHosts = it.secureHosts, dashboard = it.dashboard) }
        val main = Handler(Looper.getMainLooper())
        val turn = Any()
        val from = SystemClock.elapsedRealtime()
        readdressing = turn
        addressOpen = true
        fun answered(problem: Throwable?) {
            if (readdressing !== turn) return // answered already, or another address since
            readdressing = null
            val took = SystemClock.elapsedRealtime() - from
            if (problem == null) {
                started = s
                addressOpen = false
                grantsChecked = false // what a page of the old address was allowed goes with the next page
                Log.i(logTag, "New dashboard address: Gecko took it on in $took ms, no restart")
            } else {
                Log.w(logTag, "New dashboard address: Gecko didn't take it on after $took ms", problem)
            }
            done(problem == null)
        }
        main.postDelayed({ answered(TimeoutException("no answer")) }, READDRESS_MAX_MS)
        runCatching {
            writeConfig(app, s) // what the next start reads anyway, also if this process ends before it can say so
            hosts.allow(SecureHosts.listOf(s)) { problem -> main.post { answered(problem) } }
        }.onFailure(::answered)
    }

    @Volatile private var grantsChecked = false

    /**
     * Once per process, at the first page: content permissions Gecko saved for a page the app doesn't trust go back to
     * asking (#847). Gecko keeps a page's answer and doesn't call the delegate again, and builds before #847 allowed
     * every page. A later request from such a page then reaches the delegate, which refuses it. A read that fails, or
     * that answers once the page is gone, is tried again with the next page.
     */
    private fun forgetUntrustedGrants(rt: GeckoRuntime, host: PageHost) {
        if (grantsChecked) return
        grantsChecked = true
        val storage = try { rt.storageController } catch (e: Exception) { Log.w(logTag, "No saved content permissions to check", e); return }
        // Weak: the read waits for Gecko's profile, and Gecko's dispatcher holds it until then (forever, where Gecko
        // never starts: the JVM tests). It mustn't keep the activity, or this engine, alive meanwhile.
        val hostRef = WeakReference(host)
        val engineRef = WeakReference(this)
        val tag = logTag
        storage.allPermissions.accept({ saved ->
            val h = hostRef.get()
            if (h == null) engineRef.get()?.grantsChecked = false else forget(saved.orEmpty(), storage, h, tag)
        }, { e ->
            Log.w(tag, "Couldn't read saved content permissions; trying again with the next page", e)
            engineRef.get()?.grantsChecked = false
        })
    }

    private fun helper(context: Context): GeckoResult<BuiltIn> {
        helper?.let { return it }
        return ensureRunning(runtime(context).webExtensionController, extension.location, extension.id, logTag)
            .also { r ->
                helper = r
                r.accept({ helperSettledAt = SystemClock.elapsedRealtime() }, { helperSettledAt = SystemClock.elapsedRealtime() })
            }
    }

    /** When [helper] answered (elapsedRealtime), or null while it hasn't. */
    @Volatile private var helperSettledAt: Long? = null

    /**
     * Waits for Gecko to save the helper's install (#1890). Gecko writes the add-on database at once but the list of
     * add-ons it starts at launch (`addonStartup.json.lz4`) about 1.5 s after an install. The app's restart kills the
     * process without letting Gecko shut down, so a restart in between (setup's, when it finds Home Assistant on a
     * new install) left a helper Gecko never starts again. So: done once the helper has answered and that save is due,
     * at once when it was long ago, and never later than [RESTART_WAIT_MAX_MS] after the call.
     */
    override fun beforeRestart(done: () -> Unit) {
        val h = helper ?: return done() // no page opened in this process: Gecko has installed nothing
        val main = Handler(Looper.getMainLooper())
        var finished = false
        val finish = Runnable { if (!finished) { finished = true; done() } }
        main.postDelayed(finish, RESTART_WAIT_MAX_MS)
        // The deadline above stays: a helper that answers late gets its save time only within it.
        val afterSave = Runnable {
            val wait = (helperSettledAt ?: SystemClock.elapsedRealtime()) + ADDON_SAVE_MS - SystemClock.elapsedRealtime()
            if (wait <= 0) {
                main.removeCallbacks(finish)
                finish.run()
            } else {
                Log.i(logTag, "Restart waits up to $wait ms for Gecko to save its add-ons")
                main.postDelayed(finish, wait)
            }
        }
        if (helperSettledAt != null) afterSave.run()
        else h.accept({ main.post(afterSave) }, { main.post(afterSave) })
    }

    private fun writeConfig(context: Context, s: EngineSettings): File {
        val p = geckoPrefs(s, guard?.prefs.orEmpty() + GeckoVariant.devicePrefs(context, logTag), extraPrefs, lowRam = isLowRam(context))

        val yaml = buildString {
            appendLine("# Generated by $generatedBy at startup; edits are overwritten.")
            appendLine("prefs:")
            for ((k, v) in p) {
                val value = when (v) {
                    is String -> "\"" + v.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
                    else -> v.toString()
                }
                appendLine("  $k: $value")
            }
        }
        val f = File(context.filesDir, "geckoview-config.yaml")
        f.writeText(yaml)
        val logged = yaml.lineSequence().filterNot { line ->
            line.startsWith("  ${SecureHosts.PREF}:") || (s.quiet && s.secureHosts.any { it in line })
        }
        Log.i(logTag, "Gecko config:\n${logged.joinToString("\n")}")
        return f
    }

    override fun open(activity: Activity, host: PageHost, background: Int): Page =
        GeckoPage(activity, host, background).also { it.start() }

    override val name: String get() = "GeckoView ${org.mozilla.geckoview.BuildConfig.MOZ_APP_VERSION}${GeckoVariant.LABEL}"

    override val lockedDown: Boolean get() = GeckoVariant.LOCKED_DOWN

    /**
     * GeckoView's manifest runs `GeckoChildProcessServices$tab0..39` in `:sandboxed_tab_<flags><n>` (the S1's
     * Android 10), or in `:tab<n>` (GeckoView 144 on Android 6 and 7, #198).
     */
    override fun isContentProcess(processName: String) =
        processName.substringAfter(':', "").let { it.startsWith("sandboxed_tab") || tabProcess.matches(it) }

    private val tabProcess = Regex("tab\\d+")

    private inner class GeckoPage(
        private val activity: Activity,
        private val host: PageHost,
        private val background: Int,
    ) : Page {
        private var surfaceColor: Int? = null
        private val main = Handler(Looper.getMainLooper())
        private val capture = WebCapture(main, ::hasHelper, ::stopCapture) {
            Log.e(logTag, "Couldn't confirm capture stopped after two attempts. Reloading the affected page.")
            reload()
        }
        override val view: GeckoView = TypingGeckoView(activity) { host.onTyped() }
            .also { it.capture = capture }
            .apply { if (host.clearsKeyboard) onKeyboardCovers { setPadding(0, 0, 0, it) } }
        private var session: GeckoSession? = null
        var browserId = ""
            private set
        override var canGoBack = false
            private set
        private val ports = mutableSetOf<Port>()

        /** The port of the Home Assistant page whose frontend says it's connected (content.js `dashboardConnection`). */
        private var connected: Port? = null
        override val homeAnswering: String? get() = connected?.takeIf { it in ports }?.url

        /** Runs once, when Gecko says that a page has loaded or failed: it has done by then what it was asked before. */
        private var onceLoaded: (() -> Unit)? = null

        /** The delegates outlive a session: what a closed one still says isn't about the page that's here now. */
        private fun here(from: GeckoSession) = from === session
        private val asks = PageAsks(host, ::here)

        private fun currentId(space: Space?) = WebContexts.current(activity.applicationContext, space?.name.orEmpty())

        override val canReuseDocument: Boolean
            get() = session != null && browserId == currentId(space(activity.applicationContext))

        fun start(owner: Space? = space(activity.applicationContext)) {
            browserId = currentId(owner)
            val s = GeckoSession(
                GeckoSessionSettings.Builder()
                    .usePrivateMode(false)
                    .useTrackingProtection(false)
                    .userAgentMode(GeckoSessionSettings.USER_AGENT_MODE_MOBILE)
                    .viewportMode(GeckoSessionSettings.VIEWPORT_MODE_MOBILE)
                    .allowJavascript(true)
                    .apply { if (browserId.isNotEmpty()) contextId(browserId) }
                    .build()
            )
            s.permissionDelegate = permissionDelegate
            s.mediaDelegate = object : GeckoSession.MediaDelegate {
                // A device can finish starting just after the cover's first revoke.
                override fun onRecordingStatusChanged(session: GeckoSession, devices: Array<out GeckoSession.MediaDelegate.RecordingDevice>) {
                    if (here(session) && !capture.allowed && devices.isNotEmpty()) capture.stop()
                }
            }
            s.contentDelegate = contentDelegate
            s.navigationDelegate = navigationDelegate
            s.progressDelegate = progressDelegate
            asks.watch(s)
            s.open(runtime(activity))
            if (owner != null && owner.gone.isNotEmpty()) runCatching {
                owner.gone.forEach(runtime(activity).storageController::clearDataForSessionContext)
                // It says nothing when that's done, and while it starts it only takes note. Once a page has loaded it got to it.
                onceLoaded = { owner.cleared(owner.gone) }
            }
            forgetUntrustedGrants(runtime(activity), host)
            val answer = helper(activity)
            // A session opened once the helper was up (after a content process crash) has it from its first page.
            val beforeHelper = helperSettledAt == null
            answer.accept({ h ->
                val ext = h?.extension
                if (ext != null) s.webExtensionController.setMessageDelegate(ext, messagesFor(s), extension.nativeApp)
                // The helper only started now: an app update brought a new version, a new install its first, or it had
                // to be started again (#1890). A page that began before it has no window.externalApp, and Home
                // Assistant's frontend gave up on signing in when it found none ("Unable to connect"). Load it again.
                if (beforeHelper && h != null) main.post {
                    if (!h.startedLate || closed || s !== session) return@post
                    pageBegan?.let {
                        Log.i(logTag, "Helper extension started late; loading the page again")
                        replacing = true
                        s.loadUri(it)
                    }
                }
            }, { e -> Log.e(logTag, "helper extension failed", e) })
            // A new session starts out active (shown). GeckoView makes it active when the view has a surface
            // (setSession, and each new surface) and inactive when the surface goes, but setSession without a
            // surface leaves it as it is. So a session opened while the app is in the background (the content
            // process was killed there and restart() runs) would stay "shown" until the app comes back: the page
            // keeps drawing for nobody, and Home Assistant never sees it hidden. Start it hidden; a surface shows it.
            s.setActive(false)
            view.setSession(s)
            view.coverUntilFirstPaint(background)
            surfaceColor?.let { s.compositorController.setClearColor(it) }
            session = s
            capture.cover(WebCapture.Cover.ACTIVITY, visibility.isHidden(activity))
            sessions += this
        }

        override fun restart() {
            if (closed) return
            release()
            start()
        }

        /** Keep the handle for the panel's next load. Close even pooled islands of the retired home. */
        fun release() {
            capture.newDocument()
            asks.over()
            sessions.remove(this)
            ports.clear()
            onceLoaded = null
            session?.let {
                view.releaseSession()
                it.close()
            }
            session = null
            shown = null // the new session is empty until it reports a location
            pageBegan = null
            replacing = false
            canGoBack = false // and has no history
        }

        override fun load(url: String) {
            if (closed) return
            // The sign-out edit can already be visible while the old session's release is still queued.
            val now = space(activity.applicationContext)
            if (session != null && browserId != currentId(now)) release()
            if (session == null) start(now)
            val g = guard ?: return ask(url)
            // The app's own load is a page like any other: off the dashboard's origin, it's refused (and noted). With
            // nothing on screen yet, the note has no page to show in, so the guard's words go over the page instead.
            if (!g.allows(PageGuard.Load.PAGE, url)) {
                if (blank(shown)) {
                    showStuck(g.refusedAppLoad(url))
                    refusalShown = true
                }
                return
            }
            val source = session
            g.whenReady({
                if (!closed && source === session) {
                    showStuck(null)
                    ask(url)
                }
            }, { if (!closed && source === session) showStuck(it) })
        }

        private fun ask(url: String) {
            // The page to load again for a late helper is the newest one asked for, begun or not.
            if (pageBegan != null) pageBegan = url
            session?.loadUri(url)
        }

        /** Where the page is (onLocationChange), for a guard's refusal of the app's own load. */
        private var shown: String? = null

        /** The last web page this session started (onPageStart), to load again if the helper starts after it (#1890). */
        private var pageBegan: String? = null

        /**
         * That load is on its way. Gecko says the one it takes the place of failed, which it didn't: the host would show
         * its error screen, and a hand-off would show the page, before the page that comes instead has even started.
         */
        private var replacing = false

        /** The words over the page are a refusal, which a page that then commits takes away (not a wait). */
        private var refusalShown = false

        private fun blank(url: String?) = url.isNullOrEmpty() || url == "about:blank"

        /** The guard's words for why nothing loads, over the page (GeckoView is a FrameLayout); null takes them away. */
        private var stuck: TextView? = null

        private fun showStuck(message: String?) {
            if (message == null) {
                stuck?.let { view.removeView(it) }
                stuck = null
                refusalShown = false
                return
            }
            val t = stuck ?: TextView(activity).apply {
                setTextColor(Color.WHITE)
                setBackgroundColor(Color.BLACK)
                gravity = Gravity.CENTER
                textSize = 20f
                setPadding(48, 48, 48, 48)
            }.also {
                view.addView(it, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
                stuck = it
            }
            t.text = message
            if (Looper.myLooper() == Looper.getMainLooper()) {
                if (!closed) host.onBlocked(message)
            } else {
                main.post { if (!closed) host.onBlocked(message) }
            }
        }
        override fun reload() { session?.reload() }
        override fun goBack() { if (canGoBack) session?.goBack() }

        override fun post(message: JSONObject) {
            if (message.optString("type") == "state") {
                val on = message.optJSONObject("state")?.opt("screenOn") as? Boolean
                if (on != null) capture.cover(WebCapture.Cover.PANEL, !on)
            }
            ports.toList().forEach { runCatching { it.post(message) } }
        }

        fun activityHidden(owner: Activity, hidden: Boolean) {
            if (owner === activity) capture.cover(WebCapture.Cover.ACTIVITY, hidden)
        }

        private fun hasHelper() = ports.any { it.topLevel }

        private fun stopCapture(request: Long): Int {
            // Back/forward cache can leave a frozen document's port last. The helper stops the current tab.
            val message = JSONObject().put("type", "stopCapture").put("request", request)
            return ports.toList().count { port ->
                port.topLevel && runCatching { port.post(message) }
                    .onFailure { Log.w(logTag, "Could not reach the page to end capture") }.isSuccess
            }
        }

        /** True once [close] ran: the page has no session, and nothing makes one again. */
        private var closed = false

        override fun setCovered(covered: Boolean) = capture.cover(WebCapture.Cover.SAVER, covered)

        override fun setActive(active: Boolean) {
            capture.cover(WebCapture.Cover.INACTIVE, !active)
            session?.setActive(active)
        }

        override fun setSurfaceColor(color: Int?) {
            if (closed || surfaceColor == color) return
            surfaceColor = color
            session?.compositorController?.setClearColor(color ?: background)
        }

        override fun close() {
            if (closed) return
            closed = true
            showStuck(null)
            release()
        }

        override fun capture(done: (android.graphics.Bitmap?) -> Unit) {
            // Engine.Page promises the main thread: post rather than trust which thread GeckoResult completes on.
            view.capturePixels().accept({ b -> main.post { done(b) } }, { e -> Log.w(logTag, "page capture failed", e); main.post { done(null) } })
        }

        private inner class Port(private val port: WebExtension.Port) : PagePort {
            override val storageContext = browserId
            override val url: String? get() = port.sender.url
            override val topLevel: Boolean get() = port.sender.isTopLevel
            override fun post(message: JSONObject) = port.postMessage(message)
        }

        private val permissionDelegate = object : PermissionDelegate {
            override fun onAndroidPermissionsRequest(
                session: GeckoSession,
                permissions: Array<out String>?,
                callback: PermissionDelegate.Callback
            ) {
                val requested = permissions.orEmpty().toList()
                if (!here(session)) return callback.reject()
                if (Manifest.permission.RECORD_AUDIO !in requested && Manifest.permission.CAMERA !in requested) {
                    host.onAndroidPermissions(requested) { ok -> if (ok && here(session)) callback.grant() else callback.reject() }
                    return
                }
                // Gecko asks its most recent window, which can be an inactive card. Only the later
                // MediaPermission names the requester. Until then any visible page may need a revoke.
                val candidates = sessions.map { it.capture }.filter { it.allowed }
                if (candidates.isEmpty()) return callback.reject()
                val prompt = WebCapture.Prompt()
                candidates.forEach { it.beginPrompt(prompt) }
                host.onAndroidPermissions(requested) { ok ->
                    var stillVisible = false
                    for (page in candidates) if (page.finishPrompt(prompt)) stillVisible = true
                    if (ok && stillVisible && here(session)) callback.grant() else callback.reject()
                }
            }

            // Gecko sends the top-level page as uri (the frame that asks, for storage access) and the frame that asks as
            // thirdPartyOrigin, and saves the answer for the top-level page. A refusal is PROMPT, not DENY: nothing is
            // granted, and a frame of another site doesn't leave a saved no on Home Assistant's own page (#847).
            override fun onContentPermissionRequest(
                session: GeckoSession,
                perm: ContentPermission
            ): GeckoResult<Int> {
                val frame = frameOf(perm)
                if (!trusted(perm.uri) || (frame != null && !host.trusts(frame))) {
                    Log.w(logTag, "Refusing content permission ${perm.permission} for ${forLog(frame ?: perm.uri)} on ${forLog(shown)}: not Home Assistant or a secure host")
                    return GeckoResult.fromValue(ContentPermission.VALUE_PROMPT)
                }
                Log.i(logTag, "Granting content permission ${perm.permission} for ${forLog(perm.uri)}")
                return GeckoResult.fromValue(ContentPermission.VALUE_ALLOW)
            }

            // uri is the document that asks (a frame's own, in a frame).
            override fun onMediaPermissionRequest(
                session: GeckoSession,
                uri: String,
                video: Array<out MediaSource>?,
                audio: Array<out MediaSource>?,
                callback: PermissionDelegate.MediaCallback
            ) {
                if (!here(session) || !capture.allowed) return callback.reject()
                if (!trusted(uri)) {
                    Log.w(logTag, "Refusing media for ${forLog(uri)} on ${forLog(shown)}: not Home Assistant or a secure host")
                    callback.reject()
                    return
                }
                // Without the built-in helper we have no way to revoke a grant on cover.
                if (!hasHelper()) return callback.reject()
                // Gecko caches Android grants per window and can continue after a refusal.
                // Check each device here, even when Gecko skipped the Android step.
                fun missing(permission: String) = activity.checkSelfPermission(permission) != PackageManager.PERMISSION_GRANTED
                if (!audio.isNullOrEmpty() && missing(Manifest.permission.RECORD_AUDIO)) return callback.reject()
                if (!video.isNullOrEmpty() && missing(Manifest.permission.CAMERA)) return callback.reject()
                val mic = audio?.firstOrNull { it.source == MediaSource.SOURCE_MICROPHONE } ?: audio?.firstOrNull()
                val cam = video?.firstOrNull { it.source == MediaSource.SOURCE_CAMERA } ?: video?.firstOrNull()
                Log.i(logTag, "Granting media for ${forLog(uri)}: audio=${mic?.name} video=${cam?.name}")
                capture.grant()
                callback.grant(cam, mic)
            }

            /**
             * Both the top-level page ([shown]) and the document that asks ([uri]) are ones the app trusts (#847): a
             * page off Home Assistant gets nothing, and neither does a frame of another site inside a dashboard.
             */
            private fun trusted(uri: String?): Boolean {
                val top = shown
                return top != null && uri != null && host.trusts(top) && host.trusts(uri)
            }
        }

        private val contentDelegate = object : GeckoSession.ContentDelegate {
            override fun onFirstContentfulPaint(session: GeckoSession) {
                if (here(session)) host.onFirstPaint()
            }
            override fun onFirstComposite(session: GeckoSession) {
                if (here(session)) host.onFirstComposite()
            }
            override fun onCrash(session: GeckoSession) { if (here(session)) host.onContentGone(killed = false) }
            override fun onKill(session: GeckoSession) { if (here(session)) host.onContentGone(killed = true) }
            override fun onFullScreen(session: GeckoSession, fullScreen: Boolean) = asks.fullScreen(session, fullScreen)

            // Gecko can't show it (a download): nothing saves it, and only a guard or a host that asked for it hears.
            override fun onExternalResponse(session: GeckoSession, response: WebResponse) {
                guard?.allows(PageGuard.Load.DOWNLOAD, response.uri)
                asks.download(session)
            }
        }

        private val navigationDelegate = object : GeckoSession.NavigationDelegate {
            override fun onCanGoBack(session: GeckoSession, canGoBack: Boolean) {
                if (here(session)) this@GeckoPage.canGoBack = canGoBack
            }

            // target=_blank / window.open: keep it in the single kiosk session.
            override fun onNewSession(session: GeckoSession, uri: String): GeckoResult<GeckoSession>? {
                if (!here(session)) return null
                if (guard?.allows(PageGuard.Load.WINDOW, uri) == false) return null
                if (host.opensWindow(uri) || !host.allowsLoad(uri)) return null
                session.loadUri(uri)
                return null
            }

            override fun onLocationChange(
                session: GeckoSession,
                url: String?,
                perms: MutableList<PermissionDelegate.ContentPermission>,
                hasUserGesture: Boolean,
            ) {
                if (!here(session)) return
                shown = url
                if (refusalShown && !blank(url)) {
                    showStuck(null)
                    refusalShown = false
                }
                host.onLocationChange(url)
            }

            override fun onLoadRequest(session: GeckoSession, request: GeckoSession.NavigationDelegate.LoadRequest): GeckoResult<AllowOrDeny>? {
                if (!here(session)) return GeckoResult.fromValue(AllowOrDeny.DENY)
                val current = request.target == GeckoSession.NavigationDelegate.TARGET_WINDOW_CURRENT
                if (guard?.allows(if (current) PageGuard.Load.PAGE else PageGuard.Load.WINDOW, request.uri) == false) {
                    return GeckoResult.fromValue(AllowOrDeny.DENY)
                }
                // The host's own policy, for this window and a new one (a new one opens in this session).
                if (!host.allowsLoad(request.uri)) return GeckoResult.fromValue(AllowOrDeny.DENY)
                if (!current) return null
                val target = host.redirect(request.uri) ?: return null
                // Like the activity's handler before: a redirect still queued when the activity is destroyed is dropped.
                main.post { if (!activity.isDestroyed && here(session)) session.loadUri(target) }
                return GeckoResult.fromValue(AllowOrDeny.DENY)
            }

            override fun onSubframeLoadRequest(session: GeckoSession, request: GeckoSession.NavigationDelegate.LoadRequest): GeckoResult<AllowOrDeny>? =
                if (guard?.allows(PageGuard.Load.FRAME, request.uri) == false) GeckoResult.fromValue(AllowOrDeny.DENY) else null
        }

        private val progressDelegate = object : GeckoSession.ProgressDelegate {
            override fun onPageStart(session: GeckoSession, url: String) {
                if (!here(session)) return
                replacing = false
                if (url.startsWith("http://") || url.startsWith("https://")) pageBegan = url
                host.onPageStart(url)
            }
            override fun onPageStop(session: GeckoSession, success: Boolean) {
                if (!here(session)) return
                onceLoaded?.let { onceLoaded = null; it() }
                if (success || !replacing) host.onPageStop(success)
            }
        }

        private fun messagesFor(source: GeckoSession) = object : WebExtension.MessageDelegate {
            override fun onConnect(port: WebExtension.Port) {
                if (closed || session !== source) return
                val p = Port(port)
                if (p.topLevel) capture.newDocument()
                ports += p
                port.setDelegate(object : WebExtension.PortDelegate {
                    override fun onDisconnect(port: WebExtension.Port) { ports -= p }
                    override fun onPortMessage(message: Any, port: WebExtension.Port) {
                        if (session !== source || p !in ports) return
                        if (message !is JSONObject) return
                        if (p.topLevel && message.optString("type") == "dashboardConnection") connected = p.takeIf { message.optBoolean("connected") }
                        if (p.topLevel && message.optString("type") == "captureStopped") {
                            capture.answered(message.optLong("request"), message.optBoolean("ok"))
                        } else host.onPortMessage(p, message)
                    }
                })
                host.onConnect(p)
            }
        }
    }

    private companion object {
        /** Gecko saves its add-on startup list 1.5 s after a change (JSONFile's delay), then writes it: with margin. */
        const val ADDON_SAVE_MS = 2_500L

        /** The longest a restart waits for Gecko, whatever it does (a helper that never answers). */
        const val RESTART_WAIT_MAX_MS = 5_000L

        /** Gecko takes milliseconds to take on an address: after this the app restarts instead. */
        const val READDRESS_MAX_MS = 2_000L

        /**
         * Sets [saved] grants that [host] doesn't trust back to asking: the page's, or the frame's of another site a
         * storage-access grant names. Gecko answers such a grant itself, without asking the delegate. Holds nothing of
         * the engine's.
         */
        fun forget(saved: List<ContentPermission>, storage: StorageController, host: PageHost, tag: String) {
            saved.filter { it.value == ContentPermission.VALUE_ALLOW }.forEach {
                val frame = frameOf(it)
                val untrusted = when {
                    !host.trusts(it.uri) -> it.uri
                    frame != null && !host.trusts(frame) -> frame
                    else -> return@forEach
                }
                Log.i(tag, "Forgetting content permission ${it.permission} for ${forLog(untrusted)}: not Home Assistant or a secure host")
                storage.setPermission(it, ContentPermission.VALUE_PROMPT)
            }
        }

        /**
         * The frame a content permission is for, when it isn't the page's own: Gecko's thirdPartyOrigin (a storage-access
         * request or grant), without the ^attributes an origin can carry. Null when there is none.
         */
        fun frameOf(perm: ContentPermission): String? =
            perm.thirdPartyOrigin?.substringBefore('^')?.takeIf { it.isNotBlank() }

        /** A device at or below 1.5 GiB total RAM runs GeckoView in single-process / in-process-GPU mode. */
        const val LOW_RAM_BYTES = 1_536L * 1024L * 1024L

        internal fun isLowRam(context: Context): Boolean {
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return false
            if (am.isLowRamDevice) return true
            val info = ActivityManager.MemoryInfo()
            am.getMemoryInfo(info)
            return info.totalMem in 1L..LOW_RAM_BYTES
        }

        /** A page in the log: its origin only, so a query or a path with a secret in it stays out (#847). */
        fun forLog(url: String?): String =
            url?.let { OAuth.origin(it) ?: (it.substringBefore(':', "").ifEmpty { "a page" } + ":") } ?: "no page"
    }
}

/**
 * The prefs Gecko starts with: the app's own for [s], then the page guard's ([guardPrefs], the legacy engine's), then
 * [extraPrefs] (a test's), each over the ones before it.
 */
internal fun geckoPrefs(
    s: EngineSettings,
    guardPrefs: Map<String, Any>?,
    extraPrefs: Map<String, Any>,
    lowRam: Boolean = false,
): Map<String, Any> {
    val p = linkedMapOf<String, Any>(
        // HA is usually plain http on the LAN. Treat its host as a secure context so
        // navigator.mediaDevices / getUserMedia / AudioWorklet are exposed.
        SecureHosts.PREF to SecureHosts.listOf(s),
        // Belt and braces for the same thing via the legacy insecure-media prefs.
        "media.devices.insecure.enabled" to true,
        "media.getusermedia.insecure.enabled" to true,
        // No media.navigator.permission.disabled: it hands getUserMedia the devices without asking the
        // PermissionDelegate, which grants them only to Home Assistant and the secure hosts (#847).
        // Kiosk: no prompts (the PermissionDelegate answers), autoplay allowed.
        "media.autoplay.default" to 0,
        "media.autoplay.blocking_policy" to 0,
        "media.autoplay.block-webaudio" to false,
        // Kiosk niceties.
        "browser.tabs.warnOnClose" to false,
        "dom.disable_beforeunload" to true,
        // The view ends above the keyboard (#4204), and the page is laid out in what's left. By default a page keeps its size and
        // only less of it is visible: a dialog at its bottom stays hidden.
        "dom.interactive_widget_default_resizes_visual" to false,
    )
    if (lowRam) {
        // One content process, none prelaunched, no Fission site isolation, and in-process GPU compositing
        // (matching engine-gecko-legacy Lockdown.kt). Prevents 1 GB Android 11 panels (e.g. Shelly Wall Display X1i)
        // from spawning 3+ sandboxed tab processes + GPU process (~750 MiB) and triggering lmkd OOM-kill loops.
        p["dom.ipc.processCount"] = 1
        p["dom.ipc.processPrelaunch.enabled"] = false
        p["fission.autostart"] = false
        p["layers.gpu-process.enabled"] = false
    }
    if (s.densityDpi > 0) p["layout.css.devPixelsPerPx"] = (s.densityDpi / 160f).toString()
    guardPrefs?.let(p::putAll)
    p.putAll(extraPrefs)
    return p
}
