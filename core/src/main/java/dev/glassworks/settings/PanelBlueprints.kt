/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.settings

import android.content.Context
import android.os.SystemClock
import android.util.Log
import dev.glassworks.pane.Blueprint
import dev.glassworks.pane.BlueprintAccess
import dev.glassworks.pane.BlueprintLinks
import dev.glassworks.pane.SettingsItem
import dev.glassworks.pane.blueprintCard
import dev.glassworks.Glassworks
import dev.glassworks.KioskPrefs
import dev.glassworks.auth.FrontendUrls
import dev.glassworks.auth.HaAuth
import dev.glassworks.auth.HaBlueprintClient
import dev.glassworks.auth.WsHaSocket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The panes' Blueprints cards (pane.json's `blueprints`, from the app's [Blueprint.ASSET]): the list, and
 * what the panel's own Home Assistant sign-in may do with them ([BlueprintAccess]). The check only reads
 * and runs on its own thread; [access] answers at once with the last answer and starts a new check when
 * that one is older than [FRESH_MS], so a page that is open picks up an import within seconds. An answer
 * is about one Home Assistant and one sign-in ([context]): when either changes, it is Checking again.
 * MainActivity and the Manage page each keep one.
 */
class PanelBlueprints(
    catalog: () -> List<Blueprint>,
    /** The git ref the links point at ([BlueprintLinks.ref]). */
    private val ref: String,
    /** The dashboard's Home Assistant, where the links go. */
    private val haBase: () -> String?,
    /** The check itself; blocks. Runs on this class's thread. */
    private val check: () -> BlueprintAccess,
    /** What an answer is about: the dashboard's Home Assistant and the panel's sign-in. */
    private val context: () -> Any? = haBase,
    private val clock: () -> Long = SystemClock::elapsedRealtime,
) {
    private class Answer(val context: Any?, val access: BlueprintAccess, val at: Long)

    private val byPane: Map<String, List<Blueprint>> by lazy {
        runCatching(catalog).onFailure { Log.w(TAG, "no blueprint list", it) }.getOrDefault(emptyList()).groupBy { it.pane }
    }

    @Volatile private var answer: Answer? = null
    private val checking = AtomicBoolean(false)
    private val exec = Executors.newSingleThreadExecutor { r -> Thread(r, "gw-blueprints").apply { isDaemon = true } }

    /**
     * The last answer for this [context]; a new check starts when it is older than [FRESH_MS], or there is
     * none for this context yet (Checking until it answers).
     */
    fun access(): BlueprintAccess {
        val now = context() to settingsText.language()
        val a = answer?.takeIf { it.context == now }
        if ((a == null || clock() - a.at > FRESH_MS) && !exec.isShutdown && checking.compareAndSet(false, true)) {
            runCatching {
                exec.execute {
                    val about = context() to settingsText.language()
                    val access = runCatching(check).getOrElse { BlueprintAccess.Off(HaBlueprintClient.UNREACHABLE) }
                    answer = Answer(about, access, clock())
                    checking.set(false)
                    // Home Assistant or the sign-in changed while it ran: check again for the new one.
                    if ((context() to settingsText.language()) != about) access()
                }
            }.onFailure { checking.set(false) }
        }
        return a?.access ?: BlueprintAccess.Checking
    }

    /** Stops the background check thread when its owning activity or page is destroyed. */
    fun close() {
        exec.shutdownNow()
    }

    /** [pane]'s Blueprints card, or null when it has none. [open] takes a link the panel opens in its dashboard. */
    fun item(pane: String, open: (String) -> Unit): SettingsItem.Blueprints? {
        val list = byPane[pane] ?: return null
        return SettingsItem.Blueprints(list, { surface -> blueprintCard(list, surface, access(), haBase(), ref) }, open)
    }

    companion object {
        private const val TAG = "Glassworks.Blueprints"
        const val FRESH_MS = 15_000L
        val NOT_SIGNED_IN: String get() = settingsText("settings.blueprints.signedOut")
        val OTHER_HA: String get() = settingsText("settings.blueprints.wrongServer")

        /** The panel's: its catalog asset, the app's version on its release line, the dashboard's address and [HaAuth]'s sign-in. */
        fun forPanel(context: Context, glassworks: Glassworks, prefs: KioskPrefs): PanelBlueprints {
            val app = context.applicationContext
            val client = HaBlueprintClient { url -> WsHaSocket.connect(url) }
            return PanelBlueprints(
                catalog = { app.assets.open(Blueprint.ASSET).use { Blueprint.parse(it.readBytes().toString(Charsets.UTF_8)) } },
                ref = BlueprintLinks.ref(glassworks.build, glassworks.releases::tag),
                haBase = { prefs.haBase },
                context = { prefs.haBase to (if (HaAuth.signedIn) HaAuth.signedInBase else null) },
                check = check@{
                    HaAuth.init(app)
                    if (!HaAuth.signedIn) return@check BlueprintAccess.Off(NOT_SIGNED_IN)
                    val base = HaAuth.signedInBase ?: return@check BlueprintAccess.Off(NOT_SIGNED_IN)
                    if (!FrontendUrls.sameOrigin(base, prefs.haBase)) return@check BlueprintAccess.Off(OTHER_HA)
                    // The token comes on the auth thread; the check runs here, so it never holds that thread up.
                    val done = CountDownLatch(1)
                    var access: HaAuth.Access? = null
                    HaAuth.accessToken(force = false) { a -> access = a; done.countDown() }
                    done.await(15, TimeUnit.SECONDS)
                    when (val a = access) {
                        is HaAuth.Access.Ok -> client.check(base, a.accessToken)
                        is HaAuth.Access.Failed -> BlueprintAccess.Off(if (a.signedOut) NOT_SIGNED_IN else HaBlueprintClient.UNREACHABLE)
                        null -> BlueprintAccess.Off(HaBlueprintClient.UNREACHABLE)
                    }
                },
            )
        }
    }
}
