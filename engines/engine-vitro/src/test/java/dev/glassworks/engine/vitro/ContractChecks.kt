/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import dev.glassworks.engine.vitro.data.LockOrder
import dev.glassworks.engine.vitro.data.OrderedLock
import dev.glassworks.engine.vitro.ui.VitroThreads
import org.junit.rules.ExternalResource
import org.junit.runner.Description
import org.junit.runners.model.Statement

/**
 * Turns on the main-thread contract of VitroView's collaborators for a test ([VitroThreads]): a call from another thread
 * throws where it lands. For the Robolectric tests that build views (the rule runs in Robolectric's sandbox, where the
 * test's main thread is Android's).
 */
class MainThreadChecks : ExternalResource() {
    override fun before() {
        VitroThreads.checking = true
    }

    override fun after() {
        VitroThreads.checking = false
    }
}

/**
 * Turns on the data layer's lock order for a test ([LockOrder]): a lock taken out of order, or a transport lock held into
 * a callback, throws on its thread, and fails the test at its end even when the socket's threads swallowed the throw.
 */
class LockOrderChecks : org.junit.rules.TestRule {
    override fun apply(base: Statement, description: Description): Statement = object : Statement() {
        override fun evaluate() {
            LockOrder.reset()
            OrderedLock.checking = true
            try {
                base.evaluate()
            } finally {
                OrderedLock.checking = false
            }
            val seen = LockOrder.violations.toList()
            LockOrder.reset()
            if (seen.isNotEmpty()) throw AssertionError("lock order broken in ${description.methodName}:\n${seen.joinToString("\n")}")
        }
    }
}
