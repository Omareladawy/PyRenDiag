package io.github.omareladawy.pyrendiag.bluetooth

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothSocket
import io.github.omareladawy.pyrendiag.transport.RawByteTransport
import io.github.omareladawy.pyrendiag.transport.TransportCancelledException
import io.github.omareladawy.pyrendiag.transport.TransportDisconnectedException
import io.github.omareladawy.pyrendiag.transport.TransportException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Bluetooth Classic RFCOMM SPP implementation of [RawByteTransport].
 *
 * Safety & OS Compatibility Rules:
 * - Connects strictly to an already-bonded [BluetoothDevice] via standard SPP UUID, closing any
 *   failed secure socket before falling back to an insecure RFCOMM socket.
 * - NEVER calls `BluetoothAdapter.cancelDiscovery()` (which requires `BLUETOOTH_SCAN` on API 31+).
 * - Uses a dedicated background reader thread pumping [InputStream] chunks into a bounded
 *   [LinkedBlockingQueue] with an immediate EOF sentinel so [read] obeys millisecond timeouts,
 *   cooperative cancellation, and API 37+ `-1` EOF disconnect wakeups without blocking indefinitely.
 */
class BluetoothByteTransport(
    private val device: BluetoothDevice,
) : RawByteTransport {

    private sealed interface RxEvent {
        class Data(val bytes: ByteArray, var offset: Int = 0) : RxEvent {
            val remaining: Int
                get() = bytes.size - offset
        }

        class Closed(val cause: Throwable? = null) : RxEvent
    }

    private val stateLock = Any()
    private val readLock = Any()
    private val rxQueue = LinkedBlockingQueue<RxEvent>(QUEUE_CAPACITY)
    private val bufferedCount = AtomicInteger(0)

    @Volatile
    private var socket: BluetoothSocket? = null

    @Volatile
    private var inputStream: InputStream? = null

    @Volatile
    private var outputStream: OutputStream? = null

    @Volatile
    private var readerThread: Thread? = null

    @Volatile
    private var connected: Boolean = false

    @Volatile
    private var streamClosedCause: Throwable? = null

    private var leftoverChunk: RxEvent.Data? = null

    override val isConnected: Boolean
        get() = connected

    @SuppressLint("MissingPermission")
    override fun connect() {
        disconnect()

        val establishedSocket = connectWithInsecureFallback()
        val inStream: InputStream
        val outStream: OutputStream
        try {
            inStream = establishedSocket.inputStream
            outStream = establishedSocket.outputStream
        } catch (ioe: IOException) {
            runCatching { establishedSocket.close() }
            throw TransportException("Failed to open Bluetooth RFCOMM streams", ioe)
        }

        synchronized(stateLock) {
            rxQueue.clear()
            bufferedCount.set(0)
            leftoverChunk = null
            streamClosedCause = null
            socket = establishedSocket
            inputStream = inStream
            outputStream = outStream
            connected = true

            val thread = Thread(
                { pumpInputStream(inStream) },
                "PyRenDiag-BtReader-${device.address}",
            ).apply {
                isDaemon = true
            }
            readerThread = thread
            thread.start()
        }
    }

    @SuppressLint("MissingPermission")
    private fun connectWithInsecureFallback(): BluetoothSocket {
        val secureSocket: BluetoothSocket = try {
            device.createRfcommSocketToServiceRecord(SPP_UUID)
        } catch (sec: SecurityException) {
            throw TransportException("Missing BLUETOOTH_CONNECT permission", sec)
        } catch (ioe: IOException) {
            throw TransportException("Unable to create RFCOMM socket", ioe)
        }

        try {
            secureSocket.connect()
            return secureSocket
        } catch (sec: SecurityException) {
            runCatching { secureSocket.close() }
            throw TransportException("Missing BLUETOOTH_CONNECT permission during connect", sec)
        } catch (primaryError: IOException) {
            // Explicitly close the failed primary socket before trying insecure RFCOMM fallback
            runCatching { secureSocket.close() }

            val insecureSocket: BluetoothSocket = try {
                device.createInsecureRfcommSocketToServiceRecord(SPP_UUID)
            } catch (sec: SecurityException) {
                throw TransportException("Missing BLUETOOTH_CONNECT permission", sec)
            } catch (fallbackCreateError: IOException) {
                throw TransportException(
                    "RFCOMM connect failed (${primaryError.message}); could not create fallback socket",
                    fallbackCreateError,
                )
            }

            try {
                insecureSocket.connect()
                return insecureSocket
            } catch (sec: SecurityException) {
                runCatching { insecureSocket.close() }
                throw TransportException("Missing BLUETOOTH_CONNECT permission", sec)
            } catch (fallbackConnectError: IOException) {
                runCatching { insecureSocket.close() }
                throw TransportException(
                    "Unable to connect to Bluetooth adapter (secure & insecure SPP failed): ${fallbackConnectError.message ?: primaryError.message}",
                    fallbackConnectError,
                )
            }
        }
    }

    override fun disconnect() {
        val sockToClose: BluetoothSocket?
        val inToClose: InputStream?
        val outToClose: OutputStream?
        val threadToInterrupt: Thread?

        synchronized(stateLock) {
            val wasConnected = connected
            connected = false
            sockToClose = socket
            inToClose = inputStream
            outToClose = outputStream
            threadToInterrupt = readerThread
            socket = null
            inputStream = null
            outputStream = null
            readerThread = null

            if (wasConnected && streamClosedCause == null) {
                streamClosedCause = TransportDisconnectedException("Bluetooth transport disconnected")
            }
            enqueueClosedSentinel(streamClosedCause)
        }

        runCatching { inToClose?.close() }
        runCatching { outToClose?.close() }
        runCatching { sockToClose?.close() }
        threadToInterrupt?.interrupt()
    }

    override fun write(bytes: ByteArray) {
        if (!connected) {
            throw TransportDisconnectedException(
                "Bluetooth transport is disconnected",
                streamClosedCause,
            )
        }
        val out = outputStream ?: throw TransportDisconnectedException("Bluetooth OutputStream unavailable")
        try {
            synchronized(out) {
                out.write(bytes)
                out.flush()
            }
        } catch (ioe: IOException) {
            signalReaderClosed(ioe)
            disconnect()
            throw TransportDisconnectedException("Bluetooth write failed: ${ioe.message}", ioe)
        }
    }

    override fun read(maxBytes: Int, timeoutMs: Long, cancelFlag: AtomicBoolean): ByteArray {
        require(maxBytes > 0) { "maxBytes must be > 0" }
        require(timeoutMs >= 0L) { "timeoutMs must be >= 0" }

        synchronized(readLock) {
            if (cancelFlag.get()) {
                throw TransportCancelledException()
            }

            // 1. Drain immediately if bytes are already buffered from a previous chunk
            val immediate = drainAvailableNonBlockingLocked(maxBytes)
            if (immediate.isNotEmpty()) {
                return immediate
            }

            if (!connected) {
                throw TransportDisconnectedException(
                    "Bluetooth stream disconnected",
                    streamClosedCause,
                )
            }

            val deadlineNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)

            while (true) {
                if (cancelFlag.get()) {
                    throw TransportCancelledException()
                }
                if (!connected && rxQueue.isEmpty() && leftoverChunk == null) {
                    throw TransportDisconnectedException(
                        "Bluetooth stream closed",
                        streamClosedCause,
                    )
                }

                val remainingNanos = deadlineNanos - System.nanoTime()
                if (remainingNanos <= 0L) {
                    val lastCheck = drainAvailableNonBlockingLocked(maxBytes)
                    if (lastCheck.isNotEmpty()) return lastCheck
                    if (!connected) {
                        throw TransportDisconnectedException(
                            "Bluetooth stream closed",
                            streamClosedCause,
                        )
                    }
                    return ByteArray(0)
                }

                val pollWaitNanos = minOf(POLL_SLICE_NANOS, remainingNanos)
                val event: RxEvent? = try {
                    rxQueue.poll(pollWaitNanos, TimeUnit.NANOSECONDS)
                } catch (interrupted: InterruptedException) {
                    Thread.currentThread().interrupt()
                    if (cancelFlag.get()) {
                        throw TransportCancelledException(cause = interrupted)
                    }
                    throw TransportDisconnectedException("Interrupted during Bluetooth read", interrupted)
                }

                when (event) {
                    null -> {
                        if (System.nanoTime() >= deadlineNanos) {
                            if (!connected) {
                                throw TransportDisconnectedException(
                                    "Bluetooth stream closed",
                                    streamClosedCause,
                                )
                            }
                            return ByteArray(0)
                        }
                    }

                    is RxEvent.Closed -> {
                        // Re-offer sentinel so any subsequent callers also wake immediately
                        enqueueClosedSentinel(event.cause)
                        throw TransportDisconnectedException(
                            "Bluetooth RFCOMM stream closed",
                            event.cause ?: streamClosedCause,
                        )
                    }

                    is RxEvent.Data -> {
                        leftoverChunk = event
                        return drainAvailableNonBlockingLocked(maxBytes)
                    }
                }
            }
        }
    }

    override fun availableBytes(): Int {
        val count = bufferedCount.get()
        if (count == 0 && !connected) {
            throw TransportDisconnectedException(
                "Bluetooth stream disconnected",
                streamClosedCause,
            )
        }
        return count
    }

    override fun clearInputBuffer() {
        synchronized(readLock) {
            if (!connected && bufferedCount.get() == 0) {
                throw TransportDisconnectedException(
                    "Bluetooth stream disconnected",
                    streamClosedCause,
                )
            }
            leftoverChunk?.let { chunk ->
                bufferedCount.addAndGet(-chunk.remaining)
                leftoverChunk = null
            }
            while (true) {
                val peeked = rxQueue.peek() ?: break
                if (peeked is RxEvent.Closed) {
                    // Preserve EOF sentinel
                    break
                }
                val polled = rxQueue.poll()
                if (polled is RxEvent.Data) {
                    bufferedCount.addAndGet(-polled.remaining)
                }
            }
        }
    }

    private fun drainAvailableNonBlockingLocked(maxBytes: Int): ByteArray {
        val out = ByteArray(maxBytes)
        var written = 0

        while (written < maxBytes) {
            var current = leftoverChunk
            if (current == null || current.remaining <= 0) {
                leftoverChunk = null
                val next = rxQueue.peek()
                if (next is RxEvent.Data) {
                    rxQueue.poll()
                    current = next
                    leftoverChunk = current
                } else {
                    break
                }
            }

            val toCopy = minOf(maxBytes - written, current.remaining)
            System.arraycopy(current.bytes, current.offset, out, written, toCopy)
            current.offset += toCopy
            written += toCopy
            bufferedCount.addAndGet(-toCopy)

            if (current.remaining <= 0) {
                leftoverChunk = null
            }
        }

        return if (written == maxBytes) out else out.copyOf(written)
    }

    private fun pumpInputStream(stream: InputStream) {
        val readBuffer = ByteArray(READ_BUFFER_SIZE)
        try {
            while (connected && !Thread.currentThread().isInterrupted) {
                val bytesRead = stream.read(readBuffer)
                if (bytesRead < 0) {
                    // API 37+ and standard RFCOMM EOF (-1): mark closed & wake pending read()
                    signalReaderClosed(
                        TransportDisconnectedException("Bluetooth RFCOMM stream reached EOF (-1)"),
                    )
                    return
                }
                if (bytesRead == 0) {
                    continue
                }

                val chunk = readBuffer.copyOf(bytesRead)
                val dataEvent = RxEvent.Data(chunk)
                bufferedCount.addAndGet(bytesRead)

                var enqueued = false
                while (connected && !enqueued) {
                    enqueued = rxQueue.offer(dataEvent, 50L, TimeUnit.MILLISECONDS)
                }
                if (!enqueued) {
                    bufferedCount.addAndGet(-bytesRead)
                    return
                }
            }
        } catch (ioe: IOException) {
            signalReaderClosed(ioe)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            signalReaderClosed(null)
        }
    }

    private fun signalReaderClosed(cause: Throwable?) {
        synchronized(stateLock) {
            connected = false
            if (streamClosedCause == null && cause != null) {
                streamClosedCause = cause
            }
            enqueueClosedSentinel(streamClosedCause)
        }
    }

    private fun enqueueClosedSentinel(cause: Throwable?) {
        val sentinel = RxEvent.Closed(cause)
        if (!rxQueue.offer(sentinel)) {
            // Make room for the immediate-wake EOF sentinel if the bounded queue is completely full
            val evicted = rxQueue.poll()
            if (evicted is RxEvent.Data) {
                bufferedCount.addAndGet(-evicted.remaining)
            }
            rxQueue.offer(sentinel)
        }
    }

    companion object {
        val SPP_UUID: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")
        private const val READ_BUFFER_SIZE: Int = 512
        private const val QUEUE_CAPACITY: Int = 256
        private val POLL_SLICE_NANOS: Long = TimeUnit.MILLISECONDS.toNanos(20L)
    }
}
