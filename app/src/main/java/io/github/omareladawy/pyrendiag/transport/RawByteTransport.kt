package io.github.omareladawy.pyrendiag.transport

import java.io.Closeable
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Pyserial-compatible raw byte stream abstraction shared by Kotlin OBD-II clients and future
 * PyRen3 (mod_elm.Port) bridges.
 *
 * Implementations MUST obey the strict [read] contract:
 * 1. Return immediately once `1..maxBytes` are available (do NOT block waiting to fill `maxBytes`).
 * 2. Return an empty [ByteArray] ONLY if `0` bytes arrive before `timeoutMs` expires.
 * 3. Throw [TransportCancelledException] if `cancelFlag` becomes `true`.
 * 4. Throw [TransportDisconnectedException] if disconnected or on EOF / stream close (`-1`).
 */
interface RawByteTransport : Closeable {
    val isConnected: Boolean

    @Throws(TransportException::class)
    fun connect()

    fun disconnect()

    @Throws(TransportException::class)
    fun write(bytes: ByteArray)

    @Throws(TransportException::class)
    fun read(maxBytes: Int, timeoutMs: Long, cancelFlag: AtomicBoolean): ByteArray

    @Throws(TransportException::class)
    fun availableBytes(): Int

    @Throws(TransportException::class)
    fun clearInputBuffer()

    override fun close() {
        disconnect()
    }
}
