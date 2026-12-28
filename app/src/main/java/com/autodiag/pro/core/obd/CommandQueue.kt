package com.autodiag.pro.core.obd

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.TimeoutCancellationException
import java.io.IOException

enum class CommandPriority(val rank: Int) { SAFETY(0), DIAGNOSTIC(1), LIVE_DATA(2), BACKGROUND(3) }

data class ObdCommand(
    val text: String,
    val priority: CommandPriority = CommandPriority.LIVE_DATA,
    val timeoutMs: Long = 1800,
    val retries: Int = 1
)

interface ObdTransport {
    suspend fun write(command: String)
    suspend fun readResponse(): String
    suspend fun close()
}

/**
 * Single-flight transport gate. No two AT/PID commands can consume each other's response.
 * Priority is explicit at the API boundary; callers should submit safety/diagnostic work first.
 */
class CommandQueue(private val transport: ObdTransport) {
    private val mutex = Mutex()
    @Volatile private var closed = false

    suspend fun execute(command: ObdCommand): ParseResult<String> = withContext(Dispatchers.IO) {
        mutex.withLock {
            if (closed) return@withContext ParseResult.Error("Transport is closed", "")
            var lastError = ""
            repeat(command.retries.coerceAtLeast(0) + 1) {
                try {
                    val response = withTimeout(command.timeoutMs) {
                        transport.write(command.text.trim() + "\r")
                        transport.readResponse()
                    }
                    return@withContext ParseResult.Success(response, response)
                } catch (e: TimeoutCancellationException) {
                    lastError = "TIMEOUT"
                } catch (e: IOException) {
                    lastError = e.message ?: "I/O error"
                }
            }
            ParseResult.Error(lastError, lastError)
        }
    }

    suspend fun close() = withContext(Dispatchers.IO) {
        mutex.withLock { closed = true; transport.close() }
    }
}
