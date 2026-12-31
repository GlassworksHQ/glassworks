/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.data

/**
 * Runs answers one at a time, in the order they came, with no lock held. The deadline and the socket can finish Home on
 * different threads. The first one drains the queue, including anything that arrives while it parses or calls the
 * listener.
 */
internal class AnswersInOrder(private val where: String) {
    private val lock = OrderedLock(OrderedLock.LEAF, "AnswersInOrder", leaf = true)
    private val answers = java.util.ArrayDeque<() -> Unit>()

    fun deliver(answer: () -> Unit) {
        lock.locked {
            answers.addLast(answer)
            if (answers.size > 1) return
        }
        var next = answer
        while (true) {
            HaWsTransport.contained(where, next)
            next = lock.locked {
                answers.removeFirst()
                answers.peekFirst() ?: return
            }
        }
    }
}
