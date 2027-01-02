/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.LovelaceResource
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.CardScope
import dev.glassworks.engine.vitro.ui.ViewBuildTag
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroFontContext
import dev.glassworks.engine.vitro.ui.VitroFonts
import dev.glassworks.engine.vitro.ui.VitroSession
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.lang.reflect.Method
import java.lang.reflect.Modifier

/**
 * [VitroCardContext] is its [VitroSession] (the page's) and its [CardScope] (the card's), and nothing else: every
 * property reads through to one of them, so a copy for a card ([VitroCardContext.withFontFamily]) can't leave a field
 * behind. A field added to the context itself fails here: it belongs in the session or the scope.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class VitroCardContextShapeTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }

    /** The per-view hooks: the context binds them to its scope's [ViewBuildTag], so they are new functions, not the session's. */
    private val bound = setOf("watchAllEntities", "needsFrontend", "islandCardSize", "islandFailed")

    private val seen = ArrayList<Pair<String, ViewBuildTag>>()

    private val unscoped = mutableListOf<String>()
    private val reads = mutableListOf<Pair<ViewBuildTag, String>>()

    private fun session() = VitroSession(
        haBase = "http://192.0.2.1:8123",
        store = EntityStore(),
        accessToken = { null },
        callService = { _, _, _, _ -> },
        navigate = {},
        openMoreInfo = {},
        fetchHistory = { _, _, _ -> },
        subscribeTemplate = { _, _ -> {} },
        touch = false,
        watchEntity = { id -> unscoped += id },
        watchViewEntities = { tag, ids -> ids.forEach { reads += tag to it } },
        watchAllEntities = { tag -> seen += "watchAllEntities" to tag },
        needsFrontend = { tag, _, _, _ -> seen += "needsFrontend" to tag },
        islandCardSize = { tag, _, _ -> seen += "islandCardSize" to tag },
        islandFailed = { tag, _, _ -> seen += "islandFailed" to tag },
    )

    private fun scope() = CardScope(
        context = activity,
        theme = ThemeResolver.resolve(ThemeCatalog(), true),
        build = ViewBuildTag(listOf(LovelaceResource("/local/card.js", "module")), viewIndex = 2, walkGen = 3, serverGen = 4),
        cardVars = mapOf("x" to "1"),
        cardLayout = "grid",
        viewType = "sections",
    )

    private fun Method.isGetter() = parameterCount == 0 && !Modifier.isStatic(modifiers) && !isSynthetic &&
        (name.startsWith("get") || name.startsWith("is")) && returnType != Void.TYPE

    /** The Kotlin property a getter reads (`getFoo$engine_vitro_debug` → `foo`). */
    private fun Method.property(): String {
        val bare = name.substringBefore('$')
        return if (bare.startsWith("is")) bare else bare.removePrefix("get").replaceFirstChar { it.lowercaseChar() }
    }

    private fun Any.getter(property: String): Method? = javaClass.methods.firstOrNull { it.isGetter() && it.property() == property }

    @Test
    fun aContextHoldsNothingButItsSessionAndItsScope() {
        val fields = VitroCardContext::class.java.declaredFields
            .filterNot { Modifier.isStatic(it.modifiers) || it.isSynthetic }
            .map { it.name }
            .toSet()
        assertEquals("VitroCardContext's fields (anything else goes in VitroSession or CardScope)", setOf("session", "scope"), fields)
    }

    @Test
    fun everyPropertyReadsThroughToTheSessionOrTheScope() {
        val session = session()
        val scope = scope()
        val ctx = VitroCardContext(session, scope)
        val getters = VitroCardContext::class.java.declaredMethods.filter { it.isGetter() && it.property() !in setOf("session", "scope") }
        assertTrue("found the context's properties", getters.size > 40)
        for (g in getters) {
            val name = g.property()
            if (name in bound) {
                assertNotNull("${g.name} is a session hook", session.getter(name))
                continue
            }
            val source = listOf(session, scope, scope.build).firstOrNull { it.getter(name) != null }
            assertNotNull("VitroCardContext.$name reads through to the session or the scope", source)
            val expected = source!!.getter(name)!!.invoke(source)
            val actual = g.invoke(ctx)
            if (g.returnType.isPrimitive) {
                assertEquals("VitroCardContext.$name", expected, actual)
            } else {
                assertSame("VitroCardContext.$name", expected, actual)
            }
        }
    }

    @Test
    fun theCardsStateIsSetOnItsScope() {
        val scope = scope()
        val ctx = VitroCardContext(session(), scope)
        ctx.cardVars = mapOf("y" to "2")
        ctx.cardLayout = null
        ctx.viewType = "masonry"
        assertEquals(mapOf("y" to "2"), scope.cardVars)
        assertEquals(null, scope.cardLayout)
        assertEquals("masonry", scope.viewType)
    }

    @Test
    fun theViewHooksTellTheSessionWhichViewBuildTheCardIsOf() {
        val scope = scope()
        val card = CardConfig("custom:x", JSONObject("""{"type": "custom:x"}"""))
        for (ctx in listOf(VitroCardContext(session(), scope), VitroCardContext(session(), scope).withFontFamily("serif"))) {
            seen.clear()
            ctx.watchAllEntities()
            ctx.needsFrontend(card, listOf("ha-icon"), listOf("custom:x"))
            ctx.islandCardSize(card, 2.0)
            ctx.islandFailed(card, "reason")
            assertEquals(bound.map { it to scope.build }.toSet(), seen.toSet())
            assertEquals(4, seen.size)
        }
    }

    @Test
    fun runtimeReadsUseTheCardsOwnViewEvenWhenAnotherSharesItsSession() {
        val session = session()
        val first = scope()
        val other = first.copy(build = first.build.copy(viewIndex = 4))
        val card = VitroCardContext(session, first).withFontFamily("serif")
        VitroCardContext(session, other).watchEntity("sensor.garden")
        card.watchEntity("sensor.kitchen")
        VitroCardContext(session, first.copy(build = ViewBuildTag())).watchEntity("sensor.hall")
        assertEquals(listOf(other.build to "sensor.garden", first.build to "sensor.kitchen"), reads)
        assertEquals(listOf("sensor.hall"), unscoped)
    }

    @Test
    fun aFontCopyKeepsTheSessionAndTheBuild() {
        val ctx = VitroCardContext(session(), scope())
        val copy = ctx.withFontFamily("Pacifico")
        assertSame(ctx.session, copy.session)
        assertSame(ctx.scope.build, copy.scope.build)
        assertSame(ctx.main, copy.main)
        assertEquals("Pacifico", (copy.context as VitroFontContext).fontFamily)
        assertEquals(ctx.scope.copy(context = copy.context), copy.scope)
    }

    @Test
    fun aCardUnderACardOfTheSameFontAddsNoWrapper() {
        // A card-mod font inside a card of the same font: one VitroFontContext, not a chain of them.
        val ctx = VitroCardContext(session(), scope()).withFontFamily("Pacifico")
        assertSame(ctx, ctx.withFontFamily("Pacifico"))
        assertSame(ctx.scope, ctx.scope.withFontFamily("Pacifico"))
        // Another font wraps again; the page's own font (no card set it) is never taken for a card's.
        val other = ctx.withFontFamily("Lobster")
        assertEquals("Lobster", (other.context as VitroFontContext).fontFamily)
        val plain = VitroCardContext(session(), scope())
        assertTrue(plain.withFontFamily(VitroFonts.familyOf(activity)).context is VitroFontContext)
    }

    @Test
    fun aViewBuildTagNeedsNoResources() {
        assertEquals(emptyList<LovelaceResource>(), ViewBuildTag(viewIndex = 1).resources)
    }

    @Test
    fun theScopesCopiesChangeOnlyWhatTheyName() {
        val scope = scope()
        val dark = ThemeResolver.resolve(ThemeCatalog(), false)
        assertEquals(scope.copy(theme = dark), scope.withTheme(dark))
        val child = scope.forChild(mapOf("z" to "3"), null)
        assertEquals(scope.copy(cardVars = mapOf("z" to "3"), cardLayout = null), child)
        assertEquals(mapOf("x" to "1"), scope.cardVars)
    }
}
