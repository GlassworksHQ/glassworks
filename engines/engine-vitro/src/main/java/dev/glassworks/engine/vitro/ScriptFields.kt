/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.os.Handler
import android.util.JsonWriter
import dev.glassworks.engine.vitro.cards.MoreInfoScriptPresenter
import dev.glassworks.engine.vitro.ui.OpenWindows
import dev.glassworks.engine.vitro.ui.VitroSession
import dev.glassworks.engine.vitro.ui.VitroView
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.OutputStreamWriter
import java.lang.ref.WeakReference

/** One tile press, including the registry and service reads before More Info opens. */
internal class ScriptForms(private val main: Handler, private val currentUser: () -> String? = { null }) {
    var open: ((String, ScriptFields) -> Unit)? = null
    private var pending: ScriptFields? = null
    private var generation = 0
    private var owner: String? = null

    /** The view beside the page whose card asked; null: one of the page's. */
    private var asker: WeakReference<VitroView>? = null

    /** [covered]: Home Assistant's page is in front. [ordinary] opens its own dialog there, without the values. */
    fun bind(view: VitroView, signedIn: () -> Boolean, covered: () -> Boolean, ordinary: (String) -> Unit) {
        open = { id, fields ->
            when {
                !signedIn() -> fields.clear()
                covered() -> { fields.clear(); ordinary(id) }
                !view.moreInfoInFrontend(id, null, MoreInfoScriptPresenter.fieldsReason(), fields) -> fields.clear()
            }
        }
    }

    fun discard(request: Int) {
        if (request == generation) cancel()
    }

    // auth/current_user answers on every connection, sometimes during the very first lookup.
    fun userChanged() {
        val user = currentUser()
        if (user == null || (owner != null && owner != user)) cancel() else owner = user
    }

    /** [view] closes its More Info, shows another dashboard or goes. The page ends any request; a view beside it only its own. */
    fun leave(view: VitroView) {
        val beside = OpenWindows.beside(view.context)
        if (beside == null || beside === asker?.get()) cancel()
    }

    fun cancel() {
        generation++
        owner = null
        asker = null
        pending?.clear()
        pending = null
    }

    fun begin(id: String, data: Any?, beside: VitroView? = null): Int {
        cancel()
        owner = currentUser()
        asker = beside?.let(::WeakReference)
        pending = ScriptFields.capture(id, data)?.also { main.postDelayed(it::clear, 30_000L) }
        return generation
    }

    fun finish(request: Int, fields: JSONObject?, show: (ScriptFields?) -> Unit) {
        if (request != generation) return
        if (owner != null && owner != currentUser()) return cancel()
        val snapshot = pending
        pending = null
        cancel()
        show(snapshot?.declared(fields))
    }
}

/** Where a script tile's form opens: Home Assistant's page with the values, or its ordinary dialog when it's in front already. */
internal fun VitroSession.bindScriptForms(view: VitroView, signedIn: () -> Boolean, covered: () -> Boolean) =
    scriptForms.bind(view, signedIn, covered, openMoreInfo)

/** The port converts JSON objects to GeckoBundles, whose arrays must be homogeneous. Keep mixed selector
 * values in one bounded JSON string, consumed synchronously by the matching page port. */
internal class ScriptFields private constructor(val entity: String, private var encoded: String?) {
    override fun toString() = javaClass.simpleName
    fun clear() { encoded = null }
    fun take(): String? = encoded.also { clear() }

    fun declared(fields: JSONObject?): ScriptFields? {
        val json = take() ?: return null
        if (fields == null) return null
        val data = JSONObject(json)
        for (key in data.keys().asSequence().toList()) if (!fields.has(key)) data.remove(key)
        // With nothing left to fill in, the ordinary form opens with Home Assistant's defaults.
        if (data.length() == 0) return null
        encoded = encode(data)
        return takeIf { encoded != null }
    }

    companion object {
        fun capture(id: String, data: Any?) = (data as? JSONObject)?.let { encode(it) }?.let { ScriptFields(id, it) }

        // Keep in step with seedScriptForm. Reject the whole object before removing undeclared fields.
        private fun encode(data: JSONObject): String? {
            if (data.length() > 64) return null
            val bytes = ByteArrayOutputStream()
            val out = JsonWriter(OutputStreamWriter(bytes, Charsets.UTF_8))
            var remaining = 512
            var chars = 16_384
            fun fits(text: String): Boolean {
                chars -= text.length
                return chars >= 0 && Charsets.UTF_8.newEncoder().canEncode(text)
            }
            fun write(value: Any?, depth: Int): Boolean {
                if (--remaining < 0 || depth > 8) return false
                when {
                    value === JSONObject.NULL -> out.nullValue()
                    value is Boolean -> out.value(value)
                    value is String -> if (fits(value)) out.value(value) else return false
                    value is Byte || value is Short || value is Int || value is Long -> out.value((value as Number).toLong())
                    value is Double && value.isFinite() -> out.value(value)
                    value is Float && value.isFinite() -> out.value(value as Number)
                    value is JSONArray -> {
                        out.beginArray()
                        for (i in 0 until value.length()) if (!write(value.opt(i), depth + 1)) return false
                        out.endArray()
                    }
                    value is JSONObject -> {
                        out.beginObject()
                        for (key in value.keys()) {
                            if (!fits(key) || key == "__proto__" || key == "constructor" || key == "prototype") return false
                            out.name(key)
                            if (!write(value.opt(key), depth + 1)) return false
                        }
                        out.endObject()
                    }
                    else -> return false
                }
                return true
            }
            if (!write(data, 0)) return null
            out.close()
            return if (bytes.size() <= 16_384) String(bytes.toByteArray(), Charsets.UTF_8) else null
        }
    }
}

/** Gecko reads each key through JSONObject.get. Diagnostics must not stringify the port payload. */
internal class MoreInfoMessage : JSONObject() {
    override fun toString() = "${javaClass.simpleName}(${length()})"
    override fun toString(indentSpaces: Int) = toString()
}
