package dev.glassworks.shellyxl.frame

import dev.glassworks.esphome.ApiEntity
import dev.glassworks.esphome.SensorEntity
import dev.glassworks.pane.Pane
import dev.glassworks.pane.PaneContext
import java.io.File
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

/**
 * The XL's on-board CHT8305 room temperature and humidity sensor, exposed to Home Assistant as always-on ESPHome
 * sensors. On the RK3566 Blake board the `px30-cht8305` driver pairs with `twi.1` and publishes world-readable
 * milli-unit sysfs nodes (`temp1_input` in m°C, `humidity1_input` in m% RH); verified live on Android 11 without root.
 */
class ClimateSensorsPane(
    private val ctx: PaneContext,
    private val poll: ScheduledExecutorService?,
    private val tempFile: File = DEFAULT_TEMP_FILE,
    private val humidityFile: File = DEFAULT_HUMIDITY_FILE,
    private val pollMs: Long = POLL_MS,
) : Pane {
    override val id = "climate"

    @Volatile var temperatureC: Float? = null
        private set

    @Volatile var humidityPct: Float? = null
        private set

    private val lock = Any()
    private var polling: ScheduledFuture<*>? = null
    private var publishedTempDeci: Int? = null
    private var publishedHumidityDeci: Int? = null

    val temperatureEntity = SensorEntity(
        TEMPERATURE, "Temperature", unit = "°C", accuracy = 1, deviceClass = "temperature",
        get = { temperatureC },
    )

    val humidityEntity = SensorEntity(
        HUMIDITY, "Humidity", unit = "%", accuracy = 1, deviceClass = "humidity",
        get = { humidityPct },
    )

    override fun entities(): List<ApiEntity> = listOf(temperatureEntity, humidityEntity)

    override fun start() {
        refresh()
        synchronized(lock) {
            polling?.cancel(false)
            polling = poll?.scheduleWithFixedDelay({ refresh() }, pollMs, pollMs, TimeUnit.MILLISECONDS)
        }
    }

    override fun stop() {
        synchronized(lock) {
            polling?.cancel(false)
            polling = null
        }
    }

    /** Reads both sysfs nodes and publishes when either reading crosses a 0.1-unit step or changes availability. */
    fun refresh() {
        val t = readMilli(tempFile, MIN_TEMP_C, MAX_TEMP_C)
        val h = readMilli(humidityFile, MIN_HUMIDITY_PCT, MAX_HUMIDITY_PCT)
        val tDeci = t?.let { (it * 10f).roundToInt() }
        val hDeci = h?.let { (it * 10f).roundToInt() }
        val changed = synchronized(lock) {
            temperatureC = t
            humidityPct = h
            val diff = tDeci != publishedTempDeci || hDeci != publishedHumidityDeci
            if (diff) {
                publishedTempDeci = tDeci
                publishedHumidityDeci = hDeci
            }
            diff
        }
        if (changed) ctx.publishStates()
    }

    companion object {
        const val TEMPERATURE = "temperature"
        const val HUMIDITY = "humidity"
        const val POLL_MS = 15_000L

        private const val MIN_TEMP_C = -40f
        private const val MAX_TEMP_C = 100f
        private const val MIN_HUMIDITY_PCT = 0f
        private const val MAX_HUMIDITY_PCT = 100f

        val DEFAULT_TEMP_FILE = File("/sys/devices/platform/twi.1/i2c-1/1-0040/temp1_input")
        val DEFAULT_HUMIDITY_FILE = File("/sys/devices/platform/twi.1/i2c-1/1-0040/humidity1_input")

        internal fun readMilli(file: File, min: Float, max: Float): Float? {
            val raw = runCatching { file.readText().trim().toLongOrNull() }.getOrNull() ?: return null
            val value = raw / 1000f
            return value.takeIf { it in min..max }
        }
    }
}
