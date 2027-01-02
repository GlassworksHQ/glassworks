package dev.glassworks.esphome.android

import dev.glassworks.esphome.*
import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import java.util.Timer
import kotlin.concurrent.schedule

/**
 * Advertises `<name>._esphomelib._tcp` with Android [NsdManager], with the TXT records ESPHome
 * publishes (esphome `mdns/mdns_component.cpp`): `friendly_name`, `version`, `mac` (12 lowercase
 * hex digits), `project_name` and `project_version` ([DeviceIdentity.hasProject]), `board`, `network`, and
 * the encryption records of esphome 2026.10.2
 * `mdns_component.cpp`: `api_encryption` = `Noise_NNpsk0_25519_ChaChaPoly_SHA256` when a key is in
 * use; otherwise `api_encryption_supported` = the same value plus `api_provisioning` = `zero-psk`.
 * Home Assistant's ESPHome integration listens for `_esphomelib._tcp.local.`, requires the `mac`
 * record and only treats `api_encryption` as "key required" (config_flow.py `async_step_zeroconf`).
 *
 * The SRV target is the Android hostname, not `<name>.local`; HA replaces the discovered name with
 * `DeviceInfoResponse.name` once it connects.
 *
 * Re-advertise ([stop] then [start]) when the encryption state changes, e.g. from
 * [ApiServer.onKeyActivated], so HA sees that a key is now required.
 *
 * Call it from one thread, or synchronize: it keeps one registration and isn't thread-safe.
 *
 * @param context Any context; the application context is kept.
 * @param board The `board` TXT record (ESPHome puts its board id there), or null to leave it out.
 */
public class EspHomeMdns(context: Context, private val board: String? = null) {
    private val app = context.applicationContext ?: context
    /** For the tries after a failed one. Made with the first. */
    private val timer by lazy { Timer("esphome-mdns", true) }

    /**
     * Made on the first [start], on its thread: NsdManager's constructor waits for its channel to Android's NsdService
     * to connect (a quarter of a second on a slow device), so making this object costs the thread that makes it nothing.
     */
    private val nsd: NsdManager? by lazy { app.getSystemService(Context.NSD_SERVICE) as? NsdManager }

    private val controller = MdnsRegistrationController(
        register = { identity, port, encrypted, provisionable, onRegistered, onFailed ->
            val manager = nsd ?: run {
                EspHomeLog.w("mDNS: this device has no NsdManager")
                return@MdnsRegistrationController null
            }
            val info = NsdServiceInfo().apply {
                serviceName = identity.name
                serviceType = "_esphomelib._tcp"
                setPort(port)
                txtRecords(identity, board, encrypted, provisionable).forEach { (key, value) -> setAttribute(key, value) }
            }
            val l = object : NsdManager.RegistrationListener {
                override fun onServiceRegistered(info: NsdServiceInfo) {
                    EspHomeLog.i("mDNS: registered ${info.serviceName}._esphomelib._tcp port $port")
                    onRegistered()
                }

                override fun onRegistrationFailed(info: NsdServiceInfo, errorCode: Int) {
                    EspHomeLog.w("mDNS: registration failed ($errorCode)")
                    onFailed(errorCode)
                }

                override fun onServiceUnregistered(info: NsdServiceInfo) =
                    EspHomeLog.i("mDNS: unregistered ${info.serviceName}")

                override fun onUnregistrationFailed(info: NsdServiceInfo, errorCode: Int) =
                    EspHomeLog.w("mDNS: unregistration failed ($errorCode)")
            }
            manager.registerService(info, NsdManager.PROTOCOL_DNS_SD, l)
            val unregister: () -> Unit = {
                try { manager.unregisterService(l) } catch (e: Exception) { EspHomeLog.w("mDNS: unregister threw", e) }
            }
            unregister
        },
        schedule = { delayMs, action ->
            val task = timer.schedule(delayMs) { action() }
            val cancel: () -> Unit = { task.cancel() }
            cancel
        },
    )

    /**
     * Advertises [identity] on [port]. [encrypted]: a key is in use, so Home Assistant asks for it.
     * [provisionable]: no key yet, and Home Assistant may set one. Does nothing while already advertising.
     */
    public fun start(identity: DeviceIdentity, port: Int, encrypted: Boolean, provisionable: Boolean) {
        controller.start(identity, port, encrypted, provisionable)
    }

    /** Advertises [server], which must be started, with its port and current encryption state. */
    public fun start(identity: DeviceIdentity, server: ApiServer) {
        val (encrypted, provisionable) = serverAdvertisement(server)
        start(identity, server.localPort, encrypted = encrypted, provisionable = provisionable)
    }

    /** Stops advertising. Does nothing when not advertising. */
    public fun stop() {
        controller.stop()
    }
}

internal fun serverAdvertisement(server: ApiServer): Pair<Boolean, Boolean> = server.keyed to server.provisionable

/**
 * Coordinates one mDNS registration with backoff retries on failure (no polling once registered).
 * Separated from [NsdManager] so pure-JVM unit tests can drive registration callbacks directly.
 */
internal class MdnsRegistrationController(
    private val register: (
        identity: DeviceIdentity,
        port: Int,
        encrypted: Boolean,
        provisionable: Boolean,
        onRegistered: () -> Unit,
        onFailed: (Int) -> Unit,
    ) -> (() -> Unit)?,
    private val schedule: (delayMs: Long, action: () -> Unit) -> () -> Unit,
) {
    private val lock = Any()
    private var active = false
    private var currentToken: Any? = null
    private var unregisterCurrent: (() -> Unit)? = null
    private var retryAttempt = 0
    private var cancelRetry: (() -> Unit)? = null

    fun start(identity: DeviceIdentity, port: Int, encrypted: Boolean, provisionable: Boolean) {
        synchronized(lock) {
            if (active) return
            active = true
            retryAttempt = 0
        }
        attempt(identity, port, encrypted, provisionable)
    }

    private fun attempt(identity: DeviceIdentity, port: Int, encrypted: Boolean, provisionable: Boolean) {
        val token = Any()
        synchronized(lock) {
            if (!active || currentToken != null) return
            currentToken = token
        }
        val unregister = try {
            register(
                identity, port, encrypted, provisionable,
                { synchronized(lock) { if (currentToken === token) retryAttempt = 0 } },
                { scheduleRetry(token, identity, port, encrypted, provisionable) },
            )
        } catch (e: Exception) {
            EspHomeLog.w("mDNS: registerService threw", e)
            scheduleRetry(token, identity, port, encrypted, provisionable)
            return
        }
        if (unregister == null) {
            synchronized(lock) {
                if (currentToken === token) {
                    currentToken = null
                    active = false
                }
            }
            return
        }
        val stale = synchronized(lock) {
            if (currentToken === token && active) {
                unregisterCurrent = unregister
                false
            } else {
                true
            }
        }
        if (stale) unregister()
    }

    private fun scheduleRetry(
        failedToken: Any,
        identity: DeviceIdentity,
        port: Int,
        encrypted: Boolean,
        provisionable: Boolean,
    ) {
        synchronized(lock) {
            if (currentToken !== failedToken) return
            currentToken = null
            unregisterCurrent = null
            if (!active) return
            val delayMs = minOf(RETRY_INITIAL_MS shl minOf(retryAttempt, 4), RETRY_MAX_MS)
            retryAttempt++
            cancelRetry?.invoke()
            cancelRetry = schedule(delayMs) {
                synchronized(lock) { cancelRetry = null }
                attempt(identity, port, encrypted, provisionable)
            }
        }
    }

    fun stop() {
        val unreg = synchronized(lock) {
            active = false
            retryAttempt = 0
            cancelRetry?.invoke()
            cancelRetry = null
            currentToken = null
            unregisterCurrent.also { unregisterCurrent = null }
        }
        unreg?.invoke()
    }

    internal companion object {
        const val RETRY_INITIAL_MS = 5_000L
        const val RETRY_MAX_MS = 60_000L
    }
}

/** The TXT records of [EspHomeMdns.start], in the order they're set. */
internal fun txtRecords(identity: DeviceIdentity, board: String?, encrypted: Boolean, provisionable: Boolean): Map<String, String> =
    buildMap {
        put("friendly_name", identity.friendlyName)
        put("version", identity.esphomeVersion)
        put("mac", identity.macHex)
        if (identity.hasProject) {
            put("project_name", identity.projectName)
            put("project_version", identity.projectVersion)
        }
        board?.let { put("board", it) }
        put("network", "wifi")
        if (encrypted) {
            put("api_encryption", ApiServer.NOISE_PROTOCOL)
        } else if (provisionable) {
            put("api_encryption_supported", ApiServer.NOISE_PROTOCOL)
            put("api_provisioning", "zero-psk")
        }
    }
