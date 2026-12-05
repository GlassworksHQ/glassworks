package dev.glassworks.timers

import android.graphics.Color
import dev.glassworks.theme.Themes

/**
 * The timers' colors in a theme: the theme's two lights run along the edge beam and progress bars/rings (a to b),
 * the glass surface tints from the theme's [Themes.Palette.ground] (opaque/near-opaque, no blur on the S1), and
 * text takes contrast-verified ink. Amber stays the last 10 seconds' color in every theme: it is a status color, as
 * green (done) and rose (errors) are. On a light ground the edge lights and amber text are darkened until they read
 * ([Themes.Palette.readable]).
 */
class TimerLook(val palette: Themes.Palette) {
    val light = !palette.darkGround

    /** The theme's two lights. */
    val a = palette.a
    val b = palette.b

    /**
     * Edge-glow colors (shared EdgeGlow.profile rules): on dark grounds the lights add directly; on light grounds
     * they draw over and are darkened until they reach 3:1 against the ground.
     */
    val glowA = if (light) palette.readable(a, 3.0) else a
    val glowB = if (light) palette.readable(b, 3.0) else b
    val glowAmber = if (light) palette.readable(AMBER, 3.0) else AMBER
    val glowHot = if (light) palette.readable(Themes.mix(a, b, 0.5f), 3.0) else Color.WHITE

    /** Text on the ground: the ground's ink, then muted and faint mixes of it toward the ground. */
    val ink = palette.ink
    val mu = Themes.mix(ink, palette.ground, 0.35f)
    val fa = Themes.mix(ink, palette.ground, 0.58f)

    /**
     * The glass the pills, orbs, board, chip and peek are made of: tinted from [palette.ground] so Dune stays warm,
     * Aurora stays teal-tinted, Dusk stays indigo-tinted, and Home Assistant / Custom match the dashboard. Near the
     * mid-gray light/dark boundary, the tint stays restrained so text on the glass keeps full WCAG contrast.
     */
    val glass = glassFor(palette, light)

    /**
     * Text on the [glass] (the digits, labels, board rows, chip): the ink that suits the glass itself. Guaranteed to
     * meet 4.5:1 even on unusual mid-gray custom grounds.
     */
    val glassInk = if (light) Themes.INK_DARK else Themes.INK_LIGHT
    val glassMu = readableOn(Themes.mix(glassInk, glass, 0.35f), glass, 4.5)
    val glassFa = Themes.mix(glassInk, glass, 0.56f)

    /** A 1 dp rim on the glass. */
    val edge = withAlpha(glassInk, if (light) 0.12f else 0.14f)

    /** The track under progress arcs and bars. */
    val track = withAlpha(glassInk, if (light) 0.10f else 0.12f)

    /** The top highlight on the chip's glass. */
    val sheen = if (light) Color.argb(150, 255, 255, 255) else Color.argb(15, 255, 255, 255)

    /** The Edge Glow Timer Done caption card fill: dense theme ground so busy dashboard text never bleeds through. */
    val caption = withAlpha(palette.ground, if (light) 0.94f else 0.92f)
    val captionEdge = Themes.mix(palette.ground, ink, 0.12f)

    /** The name tag's and the drag tag's pill: the ground, nearly opaque. */
    val tag = withAlpha(palette.ground, if (light) 0.92f else 0.84f)

    /** The dark round under each orb (Orb mode) that keeps it apart from a busy page: the ground. */
    val halo = palette.ground and 0xffffff

    /** The last 10 seconds: amber on the ring/bar, and amber text that reads on the ground or glass. */
    val hotRing = AMBER
    val hotText = palette.readable(AMBER, 4.5)
    val hotGlassText = readableOn(AMBER, glass, 4.5)

    /** The last 10 seconds' digits, large and on the [glass]: amber that reads there. */
    val hotDigits = readableOn(AMBER, glass, 3.0)

    /** Light a where it is drawn on the ground (the drag guide's target), made to read there. */
    val accent = palette.readable(palette.a, 3.0)

    /** Light a where it is drawn on the [glass] (the chip's arrow, the peek's arc), made to read there. */
    val glassAccent = readableOn(palette.a, glass, 3.0)

    /** Progress bar accents verified against [glass] (3:1): stays visible even on custom mid-gray grounds. */
    val glassProgressA = glassAccent
    val glassProgressB = readableOn(palette.b, glass, 3.0)
    val glassHotBar = hotDigits

    /** The guide's veil over the page while the group is dragged. */
    val veil = withAlpha(palette.ground, if (light) 0.55f else 0.42f)

    companion object {
        const val AMBER = 0xfffbbf24.toInt()
        const val AMBER_DEEP = 0xfff59e0b.toInt()

        /** Glassworks, dark: the default. */
        val DEFAULT = TimerLook(Themes.DEFAULT.palette)

        fun withAlpha(c: Int, a: Float) = (c and 0x00ffffff) or ((a.coerceIn(0f, 1f) * 255).toInt() shl 24)

        /** [c] if it reads on [bg] at [min]:1, else mixed toward black or white (whichever [bg] wants) until it does. */
        fun readableOn(c: Int, bg: Int, min: Double): Int {
            if (Themes.contrast(c, bg) >= min) return c
            val ink = if (Themes.contrast(Themes.INK_DARK, bg) >= Themes.contrast(Themes.INK_LIGHT, bg)) Themes.INK_DARK else Themes.INK_LIGHT
            for (k in 1..20) { val m = Themes.mix(c, ink, k / 20f); if (Themes.contrast(m, bg) >= min) return m }
            return ink
        }

        private fun glassFor(palette: Themes.Palette, light: Boolean): Int {
            val lum = Themes.luminance(palette.ground)
            return if (light) {
                if (lum >= 0.65) Themes.mix(palette.ground, Color.WHITE, 0.62f)
                else Themes.mix(Color.rgb(251, 251, 252), palette.ground, 0.14f)
            } else {
                if (lum <= 0.05) Themes.mix(palette.ground, Color.WHITE, 0.045f)
                else Themes.mix(Color.rgb(15, 16, 21), palette.ground, 0.14f)
            }
        }
    }
}
