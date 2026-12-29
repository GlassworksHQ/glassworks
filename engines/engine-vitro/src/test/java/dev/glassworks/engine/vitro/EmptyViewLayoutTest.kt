/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Application
import android.view.View
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.CardRouter
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.parity.ParityViews
import dev.glassworks.engine.vitro.ui.BadgePill
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.SectionsViewLayout
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.engine.vitro.ui.isMasonry
import org.json.JSONObject
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class EmptyViewLayoutTest {
    private val store = EntityStore().apply { putLocal(EntityState("light.a", "on", emptyMap())) }
    private val page by lazy { VitroView(RuntimeEnvironment.getApplication(), store, 0) }
    private val ctx by lazy { testContext(page.context, store, session = page.useTestSession()) }

    private fun tree(json: String): List<View> {
        val view = LovelaceParser.parseView(0, JSONObject(json))
        val root = page.buildViewTree(view, ctx)
        root.measure(View.MeasureSpec.makeMeasureSpec(640, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(480, View.MeasureSpec.EXACTLY))
        root.layout(0, 0, 640, 480)
        return ParityViews.all(root).toList()
    }

    @Test
    fun emptySectionsDoNotExposeImportedCardsOutsideTheEditor() {
        val json = """{"type":"sections","sections":[],"cards":[{"type":"tile","entity":"light.a"}]}"""
        val views = tree(json)
        assertFalse(views.any { it is CardSurface })
        assertTrue(views.any { it is SectionsViewLayout })
        val view = LovelaceParser.parseView(0, JSONObject(json))
        assertTrue(CardRouter.viewRoots(view).isEmpty())
        assertFalse(page.isMasonry(view))
    }

    @Test
    fun anEmptyPanelHasNoBadgeToTap() {
        val json = """{"type":"panel","cards":[],"badges":["light.a"]}"""
        assertFalse(tree(json).any { it is BadgePill })
        assertFalse(page.isMasonry(LovelaceParser.parseView(0, JSONObject(json))))
        assertTrue(tree("""{"cards":[],"badges":["light.a"]}""").any { it is BadgePill })
    }
}
