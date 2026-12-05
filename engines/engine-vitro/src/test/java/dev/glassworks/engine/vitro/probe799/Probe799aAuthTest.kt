package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Color
import android.os.Looper
import dev.glassworks.engine.EngineSettings
import dev.glassworks.engine.Page
import dev.glassworks.engine.vitro.data.HaDashboardClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** PROBE (review of #799, not for commit): a rejected token plus one failed forced refresh. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class Probe799aAuthTest {
    @get:Rule val mainThread = MainThreadChecks()
    @get:Rule val noFrontendFetch = NoHaFrontendFetch()

    private val base = FakeHaServer.BASE
    private val settings = EngineSettings(secureHosts = listOf("192.0.2.10"), zoom = 1f, remoteDebugging = false, dashboard = "$base/wall-test/living")
    private lateinit var activity: Activity
    private val host = RecordingHost()
    private val fallback = RecordingEngine()
    private val server = FakeHaServer()
    private var page: Page? = null
    private var engine: VitroEngine? = null

    /** What the token provider hands out: the cached token, and what a forced refresh returns (null: it failed). */
    @Volatile private var cached: String? = FakeHaServer.TOKEN
    @Volatile private var refreshed: String? = FakeHaServer.TOKEN

    @Before fun setUp() { activity = Robolectric.buildActivity(Activity::class.java).setup().get() }

    @After fun tearDown() {
        runCatching { engine?.islandServer?.stop() }
        page?.let { p -> runCatching { val f = p.javaClass.getDeclaredField("client"); f.isAccessible = true; (f.get(p) as? HaDashboardClient)?.close() } }
        server.shutdown()
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()
    private fun awaitMain(message: String, cond: () -> Boolean) = awaitCondition(message, tick = { idle() }, cond = cond)

    @Test fun aNewSignInKeepsTheOldUsersSocket() {
        val e = VitroEngine(
            fallback = fallback, settings = { settings },
            tokenProvider = { force, done -> done(if (force) refreshed else cached) },
            socketFactory = server::connect,
            testDashboard = { null },
        ).also { engine = it }
        val p = e.open(activity, host, Color.BLACK).also { page = it; idle() }
        p.load("$base/wall-test/living")
        awaitMain("first ready") { host.messages("ready").isNotEmpty() }
        val connects = server.connectUrls.size
        // The panel is signed in again, as another Home Assistant user (Manage's sign-in, `replaces`): HaAuth.onSignedIn
        // stores the new refresh token, caches its access token and doesn't revoke the old one; MainActivity's auth
        // listener calls loadDashboard(), which is page.load(the same dashboard URL).
        server.acceptedTokens = setOf(FakeHaServer.TOKEN, "other-user-token")
        cached = "other-user-token"
        refreshed = "other-user-token"
        p.load("$base/wall-test/living")
        val until = System.currentTimeMillis() + 3_000
        while (System.currentTimeMillis() < until) { idle(); Thread.sleep(50) }
        val auths = server.commands("auth").map { it.optString("access_token") }
        println("PROBE799A signin: connects before=$connects after=${server.connectUrls.size}, auth tokens sent=$auths")
        assertEquals("no new connection after the sign-in change", connects, server.connectUrls.size)
        assertEquals("the socket stays authenticated with the old user's token", listOf(FakeHaServer.TOKEN), auths.distinct())
    }

    @Test fun aRejectedTokenWithOneFailedRefreshNeverReconnects() {
        val e = VitroEngine(
            fallback = fallback, settings = { settings },
            tokenProvider = { force, done -> done(if (force) refreshed else cached) },
            socketFactory = server::connect,
            testDashboard = { null },
        ).also { engine = it }
        val p = e.open(activity, host, Color.BLACK).also { page = it; idle() }
        p.load("$base/wall-test/living")
        awaitMain("first ready") { host.messages("ready").isNotEmpty() }

        // The cached token has expired at HA (e.g. after a clock correction), HA restarts, and the one forced refresh
        // fails on a transient error (HaAuth.accessToken: TokenResult.Error not revoked -> Access.Failed -> null).
        server.acceptedTokens = setOf("fresh-token")
        refreshed = null
        server.dropConnection()
        awaitMain("sign-in handoff") { host.locations.contains("$base/auth/authorize") }
        val connectsAtHandoff = server.connectUrls.size

        // The network is fine again a moment later: both the cache and a refresh now give a token HA accepts. The app is
        // still signed in (its refresh token was kept), so its setup screen doesn't show and nothing calls load().
        cached = "fresh-token"
        refreshed = "fresh-token"
        val until = System.currentTimeMillis() + 15_000
        while (System.currentTimeMillis() < until) { idle(); Thread.sleep(100) }

        val f = p.javaClass.getDeclaredField("client"); f.isAccessible = true
        println("PROBE799A auth: connects at handoff=$connectsAtHandoff, 15 s later=${server.connectUrls.size}, client=${f.get(p)}, " +
            "locations=${host.locations.toList()}, timeline=${server.describe()}")
        assertNull("the page has no client after the handoff", f.get(p))
        assertEquals("no reconnect in 15 s once the token works again", connectsAtHandoff, server.connectUrls.size)
    }
}
