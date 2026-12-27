/* SPDX-License-Identifier: MIT AND BSD-2-Clause
 * Adapted from suncalc3 2.0.5, suncalc.js. Copyright (c) 2014, Vladimir Agafonkin.
 * (c) 2011-2015 Vladimir Agafonkin, additional Copyright (c) 2022 Robert Gester.
 * See LICENSES/BSD-2-Clause-suncalc3.txt. The choice of solar day follows Horizon Card v1.5.3,
 * MIT, Copyright (c) 2021 AitorDB, (c) 2023 rejuvenate/lovelace-horizon-card (LICENSES/MIT-horizon-card.txt).
 * Changes: Kotlin, only the events and positions in the default graph, cached by local day. */

package dev.glassworks.engine.vitro.cards

import org.json.JSONObject
import java.util.Calendar
import java.util.TimeZone
import kotlin.math.PI
import kotlin.math.acos
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

private const val RAD = PI / 180
private const val DAY = 86_400_000L
private const val UNIX_EPOCH = 2440587.5
private const val J2000 = 2451545.0
private const val TILT = RAD * 23.4397

internal class SolarDay(val dawn: Long?, val rise: Long?, val noon: Long, val set: Long?, val dusk: Long?)
internal class HorizonPosition(
    val sunAltitude: Double,
    val moonAltitude: Double,
    val moonAzimuth: Double,
    val lit: Double,
    val lightAngle: Double,
    val rotation: Double,
)

/** Keep the site's coordinates private to this calculation. Never serialize or describe the location. */
internal class HorizonSky private constructor(
    private val latitude: Double,
    private val longitude: Double,
    private val elevation: Double,
    val zone: TimeZone,
) {
    val flip = latitude < 0
    private val phi = latitude * RAD
    private val west = -longitude * RAD
    private var todayRef = Long.MIN_VALUE
    private var yesterdayRef = Long.MIN_VALUE
    private var today: SolarDay? = null
    private var yesterday: SolarDay? = null

    fun sameLocation(other: HorizonSky): Boolean =
        latitude == other.latitude && longitude == other.longitude && elevation == other.elevation && zone.id == other.zone.id

    companion object {
        fun from(config: JSONObject): HorizonSky? {
            val lat = (config.opt("latitude") as? Number)?.toDouble() ?: return null
            val lon = (config.opt("longitude") as? Number)?.toDouble() ?: return null
            val height = (config.opt("elevation") as? Number)?.toDouble() ?: return null
            if (lat !in -90.0..90.0 || lon !in -180.0..180.0 || !height.isFinite()) return null
            val id = config.opt("time_zone") as? String ?: return null
            val zone = TimeZone.getTimeZone(id)
            if (zone.id == "GMT" && id != "GMT") return null
            return HorizonSky(lat, lon, maxOf(0.0, height), zone)
        }
    }

    // The release takes the calendar date and the UTC offset at the requested instant, including on DST days.
    private fun localNoon(ms: Long): Long {
        val offset = zone.getOffset(ms)
        return (ms + offset).floorDiv(DAY) * DAY + DAY / 2 - offset
    }

    fun day(now: Long): SolarDay {
        val ref = localNoon(now)
        val prevRef = localNoon(now - DAY)
        if (yesterdayRef != prevRef) {
            yesterdayRef = prevRef
            yesterday = events(prevRef)
        }
        val previous = checkNotNull(yesterday)
        if (now < previous.noon + DAY / 2) return previous
        if (todayRef != ref) {
            todayRef = ref
            today = events(ref)
        }
        return checkNotNull(today)
    }

    /** Upstream `isWinterDarkness`: uses the current instant's month in the device's zone (`Date.getMonth()`). */
    fun winterDarkness(now: Long, monthZone: TimeZone): Boolean {
        val month = Calendar.getInstance(monthZone).apply { timeInMillis = now }.get(Calendar.MONTH)
        return (month in 2..8) == flip
    }

    private fun events(ms: Long): SolarDay {
        val transit = 0.0009 + west / (2 * PI)
        val solar = transit + Math.round(days(ms) - transit)
        val anomaly = meanAnomaly(solar)
        val lon = ecliptic(anomaly)
        val dec = declination(lon, 0.0)
        val noon = J2000 + solar + 0.0053 * sin(anomaly) - 0.0069 * sin(2 * lon)
        val dip = -2.076 * sqrt(elevation) / 60
        fun angle(degrees: Double) =
            acos((sin((degrees + dip) * RAD) - sin(phi) * sin(dec)) / (cos(phi) * cos(dec))) / (2 * PI)
        fun instant(delta: Double): Long? =
            if (delta.isNaN()) null else ((noon + delta - UNIX_EPOCH) * DAY).toLong()
        val twilight = angle(-6.0)
        val horizon = angle(-0.833)
        return SolarDay(instant(-twilight), instant(-horizon), checkNotNull(instant(0.0)), instant(horizon), instant(twilight))
    }

    fun position(now: Long): HorizonPosition {
        val d = days(now)
        val sidereal = RAD * (280.16 + 360.9856235 * d) - west
        fun altitude(dec: Double, hour: Double) = asin(sin(phi) * sin(dec) + cos(phi) * cos(dec) * cos(hour))
        val sun = ecliptic(meanAnomaly(d))
        val sunDec = declination(sun, 0.0)
        val sunRa = ascension(sun, 0.0)
        val anomaly = RAD * (134.963 + 13.064993 * d)
        val lon = RAD * (218.316 + 13.176396 * d + 6.289 * sin(anomaly))
        val lat = RAD * 5.128 * sin(RAD * (93.272 + 13.229350 * d))
        val ra = ascension(lon, lat)
        val dec = declination(lon, lat)
        val hour = sidereal - ra
        val azimuth = atan2(sin(hour), cos(hour) * sin(phi) - tan(dec) * cos(phi)) + PI
        val altitude = altitude(dec, hour)
        val h = maxOf(0.0, altitude)
        val refraction = 0.0002967 / tan(h + 0.00312536 / (h + 0.08901179))
        val rotation = atan2(sin(hour), tan(phi) * cos(dec) - sin(dec) * cos(hour))
        val distance = 385001 - 20905 * cos(anomaly)
        val separation = acos(sin(sunDec) * sin(dec) + cos(sunDec) * cos(dec) * cos(sunRa - ra))
        val incidence = atan2(149598000 * sin(separation), distance - 149598000 * cos(separation))
        val angle = atan2(cos(sunDec) * sin(sunRa - ra), sin(sunDec) * cos(dec) - cos(sunDec) * sin(dec) * cos(sunRa - ra))
        fun degree(value: Double) = Math.round(value / RAD * 10) / 10.0
        return HorizonPosition(degree(altitude(sunDec, sidereal - sunRa)), degree(altitude + refraction), degree(azimuth),
            (1 + cos(incidence)) / 2, (rotation - angle) / RAD, rotation / RAD)
    }

    private fun days(ms: Long) = ms.toDouble() / DAY + UNIX_EPOCH - J2000
    private fun meanAnomaly(d: Double) = RAD * (357.5291 + 0.98560028 * d)
    private fun ecliptic(m: Double) =
        m + RAD * (1.9148 * sin(m) + 0.02 * sin(2 * m) + 0.0003 * sin(3 * m) + 102.9372) + PI
    private fun declination(lon: Double, lat: Double) = asin(sin(lat) * cos(TILT) + cos(lat) * sin(TILT) * sin(lon))
    private fun ascension(lon: Double, lat: Double) = atan2(sin(lon) * cos(TILT) - tan(lat) * sin(TILT), cos(lon))
}
