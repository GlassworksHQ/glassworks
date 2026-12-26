/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.setup

import android.content.Context
import android.view.View
import android.widget.LinearLayout
import dev.glassworks.i18n.Catalog
import dev.glassworks.pane.SetupCard
import dev.glassworks.pane.SetupHost
import dev.glassworks.pane.SetupOp
import dev.glassworks.pane.SetupScreen
import dev.glassworks.pane.SetupStep
import dev.glassworks.ui.ChoiceTile
import dev.glassworks.ui.LineIcon
import dev.glassworks.update.SilentUpdatesStep
import org.json.JSONObject

private val T = Catalog("onboarding")

/**
 * Setup's This device step (#403, the maintainer's reading A, 2026-11-18): after a download from the tablet's own
 * browser, the two things a Kiln install grants that the app asks for here instead. The home screen (Android's home
 * role or its home settings) and the device admin that lets it turn the screen off (Android's "Activate device admin
 * app?" dialog). Each has a row, and a tap asks Android for it. After a Kiln install both are on and the step never
 * shows. Never required: Continue answers it whatever is allowed, and [answered] keeps that across restarts. The same
 * facts stay on the Device page.
 *
 * [grants] is asked on every 2 s tick and several times per draw: keep it cheap. [askHome] and [askAdmin] open
 * Android's page or dialog from the setup screen's activity, and return false when Android had nothing to open.
 */
class ThisDeviceStep(
    private val grants: () -> Grants?,
    private val answered: () -> Boolean,
    private val markAnswered: () -> Unit,
    private val askHome: (Context) -> Boolean,
    private val askAdmin: (Context) -> Boolean,
    /** Silent updates, where one switch of Android's allows them: a row here instead of a step of its own. */
    private val silent: SilentUpdatesStep? = null,
) : SetupStep {
    override val id = ID
    override val title: String get() = TITLE
    override val reason = "the home screen or turning the screen off isn't allowed yet"

    /** What this device lets the app do, read from the device, not from where the APK came from. */
    data class Grants(
        /** The app is the home screen: it holds the home role (Android 10+), or answers the HOME intent (older). */
        val home: Boolean,
        /** The app is an active device admin, so it can turn the screen off (`lockNow`). */
        val admin: Boolean,
    ) {
        val missing: Boolean get() = !home || !admin
    }

    /** The card was drawn (not in a preview): it stays until answered, so the person sees each row turn on. */
    @Volatile private var shown = false

    override fun done(): Boolean = answered() || (!shown && grants()?.missing != true)

    override fun channelState(): JSONObject? = grants()?.let { g ->
        JSONObject().put("home", g.home).put("admin", g.admin).put("answered", answered())
    }

    /** For the setup channel and the LAN page: answers the step, as "Not now" does. */
    override val ops = mapOf("answer" to SetupOp { markAnswered(); null })

    override fun screen(context: Context, host: SetupHost): SetupScreen = Screen(context, host)

    private inner class Screen(private val context: Context, private val host: SetupHost) : SetupScreen {
        private val home = tile(LineIcon.HOME) { if (grants()?.home != true) noHome = !askHome(context) }
        private val admin = tile(LineIcon.MOON) { if (grants()?.admin != true) noAdmin = !askAdmin(context) }
        private val updates = tile(LineIcon.DOWNLOAD) { if (silent?.row() == false) noUpdates = !silent.openSettings(context) }
        private val rows = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            listOf(home, admin, updates).forEachIndexed { i, t ->
                addView(t, LinearLayout.LayoutParams(-1, -2).apply { if (i > 0) topMargin = (TILE_GAP_DP * resources.displayMetrics.density).toInt() })
            }
        }
        private var last: Grants? = null
        private var lastSilent: Boolean? = null
        /** Android had no page or dialog to open for that row. */
        private var noHome = false
        private var noAdmin = false
        private var noUpdates = false

        /** One thing to allow. A tap asks Android for it; allowed already, it does nothing. */
        private fun tile(icon: LineIcon, ask: () -> Unit) = ChoiceTile(context, icon, wide = true, ChoiceTile.Role.BUTTON).apply {
            onTap = { if (!host.preview) ask(); host.redraw() }
        }

        private fun ChoiceTile.shows(name: String, allowed: Boolean, line: String) {
            say(name, line, word = if (allowed) T("onboarding.device.done") else T("onboarding.device.allow"))
            on = allowed
        }

        override fun bind(card: SetupCard, entered: Boolean) {
            val g = grants()
            // Only a live card with something missing latches: one gone back to once done stays done (#524).
            if (!host.preview && g?.missing == true) shown = true
            last = g
            lastSilent = silent?.row()
            card.title(TITLE_TEXT)
            card.body(null)
            val atHome = g?.home == true
            val off = g?.admin == true
            home.shows(HOME, atHome, when { atHome -> HOME_ON; noHome -> NO_HOME; else -> HOME_OFF })
            admin.shows(SCREEN, off, when { off -> SCREEN_ON; noAdmin -> NO_ADMIN; else -> SCREEN_OFF })
            updates.visibility = if (lastSilent == null) View.GONE else View.VISIBLE
            updates.shows(UPDATES, lastSilent == true, if (noUpdates && lastSilent == false) SilentUpdatesStep.NO_SETTINGS else UPDATES_LINE)
            card.content(rows)
            card.more(T("onboarding.device.more"), listOfNotNull(
                HOME to T("onboarding.device.more.home"), SCREEN to T("onboarding.device.more.screen"), (UPDATES to T("onboarding.device.more.updates")).takeIf { lastSilent != null },
            ))
            // None of it is required: Continue answers the step whatever is allowed by then.
            card.primary(T("onboarding.continue")) {
                if (!host.preview) { markAnswered(); if (silent?.row() != null) silent.settle() }
                host.next()
            }
        }

        /** Back from Android's page or dialog: draw the card again when the answer changed. */
        override fun tick(current: Boolean) {
            if (current && (grants() != last || silent?.row() != lastSilent)) host.redraw()
        }
    }

    companion object {
        const val ID = "this_device"
        val TITLE: String get() = T("onboarding.device.step")
        val TITLE_TEXT: String get() = T("onboarding.device.title")
        val HOME: String get() = T("onboarding.device.home")
        val HOME_ON: String get() = T("onboarding.device.home.on")
        val HOME_OFF: String get() = T("onboarding.device.home.off")
        val NO_HOME: String get() = T("onboarding.device.home.no_settings")
        val SCREEN: String get() = T("onboarding.device.screen")
        val SCREEN_ON: String get() = T("onboarding.device.screen.on")
        val SCREEN_OFF: String get() = T("onboarding.device.screen.off")
        val NO_ADMIN: String get() = T("onboarding.device.screen.no_settings")
        val UPDATES: String get() = T("onboarding.device.updates")
        val UPDATES_LINE: String get() = T("onboarding.device.updates.line")
        /** What Android's "Activate device admin app?" dialog says Glassworks wants it for (`EXTRA_ADD_EXPLANATION`). */
        val ADMIN_EXPLANATION: String get() = T("onboarding.device.admin_explanation")
        const val TILE_GAP_DP = 10f
    }
}
