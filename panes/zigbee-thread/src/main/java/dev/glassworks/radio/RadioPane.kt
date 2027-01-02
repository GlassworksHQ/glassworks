/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.radio

import dev.glassworks.frame.AgentCapability
import dev.glassworks.frame.FrameAgent
import android.util.Log
import dev.glassworks.pane.Pane
import dev.glassworks.pane.PaneContext
import dev.glassworks.pane.PanelEvent
import dev.glassworks.esphome.ApiEntity
import dev.glassworks.esphome.ButtonEntity
import dev.glassworks.esphome.EntityCategory
import dev.glassworks.esphome.SelectEntity
import dev.glassworks.esphome.TextEntity
import dev.glassworks.esphome.TextSensorEntity
import dev.glassworks.auth.HaAuth
import dev.glassworks.auth.ThreadFetch
import dev.glassworks.auth.ThreadJoin

/**
 * The S1's Zigbee/Thread radio as a pane (frames/aqara-s1-plus/docs/radio.md): the [RadioController], its Home Assistant
 * entities, and the Thread join from Home Assistant. While it runs, the setup screen, the setup
 * channel and the settings menu reach the controller through [running] ([RadioDefinition.pane]).
 */
class RadioPane(
    private val ctx: PaneContext,
    private val running: RunningRadio,
    /** The panel's LAN address, for the ZHA serial path in the status text. */
    panelIp: () -> String?,
    /** The frame's agent: the radio's capabilities and requests go through it. */
    agent: FrameAgent,
    /**
     * Modes offered on this frame now (default: every mode, as on the S1). Read on every use: the entities follow it,
     * so a frame agent that starts after the app adds its roles without a restart (#2819).
     */
    private val supportedModes: () -> Set<RadioMode> = { RadioMode.entries.toSet() },
    internal val radio: RadioController = newController(ctx, panelIp, agent, supportedModes),
) : Pane {
    override val id = "radio"

    private val threadJoinListener: (ThreadJoin.State) -> Unit = { ctx.publishStates() }

    private val hasFirmware = AgentCapability.RADIO_FIRMWARE in agent.declared
    private val hasFirewall = AgentCapability.RADIO_FIREWALL in agent.declared

    /** The entities for the modes offered when they were last built ([entities]). */
    @Volatile private var built: Pair<Set<RadioMode>, List<ApiEntity>>? = null

    override fun entities(): List<ApiEntity> {
        val modes = supportedModes()
        built?.let { (forModes, list) -> if (forModes == modes) return list }
        return build(modes).also { built = modes to it }
    }

    private fun build(offered: Set<RadioMode>): List<ApiEntity> = buildList {
        val hasThread = RadioMode.THREAD in offered || RadioMode.THREAD_ROUTER in offered
        val hasRouter = RadioMode.ZIGBEE_ROUTER in offered
        add(SelectEntity(
            "radio_mode", "Radio mode", "mdi:zigbee", disabledByDefault = true,
            options = RadioMode.entries.filter { it in offered }.map { it.label },
            get = { radio.mode.label }, set = { radio.request(it) },
        ).apply { authOnly = true }) // like every control that changes the radio: Home Assistant with the key only (#847)
        add(TextSensorEntity(
            "radio_status", "Radio status", "mdi:radio-tower", EntityCategory.DIAGNOSTIC,
            get = { radio.statusText() },
        ))
        // Who may reach the radio's network services (EZSP :6638, OTBR REST :8081); empty = Home Assistant only.
        if (hasFirewall) {
            add(TextEntity(
                "radio_allowed_clients", "Radio allowed clients", "mdi:shield-lock-outline", disabledByDefault = true, maxLength = RadioAllow.MAX_LEN,
                get = { radio.allowedClients() },
                set = { v ->
                    radio.setAllowedClients(v)?.let { Log.w(RadioController.TAG, "Radio allowed clients: $it") }
                    ctx.publishStates()
                },
            ).apply { authOnly = true })
        }
        // Zigbee stack behind the coordinator mode (helper v4): Aqara's (EZSP 12) or Silicon Labs' (EZSP 18,
        // for Zigbee2MQTT; the panel downloads it from Silicon Labs). frames/aqara-s1-plus/docs/radio.md "Zigbee stack".
        if (hasFirmware) {
            add(SelectEntity(
                "zigbee_stack", "Zigbee stack", "mdi:layers-outline", disabledByDefault = true, options = ZigbeeStack.LABELS,
                get = { radio.zigbeeStack.label }, set = { radio.setZigbeeStack(it) },
            ).apply { authOnly = true })
        }
        // Who uses the coordinator's EZSP port now (#217): "Home Assistant · 192.0.2.20 · since 14:32", or "Nobody".
        if (RadioMode.ZIGBEE_TCP in offered) {
            add(TextSensorEntity("radio_connected", "Radio connected client", "mdi:lan-connect", EntityCategory.DIAGNOSTIC, disabledByDefault = true, get = { radio.connectedText() }))
        }
        add(TextSensorEntity("radio_helper", "Radio helper", "mdi:shield-check-outline", EntityCategory.DIAGNOSTIC, disabledByDefault = true, get = { radio.helperStatusText() }))
        // Radio firmware (helper v4): never automatic. Pick an image (armed for 2 minutes), then press Flash.
        if (hasFirmware) {
            add(TextSensorEntity("radio_firmware", "Radio firmware", "mdi:chip", EntityCategory.DIAGNOSTIC, disabledByDefault = true, get = { radio.firmwareText() }))
            add(SelectEntity(
                "radio_firmware_image", "Radio firmware image", "mdi:chip", disabledByDefault = true, options = RadioFirmware.OPTIONS,
                get = { radio.firmwareSelected() }, set = { radio.firmwareSelect(it) },
            ).apply { authOnly = true })
            add(ButtonEntity("radio_firmware_flash", "Flash radio firmware", "mdi:flash-alert", EntityCategory.CONFIG, disabledByDefault = true, press = { radio.firmwareFlash() })
                .apply { authOnly = true })
        }
        // Zigbee router: join/leave the network that has permit-join open (frames/aqara-s1-plus/docs/radio.md "Zigbee router").
        if (hasRouter) {
            add(ButtonEntity("zigbee_router_join", "Join Zigbee network", "mdi:zigbee", EntityCategory.CONFIG, disabledByDefault = true, press = { radio.routerJoin() })
                .apply { authOnly = true })
            add(ButtonEntity("zigbee_router_leave", "Leave Zigbee network", "mdi:link-variant-off", EntityCategory.CONFIG, disabledByDefault = true, press = { radio.routerLeave() })
                .apply { authOnly = true })
        }
        // Thread entities: only on frames that offer Thread roles.
        if (hasThread) {
            // Forget the Thread network (helper v4, any mode): deletes the dataset (network key) and router settings.
            add(ButtonEntity("thread_leave", "Leave Thread network", "mdi:link-variant-off", EntityCategory.CONFIG, disabledByDefault = true, press = { radio.threadLeave() })
                .apply { authOnly = true })
            // Join HA's preferred Thread network without copying the dataset (auth/ThreadJoin): the panel's
            // own sign-in if it's an administrator, else the panel shows a QR code for a one-off admin sign-in.
            add(ButtonEntity("thread_join_ha", "Join Home Assistant's Thread network", "mdi:qrcode-scan", EntityCategory.CONFIG,
                disabledByDefault = true, press = { running.joinWanted = null; HaAuth.threadJoin.start() })
                .apply { authOnly = true })
            add(TextSensorEntity(
                "thread_join", "Thread join", "mdi:transit-connection-variant", EntityCategory.DIAGNOSTIC,
                disabledByDefault = true, get = { ThreadJoin.describe(HaAuth.threadJoin.state) },
            ))
            // Thread router: write-only. The dataset is a secret (it holds the network key): the state is
            // always empty, it goes to the root helper and is never logged or echoed back.
            add(TextEntity(
                // Pattern: hex plus the invisible characters a copy carries (spaces, line breaks, no-break and
                // zero-width spaces), which setThreadDataset drops. 255 is Home Assistant's cap for any text
                // entity (MAX_LENGTH_STATE_STATE); longer datasets go in through the panel's settings menu.
                "thread_dataset", "Thread dataset", "mdi:key-chain", disabledByDefault = true, maxLength = 255, pattern = ThreadDataset.PATTERN, mode = 1,
                get = { "" },
                set = { v ->
                    if (v.isNotEmpty()) radio.setThreadDataset(v)?.let { Log.w(RadioController.TAG, it) }
                    ctx.publishStates()
                },
            ).apply { authOnly = true })
        }
    }

    private val deliverToRadio: (ThreadFetch.Ok) -> String? = { r -> if (running.joinWanted?.invoke() == false) ThreadJoin.NOT_WANTED else radio.joinThreadNetwork(r.tlv) }

    /**
     * Whether this pane took the process-wide Thread join ([start]). Taken whatever the modes are now: a frame may
     * offer its Thread roles only once its agent starts (#2819), and a join for a radio that isn't a Thread router
     * is refused by the controller.
     */
    @Volatile private var joinTaken = false

    override fun start() {
        running.controller = radio
        joinTaken = true
        HaAuth.threadJoin.deliver = deliverToRadio
        HaAuth.threadJoin.addListener(threadJoinListener)
        radio.start()
    }

    override fun stop() {
        if (joinTaken) {
            joinTaken = false
            HaAuth.threadJoin.removeListener(threadJoinListener)
            // Both are process-wide: clear them only while they are still this pane's.
            if (HaAuth.threadJoin.deliver === deliverToRadio) HaAuth.threadJoin.deliver = null
        }
        if (running.controller === radio) running.controller = null
        radio.stop()
    }

    override fun onEvent(event: PanelEvent) {
        // Only Home Assistant may reach the radio's TCP services; only an authenticated one may say where it is.
        if (event is PanelEvent.HomeAssistantSubscribed && event.authenticated) radio.homeAssistantConnected(event.address, event.holds)
        // Forgotten with the Home Assistant that had the panel: that one may not reach them any more.
        if (event is PanelEvent.HomeLeft) radio.allowAgain()
    }

    private companion object {
        fun newController(ctx: PaneContext, panelIp: () -> String?, agent: FrameAgent, supportedModes: () -> Set<RadioMode>): RadioController {
            val app = ctx.context
            val prefs = RadioPrefs(ctx.prefs("radio"))
            // The app-hosted Zigbee router (the S1's, without a mode command file). A frame whose agent runs the router
            // (a mode command file) never needs it, so reading the modes once here is enough.
            val hasRouter = RadioMode.ZIGBEE_ROUTER in supportedModes()
            val hasFirmware = AgentCapability.RADIO_FIRMWARE in agent.declared
            return RadioController(
                agent = agent,
                load = { prefs.mode },
                store = { prefs.mode = it },
                onChange = ctx.publishStates,
                panelIp = panelIp,
                filesDir = app.filesDir,
                routerHostFactory = if (!hasRouter || agent.radio?.modeCommandFile != null) null else { onStatus ->
                    ZigbeeRouterHost(log = { Log.i(RadioController.TAG, it) }, onStatus = { onStatus() })
                },
                allow = prefs,
                stackStore = prefs,
                bundle = if (!hasFirmware) null else agent.bundle?.let { RadioBundle(it, AssetBundleSource(app.assets), app.filesDir, log = { Log.i(RadioController.TAG, it) }) },
                zigbeedFetcher = if (!hasFirmware) null else { dest, progress ->
                    SisdkZigbeed.fetch(dest, app.cacheDir, "glassworks-aqara-s1-plus/${ctx.build.versionName} (+https://github.com/GlassworksHQ/glassworks)", progress)
                },
                supportedModes = supportedModes,
                // The modes changed (the frame agent started, #2819): Home Assistant gets the new entities.
                modesChanged = ctx.entitiesChanged,
            )
        }
    }
}
