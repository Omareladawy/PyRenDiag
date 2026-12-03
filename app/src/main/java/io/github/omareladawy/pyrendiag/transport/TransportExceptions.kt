package io.github.omareladawy.pyrendiag.transport

import java.io.IOException

/**
 * Base exception for all ELM327 / raw transport errors.
 */
open class TransportException(
    message: String,
    cause: Throwable? = null,
) : IOException(message, cause)

/**
 * Thrown when the underlying transport disconnects, closes, or reaches EOF (e.g., read() == -1).
 */
class TransportDisconnectedException(
    message: String = "Transport disconnected",
    cause: Throwable? = null,
) : TransportException(message, cause)

/**
 * Thrown when an in-flight transport operation is cooperatively cancelled via cancelFlag.
 */
class TransportCancelledException(
    message: String = "Transport operation cancelled",
    cause: Throwable? = null,
) : TransportException(message, cause)

/**
 * Thrown by higher-level protocol clients when an expected delimiter (such as '>') does not
 * arrive within the allotted per-command timeout.
 */
class TransportTimeoutException(
    message: String = "Timed out waiting for adapter response",
    cause: Throwable? = null,
) : TransportException(message, cause)
