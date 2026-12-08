/* SPDX-License-Identifier: MIT
 *
 * Ported from android-ip-camera: aguilaair/android-ip-camera, branch onvif-rtsp-motion, commit
 * 7b5e6f28; a fork of DigitallyRefined/android-ip-camera. Copyright (c) 2025 DigitallyRefined and
 * contributors. The licence text is in THIRD-PARTY-NOTICES.md and LICENSES/MIT.txt.
 * Changes: package; a frame smaller than the grid ends motion (upstream kept it); cell bounds are
 * spread over the whole frame, so sizes that don't divide by 48x27 are sampled to the edges (the same
 * samples as upstream when they divide); reset() also clears the lighting pause; illumination
 * compensation uses a robust affine (gain + offset) model with saturation awareness, symmetric
 * lighting-jump and settling cooldown tracking, and localized lighting rejection. */

package dev.glassworks.camera

import java.util.Arrays
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Pure-JVM frame-difference motion detector working on a coarse luma grid.
 *
 * Each sampled frame is reduced to [GRID_W]×[GRID_H] block averages and compared against a slowly
 * adapting background. Before thresholding, a two-pass robust affine illumination model (`a * bg + d`,
 * clamped to `[0, 255]`) removes frame-wide brightness and exposure/gain changes without letting a
 * person bias the fit. Motion starts after [startFrames] consecutive positive frames and ends [holdMs]
 * after the last.
 *
 * Lighting changes re-seed the background instead of counting as motion:
 * - Global transitions: a symmetric jump in median brightness ([LIGHTING_JUMP]) or exposure gain
 *   ([LIGHTING_GAIN_JUMP]), a broad unidirectional shift across the room, or changes covering over
 *   [LIGHTING_CHANGE_FRACTION] of the frame. Detection pauses for [LIGHTING_HOLD_FRAMES] while the
 *   background tracks the settling exposure; if brightness or gain keeps shifting (camera AE hunting
 *   or a dimmer fading), the pause extends until [LIGHTING_SETTLE_FRAMES] stable frames pass.
 * - Localized lighting (a lamp on one side, hallway light, sunbeam, or light cone): rejected when
 *   changed textured cells keep strong positive correlation with the background or when the log-ratio
 *   field varies smoothly without object-boundary steps.
 */
class MotionDetectorCore(
    private val sensitivity: () -> Int = { 5 },      // 1 (least) .. 10 (most sensitive)
    private val holdMs: Long = 8_000L,
    private val startFrames: Int = 2,
    private val onMotion: (Boolean) -> Unit,
) {
    companion object {
        const val GRID_W = 48
        const val GRID_H = 27
        private const val CELLS = GRID_W * GRID_H
        private const val LIGHTING_CHANGE_FRACTION = 0.5
        /** Symmetric relative jump in median brightness treated as a lighting change. */
        private const val LIGHTING_JUMP = 0.20
        /** Global gain ratio (or its reciprocal) treated as a lighting/exposure change. */
        private const val LIGHTING_GAIN_JUMP = 1.22
        /** Minimum luma shift before median/gain jumps trigger, so dark-room noise doesn't re-seed. */
        private const val LIGHTING_MIN_SHIFT = 6.0
        private const val LIGHTING_HOLD_FRAMES = 5
        /** Stable frames required after an ongoing brightness/AE ramp stops before resuming detection. */
        private const val LIGHTING_SETTLE_FRAMES = 3
        private const val COOLDOWN_SHIFT = 4.0
        private const val COOLDOWN_GAIN = 0.06
        private const val BROAD_UNIDIR_FRACTION = 0.70
        private const val BROAD_OPPOSITE_MAX = 0.05
        private const val BROAD_DELTA = 4.0
        private const val BG_ALPHA = 0.05
        private const val BG_ALPHA_QUIET = 0.08
        /** Variance prior keeping gain near 1.0 on low-contrast or flat scenes. */
        private const val RIDGE_SIGMA2 = 100.0
        private const val MIN_GAIN = 0.25
        private const val MAX_GAIN = 4.0
        private const val MIN_FIT_CELLS = 32
        private const val CLIP_LOW = 5.0
        private const val CLIP_HIGH = 250.0
        private const val LOG_EPS = 12.0
        private const val LOCAL_MIN_CELLS = 5
        private const val LOCAL_CORR_MIN_CELLS = 20
        private const val LOCAL_TEXTURE_VAR = 144.0
        private const val LOCAL_CORR_THRESHOLD = 0.90
        private const val LOCAL_AFFINE_MAX_CHANGED = 0.25
        private const val SMOOTH_P90_RATIO = 0.45
        private const val SMOOTH_MEAN_RATIO = 0.26
        private const val SMOOTH_BOUNDARY_P75_RATIO = 0.45
        private const val SMOOTH_BOUNDARY_MEAN_RATIO = 0.32
    }

    private val bg = DoubleArray(CELLS)
    private val cur = DoubleArray(CELLS)
    private val diffs = DoubleArray(CELLS)
    private val res = DoubleArray(CELLS)
    private val rho = DoubleArray(CELLS)
    private val scratch = DoubleArray(CELLS)
    private val boundaryScratch = DoubleArray(CELLS)
    private val nonClipped = BooleanArray(CELLS)
    private val inliers = BooleanArray(CELLS)
    private val changedMask = BooleanArray(CELLS)

    private var fitA = 1.0
    private var fitD = 0.0
    private var seeded = false
    private var positives = 0
    private var lastPositiveMs = 0L
    private var cooldown = 0

    @Volatile var active = false
        private set
    /** Fraction of grid cells that changed on the last evaluated frame (diagnostics / UI). */
    @Volatile var lastChangedFraction = 0.0
        private set

    fun reset() {
        // Glassworks: a new start also drops a lighting pause left from before. A source that kept
        // switching between sizes below and above the grid would clear pauses too; CameraHub keeps one size.
        seeded = false; positives = 0; cooldown = 0
        if (active) { active = false; onMotion(false) }
    }

    /**
     * Evaluate one frame. [luma] is read as unsigned bytes at index `y * rowStride + x * pixelStride`.
     */
    fun process(luma: (Int) -> Int, width: Int, height: Int, rowStride: Int, pixelStride: Int, nowMs: Long) {
        // Glassworks: a frame too small for the grid ends motion rather than keeping it forever.
        if (width < GRID_W || height < GRID_H) { reset(); return }
        // Block averages over a sparse 4×4 sample per cell — plenty for motion and cheap at 1080p.
        // Glassworks: each cell's bounds come from the full size, so a remainder isn't left unsampled
        // (the same samples as upstream when the size divides evenly).
        for (gy in 0 until GRID_H) for (gx in 0 until GRID_W) {
            val y0 = gy * height / GRID_H; val ch = (gy + 1) * height / GRID_H - y0
            val x0 = gx * width / GRID_W; val cw = (gx + 1) * width / GRID_W - x0
            var sum = 0
            for (sy in 0 until 4) {
                val y = y0 + (sy * ch) / 4 + ch / 8
                val row = y * rowStride
                for (sx in 0 until 4) {
                    val x = x0 + (sx * cw) / 4 + cw / 8
                    sum += luma(row + x * pixelStride)
                }
            }
            cur[gy * GRID_W + gx] = sum / 16.0
        }
        evaluate(nowMs)
    }

    /** Variant for tests/callers that already have a grid of [GRID_W]×[GRID_H] luma values. */
    fun processGrid(grid: DoubleArray, nowMs: Long) {
        require(grid.size == CELLS)
        grid.copyInto(cur)
        evaluate(nowMs)
    }

    private fun evaluate(nowMs: Long) {
        if (!seeded) { cur.copyInto(bg); seeded = true; return }

        var bgSum = 0.0
        var curSum = 0.0
        var ncCount = 0
        for (i in 0 until CELLS) {
            val b = bg[i]
            val c = cur[i]
            bgSum += b
            curSum += c
            val d = c - b
            diffs[i] = d
            scratch[i] = d
            val ok = b in CLIP_LOW..CLIP_HIGH && c in CLIP_LOW..CLIP_HIGH
            nonClipped[i] = ok
            if (ok) ncCount++
        }
        val bgMean = bgSum / CELLS
        val curMean = curSum / CELLS
        val minMean = max(min(bgMean, curMean), 10.0)
        Arrays.sort(scratch, 0, CELLS)
        val medianDiff = scratch[CELLS / 2]

        // Pass 1: global affine fit (a * bg + d) on non-clipped cells.
        fitAffine(nonClipped)
        val a1 = fitA
        val d1 = fitD

        // Pass 2: robust inlier refit so a person covering up to ~40% of the frame doesn't bias (a, d).
        if (ncCount >= MIN_FIT_CELLS * 2) {
            var k = 0
            for (i in 0 until CELLS) {
                val r = abs(residual(bg[i], cur[i], a1, d1))
                res[i] = r
                if (nonClipped[i]) scratch[k++] = r
            }
            Arrays.sort(scratch, 0, k)
            val cut = max(scratch[k / 2] * 2.5, 8.0)
            var inCount = 0
            for (i in 0 until CELLS) {
                val ok = nonClipped[i] && res[i] <= cut
                inliers[i] = ok
                if (ok) inCount++
            }
            if (inCount >= k / 2) fitAffine(inliers)
        }
        val a = fitA
        val d = fitD

        val s = sensitivity().coerceIn(1, 10)
        val threshold = 34.0 - s * 2.6            // luma delta per cell: ~31 (s=1) .. 8 (s=10)
        val areaFraction = 0.04 / s               // share of the frame: 4% (s=1) .. 0.4% (s=10)

        var changed = 0
        for (i in 0 until CELLS) {
            val r = residual(bg[i], cur[i], a, d)
            res[i] = r
            val hit = abs(r) > threshold
            changedMask[i] = hit
            if (hit) changed++
        }
        val fraction = changed.toDouble() / CELLS
        lastChangedFraction = fraction

        // Global / broad lighting transition checks:
        val medianJump = abs(medianDiff) >= LIGHTING_MIN_SHIFT &&
            abs(medianDiff) / minMean > LIGHTING_JUMP
        val gainJump = (a > LIGHTING_GAIN_JUMP || a < 1.0 / LIGHTING_GAIN_JUMP) &&
            abs(curMean - bgMean) >= LIGHTING_MIN_SHIFT
        val broadUnidir = isBroadUnidirectionalShift(areaFraction)

        if (fraction > LIGHTING_CHANGE_FRACTION || medianJump || gainJump || broadUnidir) {
            // Lighting change (TV scene cut, lamp, camera moved): re-seed, don't call it motion.
            cur.copyInto(bg); positives = 0; cooldown = LIGHTING_HOLD_FRAMES
            endIfIdle(nowMs)
            return
        }

        if (cooldown > 0) {
            // Keep background synced with the settling exposure/dimmer without absorbing a foreground object
            // that arrives during the pause and stops.
            val stillShifting = abs(medianDiff) >= COOLDOWN_SHIFT || abs(a - 1.0) > COOLDOWN_GAIN
            if (changed == 0 || isLocalizedLighting(changed, threshold)) {
                cur.copyInto(bg)
            } else {
                for (i in 0 until CELLS) {
                    if (!changedMask[i]) {
                        bg[i] = cur[i]
                    } else {
                        val lit = (a * bg[i] + d).coerceIn(0.0, 255.0)
                        bg[i] = lit + (cur[i] - lit) * BG_ALPHA
                    }
                }
            }
            positives = 0
            if (stillShifting) {
                if (cooldown < LIGHTING_SETTLE_FRAMES) cooldown = LIGHTING_SETTLE_FRAMES
            } else {
                cooldown--
            }
            endIfIdle(nowMs)
            return
        }

        if (fraction >= areaFraction && isLocalizedLighting(changed, threshold)) {
            cur.copyInto(bg)
            positives = 0
            endIfIdle(nowMs)
            return
        }

        // Adapt slowly toward the current frame so gradual light changes fade into the background.
        val alpha = if (fraction < areaFraction) BG_ALPHA_QUIET else BG_ALPHA
        for (i in 0 until CELLS) bg[i] += (cur[i] - bg[i]) * alpha

        if (fraction >= areaFraction) {
            positives++
            if (positives >= startFrames) {
                lastPositiveMs = nowMs
                if (!active) { active = true; onMotion(true) }
            }
        } else {
            positives = 0
            endIfIdle(nowMs)
        }
    }

    /** Fits `cur ≈ a * bg + d` over [mask] with a ridge prior toward `a = 1` and a median offset `d`. */
    private fun fitAffine(mask: BooleanArray) {
        var n = 0
        var sb = 0.0
        var sc = 0.0
        for (i in 0 until CELLS) if (mask[i]) { n++; sb += bg[i]; sc += cur[i] }
        val useAll = n < MIN_FIT_CELLS
        if (useAll) {
            n = CELLS; sb = 0.0; sc = 0.0
            for (i in 0 until CELLS) { sb += bg[i]; sc += cur[i] }
        }
        val mb = sb / n
        val mc = sc / n
        var sbb = 0.0
        var sbd = 0.0
        for (i in 0 until CELLS) {
            if (useAll || mask[i]) {
                val db = bg[i] - mb
                val dd = (cur[i] - bg[i]) - (mc - mb)
                sbb += db * db
                sbd += db * dd
            }
        }
        val a = (1.0 + sbd / (sbb + n * RIDGE_SIGMA2)).coerceIn(MIN_GAIN, MAX_GAIN)
        var k = 0
        for (i in 0 until CELLS) {
            if (useAll || mask[i]) scratch[k++] = cur[i] - a * bg[i]
        }
        Arrays.sort(scratch, 0, k)
        fitA = a
        fitD = scratch[k / 2]
    }

    /** Residual `cur - clamp(a * bg + d, 0, 255)`, ignoring shifts consistent with prior saturation. */
    private fun residual(b: Double, c: Double, a: Double, d: Double): Double {
        val pred = (a * b + d).coerceIn(0.0, 255.0)
        if (b >= CLIP_HIGH && a < 1.0 && c >= pred) return 0.0
        if (b <= CLIP_LOW && a > 1.0 && c <= pred) return 0.0
        return c - pred
    }

    /**
     * True when almost the entire non-saturated frame shifted in one brightness direction (e.g. an uneven
     * lamp with bounce light) and there is no significant opposite-sign residual (which a person + AE has).
     */
    private fun isBroadUnidirectionalShift(areaFraction: Double): Boolean {
        var activeCells = 0
        var pos = 0
        var neg = 0
        for (i in 0 until CELLS) {
            val bothHigh = bg[i] >= CLIP_HIGH && cur[i] >= CLIP_HIGH
            val bothLow = bg[i] <= CLIP_LOW && cur[i] <= CLIP_LOW
            if (bothHigh || bothLow) continue
            activeCells++
            val d = diffs[i]
            if (d >= BROAD_DELTA) pos++ else if (d <= -BROAD_DELTA) neg++
        }
        if (activeCells < MIN_FIT_CELLS) return false
        val posFrac = pos.toDouble() / activeCells
        val negFrac = neg.toDouble() / activeCells
        if (posFrac >= BROAD_UNIDIR_FRACTION && negFrac < BROAD_OPPOSITE_MAX) {
            var opp = 0
            for (i in 0 until CELLS) if (changedMask[i] && res[i] < 0.0) opp++
            return opp.toDouble() / CELLS < areaFraction
        }
        if (negFrac >= BROAD_UNIDIR_FRACTION && posFrac < BROAD_OPPOSITE_MAX) {
            var opp = 0
            for (i in 0 until CELLS) if (changedMask[i] && res[i] > 0.0) opp++
            return opp.toDouble() / CELLS < areaFraction
        }
        return false
    }

    /**
     * True when the changed cells look like localized illumination rather than an occluding object:
     * either (1) textured background structure is preserved (`corr >= 0.90` with small local affine error),
     * or (2) the log-ratio field varies smoothly across the changed cells without sharp boundary steps.
     */
    private fun isLocalizedLighting(changedCount: Int, threshold: Double): Boolean {
        if (changedCount < LOCAL_MIN_CELLS) return false

        // 1. Local structure preservation on textured backgrounds (e.g. sunbeam or hallway light on furniture).
        if (changedCount >= LOCAL_CORR_MIN_CELLS) {
            var mb = 0.0
            var mc = 0.0
            for (i in 0 until CELLS) if (changedMask[i]) { mb += bg[i]; mc += cur[i] }
            mb /= changedCount
            mc /= changedCount
            var sbb = 0.0
            var scc = 0.0
            var sbc = 0.0
            for (i in 0 until CELLS) if (changedMask[i]) {
                val db = bg[i] - mb
                val dc = cur[i] - mc
                sbb += db * db
                scc += dc * dc
                sbc += db * dc
            }
            if (sbb / changedCount >= LOCAL_TEXTURE_VAR && scc / changedCount >= LOCAL_TEXTURE_VAR) {
                val corr = sbc / sqrt(sbb * scc)
                if (corr >= LOCAL_CORR_THRESHOLD) {
                    val aLoc = (sbc / sbb).coerceIn(MIN_GAIN, MAX_GAIN)
                    val dLoc = mc - aLoc * mb
                    var stillChanged = 0
                    for (i in 0 until CELLS) if (changedMask[i]) {
                        if (abs(residual(bg[i], cur[i], aLoc, dLoc)) > threshold) stillChanged++
                    }
                    if (stillChanged.toDouble() / changedCount < LOCAL_AFFINE_MAX_CHANGED) return true
                }
            }
        }

        // 2. Smooth log-ratio field: cur/bg cancels underlying surface edges, so a directional lamp or
        //    light cone stays smooth even across doorways/furniture, while an object creates sharp steps.
        //    Boundary cells (bordering unchanged cells) are also checked separately so a large flat
        //    interior (e.g. a close person entering from an edge) cannot dilute a sharp outline.
        for (i in 0 until CELLS) {
            val r = ln((max(cur[i], 0.0) + LOG_EPS) / (max(bg[i], 0.0) + LOG_EPS))
            rho[i] = r
            scratch[i] = r
        }
        Arrays.sort(scratch, 0, CELLS)
        val bgRho = scratch[CELLS / 2]

        var maxAbs = 0.0
        var gradSum = 0.0
        var k = 0
        var bSum = 0.0
        var bk = 0
        for (y in 0 until GRID_H) {
            val row = y * GRID_W
            for (x in 0 until GRID_W) {
                val i = row + x
                if (!changedMask[i]) continue
                val ar = abs(rho[i] - bgRho)
                if (ar > maxAbs) maxAbs = ar
                var g = 0.0
                var bStep = 0.0
                var onBoundary = false
                if (x > 0) {
                    val ni = i - 1
                    val step = abs(rho[i] - rho[ni])
                    if (step > g) g = step
                    if (!changedMask[ni]) { onBoundary = true; if (step > bStep) bStep = step }
                }
                if (x + 1 < GRID_W) {
                    val ni = i + 1
                    val step = abs(rho[i] - rho[ni])
                    if (step > g) g = step
                    if (!changedMask[ni]) { onBoundary = true; if (step > bStep) bStep = step }
                }
                if (y > 0) {
                    val ni = i - GRID_W
                    val step = abs(rho[i] - rho[ni])
                    if (step > g) g = step
                    if (!changedMask[ni]) { onBoundary = true; if (step > bStep) bStep = step }
                }
                if (y + 1 < GRID_H) {
                    val ni = i + GRID_W
                    val step = abs(rho[i] - rho[ni])
                    if (step > g) g = step
                    if (!changedMask[ni]) { onBoundary = true; if (step > bStep) bStep = step }
                }
                scratch[k++] = g
                gradSum += g
                if (onBoundary) {
                    boundaryScratch[bk++] = bStep
                    bSum += bStep
                }
            }
        }
        if (k == 0 || maxAbs <= 1e-6) return false
        Arrays.sort(scratch, 0, k)
        val p90 = scratch[(k * 9) / 10]
        val meanGrad = gradSum / k
        if (p90 >= SMOOTH_P90_RATIO * maxAbs || meanGrad >= SMOOTH_MEAN_RATIO * maxAbs) return false
        if (bk > 0) {
            Arrays.sort(boundaryScratch, 0, bk)
            val bp75 = boundaryScratch[(bk * 3) / 4]
            val bMean = bSum / bk
            if (bp75 >= SMOOTH_BOUNDARY_P75_RATIO * maxAbs || bMean >= SMOOTH_BOUNDARY_MEAN_RATIO * maxAbs) return false
        }
        return true
    }

    private fun endIfIdle(nowMs: Long) {
        if (active && nowMs - lastPositiveMs >= holdMs) { active = false; onMotion(false) }
    }
}
