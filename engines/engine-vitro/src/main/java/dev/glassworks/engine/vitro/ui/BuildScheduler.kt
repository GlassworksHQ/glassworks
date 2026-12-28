/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.os.SystemClock
import android.util.Log
import android.view.View
import android.view.View.VISIBLE
import android.widget.FrameLayout
import dev.glassworks.engine.vitro.cards.CardSpecs
import dev.glassworks.engine.vitro.cards.HaMotion
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.CardRouter
import dev.glassworks.engine.vitro.model.DashboardConfig
import dev.glassworks.engine.vitro.model.ViewConfig
import dev.glassworks.engine.vitro.ui.LayerPool.CardLayerBudget
import dev.glassworks.engine.vitro.ui.VitroView.Companion.TAG

/**
 * A card of a masonry or sections view still to be added ([SlicedBuild]): [make] builds it, [place] puts it in its
 * column or grid section in place of the slot that held its place there. A card is placed in the chunk that makes it,
 * so it's never out of its view's tree: whatever it opens (an island's page, its subscriptions, a camera) goes with the
 * view. [joinsNext]: the next step's card shares a grid row with this one ([buildSectionsLayout]), so the same chunk
 * makes it, up to [BuildScheduler.JOINED_OVERRUN] budgets: a row whose height a card placed later changed would stretch
 * the cards placed before it in it again.
 */
internal class CardStep(
    val card: CardConfig,
    val make: () -> View,
    val place: (card: View) -> Unit,
    val joinsNext: Boolean = false,
    val firstScreen: Boolean = false,
)

/**
 * A masonry or sections view on screen whose cards below its first screen are still being added. Home Assistant's masonry
 * view (`hui-masonry-view.ts` `_createColumns`) puts its columns up first and adds every card in 16 ms slices with
 * a frame between, which on a panel draws the first screen over many frames and stretches the whole build.
 * Vitro builds the first screen in one pass instead ([buildMasonryLayout]: the cards whose column, decided from
 * the config, puts them within it by HA's card sizes), so the first frame shows it whole. Once that screen has
 * been drawn twice (it settles first: [BuildScheduler.postSlice]), it makes the rest in chunks of at most
 * [BuildScheduler.REST_SLICE_BUDGET_MS], one a frame, each after its frame has been drawn; a card that takes long to
 * make starts a chunk ([BuildScheduler.isHeavyCard]).
 * A chunk puts the cards it made in their columns, so the next frame lays out and draws those and no others, a
 * frame about the size of its chunk. (Keeping them all for one pass at the end made that one frame lay out and draw
 * the whole rest at once: 0.7-1.0 s on the S1.) A card placed later lays out none of the others again: it fills an
 * empty slot, and the cards above it keep their place and size. The finished view is the one a build in one go
 * makes, as every card's column is decided before any is built ([HaMasonry.place]). A sections view works the same way
 * ([buildSectionsLayout]): a card below the first screen holds its grid slot with a placeholder of the same span and
 * rows, and a chunk never splits a grid row ([CardStep.joinsNext]). What waits for the whole view
 * (the islands no card took back, the readiness and metrics, the rebuild for guessed states) waits for its last
 * chunk ([finishBuild]).
 */
internal class SlicedBuild(
    private val scheduler: BuildScheduler,
    val index: Int,
    val viewCfg: ViewConfig,
    val startedAt: Long,
    val unfinished: UnfinishedBuild,
    val foreground: Boolean = true,
) {
    val steps: ArrayDeque<CardStep> get() = unfinished.steps
    val layers: CardLayerBudget get() = unfinished.layers
    var slices: Int
        get() = unfinished.slices
        set(value) { unfinished.slices = value }
    var longestMs: Long
        get() = unfinished.longestMs
        set(value) { unfinished.longestMs = value }
    /** Chunks run by this [SlicedBuild] instance (so a promoted off-screen build still lets its first screen settle). */
    var localSlices = 0
    /** [VitroView.onFirstScreenDrawn] has been told for this build. */
    var firstScreenTold = false
    /** Whether the preceding chunk's frame used all of the frame target before that chunk began. */
    var previousFrameOverBudget = false
    val run = Runnable { scheduler.runSlice(this) }
    private var scheduled: (() -> Unit)? = null

    /** The next chunk; the first foreground chunk waits for the first screen to be drawn twice ([BuildScheduler.postSlice]). */
    fun schedule() {
        scheduled = scheduler.postSlice(run, foreground && localSlices <= 1)
    }

    fun unschedule() {
        scheduled?.invoke()
        scheduled = null
    }
}

/**
 * When a [VitroView]'s view builds run, and the build in progress. A first build can wait: for the dashboard's
 * Lovelace resources ([holdForResources]) and for the view's first states ([holdForStates]); a view built with
 * states it had to guess is built again when they land ([rebuildWhenStatesLand]). A masonry view's cards below its
 * first screen are added in chunks, one a frame ([SlicedBuild], [runSlice]). It also holds what a build collects
 * while [VitroView.buildViewTree] runs: the view's index ([buildingIndex]), the cards left for later chunks
 * ([pendingSteps]) and the pinned cards ([pendingPinned]). [VitroView] owns one, for as long as it lives.
 *
 * Threading: main thread only. The state listeners of [holdForStates] and [rebuildWhenStatesLand] hear the entity
 * store on its own thread and post to the main thread ([VitroView.mainHandler]) before they touch anything here. Every
 * entry point checks it ([VitroThreads], in tests).
 */
internal class BuildScheduler(private val view: VitroView) {
    val routeLog = ViewRouteLog()

    // ---- Holding a first build ----

    /**
     * How long a first build waits for the resources' answer ([VitroView.resourcesKnown]; 0: it doesn't). The engine
     * sets it ([VitroView.holdFirstBuildForResourcesMs]). They're asked before the dashboard's config, but a dashboard
     * that loads Bubble Card hears them only after the modules check ([dev.glassworks.engine.vitro.data.BubbleModules]:
     * a command, a subscription and a file), and the config lands first. Without the wait, a view of Bubble cards that
     * only an island draws went to HA's frontend ("no Lovelace resource loads Bubble Card's script") and came back once
     * they landed (tablet Vitro run 3). Past the wait it builds with what it has, and the answer rebuilds it.
     */
    var holdFirstBuildForResourcesMs: Long = 0

    /** A first build waiting for the resources ([holdFirstBuildForResourcesMs]): its view, its config, its timer. */
    class ResourceHold(val index: Int, val config: DashboardConfig, val timeout: Runnable)

    /** The first build waiting for the resources, or null. */
    var resourceHold: ResourceHold? = null
        private set

    /**
     * How long a view's first build waits for its first states (0: it doesn't). The engine sets it
     * ([VitroView.holdFirstBuildForStatesMs]): the dashboard's entities are subscribed once per connection, the view on
     * screen's first, so this waits only for the first view after a connection (later views find their states in the
     * store), and its states usually land within a round trip. Past the wait it builds anyway, and a card that guessed
     * without state is built again when it lands ([rebuildWhenStatesLand]).
     */
    var holdFirstBuildForStatesMs: Long = 0

    /** A view's first build waiting for its states, and what ends the wait (its listener and timer). */
    class Wait(val index: Int, val cancel: () -> Unit)

    /** The wait in progress. Each wait is its own object: a late callback of an older wait never ends a newer one. */
    private var holding: Wait? = null

    /** True while a view's first build is waiting for its states ([holdForStates]). */
    val isHoldingForStates: Boolean get() = holding != null

    /** Read-only check matching [holdForStates]: true when opening [index] would wait for missing states. */
    fun wouldHoldForStates(index: Int, viewCfg: ViewConfig): Boolean {
        if (holdFirstBuildForStatesMs <= 0 || index in waited) return false
        val store = view.store
        val refs = CardRouter.referencedEntities(viewCfg)
        val all = CardRouter.followsAllEntities(viewCfg)
        if (refs.isEmpty() && !all) return false
        return !(refs.all { store[it] != null || store.isMissing(it) } && (!all || store.answeredAll))
    }

    /** Views of this dashboard that have waited once: past the wait (states or not), they build. */
    private val waited = HashSet<Int>()

    /** Per view index: the listener waiting for the states its build guessed at. */
    private val stateRebuilds = HashMap<Int, () -> Unit>()

    /**
     * True when view [index]'s first build waits for the resources' answer: none yet for this server, and the view
     * isn't built. Past [holdFirstBuildForResourcesMs] it builds without them.
     */
    fun holdForResources(index: Int, cfg: DashboardConfig): Boolean {
        VitroThreads.assertMain("BuildScheduler.holdForResources")
        if (view.resourcesKnown || holdFirstBuildForResourcesMs <= 0 || view.viewCache[index] != null) return false
        resourceHold?.let { h ->
            if (h.index == index && h.config === cfg) return true
            view.mainHandler.removeCallbacks(h.timeout)
        }
        lateinit var hold: ResourceHold
        hold = ResourceHold(index, cfg, Runnable {
            if (resourceHold !== hold) return@Runnable
            resourceHold = null
            // No answer in time (a Home Assistant that never sends one): built as if it had none, from now on.
            view.resourcesKnown = true
            Log.w(TAG, "No Lovelace resources after $holdFirstBuildForResourcesMs ms: building without them")
            if (view.dashboard === cfg) view.renderView(index, forceRebuild = false, pushHistory = false)
        })
        resourceHold = hold
        view.mainHandler.postDelayed(hold.timeout, holdFirstBuildForResourcesMs)
        return true
    }

    /** The resources' answer came: the first build waiting for it, if one did, waits no longer, and is returned. */
    fun takeResourceHold(): ResourceHold? {
        VitroThreads.assertMain("BuildScheduler.takeResourceHold")
        val held = resourceHold
        resourceHold = null
        if (held != null) view.mainHandler.removeCallbacks(held.timeout)
        return held
    }

    /** No first build waits for the resources any more ([resourceHold]). */
    fun dropResourceHold() {
        VitroThreads.assertMain("BuildScheduler.dropResourceHold")
        resourceHold?.let { view.mainHandler.removeCallbacks(it.timeout) }
        resourceHold = null
    }

    /**
     * True when the first build of view [index] waits: one of its entities isn't known yet (no state, and HA hasn't
     * said it doesn't exist). Views share entities (a dashboard's header cards), so one known entity says little: a
     * view built with most of its states missing renders, and lays out, every card again as they land. It's built
     * once every entity is known (HA's first event for the subscription that asked for them), or after
     * [holdFirstBuildForStatesMs].
     */
    fun holdForStates(index: Int, viewCfg: ViewConfig): Boolean {
        VitroThreads.assertMain("BuildScheduler.holdForStates")
        if (holdFirstBuildForStatesMs <= 0 || index in waited) return false
        holding?.let { if (it.index == index) return true }
        holding?.cancel?.invoke()
        holding = null
        val store = view.store
        val refs = CardRouter.referencedEntities(viewCfg)
        // A view that picks its entities at run time (auto-entities) names none of them: it waits for HA's answer for
        // every entity, as HA's frontend draws a view once hass has every state. Built before, it matches nothing.
        val all = CardRouter.followsAllEntities(viewCfg)
        fun known() = refs.all { store[it] != null || store.isMissing(it) } && (!all || store.answeredAll)
        if ((refs.isEmpty() && !all) || known()) return false
        val config = view.dashboard
        lateinit var timeout: Runnable
        lateinit var mine: Wait
        fun release() {
            if (holding !== mine) return
            holding = null
            mine.cancel()
            waited += index
            if (view.dashboard === config && view.currentViewIndex == index && view.viewCache[index] == null) {
                view.renderView(index, forceRebuild = false, pushHistory = false)
            }
        }
        timeout = Runnable { release() }
        // One check queued at a time: a snapshot tells hundreds of entities at once, on the socket's thread.
        val checkQueued = java.util.concurrent.atomic.AtomicBoolean(false)
        val check = Runnable {
            checkQueued.set(false)
            if (known()) release()
        }
        fun queueCheck() {
            if (checkQueued.compareAndSet(false, true)) view.mainHandler.post(check)
        }
        // Each unknown entity's listener hears its state land, and HA's answer that it doesn't exist (markSnapshot).
        val unsubs = refs.filter { store[it] == null }.map { id -> store.subscribe(id) { queueCheck() } } +
            listOfNotNull(if (all) store.subscribeSnapshot { queueCheck() } else null)
        mine = Wait(index) {
            unsubs.forEach { it() }
            view.mainHandler.removeCallbacks(timeout)
            view.mainHandler.removeCallbacks(check)
        }
        holding = mine
        view.mainHandler.postDelayed(timeout, holdFirstBuildForStatesMs)
        // States that landed between the check above and the listeners (the store is written on another thread).
        queueCheck()
        return true
    }

    /**
     * HA re-renders when hass updates; a Mushroom card's class and grid rows follow its entity's features, which a
     * view's first build can come before (its states hadn't landed, or the wait ran out). When any of [ids] lands, the
     * view [index] is built again, once: now if it's on screen, else its cached tree is dropped for the next visit.
     */
    fun rebuildWhenStatesLand(index: Int, ids: Set<String>) {
        VitroThreads.assertMain("BuildScheduler.rebuildWhenStatesLand")
        stateRebuilds.remove(index)?.invoke()
        if (ids.isEmpty()) return
        val store = view.store
        val config = view.dashboard
        var unsub: (() -> Unit)? = null
        fun rebuild() {
            val mine = unsub ?: return
            if (stateRebuilds[index] !== mine) return
            stateRebuilds.remove(index)
            mine()
            if (view.dashboard !== config) return
            if (view.currentViewIndex == index) {
                view.renderView(index, forceRebuild = true, pushHistory = false, inPlace = true)
            } else {
                val wasPrepared = index in view.viewCache.preparedViews
                view.keptViews.remember(index)
                view.dropView(index, keepIslands = false)
                if (wasPrepared) view.idlePreparer.onPreparedDropped()
            }
        }
        unsub = store.subscribeAny { changed ->
            if (changed.none { it in ids }) return@subscribeAny
            view.mainHandler.post { rebuild() }
        }
        stateRebuilds[index] = unsub
        // A state that landed while the view was being built (the store is written on the reader thread) reached
        // no listener: it counts as landing now.
        if (ids.any { store[it] != null }) view.mainHandler.post { rebuild() }
    }

    /** Stops waiting for guessed states of view [index] (when its tree is dropped). */
    fun forgetStateRebuild(index: Int) {
        VitroThreads.assertMain("BuildScheduler.forgetStateRebuild")
        stateRebuilds.remove(index)?.invoke()
    }

    /** Stops waiting for guessed states of every view (when all built views are dropped). */
    fun forgetStateRebuilds() {
        VitroThreads.assertMain("BuildScheduler.forgetStateRebuilds")
        stateRebuilds.values.forEach { it() }
        stateRebuilds.clear()
    }

    /**
     * A new dashboard or another Home Assistant: the wait for states in progress ends, every view may wait again, and
     * no view is built again for the states it guessed.
     */
    fun forgetWaits() {
        VitroThreads.assertMain("BuildScheduler.forgetWaits")
        routeLog.invalidate()
        holding?.cancel?.invoke()
        holding = null
        waited.clear()
        stateRebuilds.values.forEach { it() }
        stateRebuilds.clear()
    }

    /**
     * The page is gone ([VitroView.cancelPendingBuilds]): the build in progress stops, a view waiting for its first
     * states or the resources isn't built later, and no guessed view is built again.
     */
    fun cancelPending() {
        VitroThreads.assertMain("BuildScheduler.cancelPending")
        routeLog.invalidate(replan = false)
        view.idlePreparer.stop()
        cancelBuild(dropPartial = false)
        holding?.cancel?.invoke()
        holding = null
        dropResourceHold()
        stateRebuilds.values.forEach { it() }
        stateRebuilds.clear()
    }

    // ---- The build in progress ----

    /**
     * The view whose cards [VitroView.buildViewTree] is building (Clarity's card registry). Set by VitroViewRouting.kt,
     * read by VitroViewBuilders.kt.
     */
    var buildingIndex = -1

    /**
     * The cards below a masonry or sections view's first screen, in config order, collected while [VitroView.buildViewTree] runs:
     * [renderView] hands them to a [SlicedBuild]. Null outside a build.
     */
    var pendingSteps: MutableList<CardStep>? = null

    /** Structural prep steps (e.g. off-screen section shells) queued to run across frames before [pendingSteps]. */
    var pendingPrep: ArrayDeque<() -> Unit>? = null

    /**
     * A sections view leaves the cards below its first screen for later chunks ([sectionSlices]). False: it builds
     * every card in its first pass, as before (tests compare the two).
     */
    var sliceSections = true

    /** True while an off-screen build defers every card (including the first screen) into [pendingSteps]. */
    var sliceAll = false

    /** Entities the active build or slice guessed without state ([stateForBuild]); owned per build. */
    var pendingGuessed: MutableSet<String>? = null

    /** Pinned cards collected while [VitroView.buildViewTree] runs, with their layout params in the overlay. */
    var pendingPinned: MutableList<Pair<View, FrameLayout.LayoutParams>>? = null

    /** Every card made, for a builder that must let go of them should the layout round them fail ([IdleBlock]); null to keep none. */
    var made: MutableList<View>? = null

    /** The view build still adding cards ([SlicedBuild]), or null. */
    var building: SlicedBuild? = null
        private set(value) {
            field = value
            askForTurn()
        }

    /** The view on screen is still adding its cards ([SlicedBuild]). */
    val buildInProgress: Boolean get() = building != null

    // ---- Work that takes turns with a build ----

    /** What waits for a frame of its own ([afterFrame]), and whether that frame is asked for, or [takeTurn] on its way behind it. */
    private var turn: Runnable? = null
    private var turnAsked = false
    private val takeTurn = Runnable {
        turnAsked = false
        val task = turn
        turn = null
        task?.run()
    }
    // Behind this frame's layout and draw, as a chunk ([postSlice]).
    private val turnFrame = android.view.Choreographer.FrameCallback { view.mainHandler.sendMessage(chunkMessage(takeTurn)) }

    /**
     * Runs [task] once the next frame has been drawn, or, while a view is being built, once a frame has been drawn after its
     * last chunk: a build comes first, and the two never ask for the same frame. One task at a time ([GraphTurns] has the
     * queue); a newer one takes its place. Returns what cancels it.
     */
    fun afterFrame(task: Runnable): () -> Unit {
        VitroThreads.assertMain("BuildScheduler.afterFrame")
        turn = task
        askForTurn()
        return {
            if (turn === task) turn = null
            askForTurn()
        }
    }

    /** The frame for [turn] is asked for exactly while there's one and no build. One that starts behind that frame takes [takeTurn] back too. */
    private fun askForTurn() {
        val wanted = turn != null && building == null
        if (wanted == turnAsked) return
        turnAsked = wanted
        if (wanted) return postFrame(turnFrame)
        android.view.Choreographer.getInstance().removeFrameCallback(turnFrame)
        view.mainHandler.removeCallbacks(takeTurn)
    }

    /** Asks for the next frame, for a chunk or a turn. Tests count them. */
    var postFrame: (android.view.Choreographer.FrameCallback) -> Unit = { android.view.Choreographer.getInstance().postFrameCallback(it) }

    /**
     * Runs [task] once the next frame has been drawn, or, [afterFrames], once the first screen has been drawn and drawn
     * again (the first chunk: what the first screen does on its next pass, a graph sized now, an image, comes before
     * any card below it), and returns what cancels it. One chunk a frame: a frame callback runs before its frame's
     * layout and draw, and the ordinary message it sends ([chunkMessage]) runs after them, so every chunk leaves the
     * next frame its turn (an asynchronous message would pass the frame's barrier and starve it: on the S1, only 39 of
     * 106 chunks back to back had a frame between them), and lays out only the cards its chunk placed. Tests give their
     * own.
     */
    var postSlice: (Runnable, Boolean) -> (() -> Unit) = { task, afterFrames ->
        fun send() = view.mainHandler.sendMessage(chunkMessage(task))
        val choreographer = android.view.Choreographer.getInstance()
        val second = android.view.Choreographer.FrameCallback {
            // An animation callback runs before the frame's layout and draw: what follows, up to the chunk, is them.
            frameWorkStartedAt = sliceClock()
            send()
        }
        val first = android.view.Choreographer.FrameCallback { postFrame(second) }
        postFrame(if (afterFrames) first else second)
        val cancel = {
            choreographer.removeFrameCallback(first)
            choreographer.removeFrameCallback(second)
            view.mainHandler.removeCallbacks(task)
        }
        cancel
    }

    /**
     * When the frame before the next chunk began its layout and draw ([postSlice]), on [sliceClock]; -1 when unknown
     * (tests that post their own chunks). [restBudget] reads it once.
     */
    var frameWorkStartedAt = -1L

    /** The message a chunk runs in: an ordinary one, which a pending frame's barrier holds back ([postSlice]). */
    fun chunkMessage(task: Runnable): android.os.Message = android.os.Message.obtain(view.mainHandler, task)

    /** Told the cards each chunk made, in the order it made them (tests); nothing keeps them here. */
    var onChunk: ((List<View>) -> Unit)? = null

    /** How many chunks this view has run ([runSlice]). Tests. */
    var chunksRun = 0
        private set

    /**
     * The clock a chunk's budget is read on ([SLICE_BUDGET_MS], [REST_SLICE_BUDGET_MS]). Tests set one that moves: Robolectric's stands still
     * while the main thread works, so every view builds there in one slice, as before.
     */
    var sliceClock: () -> Long = { SystemClock.uptimeMillis() }

    /**
     * View [index]'s first screen is built and on screen, with [unfinished] left below it ([SlicedBuild]): they're
     * added in chunks, the first now, while what's left of HA's [SLICE_BUDGET_MS] since [firstSliceFrom] lasts.
     */
    fun startSliced(index: Int, viewCfg: ViewConfig, startedAt: Long, unfinished: UnfinishedBuild, firstSliceFrom: Long) {
        VitroThreads.assertMain("BuildScheduler.startSliced")
        frameWorkStartedAt = -1L
        val b = SlicedBuild(this, index, viewCfg, startedAt, unfinished, foreground = true)
        building = b
        runSlice(b, start = firstSliceFrom)
    }

    /** Continues an off-screen build of [index] in small [OFFSCREEN_SLICE_BUDGET_MS] slices, one per frame. */
    fun startOffscreenSliced(
        index: Int,
        viewCfg: ViewConfig,
        unfinished: UnfinishedBuild,
        firstSliceFrom: Long? = null,
        deferFirstSlice: Boolean = false,
    ) {
        VitroThreads.assertMain("BuildScheduler.startOffscreenSliced")
        frameWorkStartedAt = -1L
        val b = SlicedBuild(this, index, viewCfg, 0L, unfinished, foreground = false)
        building = b
        if (deferFirstSlice) b.schedule() else runSlice(b, start = firstSliceFrom)
    }

    /** Stops scheduling [building] without discarding its [UnfinishedBuild] steps (when promoting to foreground). */
    fun pauseBuild() {
        VitroThreads.assertMain("BuildScheduler.pauseBuild")
        frameWorkStartedAt = -1L
        val b = building ?: return
        building = null
        b.unschedule()
    }

    /**
     * The next chunk gets what remains of [FRAME_TARGET_MS] after layout and draw, up to [REST_SLICE_BUDGET_MS].
     * A chunk and the next frame's layout and draw share one frame interval. On the Shelly XL heavy view
     * (2026-12-03), placing the cards took 31 ms and drawing them took about 24 ms more, so nearly every
     * interval exceeded 50 ms. The preceding frame estimates that layout and draw cost.
     *
     * The usual floor is [MIN_REST_SLICE_MS] (8 ms). When two consecutive frames on [b] each use the whole
     * target before the chunk starts, the floor rises to [SLICE_BUDGET_MS] (16 ms) to avoid a traversal per card.
     * One frame under the target restores the usual floor.
     */
    fun restBudget(b: SlicedBuild): Long {
        val began = frameWorkStartedAt
        frameWorkStartedAt = -1L
        val frameMs = if (began < 0) 0L else sliceClock() - began
        val over = frameMs >= FRAME_TARGET_MS
        val floor = if (over && b.previousFrameOverBudget) SLICE_BUDGET_MS else MIN_REST_SLICE_MS
        b.previousFrameOverBudget = over
        return (FRAME_TARGET_MS - frameMs).coerceIn(floor, REST_SLICE_BUDGET_MS)
    }

    /**
     * Stops the build in progress: no card is made or added after this. [dropPartial]: its half-built view goes too,
     * its islands closed (another view is shown, so none is handed over); else the caller drops or rebuilds it.
     */
    fun cancelBuild(dropPartial: Boolean) {
        VitroThreads.assertMain("BuildScheduler.cancelBuild")
        val b = building ?: return
        building = null
        b.unschedule()
        b.unfinished.prepSteps.clear()
        b.steps.clear()
        if (dropPartial) view.dropView(b.index, keepIslands = false) else view.viewCache.unfinished.remove(b.index)
    }

    /**
     * One chunk of [b]: cards made in config order until the budget runs out (at least one), off the
     * tree, then attached together, so the next frame lays out only them. The last chunk finishes the view. The first
     * chunk runs in the build's own pass ([startSliced]), with HA's [SLICE_BUDGET_MS] counted from the build's start:
     * a first screen that took longer than that is drawn before any card below it is made.
     */
    fun runSlice(b: SlicedBuild, start: Long? = null) {
        VitroThreads.assertMain("BuildScheduler.runSlice")
        if (building !== b) return
        if (!b.foreground && !view.idlePreparer.mayContinueOffscreen()) {
            pauseBuild()
            view.idlePreparer.onOffscreenPaused()
            return
        }
        if (!b.foreground && runOffscreenPhase(b)) return
        val budgetMs = when {
            !b.foreground -> OFFSCREEN_SLICE_BUDGET_MS
            start == null -> restBudget(b)
            else -> SLICE_BUDGET_MS
        }
        // Every chunk after the build's own first one runs once the first screen has been drawn ([postSlice]).
        if (b.foreground && b.localSlices > 0 && !b.firstScreenTold) {
            b.firstScreenTold = true
            view.onFirstScreenDrawn?.invoke(b.index)
        }
        chunksRun++
        val offscreenTiming = if (!b.foreground) view.idlePreparer.onTiming else null
        val sliceStartNs = if (offscreenTiming != null) System.nanoTime() else 0L
        val began = sliceClock()
        // A chunk after the first counts from its own start, on the same reading, so it always makes a card.
        val from = start ?: began
        b.slices++
        b.localSlices++
        val made = ArrayList<Pair<CardStep, View>>()
        buildingIndex = b.index
        view.layerPool.buildingLayers = b.layers
        pendingGuessed = b.unfinished.guessedStates
        val split = if (b.foreground) view.buildSplit else null
        val madeFrom = split?.now() ?: 0L
        android.os.Trace.beginSection("Vitro chunk")
        try {
            // A card whose build ends this one (a re-entrant render or drop) leaves the rest unmade.
            // The card somebody types in comes without a frame between, or the keyboard would close.
            var typing = b.foreground && view.typedFields.awaits(b.steps.map { it.card })
            while (building === b && b.steps.isNotEmpty()) {
                val counted = !typing && (made.isNotEmpty() || from != began)
                if (made.lastOrNull()?.first?.joinsNext != true) {
                    if (counted && sliceClock() - from > budgetMs) break
                    // A card that takes long to make starts a chunk of its own budget: after other cards, it'd run it over.
                    if (!typing && made.isNotEmpty() && isHeavyCard(b.steps.first().card)) break
                } else if (counted && sliceClock() - from > budgetMs * JOINED_OVERRUN) {
                    // A card that shares a grid row with the one before it comes with it, past the budget, up to
                    // [JOINED_OVERRUN] budgets: a section of staggered multi-row cards is one long chain of shared rows,
                    // which would otherwise make the whole section in one frame. Past that, the chain is split, and the
                    // next chunk stretches the cards of the row it splits once more.
                    break
                }
                val step = b.steps.removeFirst()
                made += step to if (b.foreground) step.make() else view.trackOffscreenFontAsks(b.index) { step.make() }
                if (typing && view.typedFields.isAwaited(made.last().second)) typing = false
            }
            android.os.Trace.beginSection("Vitro chunk: ${made.size} cards")
            android.os.Trace.endSection()
        } finally {
            android.os.Trace.endSection()
            buildingIndex = -1
            view.layerPool.buildingLayers = null
            pendingGuessed = null
        }
        val placeFrom = split?.now() ?: 0L
        if (split != null) {
            split.chunks++
            split.chunkMakeNs += placeFrom - madeFrom
        }
        // A card whose build ended this one: the cards this chunk made are never placed, so never attached or detached.
        // What they listen to ends, and the islands they opened close: no build takes them back from outside the tree.
        if (building !== b) {
            made.forEach {
                releaseBuildListeners(it.second)
                releaseIslandsIn(it.second)
            }
            return
        }
        // Into their columns, in config order: the next frame lays out and draws these.
        android.os.Trace.beginSection("Vitro place")
        try {
            for ((step, card) in made) step.place(card)
        } finally {
            android.os.Trace.endSection()
        }
        if (split != null) split.chunkPlaceNs += split.now() - placeFrom
        val added = made.map { it.second }
        onChunk?.invoke(added)
        b.longestMs = maxOf(b.longestMs, sliceClock() - began)
        // Islands of the cards just added run only while their view is on screen, as [updateIslandsShown] sets them.
        val root = view.viewCache[b.index]
        if (root != null) {
            // Cards added to a tree whose cards wait ([updateCardsHidden]: another view shown, the screen off) wait too.
            if (view.viewCache.cardsHidden[root] == true) for (card in added) view.forEachCard(card) { it.setViewHidden(true) }
            val shown = view.dashboardShown && view.activityShown && b.index == view.currentViewIndex && root.visibility == VISIBLE
            for (card in added) view.islandsIn(card).forEach { it.setShown(shown && view.visibleWithin(it as View, root)) }
            if (b.foreground) view.typedFields.putBack(b.index)
        }
        if (b.foreground) {
            if (b.steps.isEmpty()) {
                building = null
                view.viewCache.unfinished.remove(b.index)
                view.finishBuild(
                    b.index, b.viewCfg, b.startedAt, cached = false, slices = b.slices, longestSliceMs = b.longestMs,
                    guessed = b.unfinished.guessedStates, firstShow = true,
                )
            } else {
                b.schedule()
            }
        } else {
            b.unfinished.placedSinceLayout += made.size
            if (b.steps.isEmpty()) b.unfinished.needsFinalLayout = true
            if (offscreenTiming != null) {
                val dt = System.nanoTime() - sliceStartNs
                offscreenTiming("slice", b.index, dt)
                offscreenTiming("sliceTotal", b.index, dt)
            }
            b.schedule()
        }
    }

    /**
     * Handles the non-card-build phases of an off-screen build, each on its own frame so structural prep, incremental
     * pre-layout, and finalization never stack onto a card-build slice. Returns true when this frame was consumed.
     */
    private fun runOffscreenPhase(b: SlicedBuild): Boolean {
        val timing = view.idlePreparer.onTiming
        if (b.unfinished.prepSteps.isNotEmpty()) {
            chunksRun++
            b.slices++
            b.localSlices++
            val t0 = if (timing != null) System.nanoTime() else 0L
            val began = sliceClock()
            val prepPinned = ArrayList<Pair<View, FrameLayout.LayoutParams>>()
            val prepStepsOut = ArrayList<CardStep>()
            buildingIndex = b.index
            view.layerPool.buildingLayers = b.layers
            pendingGuessed = b.unfinished.guessedStates
            pendingPinned = prepPinned
            pendingSteps = prepStepsOut
            sliceAll = true
            try {
                var ran = 0
                HaMotion.settled {
                    view.trackOffscreenFontAsks(b.index) {
                        while (building === b && b.unfinished.prepSteps.isNotEmpty()) {
                            if (ran > 0 && sliceClock() - began > OFFSCREEN_SLICE_BUDGET_MS) break
                            b.unfinished.prepSteps.removeFirst().invoke()
                            ran++
                        }
                    }
                }
            } finally {
                buildingIndex = -1
                view.layerPool.buildingLayers = null
                pendingGuessed = null
                pendingPinned = null
                pendingSteps = null
                sliceAll = false
            }
            if (building !== b) {
                prepPinned.forEach { (v, _) -> releaseBuildListeners(v); releaseIslandsIn(v) }
                return true
            }
            view.viewCache[b.index]?.let { root -> view.attachPinnedCards(b.index, root, prepPinned, b.layers, foreground = false) }
            if (prepStepsOut.isNotEmpty()) b.steps.addAll(prepStepsOut)
            b.longestMs = maxOf(b.longestMs, sliceClock() - began)
            if (b.unfinished.prepSteps.isEmpty() && b.steps.isEmpty()) b.unfinished.needsFinalLayout = true
            if (timing != null) {
                val dt = System.nanoTime() - t0
                timing("prepSlice", b.index, dt)
                timing("sliceTotal", b.index, dt)
            }
            b.schedule()
            return true
        }
        if (b.steps.isNotEmpty() && b.unfinished.placedSinceLayout >= PRELAYOUT_EVERY_CARDS) {
            chunksRun++
            b.unfinished.placedSinceLayout = 0
            val t0 = if (timing != null) System.nanoTime() else 0L
            view.idlePreparer.onPreparedSlice(b.index)
            if (timing != null) timing("sliceTotal", b.index, System.nanoTime() - t0)
            if (building === b) b.schedule()
            return true
        }
        if (b.steps.isEmpty()) {
            chunksRun++
            b.unfinished.needsFinalLayout = false
            building = null
            view.viewCache.unfinished.remove(b.index)
            val t0 = if (timing != null) System.nanoTime() else 0L
            rebuildWhenStatesLand(b.index, b.unfinished.guessedStates.toSet())
            view.closePooledIslands()
            view.updateIslandsShown()
            view.updateCardsHidden()
            view.idlePreparer.onPreparedFinished(b.index)
            if (timing != null) timing("sliceTotal", b.index, System.nanoTime() - t0)
            return true
        }
        return false
    }

    companion object {
        /** Budget for an off-screen idle-prepare slice: small enough to leave room for an incoming scroll frame. */
        const val OFFSCREEN_SLICE_BUDGET_MS = 6L

        /** Cards placed off-screen before scheduling a dedicated incremental [IdleViewPreparer.onPreparedSlice] frame. */
        const val PRELAYOUT_EVERY_CARDS = 4
        /**
         * How long a masonry build goes on past its first screen before that screen is drawn ([SlicedBuild]): HA's
         * `_createColumns` waits for the next render once more than 16 ms went by since its slice began
         * (`hui-masonry-view.ts`).
         */
        const val SLICE_BUDGET_MS = 16L

        /**
         * The longest chunk of cards below a masonry view's first screen ([SlicedBuild]): with the frame that lays its
         * cards out, under the 50 ms a task may wait before the main thread counts as busy (RAIL's input budget, which
         * Clarity's main-thread probe uses too). One card that takes longer is still made whole.
         */
        const val REST_SLICE_BUDGET_MS = 24L

        /** A chunk and the frame before it together: under Clarity's 50 ms, less a margin for the frame's own jitter ([restBudget]). */
        const val FRAME_TARGET_MS = 44L

        /**
         * How many budgets a chunk may run to while the cards it makes share grid rows ([CardStep.joinsNext]): a row of a
         * few cards always comes whole, a chain of staggered multi-row cards is split ([runSlice]).
         */
        const val JOINED_OVERRUN = 2

        /** Usual floor for [restBudget]. Consecutive overruns raise it to [SLICE_BUDGET_MS] (16 ms). */
        const val MIN_REST_SLICE_MS = 8L

        /**
         * A card that takes long to make, so a chunk starts with it ([runSlice]): a graph, a map, a logbook, a calendar
         * or a forecast, an entities card of many rows (a 20-row one took 54-91 ms on the S1), or a stack or grid
         * holding one: each type's spec says which (CardSpec.heavy). It reads nothing of the view.
         */
        fun isHeavyCard(card: CardConfig): Boolean =
            CardSpecs[card.type]?.heavy?.invoke(card) ?: card.childCards.any(::isHeavyCard)
    }
}

/** Runs [task] once a frame has been drawn: the first callback comes before the next one is, the second after it. */
internal fun afterAFrame(task: () -> Unit) {
    val frames = android.view.Choreographer.getInstance()
    frames.postFrameCallback { frames.postFrameCallback { task() } }
}
