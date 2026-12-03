package io.github.omareladawy.pyrendiag.transport

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.supervisorScope
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class ElmSessionExecutorTest {

    private val executor = ElmSessionExecutor(threadName = "Test-ElmSession")

    @After
    fun tearDown() {
        executor.close()
    }

    @Test
    fun `execute serializes tasks sequentially onto a single background thread`() = runBlocking {
        val observedThreads = Collections.synchronizedSet(mutableSetOf<String>())
        val executionOrder = Collections.synchronizedList(mutableListOf<Int>())

        val deferreds = (1..8).map { index ->
            async(Dispatchers.Default) {
                executor.execute { cancelFlag ->
                    assertFalse(cancelFlag.get())
                    observedThreads.add(Thread.currentThread().name)
                    Thread.sleep(10L)
                    executionOrder.add(index)
                    index * 10
                }
            }
        }

        val results = deferreds.awaitAll()
        assertEquals(listOf(10, 20, 30, 40, 50, 60, 70, 80), results)
        assertEquals(1, observedThreads.size)
        assertEquals("Test-ElmSession", observedThreads.single())
        assertEquals(8, executionOrder.size)
    }

    @Test
    fun `cancelCurrent sets active AtomicBoolean and allows subsequent tasks to run`() = runBlocking {
        val mock = MockByteTransport()
        mock.connect()
        val enteredReadLatch = CountDownLatch(1)

        supervisorScope {
            val blockedJob = async(Dispatchers.Default) {
                executor.execute { cancelFlag ->
                    enteredReadLatch.countDown()
                    // Read with no command written so rxQueue stays empty until cancelled
                    mock.read(maxBytes = 64, timeoutMs = 5_000L, cancelFlag = cancelFlag)
                }
            }

            assertTrue(enteredReadLatch.await(2, TimeUnit.SECONDS))
            executor.cancelCurrent()

            try {
                blockedJob.await()
                fail("Expected TransportCancelledException")
            } catch (_: TransportCancelledException) {
                // Expected cooperative cancellation
            }
        }

        // Subsequent tasks must receive a fresh uncancelled flag
        val recovery = executor.execute { cancelFlag ->
            assertFalse(cancelFlag.get())
            "RECOVERED"
        }
        assertEquals("RECOVERED", recovery)
        mock.disconnect()
    }

    @Test
    fun `coroutine cancellation triggers AtomicBoolean cooperative cancellation`() = runBlocking {
        val enteredLatch = CountDownLatch(1)
        val observedCancel = CountDownLatch(1)

        val job = launch(Dispatchers.Default) {
            executor.execute { cancelFlag ->
                enteredLatch.countDown()
                val deadline = System.currentTimeMillis() + 3_000L
                while (System.currentTimeMillis() < deadline) {
                    if (cancelFlag.get()) {
                        observedCancel.countDown()
                        throw TransportCancelledException()
                    }
                    Thread.sleep(10L)
                }
            }
        }

        assertTrue(enteredLatch.await(2, TimeUnit.SECONDS))
        job.cancel()
        assertTrue(observedCancel.await(2, TimeUnit.SECONDS))
    }
}
