package io.github.omareladawy.pyrendiag.transport

import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.Closeable
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Serializes all ELM327 / raw byte session work onto a single dedicated background JVM thread.
 *
 * Accepts arbitrary `(AtomicBoolean) -> T` blocks so both Kotlin OBD-II operations and future
 * blocking PyRen3 sessions execute sequentially on the exact same thread with cooperative
 * cancellation via [cancelCurrent] or coroutine cancellation.
 */
class ElmSessionExecutor(
    threadName: String = "PyRenDiag-ElmSession",
) : Closeable {

    private val inFlightFlags = CopyOnWriteArraySet<AtomicBoolean>()
    private val closed = AtomicBoolean(false)

    private val executor: ExecutorService = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, threadName).apply {
            isDaemon = true
        }
    }

    /**
     * Submits [block] to the dedicated ELM327 session thread and suspends until it completes.
     * The supplied [AtomicBoolean] is set to `true` if either [cancelCurrent] is invoked or the
     * calling coroutine is cancelled.
     */
    suspend fun <T> execute(block: (AtomicBoolean) -> T): T {
        if (closed.get()) {
            throw TransportDisconnectedException("ElmSessionExecutor is closed")
        }
        val cancelFlag = AtomicBoolean(false)
        inFlightFlags.add(cancelFlag)

        return suspendCancellableCoroutine { continuation ->
            val future = try {
                executor.submit {
                    try {
                        if (cancelFlag.get() || !continuation.isActive) {
                            cancelFlag.set(true)
                            throw TransportCancelledException()
                        }
                        val result = block(cancelFlag)
                        if (continuation.isActive) {
                            continuation.resume(result)
                        }
                    } catch (t: Throwable) {
                        if (continuation.isActive) {
                            continuation.resumeWithException(t)
                        }
                    } finally {
                        inFlightFlags.remove(cancelFlag)
                    }
                }
            } catch (rejected: RejectedExecutionException) {
                inFlightFlags.remove(cancelFlag)
                continuation.resumeWithException(
                    TransportDisconnectedException("ElmSessionExecutor rejected task", rejected),
                )
                return@suspendCancellableCoroutine
            }

            continuation.invokeOnCancellation {
                cancelFlag.set(true)
                future.cancel(false)
            }
        }
    }

    /**
     * Signals cooperative cancellation (`cancelFlag = true`) to any currently running or queued
     * operation on the session thread. Operations submitted afterwards receive a fresh flag.
     */
    fun cancelCurrent() {
        for (flag in inFlightFlags) {
            flag.set(true)
        }
    }

    override fun close() {
        if (closed.compareAndSet(false, true)) {
            cancelCurrent()
            executor.shutdownNow()
        }
    }
}
