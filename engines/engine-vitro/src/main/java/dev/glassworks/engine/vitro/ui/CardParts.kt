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
        releaseBuildListeners(root)
        releaseIslandsIn(root)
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
        if (viewCache.unfinished[index]?.steps?.firstOrNull()?.parts == null) continue
        keptViews.drop(index)
        idlePreparer.onPreparedDropped()
    }
}

internal fun VitroView.staleCardParts(index: Int): Boolean {
    val parts = viewCache.unfinished[index]?.steps?.firstOrNull()?.parts ?: return false
    return parts.displayGeneration != store.displayGeneration
}

/** A first-screen slot has to have its final height before the first draw, even on an early tap. */
internal fun CardStep.finishCard(): View {
    val work = parts ?: return make()
    work.advance { false }
    return work.root
}

/** Resume a promoted card after attachment, when its timers can see the window. */
internal fun CardStep.placeCard(view: View, hidden: Boolean) {
    place(view)
    val work = parts ?: return
    parts = null
    if (!hidden) setWaiting(view, false)
    work.placed()
}

/** Null yields the same step to the next frame. Never leave a build hook installed between frames. */
internal fun VitroView.prepareCard(build: SlicedBuild, step: CardStep, from: Long): View? {
    val tag = viewCache.preparedNative[build.index]?.tag ?: return step.make()
    if (step.parts == null && !step.card.needsParts()) return step.make()
    if (staleCardParts(build.index)) {
        keptViews.drop(build.index)
        idlePreparer.onPreparedDropped()
        return null
    }
    val previous = step.parts
    step.parts = null
    val work = previous ?: CardParts(store.displayGeneration)
    tag.parts = work
    try {
        if (previous == null) {
            work.root = step.make()
            setWaiting(work.root, true)
        }
        var count = if (previous == null) 1 else 0
        val complete = work.advance {
            val spent = count > 0 && scheduler.sliceClock() - from >= BuildScheduler.OFFSCREEN_SLICE_BUDGET_MS
            scheduler.building !== build || spent || count++ >= MOST_AT_ONCE
        }
        if (complete && work.displayGeneration == store.displayGeneration) {
            work.placed()
            return work.root
        }
        if (scheduler.building === build) {
            step.parts = work
            if (work.checkMemory()) idlePreparer.checkCardMemory(build.index)
        } else work.drop()
        return null
    } finally {
        tag.parts = null
    }
}
