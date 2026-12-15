package com.msgmcp.cdp

import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

/** Wall clock in epoch milliseconds; injected so tests control time without sleeping. */
fun interface Clock {
    fun nowMs(): Long

    companion object {
        val SYSTEM = Clock { System.currentTimeMillis() }
    }
}

fun interface Cancellable {
    fun cancel()
}

/**
 * Runs SDK work off the caller's thread. All flushing happens on the scheduler, so a single
 * threaded implementation also serialises network sends without extra locking.
 */
interface Scheduler {
    fun schedule(delayMs: Long, task: () -> Unit): Cancellable
}

/** Production scheduler: one daemon thread, so an idle SDK never keeps a JVM process alive. */
class ExecutorScheduler(
    private val executor: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor { runnable ->
        Thread(runnable, "msgmcp-cdp").apply { isDaemon = true }
    },
) : Scheduler {
    override fun schedule(delayMs: Long, task: () -> Unit): Cancellable {
        val future = executor.schedule({ task() }, Math.max(0, delayMs), TimeUnit.MILLISECONDS)
        return Cancellable { future.cancel(false) }
    }

    fun shutdown() {
        executor.shutdown()
    }
}
