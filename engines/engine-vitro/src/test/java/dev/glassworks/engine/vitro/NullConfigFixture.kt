/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.view.View
import android.view.ViewGroup
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.robolectric.Robolectric
import org.robolectric.shadows.ShadowLooper

/**
 * What the null-config tests (#1659: [NullConfigKeysTest], [NullConfigNamesTest]) share: configs that read a JSON null
 * as a panel does ([android]: Android's org.json reads it as the text "null", where the host JVM's hides the bug), a
 * card context on a local store, and a card laid out at a width with its views walked.
 */
abstract class NullConfigFixture {
    protected val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    protected val store = EntityStore()

    /** Where the cards navigated to (`navigate` and `url` actions alike). */
    protected val navigated = ArrayList<String>()

    @After fun forgetDisplay() = HaDisplay.reset()

    protected fun ctx() = VitroCardContext(
        context = activity, haBase = FakeHaServer.BASE, store = store,
        theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
        accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> }, navigate = { navigated += it }, openMoreInfo = {},
        fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
    )

    /** [json] with every object, at every depth, reading a JSON null as Android's org.json does. */
    protected fun android(json: String): JSONObject = deep(JSONObject(json)) as JSONObject

    private fun deep(v: Any?): Any? = when (v) {
        is JSONObject -> AndroidJson().also { o -> v.keys().forEach { k -> o.put(k, deep(v.get(k))) } }
        is JSONArray -> JSONArray().also { a -> for (i in 0 until v.length()) a.put(deep(v.get(i))) }
        else -> v
    }

    /** A card config of [json], read as a panel reads it ([android]). */
    protected fun card(json: String) = CardConfig(JSONObject(json).getString("type"), android(json))

    /** [v] on screen, measured and laid out [w] px wide. */
    protected fun lay(v: View, w: Int = 400): View {
        activity.setContentView(v)
        ShadowLooper.idleMainLooper()
        v.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        v.layout(0, 0, w, v.measuredHeight)
        return v
    }

    /** [v] and every view under it, depth first. */
    protected fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    /** An entity in the local store. */
    protected fun put(id: String, state: String, vararg attrs: Pair<String, Any>) = store.putLocal(EntityState(id, state, mapOf(*attrs)))
}
