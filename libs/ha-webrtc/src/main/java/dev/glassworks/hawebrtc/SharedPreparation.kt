package dev.glassworks.hawebrtc

import java.util.concurrent.Executor

/**
 * One blocking operation at a time. Callers share the result and can leave while Android is still
 * blocked. The worker captures only the operation, never the first player or its view. Callbacks
 * run on that worker, with the result held until every caller has had a chance to take a reference.
 */
internal class SharedPreparation<T>(
    private val executor: Executor,
    private val release: (T) -> Unit = {},
) {
    private val waiting = mutableSetOf<(Result<T>) -> Unit>()
    private var running = false

    fun start(prepare: () -> T, done: ((Result<T>) -> Unit)? = null): StreamScheduler.Cancellable {
        val launch = synchronized(this) {
            if (done != null) waiting.add(done)
            (!running).also { running = true }
        }
        if (launch) executor.execute { finish(runCatching(prepare)) }
        return StreamScheduler.Cancellable { if (done != null) synchronized(this) { waiting.remove(done) } }
    }

    @Synchronized
    fun watch(done: (Result<T>) -> Unit): StreamScheduler.Cancellable? {
        if (!running) return null
        waiting.add(done)
        return StreamScheduler.Cancellable { synchronized(this) { waiting.remove(done) } }
    }

    private fun finish(result: Result<T>) {
        val callbacks = synchronized(this) {
            running = false
            waiting.toList().also { waiting.clear() }
        }
        try {
            for (callback in callbacks) callback(result)
        } finally {
            result.onSuccess(release)
        }
    }

    companion object {
        fun worker(name: String) = Executor { task -> Thread(task, name).apply { isDaemon = true }.start() }
    }
}
