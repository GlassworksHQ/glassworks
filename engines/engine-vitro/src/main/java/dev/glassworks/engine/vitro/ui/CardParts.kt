/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.view.View

/**
 * The original step keeps its slot until every child is in. Its detached tree shares the page gate,
 * layer budget and state tracking. Only the step at the head of the idle queue can have such a tree.
 */
internal class CardParts(val displayGeneration: Int) {
    lateinit var root: View
    val tree: View? get() = if (::root.isInitialized) root else null
    var building = false
    private class Cursor(val owner: View, val next: () -> Unit)
    private val pending = ArrayDeque<Cursor>()
    val depth: Int get() = pending.size
    private var gate: CardGate? = null
    private var sinceCheck = 0

    // Recheck even if the stack is the only card on the page. No layout until the last child.
    fun checkMemory(): Boolean {
        if (sinceCheck < MOST_AT_ONCE) return false
        sinceCheck = 0
        return true
    }

    // A tap can open the page while this tree is still detached. Keep its requests behind
    // a separate gate until its conditions have caught up and the card is in its slot.
    fun around(parent: VitroCardContext): VitroCardContext {
        if (gate != null) return parent
        val local = CardGate(parent.scope.gate, shown = true)
        gate = local
        return VitroCardContext(parent.session, parent.scope.withGate(local))
    }

    fun placed() {
        gate?.let { root.endOnDrop(it.tie()) }
    }

    // A wrapper can fail after its column queued work. A cursor only belongs to the returned
    // tree if that tree contains its owner. Release the whole abandoned branch, including guards.
    fun keepInside(before: Int, tree: View, failed: Boolean = false) {
        while (pending.size > before) {
            var host = pending.first().owner
            while (host !== tree) host = host.parent as? View ?: break
            if (host === tree && !failed) return
            pending.removeFirst()
            if (host !== tree) {
                releaseBuildListeners(host)
                releaseIslandsIn(host)
            }
        }
    }

    // One cursor per depth. A child can push another cursor ahead of its parent's next item.
    fun <T> enqueue(owner: View, items: List<T>, finish: () -> Unit, add: (T) -> Unit) {
        var index = 0
        lateinit var cursor: Cursor
        cursor = Cursor(owner) {
            if (index == items.size) {
                owner.runGuarded("build", finish)
            } else {
                val before = depth
                pending.addFirst(cursor)
                if (!owner.runGuarded("build") { add(items[index++]) }) keepInside(before, owner, failed = true)
            }
        }
        pending.addFirst(cursor)
    }

    fun advance(yieldNow: () -> Boolean): Boolean {
        while (pending.isNotEmpty()) {
            if (yieldNow()) return false
            pending.removeFirst().next()
            sinceCheck++
        }
        return true
    }

    fun drop() {
        // A synchronous cancellation can arrive inside make() or add(). The slice's finally
        // releases the finished tree then, including anything the callback is still creating.
        if (building) return
        val view = tree ?: return
        releaseBuildListeners(view)
        releaseIslandsIn(view)
    }
}

internal fun <T> ViewBuildTag.inParts(owner: View, items: List<T>, finish: () -> Unit = {}, add: (T) -> Unit) {
    val queue = parts
    if (queue != null) queue.enqueue(owner, items, finish, add)
    else {
        items.forEach(add)
        finish()
    }
}

internal fun UnfinishedBuild.dropCardParts() {
    for (step in steps) step.parts?.drop()
}

/** The detached card misses viewport notifications, and a reconnect can replace its inputs. */
internal fun VitroView.discardCardParts() {
    for (index in viewCache.preparedViews.toList()) {
        if (viewCache.unfinished[index]?.steps?.any { it.parts != null } != true) continue
        keptViews.drop(index)
        idlePreparer.onPreparedDropped()
    }
}

internal fun VitroView.staleCardParts(index: Int): Boolean =
    viewCache.unfinished[index]?.steps?.any { step ->
        step.parts?.let { it.building || it.displayGeneration != store.displayGeneration } == true
    } == true

/** A first-screen slot has to have its final height before the first draw, even on an early tap. */
internal fun CardStep.finishCard(): View {
    val work = parts ?: return make()
    work.advance { false }
    return work.root
}

/** An empty view in place of a card that's still to come: not there for a finger, the focus or a screen reader. */
internal fun View.holdingAPlace(): View = apply {
    isClickable = false
    isFocusable = false
    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
}

/** Resume a promoted card after attachment, when its timers can see the window. */
internal fun CardStep.placeCard(view: View, hidden: Boolean) {
    place(view)
    val work = parts ?: return
    parts = null
    if (!hidden) setWaiting(view, false)
    work.placed()
}

/** Null yields the same step to the next frame, or ends the build when the card asked for a browser page. */
internal fun VitroView.prepareCard(
    build: SlicedBuild,
    step: CardStep,
    from: Long,
    budgetMs: Long = BuildScheduler.OFFSCREEN_SLICE_BUDGET_MS,
): View? {
    val inputs = viewCache.preparedNative[build.index] ?: return step.make()
    val card = prepareCard(build, step, from, inputs.tag, budgetMs)
    if (!inputs.pageRefused) return card
    if (card != null) {
        releaseBuildListeners(card)
        releaseIslandsIn(card)
    }
    if (scheduler.building === build) idlePreparer.onPageRefused(build.index, step.card)
    return null
}

/** Never leave a build hook installed between frames. */
private fun VitroView.prepareCard(build: SlicedBuild, step: CardStep, from: Long, tag: ViewBuildTag, budgetMs: Long): View? {
    val previous = step.parts
    if (previous == null && !step.card.needsParts()) return step.make()
    if (previous != null && previous.displayGeneration != store.displayGeneration) {
        keptViews.drop(build.index)
        idlePreparer.onPreparedDropped()
        return null
    }
    val work = previous ?: CardParts(store.displayGeneration)
    step.parts = work
    work.building = true
    tag.parts = work
    try {
        if (previous == null) {
            work.root = step.make()
            setWaiting(work.root, true)
        }
        var count = if (previous == null) 1 else 0
        val complete = work.advance {
            val spent = count > 0 && scheduler.sliceClock() - from >= budgetMs
            scheduler.building !== build || spent || count++ >= MOST_AT_ONCE
        }
        if (scheduler.building !== build) return null
        if (work.displayGeneration != store.displayGeneration) {
            keptViews.drop(build.index)
            idlePreparer.onPreparedDropped()
        } else if (complete) {
            step.parts = null
            work.placed()
            return work.root
        } else if (work.checkMemory()) idlePreparer.checkCardMemory(build.index)
        return null
    } finally {
        tag.parts = null
        work.building = false
        if (scheduler.building !== build && step.parts === work) {
            step.parts = null
            work.drop()
        }
    }
}

/**
 * [step]'s card for the page in front while somebody moves it ([HandPace]): a stack or a list in parts of [budgetMs], over as many
 * frames as it takes. Null while there's more to do. Whoever needs it whole meanwhile finishes it ([finishCard]).
 */
internal fun VitroView.prepareInHand(build: SlicedBuild, step: CardStep, from: Long, budgetMs: Long): View? {
    val tag = build.unfinished.tag
    if (tag == null || step.parts == null && !step.card.needsParts()) return step.finishCard()
    // Home Assistant's names or icons changed since it was begun: begun again.
    if (step.parts?.let { it.displayGeneration != store.displayGeneration } == true) {
        step.parts?.drop()
        step.parts = null
    }
    val begun = step.parts
    val work = begun ?: CardParts(store.displayGeneration)
    step.parts = work
    work.building = true
    tag.parts = work
    try {
        if (begun == null) {
            work.root = step.make()
            // It waits like a page that isn't shown, and goes on once it's in its place ([placeCard]).
            setWaiting(work.root, true)
        }
        var done = begun == null
        val whole = work.advance { scheduler.building !== build || (done && scheduler.sliceClock() - from >= budgetMs).also { done = true } }
        return work.root.takeIf { whole && scheduler.building === build }
    } finally {
        tag.parts = null
        work.building = false
        if (scheduler.building !== build && step.parts === work) {
            step.parts = null
            work.drop()
        }
    }
}
