/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.camera

import android.content.SharedPreferences
import dev.glassworks.frame.Capability
import dev.glassworks.i18n.Language
import dev.glassworks.pane.Pane
import dev.glassworks.pane.PaneDefinition
import dev.glassworks.pane.PaneSwitch
import dev.glassworks.pane.SettingsChange
import dev.glassworks.pane.SettingsItem
import dev.glassworks.pane.keyed
import dev.glassworks.pane.SettingsSection
import dev.glassworks.pane.SetupStep
import java.text.DateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

/**
 * The camera pane ([CameraPane]) for the whole process. It [requires] a camera: on a frame without one
 * (the S1) the app wraps it in [dev.glassworks.pane.CantRun]: not shown, with no page, on/off,
 * setup card or entity, as every pane that lacks its hardware (#23); the device shell builds the pane
 * only where it isn't. Its settings have no MainActivity
 * extras: any app can send those, and on a tablet another app could turn privacy off or open the
 * stream. The app sets them from adb through its own adb-only activity.
 *
 * Where it runs: a card on setup's Panes step, setup's Camera step ([CameraSetupStep]), and the page of
 * #117's approved design. [granted] reads Android's camera permission; [pickers] draws the two use
 * cards (without it, the page offers the use as a list). [touch]: the screen takes a tap (the frame's input).
 */
class CameraDefinition(
    private val file: SharedPreferences,
    private val granted: () -> Boolean = { false },
    private val pickers: CameraUsePickers? = null,
    /** A time of day as the page shows it. */
    private val time: (Long) -> String = { timeOfDay(it) },
    touch: () -> Boolean = { true },
) : PaneDefinition {
    override val id = CameraPane.ID
    override val requires = setOf(Capability.CAMERA)
    override val permissions = setOf(android.Manifest.permission.CAMERA)
    override val givesPresence = true
    val prefs = CameraPrefs(file)

    override val switch = PaneSwitch(
        file, CameraPrefs.KEY_ENABLED, default = false,
        title = { TITLE }, detail = { cameraText("camera.setup.detail") },
        objectId = "camera_pane", entityName = "Camera pane", icon = "mdi:cctv", inSetup = true, offNote = { OFF_NOTE },
    )

    private val step = CameraSetupStep(prefs, on = { switch.on }, turnOff = { switch.on = false }, granted = granted, touch = touch)

    /** CantRun drops it on a frame without a camera, as it drops the card. */
    override val setupSteps: List<SetupStep> get() = listOf(step)

    /**
     * The camera's page: how it is doing, what it may do, the readings, privacy, and the stream with its
     * sign-in and addresses. The core adds the pane's entities as Home Assistant shows them
     * ([SettingsSection.covers] is empty: the page shows none). Without a camera there is no page (CantRun).
     */
    override fun settings(): List<SettingsSection> = settings(null)

    override fun settings(running: Pane?): List<SettingsSection> {
        val pane = running as? CameraReadout
        // Once per page: the address asks the network, and the rows below read [read] every couple of seconds.
        val address = pane?.address()
        fun read() = (pane?.reading() ?: CameraReading(
            prefs.use, prefs.privacy, prefs.onvif && prefs.policy.stillsMayLeave, prefs.signIn != null, running = false,
            problem = null, detecting = false, near = null, nearSince = null, leaving = false, lastStill = null,
            streaming = false, watchers = emptyList(),
        )).copy(address = address)
        // The camera doesn't change: once per page, as the address.
        val fit = read().streamFit
        val use = pickers?.let { p -> usePickerItem(p) } ?: useChoice()
        val refusal = CameraPage.streamRefusal(prefs.privacy, prefs.use, fit)
        return listOf(
            SettingsSection(
                id, TITLE,
                listOf(
                    SettingsItem.Status(
                        text = { CameraPage.status(read()).first },
                        ok = { CameraPage.status(read()).second == CameraPage.Tone.OK },
                        problem = { CameraPage.status(read()).second == CameraPage.Tone.PROBLEM },
                    ),
                    use,
                    sensitivity(),
                    SettingsItem.Tiles(3) { CameraPage.tiles(read(), time) },
                    SettingsItem.Group(cameraText("camera.privacy.group"), listOf(
                        SettingsItem.Switch(PRIVACY_TITLE, CameraPage.PRIVACY_DETAIL, { prefs.privacy }) { on, done -> prefs.privacy = on; done(null) }.keyed("Camera privacy"),
                    )).keyed("Privacy"),
                    SettingsItem.Group(cameraText("camera.stream.group"), listOf(
                        // Its line follows privacy and the use: a different line draws the page again (the
                        // overlay's shape has it), so a card tapped above it updates the switch too.
                        SettingsItem.Switch(cameraText("camera.stream.enable"), CameraPage.streamDetail(prefs.privacy, prefs.use, fit), { prefs.onvif && prefs.policy.stillsMayLeave && fit is StreamFit.Size },
                            see = when (refusal) { CameraPage.NEEDS_CAMERA -> USE_COPY_KEY; CameraPage.PRIVACY_ON -> "Privacy/Camera privacy"; else -> null }) { on, done ->
                            // Refused under privacy, in Presence only and on a camera that can't stream, as from Home Assistant (the approved design).
                            val no = CameraPage.streamRefusal(prefs.privacy, prefs.use, fit)
                            if (on && no != null) done(no) else { prefs.onvif = on; done(null) }
                        }.keyed("Stream over ONVIF and RTSP"),
                        // The user name shows; the password is write-only on every surface (maintainer, 2026-11-15).
                        // Cleared, the stream closes until someone sets a new one.
                        SettingsItem.SignIn(
                            cameraText("camera.stream.signIn"), isSet = { prefs.signIn != null || prefs.signInUnreadable }, user = { prefs.signIn?.first ?: CameraPrefs.DEFAULT_USER },
                            shown = { CameraPage.signIn(prefs.signIn) },
                        ) { v, done ->
                            // An empty field keeps the stored password; if it was cleared since the sheet opened, there is none to keep.
                            val kept = prefs.signIn?.second
                            when {
                                // The stored one can't be read now (an outage): it can't be kept, so nothing is saved.
                                v?.second == null && v != null && kept == null ->
                                    done(if (prefs.signInUnreadable) CameraPrefs.NOT_SAVED else SettingsChange.TYPE_PASSWORD)
                                else -> done(runCatching { prefs.signIn = v?.let { (u, p) -> u to (p ?: kept!!) } }.exceptionOrNull()?.message)
                            }
                        }.keyed("Sign-in"),
                        SettingsItem.Info({ cameraText("camera.stream.address") }, { CameraPage.address(read().address) }),
                        SettingsItem.Info({ cameraText("camera.stream.title") }, { CameraPage.stream(read()) }),
                        SettingsItem.Info({ cameraText("camera.stream.device") }, { CameraPage.device(read()) }),
                        SettingsItem.Info({ cameraText("camera.stream.viewers") }, { CameraPage.watching(read()) }),
                    )).keyed("ONVIF stream"),
                ),
                source = pane,
                covers = emptySet(),
            ),
        )
    }

    /**
     * The use as two cards, Presence only and Presence + camera: the panel's own when it has no cards, and the
     * cards' twin everywhere else (the Manage page, on every frame: it changes what the panel's settings change).
     * Under privacy it is refused, as the panel's cards are dimmed then.
     */
    private fun useChoice() = SettingsItem.Choice(
        USE_TITLE, { prefs.use.name },
        { listOf(CameraUse.PRESENCE.name to CameraPrefs.presenceLabel, CameraUse.PRESENCE_AND_SNAPSHOTS.name to CameraPrefs.cameraLabel) },
        cards = { id -> if (id == CameraUse.PRESENCE.name) CameraPrefs.USE_PRESENCE_LINE else CameraPrefs.USE_CAMERA_LINE },
    ) { v, done ->
        val use = CameraUse.entries.firstOrNull { it.name == v } ?: return@Choice done(cameraText("camera.use.invalid"))
        if (prefs.privacy && use != prefs.use) return@Choice done(CameraPage.PRIVACY_ON)
        prefs.use = use
        done(null)
    }.keyed(USE_COPY_KEY)

    /** How little movement counts as someone there: Home Assistant's *Camera sensitivity*. Under privacy nothing is looked at. */
    private fun sensitivity() = SettingsItem.Slider(
        cameraText("camera.sensitivity"), { prefs.sensitivity.toFloat() }, CameraPrefs.SENSITIVITY.first.toFloat(), CameraPrefs.SENSITIVITY.last.toFloat(), 1f,
        { it.roundToInt().toString() }, detail = cameraText("camera.sensitivityDetail"), visible = { !prefs.privacy },
    ) { v, done -> prefs.sensitivity = v.roundToInt(); done(null) }.keyed("sensitivity")

    /** The two cards, as a native view: taps set the use at once, as Home Assistant's select does. */
    private fun usePickerItem(p: CameraUsePickers) = SettingsItem.Native(USE_KEY, USE_TITLE, twin = { listOf(useChoice()) }) { host ->
        val picker = p.create(host.context)
        picker.onPick = { u -> prefs.use = u; picker.bind(u, enabled = !prefs.privacy) }
        object : SettingsItem.NativeView {
            override val view = picker.view
            override fun refresh() = picker.bind(prefs.use, enabled = !prefs.privacy && granted())
        }
    }

    companion object {
        internal fun timeOfDay(ms: Long): String {
            // Keep the device's regional time format when it speaks the panel's language.
            val locale = Locale.getDefault().takeIf { it.language == Language.locale.language } ?: Language.locale
            return DateFormat.getTimeInstance(DateFormat.SHORT, locale).format(Date(ms))
        }

        val TITLE: String get() = cameraText("camera.title")
        const val USE_KEY = "camera-use"
        /** The use's row: its key on the Manage page, and its name in the Log. */
        // Manage used these English paths before catalogs. Keep the keys (and see links) stable.
        private const val USE_COPY_KEY = "Camera use"
        val USE_TITLE: String get() = cameraText("camera.use.title")
        val PRIVACY_TITLE: String get() = cameraText("camera.privacy.title")
        val OFF_NOTE: String get() = cameraText("camera.off")
    }
}
