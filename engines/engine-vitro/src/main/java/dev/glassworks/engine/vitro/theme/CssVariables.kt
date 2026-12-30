/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.theme

/** A computed layer of CSS custom properties. A missing entry inherits. An invalid one masks the parent. */
internal class CssVariables(
    private val around: Map<String, String>,
    private val own: Map<String, String>,
) : AbstractMap<String, String>() {
    override fun get(key: String): String? = (own[key] ?: around[key])?.takeUnless { it.equals("initial", true) }
    override fun containsKey(key: String) = get(key) != null
    override val entries get() = (around + own).filterValues { !it.equals("initial", true) }.entries

    /** The value above the theme, including an explicit mask. */
    fun local(name: String): String? = own[name] ?: (around as? CssVariables)?.local(name)

    /** Inherited custom properties above the theme for a child CSS cascade. A null masks the theme. */
    fun copyLocalInto(out: MutableMap<String, String?>) {
        (around as? CssVariables)?.copyLocalInto(out)
        for ((name, value) in own) out[name] = value.takeUnless { it.equals("initial", true) }
    }

    /** A theme already paints its own declarations. Only a different value needs an overlay. */
    fun shape(name: String, base: ResolvedTheme): String? =
        local(name)?.takeUnless { it == base.vars[name] && name !in base.cardShape }

    /** Only reads of outer values reach this map. A local declaration can hide an outer name completely. */
    class Reads(private val source: Map<String, String>) : Map<String, String> by source {
        val inputs = mutableMapOf<String, String?>()
        override fun get(key: String): String? = source[key].also { inputs[key] = it }
        override fun containsKey(key: String) = get(key) != null
    }

    companion object {
        fun declared(name: String, declarations: Map<String, String>) =
            name !in ThemeDefaults.ownNames || name in declarations

        /** A renderer default does not satisfy var(). An explicit value equal to it still does. */
        fun page(vars: Map<String, String>, theme: ResolvedTheme?): Map<String, String> {
            if (vars is CssVariables || theme == null) return vars
            if (vars === theme.vars) return theme.elementInputs
            return CssVariables(theme.elementInputs, vars.filter { (name, value) ->
                declared(name, theme.themeDeclared) || value != theme.vars[name]
            })
        }

        fun cascade(parent: Map<String, String>, rules: Map<String, String>, theme: Boolean = false): Map<String, String> {
            if (rules.isEmpty() || !theme && rules.values.none(CssVarCalls::contains)) return rules
            val invalid = ThemeResolver.invalidNames(rules) { it in parent }
            val raw = CssVariables(parent, if (invalid.isEmpty()) rules else rules.mapValues { (k, v) ->
                if (k in invalid) "initial" else v
            })
            return rules.mapValues { (name, _) ->
                val value = raw[name]?.let { ThemeResolver.resolveValue(it, raw, 0) } ?: return@mapValues "initial"
                if (theme) CssColorFrom.fillIn(value) else value
            }
        }
    }
}
