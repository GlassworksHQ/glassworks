/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.mcp

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkAddress
import android.net.LinkProperties
import android.net.Network
import dev.glassworks.shard.Setting
import dev.glassworks.shard.SettingEntity
import dev.glassworks.shard.Shard
import dev.glassworks.shard.ShardContext
import dev.glassworks.shard.ShardDiagnostics
import dev.glassworks.shard.ShardEvent
import dev.glassworks.shard.ShardStatus
import java.io.IOException
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface

/**
 * Official Glassworks MCP Server shard (#4813).
 *
 * Serves a local Streamable HTTP MCP endpoint (`/mcp`, default port `8100`) while enabled, forwarding all
 * authorization, scoping, policy checks, and redaction to Glassworks Core's loopback Manage API with `service = "mcp"`.
 * Stopping or disabling the shard immediately closes the listener and drops all active sessions.
 */
class McpShard internal constructor(
    private val bindAddress: InetAddress?,
    private val managePort: Int,
    private val bridgeFactory: (Int) -> ManageBridge,
    /** Calls back, on any thread, when the panel's network addresses may have changed, until what it returns is run. */
    private val watchAddresses: (Context, () -> Unit) -> () -> Unit = ::watchNetwork,
    private val lanAddress: () -> String? = ::lanIpv4,
) : Shard {

    /** No-argument constructor invoked by the Glassworks shard loader. */
    constructor() : this(
        bindAddress = null,
        managePort = ManageApiClient.DEFAULT_MANAGE_PORT,
        bridgeFactory = { port -> ManageApiClient(managePort = port) },
    )

    private lateinit var shard: ShardContext
    private val lifecycleLock = Any()
    private val lock = Any()
    /**
     * What the owner reads is put together and shown by one thread at a time: sessions change on the server's own. Taken
     * after [lifecycleLock], never before it, so a stop that waits for the server can't wait for this too.
     */
    private val uiLock = Any()
    private var unwatch: () -> Unit = {}
    @Volatile private var stopped = false
    private var server: McpHttpServer? = null
    private var protocol: McpProtocol? = null
    private var listeningPort: Int = -1
    private var lastError: String? = null
    @Volatile private var cachedHosts: Set<String> = emptySet()
    @Volatile private var cachedHostsAtMs: Long = 0L

    /** Actual bound TCP port while listening, or -1 when stopped/failed (used by tests). */
    internal val boundPort: Int
        get() = synchronized(lock) { server?.localPort ?: -1 }

    override fun start(context: ShardContext) = synchronized(lifecycleLock) {
        shard = context
        stopped = false
        cachedHosts = computeOwnHosts()
        cachedHostsAtMs = System.nanoTime() / 1_000_000L
        startListener()
        updateUi()
        unwatch = watchAddresses(context.appContext) {
            // The new address is one to answer at from now on, not only once the old list has aged.
            cachedHosts = emptySet()
            updateUi()
        }
    }

    override fun stop() = synchronized(lifecycleLock) {
        stopped = true
        unwatch()
        unwatch = {}
        stopListener()
        synchronized(uiLock) {
            if (::shard.isInitialized) {
                shard.status.clear()
                shard.diagnostics.clear()
            }
        }
    }

    override fun onEvent(event: ShardEvent) = synchronized(lifecycleLock) {
        if (stopped || !::shard.isInitialized) return
        when (event) {
            is ShardEvent.SettingChanged -> {
                if (event.key == KEY_PORT) {
                    startListener()
                    updateUi()
                }
            }
            is ShardEvent.ButtonPressed -> {
                if (event.key == KEY_DISCONNECT) {
                    // The line over the button says that nobody is connected, and the button goes: updateUi, by way of the protocol.
                    synchronized(lock) { protocol }?.clearSessions()
                }
            }
            is ShardEvent.LanguageChanged -> updateUi()
            else -> {}
        }
    }

    private fun configuredPort(): Int {
        val raw = runCatching { shard.prefs.getFloat(KEY_PORT, DEFAULT_PORT.toFloat()).toInt() }
            .getOrDefault(DEFAULT_PORT)
        return raw.coerceIn(MIN_PORT, MAX_PORT)
    }

    private fun startListener() {
        stopListener()
        if (stopped) return
        val port = configuredPort()
        if (port == managePort) {
            synchronized(lock) {
                listeningPort = -1
                lastError = "port_reserved"
            }
            return
        }
        val docs = McpToolDocs.load(shard.assets)
        val proto = McpProtocol(
            bridge = bridgeFactory(managePort),
            ownHosts = ::ownHosts,
            tools = McpTools(docs),
            managePort = managePort,
            onSessionsChanged = { updateUi() },
        )
        val http = McpHttpServer(port = port, handler = proto::handle, bindAddress = bindAddress)
        try {
            http.start()
            synchronized(lock) {
                protocol = proto
                server = http
                listeningPort = http.localPort
                lastError = null
            }
        } catch (_: IOException) {
            proto.clearSessions()
            http.stop()
            synchronized(lock) {
                protocol = null
                server = null
                listeningPort = -1
                lastError = "bind_failed"
            }
        }
    }

    private fun stopListener() {
        val (oldServer, oldProto) = synchronized(lock) {
            val pair = server to protocol
            server = null
            protocol = null
            listeningPort = -1
            pair
        }
        oldProto?.clearSessions()
        oldServer?.stop()
    }

    private fun updateUi() = synchronized(uiLock) {
        if (stopped || !::shard.isInitialized) return
        val words = shard.words
        val port = configuredPort()
        val (activePort, errorCode, proto) = synchronized(lock) {
            Triple(listeningPort, lastError, protocol)
        }
        val sessionCount = proto?.activeSessionCount ?: 0
        val requests = proto?.requestsTotal ?: 0L
        val authFailures = proto?.authFailures ?: 0L

        val items = ArrayList<Setting>()
        items += Setting.Number(
            key = KEY_PORT,
            title = words("mcp.port.title"),
            detail = words("mcp.port.detail"),
            min = MIN_PORT.toFloat(),
            max = MAX_PORT.toFloat(),
            step = 1f,
            unit = "",
            default = DEFAULT_PORT.toFloat(),
            entity = SettingEntity.NONE,
        )
        if (activePort > 0) {
            items += Setting.Note(words("mcp.endpoint", "url" to endpointUrl(activePort)))
            items += Setting.Note(words("mcp.sessions", "count" to sessionCount))
            if (sessionCount > 0) {
                items += Setting.Button(
                    key = KEY_DISCONNECT,
                    title = words("mcp.disconnect.title"),
                    detail = words("mcp.disconnect.detail"),
                    label = words("mcp.disconnect.label"),
                )
            }
        } else if (errorCode == "port_reserved") {
            items += Setting.Note(words("mcp.status.portReserved"))
        } else {
            items += Setting.Note(words("mcp.status.bindFailed", "port" to port))
        }
        items += Setting.Note(words("mcp.securityHint"))
        shard.settings.show(items)

        val statusState: ShardStatus.State
        val statusLine: String
        val diagSummary: String
        when {
            activePort > 0 -> {
                statusState = ShardStatus.State.OK
                statusLine = if (sessionCount > 0) {
                    words("mcp.status.listeningSessions", "port" to activePort, "count" to sessionCount)
                } else {
                    words("mcp.status.listening", "port" to activePort)
                }
                diagSummary = "listening"
            }
            errorCode == "port_reserved" -> {
                statusState = ShardStatus.State.PROBLEM
                statusLine = words("mcp.status.portReserved")
                diagSummary = "port_reserved"
            }
            else -> {
                statusState = ShardStatus.State.PROBLEM
                statusLine = words("mcp.status.bindFailed", "port" to port)
                diagSummary = "bind_failed"
            }
        }
        shard.status.show(statusLine, statusState)

        shard.diagnostics.publish(
            ShardDiagnostics.Snapshot(
                schemaVersion = 1,
                state = statusState,
                summary = diagSummary,
                fields = linkedMapOf(
                    "listening" to (activePort > 0).toString(),
                    "port" to (if (activePort > 0) activePort else port).toString(),
                    "active_sessions" to sessionCount.toString(),
                    "requests_total" to requests.toString(),
                    "auth_failures" to authFailures.toString(),
                    // Core offers its sign-in only when the shard sends clients there.
                    "sign_in" to "oauth",
                    "protocol_version" to McpProtocol.DEFAULT_PROTOCOL_VERSION,
                ),
            ),
        )
    }

    private fun endpointUrl(port: Int): String {
        val host = lanAddress() ?: (shard.device.name + ".local")
        return "http://" + host + ":" + port + McpProtocol.MCP_PATH
    }

    internal fun ownHosts(): Set<String> {
        val nowMs = System.nanoTime() / 1_000_000L
        val existing = cachedHosts
        if (existing.isNotEmpty() && nowMs - cachedHostsAtMs < OWN_HOSTS_TTL_MS) return existing
        val fresh = computeOwnHosts()
        cachedHosts = fresh
        cachedHostsAtMs = nowMs
        return fresh
    }

    private fun computeOwnHosts(): Set<String> {
        val out = HashSet<String>()
        out += "localhost"
        out += "127.0.0.1"
        out += "::1"
        val node = shard.device.name.lowercase().trim()
        if (node.isNotEmpty()) {
            out += node
            out += node + ".local"
        }
        lanAddress()?.let { out += it }
        runCatching {
            for (iface in NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()) {
                for (addr in iface.inetAddresses.toList()) {
                    addr.hostAddress?.substringBefore('%')?.lowercase()?.let { out += it }
                }
            }
        }
        return out
    }

    companion object {
        const val KEY_PORT = "port"
        const val KEY_DISCONNECT = "disconnect_all"
        const val DEFAULT_PORT = 8100
        const val MIN_PORT = 1024
        const val MAX_PORT = 65535
        private const val OWN_HOSTS_TTL_MS = 5_000L

        private fun lanIpv4(): String? = runCatching {
            for (iface in NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()) {
                if (!iface.isUp || iface.isLoopback) continue
                for (addr in iface.inetAddresses.toList()) {
                    if (addr is Inet4Address && !addr.isLoopbackAddress && !addr.isLinkLocalAddress) {
                        return@runCatching addr.hostAddress
                    }
                }
            }
            null
        }.getOrNull()

        /** [changed] runs when the default network gets or loses an address, so the one shown is the one that works. */
        private fun watchNetwork(context: Context, changed: () -> Unit): () -> Unit {
            val manager = context.getSystemService(ConnectivityManager::class.java) ?: return {}
            val callback = object : ConnectivityManager.NetworkCallback() {
                private var last: List<LinkAddress>? = null
                override fun onLinkPropertiesChanged(network: Network, properties: LinkProperties) = now(properties.linkAddresses)
                override fun onLost(network: Network) = now(emptyList())
                private fun now(addresses: List<LinkAddress>) {
                    if (addresses == last) return
                    last = addresses
                    changed()
                }
            }
            return try {
                manager.registerDefaultNetworkCallback(callback)
                ({ runCatching { manager.unregisterNetworkCallback(callback) } })
            } catch (_: RuntimeException) {
                // Too many callbacks in the app, or a vendor's own idea of a permission: the address is as it was at the start.
                ({})
            }
        }
    }
}
