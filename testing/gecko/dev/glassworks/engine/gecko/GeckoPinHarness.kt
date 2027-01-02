package dev.glassworks.engine.gecko

import android.app.Application
import android.content.Intent
import android.os.Looper
import android.util.Log
import android.view.ViewGroup
import org.json.JSONObject
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSession.PermissionDelegate.ContentPermission
import org.mozilla.geckoview.GeckoSession.PermissionDelegate.MediaSource
import org.robolectric.Robolectric
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.shadows.ShadowLog
import dev.glassworks.KioskPrefs
import dev.glassworks.MainActivity
import dev.glassworks.glassworks
import dev.glassworks.auth.HaAuth
import dev.glassworks.auth.HttpPoster
import dev.glassworks.auth.StoredAuth
import dev.glassworks.auth.UrlConnectionPoster
import dev.glassworks.dashboard.Dashboards
import dev.glassworks.manage.WhoIs
import dev.glassworks.provisioning.ImprovController
import dev.glassworks.ui.Uplight
import dev.glassworks.web.HaPageData
import java.net.URI
import java.time.Duration
import java.util.concurrent.ExecutorService
import java.util.concurrent.TimeUnit

/**
 * Runs the real MainActivity on GeckoShadows. Tests see only what the app asks of GeckoView (the
 * recorded events) and what the page and the user see (ports, the loading screen, logs). This file
 * is the only one the GeckoView-behind-Engine refactor may touch; the pins stay as they are.
 */
class GeckoPinHarness(
    startIntent: Intent? = null,
    prefs: (KioskPrefs) -> Unit = {},
    /** Sets up GeckoShadows (after their reset) before the activity starts. */
    shadows: () -> Unit = {},
) : AutoCloseable {
    val app: Application = RuntimeEnvironment.getApplication()
    /** The app's own activity class (its subclass at the name its manifest declares, #22). */
    private val main: Class<out MainActivity> get() = app.glassworks.components.mainActivity
    val controller: ActivityController<out MainActivity>

    /** The light is baked in place: on a thread of its own it now and then ended the test run, in Robolectric's native code. */
    private val bakeOn = Uplight.bakeOn

    /**
     * HaAuth is process-wide: another class in the same JVM can leave it bound to an earlier test's
     * KioskPrefs (e.g. Pocket mode with a homeId), with denial/backoff state, or with a request to an
     * RFC 5737 address hanging the single `ha-auth` thread for 10 s on networks that drop it silently.
     * Isolate HaAuth's prefs, worker thread, and non-loopback network calls for the duration of this harness.
     */
    private val savedHaAuth = HA_AUTH_FIELDS.associateWith { haAuthField(it).get(HaAuth) }

    private val space = HaPageData.space
    private val restart = ImprovController::class.java.getDeclaredField("settleUntil").apply { isAccessible = true }
    private val settleUntil = restart.getLong(ImprovController)
    private var closed = false

    init {
        var isolated = false
        try {
            Uplight.bakeOn = { it.run() }
            GeckoShadows.reset()
            shadows()
            Dashboards::class.java.getDeclaredField("latest").apply { isAccessible = true }.set(null, null)
            finishAuthWork()
            isolated = true
            isolateHaAuth(app)
            // Defer a restart instead of letting it exit the test JVM.
            restart.setLong(ImprovController, Long.MAX_VALUE)
            prefs(KioskPrefs(app))
            ShadowLog.clear()
            controller = (if (startIntent == null) Robolectric.buildActivity(main)
                else Robolectric.buildActivity(main, startIntent)).setup()
            idle()
        } catch (failure: Throwable) {
            try {
                if (isolated) finishAuthWork()
            } catch (cleanup: Throwable) {
                failure.addSuppressed(cleanup)
            } finally {
                restore()
            }
            throw failure
        }
    }

    val activity: MainActivity get() = controller.get()
    val events: List<String> get() = GeckoShadows.events.toList()
    val session: GeckoSession get() = GeckoShadows.sessions.last()
    val permission get() = session.permissionDelegate!!
    val content get() = session.contentDelegate!!
    val navigation get() = session.navigationDelegate!!
    val progress get() = session.progressDelegate!!

    /** Events recorded while [block] ran (and the main looper was idled after it). */
    fun eventsDuring(block: () -> Unit): List<String> {
        val before = GeckoShadows.events.size
        block()
        idle()
        return GeckoShadows.events.drop(before)
    }

    fun idle() = shadowOf(Looper.getMainLooper()).idle()
    fun advance(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    /** Delivers [i] as Android does: with its component set, to MainActivity when the test named none. */
    fun newIntent(i: Intent) {
        controller.newIntent(if (i.component == null) Intent(i).setClass(app, main) else i)
        idle()
    }

    /** The activity's root views, bottom to top. */
    fun rootChildren(): List<android.view.View> {
        val content = activity.findViewById<ViewGroup>(android.R.id.content)
        val root = content.getChildAt(0) as ViewGroup
        return (0 until root.childCount).map { root.getChildAt(it) }
    }

    val loading: dev.glassworks.setup.LoadingOverlay
        get() = rootChildren().filterIsInstance<dev.glassworks.setup.LoadingOverlay>().single()

    /** The top edge's loading bar, for a page change over a page already shown. */
    val loadingBar: dev.glassworks.setup.LoadingBar
        get() = rootChildren().filterIsInstance<dev.glassworks.setup.LoadingBar>().single()

    /** The old page's picture, held over the page through a page change. */
    val pageHold: dev.glassworks.setup.PageHold
        get() = rootChildren().filterIsInstance<dev.glassworks.setup.PageHold>().single()

    /** The loading screen's title and detail, once its cross-fade has run. */
    fun loadingTexts(): List<String> {
        advance(1_000)
        val out = mutableListOf<String>()
        fun walk(v: android.view.View) {
            if (v is android.widget.TextView) out += v.text.toString()
            if (v is ViewGroup) (0 until v.childCount).forEach { walk(v.getChildAt(it)) }
        }
        walk(loading)
        return out.filter { it.isNotEmpty() }
    }

    /**
     * Android lets an activity ask for one set of permissions at a time and cancels the rest. Clears
     * that flag, as answering the dialog on the panel does.
     */
    fun permissionDialogAnswered() {
        android.app.Activity::class.java.getDeclaredField("mHasCurrentPermissionsRequest").apply { isAccessible = true }.setBoolean(activity, false)
    }

    fun logs(tag: String): List<String> = ShadowLog.getLogsForTag(tag).map { it.msg }
    fun errors(tag: String): List<String> = ShadowLog.getLogsForTag(tag).filter { it.type == Log.ERROR }.map { it.msg }

    /** Signs the panel in to [base] with a cached access token, without any network. */
    fun signIn(base: String, accessToken: String = "test-access-token", expiresIn: Long = 1800) {
        // HaAuth keeps the first test's prefs, whose dashboard address would read as Home Assistant having moved (#467).
        HaAuth::class.java.getDeclaredField("prefs").apply { isAccessible = true }.set(HaAuth, KioskPrefs(app))
        haAuthPrefs()!!.auth = StoredAuth(base, "http://192.0.2.99/", "test-refresh-token")
        val cache = HaAuth::class.java.getDeclaredField("cache").apply { isAccessible = true }.get(HaAuth)
        cache.javaClass.getMethod("put", String::class.java, Long::class.javaPrimitiveType).invoke(cache, accessToken, expiresIn)
    }

    fun connect(url: String, topLevel: Boolean = true): GeckoShadows.FakePort {
        val port = GeckoShadows.FakePort(url, topLevel)
        GeckoShadows.messageDelegate!!.onConnect(port)
        idle()
        return port
    }

    /** Sends [message] on [port] as content.js does; waits up to 5 s for [replies] new posts. */
    fun send(port: GeckoShadows.FakePort, message: Any, replies: Int = 1): List<JSONObject> {
        val before = port.posted.size
        port.delegate!!.onPortMessage(message, port)
        val until = System.currentTimeMillis() + 5_000
        while (port.posted.size < before + replies && System.currentTimeMillis() < until) {
            idle()
            Thread.sleep(5)
        }
        idle()
        return port.posted.drop(before)
    }

    fun <T> value(r: GeckoResult<T>?): T? {
        if (r == null) return null
        var out: T? = null
        r.accept { out = it }
        idle()
        return out
    }

    fun loadRequest(uri: String, target: Int = GeckoSession.NavigationDelegate.TARGET_WINDOW_CURRENT): GeckoSession.NavigationDelegate.LoadRequest {
        val r = GeckoShadows.allocate(GeckoSession.NavigationDelegate.LoadRequest::class.java)
        GeckoShadows.setField(r, r.javaClass, "uri", uri)
        GeckoShadows.setField(r, r.javaClass, "target", target)
        return r
    }

    fun contentPermission(uri: String, permission: Int): ContentPermission {
        val p = GeckoShadows.allocate(ContentPermission::class.java)
        GeckoShadows.setField(p, ContentPermission::class.java, "uri", uri)
        GeckoShadows.setField(p, ContentPermission::class.java, "permission", permission)
        return p
    }

    fun mediaSource(source: Int, name: String): MediaSource {
        val m = GeckoShadows.allocate(MediaSource::class.java)
        GeckoShadows.setField(m, MediaSource::class.java, "source", source)
        GeckoShadows.setField(m, MediaSource::class.java, "name", name)
        return m
    }

    override fun close() {
        if (closed) return
        closed = true
        try {
            if (!activity.isDestroyed) controller.pause().stop().destroy()
        } finally {
            try {
                finishAuthWork()
                haAuthPrefs()?.let {
                    it.auth = null
                    HaAuth.signInStored("test over")
                }
            } finally {
                restore()
            }
        }
    }

    private fun restore() {
        savedHaAuth.forEach { (name, prev) -> haAuthField(name).set(HaAuth, prev) }
        HaPageData::class.java.getDeclaredField("space").apply { isAccessible = true }.set(HaPageData, space)
        restart.setLong(ImprovController, settleUntil)
        Uplight.bakeOn = bakeOn
        forgetRestart()
    }

    /** A restart it held back belongs to this process (PendingRestart): the next harness stands for a new one. */
    private fun forgetRestart() {
        val runtime = (app as dev.glassworks.GlassworksApp).glassworks
        val restarts = runtime.javaClass.getDeclaredField("restarts").apply { isAccessible = true }.get(runtime)
        for (kept in listOf("askedAt", "carriedOutAt", "said")) restarts.javaClass.getDeclaredField(kept).apply { isAccessible = true }.set(restarts, null)
    }

    companion object {
        private val HA_AUTH_FIELDS = listOf("http", "dashboardClient", "personClient", "homeFactsClient", "homeProofClient", "prefs", "app")
        private fun haAuthField(name: String) = HaAuth::class.java.getDeclaredField(name).apply { isAccessible = true }

        /** HaAuth's own prefs (process-wide, bound to the first context that initialised it). */
        fun haAuthPrefs(): KioskPrefs? = haAuthField("prefs").get(HaAuth) as KioskPrefs?

        /** Let queued callbacks finish with their own settings and clients. They also take homeLock. */
        internal fun finishAuthWork() {
            val field = haAuthField("exec")
            val previous = synchronized(haAuthField("homeLock").get(HaAuth)!!) {
                val worker = field.get(HaAuth) as ExecutorService
                val fresh = HaAuth::class.java.getDeclaredMethod("authThread").apply { isAccessible = true }
                field.set(HaAuth, fresh.invoke(HaAuth))
                worker.shutdown()
                worker
            }
            check(previous.awaitTermination(15, TimeUnit.SECONDS)) { "HaAuth worker still busy after 15 seconds" }
        }

        private fun isolateHaAuth(app: Application) {
            val real = UrlConnectionPoster()
            fun loopback(url: String) = runCatching { URI(url).host }.getOrNull().let { it == "127.0.0.1" || it == "localhost" }
            haAuthField("http").set(HaAuth, object : HttpPoster {
                override fun postForm(url: String, body: String) = if (loopback(url)) real.postForm(url, body) else -1 to ""
                override fun get(url: String, maxBytes: Int) = if (loopback(url)) real.get(url, maxBytes) else -1 to ""
            })
            for (name in listOf("dashboardClient", "homeFactsClient", "homeProofClient")) {
                haAuthField(name).set(HaAuth, { _: String, _: String -> null })
            }
            haAuthField("personClient").set(HaAuth, { _: String, _: String -> WhoIs.NoAnswer })
            haAuthField("prefs").set(HaAuth, KioskPrefs(app))
            HaAuth.init(app)
            HaAuth.signInStored("test start")
            // Only the reset needs a context. MainActivity must bind the real settings on startup.
            haAuthField("prefs").set(HaAuth, null)
            haAuthField("app").set(HaAuth, null)
            HaPageData::class.java.getDeclaredField("space").apply { isAccessible = true }.set(HaPageData, "")
        }
    }
}
