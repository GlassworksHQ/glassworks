/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.diagnostics

import android.os.SystemClock
import dev.glassworks.pane.Pane
import dev.glassworks.pane.PaneContext
import dev.glassworks.esphome.BinarySensorEntity
import dev.glassworks.esphome.EntityCategory
import dev.glassworks.esphome.EspHomeLog
import dev.glassworks.esphome.SensorEntity
import dev.glassworks.esphome.TextSensorEntity
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/**
 * The panel's health in Home Assistant: CPU, temperature, Android's thermal status, memory, storage, Wi-Fi,
 * uptime, the battery (on a device with one) and why the app last restarted. Every entity is a diagnostic one, and most are
 * off until someone turns them on.
 *
 * It samples once every [PERIOD_S] seconds on the [device] thread. A value goes to Home Assistant
 * only when it moved past its metric's band since the last one sent. The entities' getters only read
 * the last values, so the core's own state pushes cost nothing here. The primary constructor is public
 * for tests, which pass a fake [Probe].
 */
class DiagnosticsPane(
    private val ctx: PaneContext,
    /** The frame names a thermal zone for the CPU: there is a temperature entity. */
    val hasTemperature: Boolean,
    private val device: ScheduledExecutorService,
    private val probe: Probe,
) : Pane {
    /**
     * [cpuThermalZone] is the frame's ([dev.glassworks.frame.Frame.cpuThermalZone]); null means no temperature entity.
     * [mayHaveBattery] is the frame's too ([dev.glassworks.frame.Frame.mayHaveBattery]); false means no battery entities.
     */
    constructor(
        ctx: PaneContext, cpuThermalZone: String?, mayHaveBattery: Boolean, isContentProcess: (String) -> Boolean, device: ScheduledExecutorService,
    ) : this(ctx, cpuThermalZone != null, device, AndroidProbe(ctx.context, cpuThermalZone, isContentProcess, mayHaveBattery))

    override val id = "diagnostics"

    /** One sensor: its entity, its band, and how to get its value from the last two samples. */
    private class Metric(
        val objectId: String,
        val name: String,
        val icon: String = "",
        val unit: String = "",
        val accuracy: Int = 0,
        val deviceClass: String = "",
        /** `SensorStateClass`: 1 measurement, 0 none (timestamps). */
        val stateClass: Int = 1,
        val enabled: Boolean = false,
        val band: Float,
        val value: (prev: Sample?, cur: Sample) -> Float?,
    )

    private val metrics = listOfNotNull(
        Metric("cpu_usage", "CPU usage", "mdi:cpu-32-bit", "%", enabled = true, band = 1f) { p, c -> systemCpuPercent(p?.cpu, c.cpu) },
        Metric("app_cpu_usage", "App CPU usage", "mdi:cpu-32-bit", "%", accuracy = 1, band = 0.5f, value = ::appCpuPercent),
        if (hasTemperature) {
            Metric("cpu_temperature", "CPU temperature", unit = "°C", accuracy = 1, deviceClass = "temperature", enabled = true, band = 0.5f) { _, c -> c.cpuTemperature }
        } else null,
        Metric("memory_available", "RAM available", "mdi:memory", "MiB", deviceClass = "data_size", band = 8f) { _, c -> c.memoryAvailableBytes?.let { it / MIB } },
        Metric("app_memory", "App RAM", "mdi:memory", "MiB", deviceClass = "data_size", band = 4f) { _, c -> c.appPssBytes?.let { it / MIB } },
        Metric("storage_free", "Storage free", "mdi:harddisk", "GiB", accuracy = 2, deviceClass = "data_size", band = 0.05f) { _, c -> c.storageFreeBytes?.let { it / GIB } },
        Metric("wifi_signal", "Wi-Fi signal", unit = "dBm", deviceClass = "signal_strength", enabled = true, band = 2f) { _, c -> c.wifiRssi?.toFloat() },
        Metric("wifi_link_speed", "Wi-Fi link speed", "mdi:speedometer", "Mbit/s", deviceClass = "data_rate", band = 1f) { _, c -> c.wifiLinkSpeed?.toFloat() },
        // The timestamps change only on a restart or a clock fix, so they cost Home Assistant nothing.
        Metric("uptime", "Uptime", deviceClass = "timestamp", stateClass = 0, enabled = true, band = CLOCK_BAND_S) { _, c -> ((c.wallMs - c.elapsedMs) / 1000).toFloat() },
        Metric("app_uptime", "App uptime", deviceClass = "timestamp", stateClass = 0, band = CLOCK_BAND_S) { _, c ->
            c.appStartElapsedMs?.let { ((c.wallMs - (c.elapsedMs - it)) / 1000).toFloat() }
        },
        Metric("web_content_processes", "Web content processes", "mdi:tab", band = 1f) { _, c -> c.contentProcesses?.toFloat() },
    ) + if (probe.hasBattery) listOf(
        // A tablet on a smart plug: Home Assistant turns the plug on below one level and off above another (#1331).
        Metric("battery_level", "Battery level", unit = "%", deviceClass = "battery", enabled = true, band = 1f) { _, c -> c.battery?.level },
        Metric("battery_temperature", "Battery temperature", unit = "°C", accuracy = 1, deviceClass = "temperature", band = 0.5f) { _, c ->
            c.battery?.temperatureC
        },
    ) else emptyList()

    /** What Home Assistant has, by object id. Absent: unknown. */
    private val values = ConcurrentHashMap<String, Float>()

    @Volatile private var restartReason: String? = null

    /** The battery's last reading's states, for Home Assistant: any change goes at once, with no band. Null: unknown. */
    @Volatile private var charging: Boolean? = null
    @Volatile private var chargerType: String? = null
    @Volatile private var batteryHealth: String? = null

    /** Android's thermal status in words ([thermalStatusText]), sent on any change. Null: unknown. */
    @Volatile private var thermalStatus: String? = null

    /**
     * Each metric's readings with their sample's `elapsedMs`, oldest first: the settings page's last hour
     * (#212). Kept by time, not by count, so a reading that went away for an hour leaves no old line.
     */
    private val hour = HashMap<String, ArrayDeque<Pair<Long, Float>>>()

    /** The last sample, for the settings page. Null until the first, and again once stopped. */
    @Volatile var lastSample: Sample? = null
        private set

    /** Why the app last restarted, as `ApplicationExitInfo.REASON_*`, or null when Android can't say (before 11). */
    @Volatile var lastExitReason: Int? = null
        private set

    /** Each metric's reading in the last sample; absent when that sample had none (Wi-Fi gone). */
    private val now = ConcurrentHashMap<String, Float>()

    /** [objectId]'s reading in the last sample, or null when it had none. Any thread. */
    fun current(objectId: String): Float? = now[objectId]

    /** [objectId]'s readings over the hour before the last sample, oldest first. Any thread. */
    fun lastHour(objectId: String): List<Float> = synchronized(hour) { hour[objectId]?.map { it.second }.orEmpty() }

    private val entities = metrics.map { m ->
        SensorEntity(
            m.objectId, m.name, m.icon, m.unit, m.accuracy, m.deviceClass, m.stateClass,
            EntityCategory.DIAGNOSTIC, disabledByDefault = !m.enabled, get = { values[m.objectId] },
        )
    } + TextSensorEntity(
        "last_restart_reason", "Last restart reason", "mdi:restart-alert", EntityCategory.DIAGNOSTIC,
        disabledByDefault = true, get = { restartReason },
    ) + listOfNotNull(
        // Android 10+: how hard Android throttles the device, also on one whose frame names no CPU thermal zone.
        if (probe.hasThermalStatus) {
            TextSensorEntity("thermal_status", "Thermal status", "mdi:thermometer-alert", EntityCategory.DIAGNOSTIC, disabledByDefault = true, get = { thermalStatus })
        } else null,
    ) + if (probe.hasBattery) listOf(
        BinarySensorEntity("charging", "Charging", deviceClass = "battery_charging", category = EntityCategory.DIAGNOSTIC, get = { charging }),
        TextSensorEntity("charger_type", "Charger type", "mdi:power-plug", EntityCategory.DIAGNOSTIC, disabledByDefault = true, get = { chargerType }),
        TextSensorEntity("battery_health", "Battery health", "mdi:battery-heart-variant", EntityCategory.DIAGNOSTIC, disabledByDefault = true, get = { batteryHealth }),
    ) else emptyList()

    override fun entities() = entities

    /** Only touched by [tick], on the device thread. */
    private var prev: Sample? = null
    private var ticks = 0
    private var costMs = 0L
    private var task: ScheduledFuture<*>? = null

    /** The device thread. Again after [stop] too: the pane can be turned off and on (#67). */
    override fun start() {
        lastExitReason = probe.lastExitReason()
        restartReason = exitReasonText(lastExitReason)
        prev = null
        synchronized(this) {
            task?.cancel(false)
            task = device.scheduleWithFixedDelay({ runCatching { tick() }.onFailure { EspHomeLog.w("diagnostics: sample failed", it) } }, 0, PERIOD_S, TimeUnit.SECONDS)
        }
    }

    /** Stops sampling. Its entities have no state until it starts again. */
    override fun stop() {
        synchronized(this) {
            task?.cancel(false)
            task = null
        }
        values.clear()
        restartReason = null
        charging = null
        chargerType = null
        batteryHealth = null
        thermalStatus = null
        lastExitReason = null
        lastSample = null
        now.clear()
        synchronized(hour) { hour.clear() }
        ctx.publishStates()
    }

    /** Takes one sample and publishes what moved past its band. Device thread. Public for tests. */
    fun tick() {
        val cpuStart = SystemClock.currentThreadTimeMillis()
        val cur = probe.sample()
        var changed = false
        for (m in metrics) {
            val sampled = m.value(prev, cur)?.let { roundTo(it, m.accuracy) }
            if (sampled == null) now.remove(m.objectId) else now[m.objectId] = sampled
            synchronized(hour) {
                val h = hour.getOrPut(m.objectId) { ArrayDeque(HOUR_SAMPLES) }
                if (sampled != null) h.addLast(cur.elapsedMs to sampled)
                while (h.isNotEmpty() && h.first().first <= cur.elapsedMs - HOUR_MS) h.removeFirst()
            }
            val old = values[m.objectId]
            val new = settle(old, sampled, m.band)
            if (new == old) continue
            if (new == null) values.remove(m.objectId) else values[m.objectId] = new
            changed = true
        }
        val thermal = cur.thermalStatus?.let(::thermalStatusText)
        if (probe.hasThermalStatus && thermal != thermalStatus) {
            thermalStatus = thermal
            changed = true
        }
        if (probe.hasBattery) {
            val b = cur.battery
            val states = Triple(b?.charging, b?.let { chargerTypeText(it.plugged) }, b?.let { batteryHealthText(it.health) })
            if (states != Triple(charging, chargerType, batteryHealth)) {
                charging = states.first; chargerType = states.second; batteryHealth = states.third
                changed = true
            }
        }
        prev = cur
        lastSample = cur
        if (changed) ctx.publishStates()
        val cost = SystemClock.currentThreadTimeMillis() - cpuStart
        costMs += cost
        ticks++
        // The pane's own cost, for the perf work (#105). Logged for the first three samples, then once an hour.
        if (ticks <= 3 || ticks % 60 == 0) EspHomeLog.i("diagnostics: sample $ticks took $cost ms CPU, $costMs ms in all")
    }

    companion object {
        private const val PERIOD_S = 60L
        /** An hour of samples, one every [PERIOD_S]: about 60 readings per metric. */
        const val HOUR_SAMPLES = 60
        private const val HOUR_MS = HOUR_SAMPLES * PERIOD_S * 1000
        private const val MIB = 1024f * 1024f
        private const val GIB = MIB * 1024f

        /** A Float holds a Unix time to 128 s, so a smaller band would only show rounding. */
        private const val CLOCK_BAND_S = 120f
    }
}
