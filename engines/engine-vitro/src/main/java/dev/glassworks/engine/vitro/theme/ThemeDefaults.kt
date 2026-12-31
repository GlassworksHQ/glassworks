/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.theme

/**
 * The default of every theme color Vitro reads, in light and dark mode: the one copy of them (#3050).
 *
 * [HA] holds HA's own value for each name, as its page computes it with the default theme at the pinned frontend
 * (`ha-root-vars.json`, frontend 20261125.5). ThemeDefaultsTest checks each one against [HaRootVars], so a pin bump
 * that moves one fails there. [OWN] holds the few names HA's page doesn't declare, which Vitro gives a value of its own.
 *
 * [ThemeResolver.resolve] starts every theme from these, with HA's own declaration where its page has one
 * (`var(--ha-color-primary-40)`), so a theme that moves the name it follows moves this one too.
 * [ResolvedTheme.color] falls back to them when a theme's value isn't a color.
 */
internal object ThemeDefaults {
    /** HA's values: name (no `--`) to its light and its dark value. */
    private val HA: Map<String, Pair<String, String>> = linkedMapOf(
        "primary-color" to ("#009ac7" to "#009ac7"),
        "accent-color" to ("#ff9800" to "#ff9800"),
        "primary-background-color" to ("#fafafa" to "#111111"),
        "secondary-background-color" to ("#e5e5e5" to "#282828"),
        "card-background-color" to ("#ffffff" to "#1c1c1c"),
        "clear-background-color" to ("#ffffff" to "#111111"),
        "primary-text-color" to ("#141414" to "#e1e1e1"),
        "secondary-text-color" to ("#5e5e5e" to "#9b9b9b"),
        "text-primary-color" to ("#ffffff" to "#ffffff"),
        "text-light-primary-color" to ("#212121" to "#212121"),
        "disabled-text-color" to ("#bdbdbd" to "#6f6f6f"),
        "history-unknown-color" to ("#606060" to "#606060"),
        "disabled-color" to ("#bdbdbd" to "#464646"),
        "divider-color" to ("#0000001f" to "#e1e1e11f"),
        // A light's ring: `var(--scrollbar-thumb-color)`.
        "slider-track-color" to ("#c2c2c2" to "#6e6e6e"),
        "scrollbar-thumb-color" to ("#c2c2c2" to "#6e6e6e"),
        "table-header-background-color" to ("#f5f5f5" to "#ffffff0d"),
        "light-primary-color" to ("#b3e5fc" to "#b3e5fc"),
        "error-color" to ("#db4437" to "#db4437"),
        "warning-color" to ("#ffa600" to "#ffa600"),
        "success-color" to ("#43a047" to "#43a047"),
        "info-color" to ("#039be5" to "#039be5"),
        // ha-label-badge's (a picture-elements state badge, #3331): the card's fill, the text at 80 %, error and info.
        "label-badge-background-color" to ("#ffffff" to "#1c1c1c"),
        "label-badge-text-color" to ("#212121cc" to "#e1e1e1cc"),
        "label-badge-red" to ("#db4437" to "#db4437"),
        "label-badge-blue" to ("#039be5" to "#039be5"),
        "red-color" to ("#f44336" to "#f44336"),
        "green-color" to ("#4caf50" to "#4caf50"),
        "orange-color" to ("#ff9800" to "#ff9800"),
        "teal-color" to ("#009688" to "#009688"),
        "light-blue-color" to ("#03a9f4" to "#03a9f4"),
        "energy-grid-consumption-color" to ("#488fc2" to "#488fc2"),
        "energy-grid-return-color" to ("#8353d1" to "#a280db"),
        "energy-solar-color" to ("#ff9800" to "#ff9800"),
        "energy-non-fossil-color" to ("#0f9d58" to "#0f9d58"),
        "energy-battery-out-color" to ("#4db6ac" to "#4db6ac"),
        "energy-battery-in-color" to ("#f06292" to "#f06292"),
        "energy-gas-color" to ("#8e021b" to "#8e021b"),
        "energy-water-color" to ("#00bcd4" to "#00bcd4"),
        "state-icon-color" to ("#44739e" to "#44739e"),
        "state-inactive-color" to ("#9e9e9e" to "#9e9e9e"),
        "state-light-active-color" to ("#ffc107" to "#ffc107"),
        "state-switch-active-color" to ("#ffc107" to "#ffc107"),
        "state-binary_sensor-active-color" to ("#ffc107" to "#ffc107"),
        "state-fan-active-color" to ("#00bcd4" to "#00bcd4"),
        "state-cover-active-color" to ("#2196f3" to "#2196f3"),
        "state-person-home-color" to ("#4caf50" to "#4caf50"),
        "mdc-select-label-ink-color" to ("#00000099" to "#ffffff99"),
        "state-climate-heat-color" to ("#ff6f22" to "#ff6f22"),
        "state-climate-cool-color" to ("#2196f3" to "#2196f3"),
        "state-climate-dry-color" to ("#ff9800" to "#ff9800"),
        "state-climate-fan_only-color" to ("#00bcd4" to "#00bcd4"),
        "state-humidifier-on-color" to ("#2196f3" to "#2196f3"),
        "ha-color-neutral-10" to ("#202020" to "#202020"),
        "ha-color-neutral-50" to ("#7a7a7a" to "#7a7a7a"),
        "ha-color-neutral-60" to ("#989898" to "#989898"),
        "ha-color-red-60" to ("#f3676c" to "#f3676c"),
        "ha-color-green-60" to ("#00ac49" to "#00ac49"),
        "ha-color-focus" to ("#989898" to "#989898"),
        "ha-color-text-secondary" to ("#5e5e5e" to "#cccccc"),
        "ha-color-surface-default" to ("#ffffff" to "#202020"),
        "ha-color-surface-low" to ("#f3f3f3" to "#141414"),
        "ha-color-shadow-scrollable-fade" to ("#00000014" to "#00000014"),
        "ha-color-form-background" to ("#f3f3f3" to "#363636"),
        "ha-color-form-background-disabled" to ("#cccccc" to "#363636"),
        "ha-color-border-neutral-quiet" to ("#e6e6e6" to "#5e5e5e"),
        "ha-color-border-neutral-normal" to ("#989898" to "#7a7a7a"),
        "ha-color-border-neutral-loud" to ("#5e5e5e" to "#b1b1b1"),
        "ha-color-border-primary-loud" to ("#009ac7" to "#009ac7"),
        "ha-color-border-success-loud" to ("#036730" to "#036730"),
        "ha-color-border-warning-loud" to ("#9d3800" to "#c94e00"),
        "ha-color-border-danger-normal" to ("#fd8f90" to "#dc3146"),
        "ha-color-border-danger-loud" to ("#b30532" to "#dc3146"),
        "ha-color-fill-neutral-quiet-resting" to ("#f3f3f3" to "#141414"),
        "ha-color-fill-neutral-quiet-hover" to ("#e6e6e6" to "#202020"),
        "ha-color-fill-neutral-normal-resting" to ("#e6e6e6" to "#202020"),
        "ha-color-fill-neutral-normal-hover" to ("#cccccc" to "#363636"),
        "ha-color-fill-neutral-loud-resting" to ("#5e5e5e" to "#989898"),
        "ha-color-fill-primary-quiet-resting" to ("#eff9fe" to "#001721"),
        "ha-color-fill-primary-quiet-hover" to ("#dff3fc" to "#002e3e"),
        "ha-color-fill-primary-quiet-active" to ("#eff9fe" to "#001721"),
        "ha-color-fill-primary-normal-resting" to ("#dff3fc" to "#002e3e"),
        "ha-color-fill-primary-normal-hover" to ("#b9e6fc" to "#004156"),
        "ha-color-fill-primary-loud-resting" to ("#009ac7" to "#009ac7"),
        "ha-color-fill-disabled-quiet-resting" to ("#f3f3f3" to "#202020"),
        "ha-color-fill-disabled-normal-resting" to ("#f3f3f3" to "#363636"),
        "ha-color-fill-disabled-loud-resting" to ("#cccccc" to "#4a4a4a"),
        "ha-color-fill-success-quiet-resting" to ("#e3f9e3" to "#031608"),
        "ha-color-fill-success-normal-resting" to ("#c2f2c1" to "#052310"),
        "ha-color-fill-success-loud-resting" to ("#00883c" to "#036730"),
        "ha-color-fill-warning-quiet-resting" to ("#fff0e4" to "#280700"),
        "ha-color-fill-warning-normal-resting" to ("#ffe0c8" to "#3b0f00"),
        "ha-color-fill-warning-loud-resting" to ("#ff9342" to "#9d3800"),
        "ha-color-fill-danger-normal-resting" to ("#ffdedc" to "#3e0913"),
        "ha-color-fill-danger-loud-resting" to ("#dc3146" to "#b30532"),
        "ha-color-on-neutral-quiet" to ("#7a7a7a" to "#b1b1b1"),
        "ha-color-on-neutral-normal" to ("#5e5e5e" to "#989898"),
        "ha-color-on-neutral-loud" to ("#ffffff" to "#ffffff"),
        "ha-color-on-primary-quiet" to ("#18bcf2" to "#7bd4fb"),
        "ha-color-on-primary-normal" to ("#009ac7" to "#37c8fd"),
        "ha-color-on-primary-loud" to ("#ffffff" to "#ffffff"),
        "white-color" to ("#ffffff" to "#ffffff"),
        "ha-color-on-disabled-quiet" to ("#cccccc" to "#5e5e5e"),
        "ha-color-on-disabled-normal" to ("#b1b1b1" to "#7a7a7a"),
        "ha-color-on-disabled-loud" to ("#f3f3f3" to "#7a7a7a"),
        "ha-color-on-danger-quiet" to ("#dc3146" to "#fd8f90"),
        "ha-color-on-danger-normal" to ("#b30532" to "#f3676c"),
        "ha-color-on-danger-loud" to ("#ffffff" to "#ffffff"),
        "ha-color-on-success-quiet" to ("#00883c" to "#5dc36f"),
        "ha-color-on-success-normal" to ("#036730" to "#00ac49"),
        "ha-color-on-success-loud" to ("#ffffff" to "#ffffff"),
        "ha-color-on-warning-quiet" to ("#c94e00" to "#ff9342"),
        "ha-color-on-warning-normal" to ("#9d3800" to "#f36d00"),
        "ha-color-on-warning-loud" to ("#ffffff" to "#ffffff"),
        "rgb-primary-color" to ("0, 154, 199" to "0, 154, 199"),
        "rgb-accent-color" to ("255, 152, 0" to "255, 152, 0"),
        "rgb-primary-text-color" to ("33, 33, 33" to "225,225,225"),
        "rgb-card-background-color" to ("255, 255, 255" to "28,28,28"),
    )

    /**
     * Names HA's page doesn't declare: the card's own CSS defaults, and the active color of a sensor. And 2027.1's color of heat, until the
     * pinned frontend has it. And its YAML editor's, of
     * which it declares the dark ones alone (color.globals.ts; [HaRootVars] leaves them out): light has codemirror.ts's own.
     */
    private val OWN: Map<String, Pair<String, String>> = linkedMapOf(
        "ha-card-background" to ("var(--card-background-color)" to "var(--card-background-color)"),
        "ha-card-border-width" to ("1px" to "1px"),
        "ha-card-border-radius" to ("12px" to "12px"),
        "state-sensor-active-color" to ("#2196f3" to "#2196f3"),
        "energy-heat-color" to ("#e65100" to "#e65100"),
        "codemirror-property" to ("#990055" to "#c792ea"),
        "codemirror-def" to ("#8da6ce" to "#82aaff"),
        "codemirror-string" to ("#0077aa" to "#c3e88d"),
        "codemirror-number" to ("#ca7841" to "#ff5370"),
        "codemirror-atom" to ("#ff9900" to "#f78c6c"),
        "codemirror-operator" to ("#cda869" to "#89ddff"),
    )

    /** [OWN]'s names, for the test that HA's page declares none of them. */
    internal val ownNames: Set<String> get() = OWN.keys

    private val light: Map<String, String> = (HA + OWN).mapValues { it.value.first }
    private val dark: Map<String, String> = (HA + OWN).mapValues { it.value.second }

    /** HA's names and their values in [dark] mode or light. */
    internal fun ha(dark: Boolean): Map<String, String> = HA.mapValues { if (dark) it.value.second else it.value.first }

    /** Every default in [dark] mode or light, name (no `--`) to value. */
    fun of(dark: Boolean): Map<String, String> = if (dark) this.dark else light

    private val lightColors: Map<String, Int> by lazy { colors(light) }
    private val darkColors: Map<String, Int> by lazy { colors(dark) }

    private fun colors(values: Map<String, String>): Map<String, Int> {
        val out = HashMap<String, Int>(values.size * 2)
        for ((k, v) in values) ThemeResolver.parseColor(ThemeResolver.resolveValue(v, values, 0))?.let { out[k] = it }
        return out
    }

    /** The default of [name] in [dark] mode or light as a color; null for a name with no default color. */
    fun color(name: String, dark: Boolean): Int? = (if (dark) darkColors else lightColors)[name]
}
