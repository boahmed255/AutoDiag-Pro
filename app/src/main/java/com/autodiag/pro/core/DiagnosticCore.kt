package com.autodiag.pro.core

import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Transport, ECU protocol and diagnostic-session states are deliberately separate.
 * UI must never infer ECU readiness from a successful Bluetooth/Wi-Fi connection.
 */
enum class TransportState {
    DISCONNECTED, PERMISSION_REQUIRED, BLUETOOTH_OFF, CONNECTING, CONNECTED, RECONNECTING, FAILED
}

enum class EcuState {
    UNKNOWN, INITIALIZING, NO_RESPONSE, READY, DEGRADED, BUSY, FAILED
}

enum class SessionPhase {
    IDLE, INITIALIZING, READY, POLLING, RECOVERING, FAILED
}

enum class DiagnosticFailure {
    ADAPTER_TIMEOUT, NO_ECU_RESPONSE, CLONE_UNSUPPORTED, SOCKET_CLOSED,
    PERMISSION_DENIED, PROTOCOL_ERROR, UNKNOWN
}

data class DiagnosticSnapshot(
    val transport: TransportState = TransportState.DISCONNECTED,
    val ecu: EcuState = EcuState.UNKNOWN,
    val phase: SessionPhase = SessionPhase.IDLE,
    val failure: DiagnosticFailure? = null,
    val reconnectAttempt: Int = 0
)

class ObdSessionController(
    private val maxAutomaticRetries: Int = 3
) {
    @Volatile
    private var current = DiagnosticSnapshot()

    fun snapshot(): DiagnosticSnapshot = current

    @Synchronized
    fun permissionRequired() {
        current = current.copy(
            transport = TransportState.PERMISSION_REQUIRED,
            ecu = EcuState.UNKNOWN,
            phase = SessionPhase.IDLE,
            failure = DiagnosticFailure.PERMISSION_DENIED
        )
    }

    @Synchronized
    fun bluetoothOff() {
        current = current.copy(
            transport = TransportState.BLUETOOTH_OFF,
            ecu = EcuState.UNKNOWN,
            phase = SessionPhase.IDLE,
            failure = null
        )
    }

    @Synchronized
    fun beginConnect() {
        current = current.copy(
            transport = TransportState.CONNECTING,
            ecu = EcuState.UNKNOWN,
            phase = SessionPhase.IDLE,
            failure = null,
            reconnectAttempt = 0
        )
    }

    @Synchronized
    fun transportConnected() {
        current = current.copy(
            transport = TransportState.CONNECTED,
            ecu = EcuState.INITIALIZING,
            phase = SessionPhase.INITIALIZING,
            failure = null
        )
    }

    @Synchronized
    fun initializationSucceeded(ecuResponded: Boolean) {
        current = if (ecuResponded) {
            current.copy(ecu = EcuState.READY, phase = SessionPhase.READY, failure = null)
        } else {
            current.copy(
                ecu = EcuState.NO_RESPONSE,
                phase = SessionPhase.FAILED,
                failure = DiagnosticFailure.NO_ECU_RESPONSE
            )
        }
    }

    @Synchronized
    fun startPolling() {
        check(current.transport == TransportState.CONNECTED) { "Transport is not connected" }
        check(current.ecu == EcuState.READY) { "ECU is not ready" }
        current = current.copy(phase = SessionPhase.POLLING)
    }

    @Synchronized
    fun pausePollingForExclusiveCommand() {
        if (current.phase == SessionPhase.POLLING) {
            current = current.copy(phase = SessionPhase.READY)
        }
    }

    @Synchronized
    fun markDegraded() {
        if (current.transport == TransportState.CONNECTED) {
            current = current.copy(ecu = EcuState.DEGRADED)
        }
    }

    /** Returns the next retry delay in milliseconds, or null after retry budget is exhausted. */
    @Synchronized
    fun transportLost(reason: DiagnosticFailure): Long? {
        val nextAttempt = current.reconnectAttempt + 1
        if (nextAttempt > maxAutomaticRetries) {
            current = current.copy(
                transport = TransportState.FAILED,
                ecu = EcuState.FAILED,
                phase = SessionPhase.FAILED,
                failure = reason
            )
            return null
        }

        current = current.copy(
            transport = TransportState.RECONNECTING,
            ecu = EcuState.UNKNOWN,
            phase = SessionPhase.RECOVERING,
            failure = reason,
            reconnectAttempt = nextAttempt
        )
        return 1_000L shl (nextAttempt - 1) // 1s, 2s, 4s
    }

    @Synchronized
    fun fail(reason: DiagnosticFailure) {
        current = current.copy(
            transport = if (reason == DiagnosticFailure.SOCKET_CLOSED)
                TransportState.FAILED else current.transport,
            ecu = EcuState.FAILED,
            phase = SessionPhase.FAILED,
            failure = reason
        )
    }

    @Synchronized
    fun disconnect() {
        current = DiagnosticSnapshot()
    }
}

/** A synchronous, serialized command lane. Transport implementations own I/O timeouts. */
interface ObdCommandChannel {
    @Throws(Exception::class)
    fun exchange(command: String, timeoutMs: Long): String
}

class ObdCommandQueue(private val channel: ObdCommandChannel) {
    private val lock = ReentrantLock(true)

    fun execute(command: String, timeoutMs: Long = 2_500L): String {
        require(command.isNotBlank()) { "Command cannot be blank" }
        require(timeoutMs in 100L..30_000L) { "Timeout out of supported range" }
        return lock.withLock { channel.exchange(command.trim(), timeoutMs) }
    }
}

data class PidReading(val pid: Int, val raw: Int, val value: Double, val unit: String)

object ObdDecoders {
    fun decodeMode01(responseHex: String, pid: Int): PidReading? {
        require(pid in 0..0xFF)
        val bytes = responseHex.uppercase()
            .replace(Regex("[^0-9A-F]"), "")
            .chunked(2)
            .mapNotNull { it.takeIf(String::isNotEmpty)?.toIntOrNull(16) }
        val marker = bytes.indexOfFirstIndexed { index, value ->
            value == 0x41 && bytes.getOrNull(index + 1) == pid
        }
        if (marker < 0) return null
        val a = bytes.getOrNull(marker + 2) ?: return null
        val b = bytes.getOrNull(marker + 3)

        return when (pid) {
            0x0C -> {
                val second = b ?: return null
                val raw = (a shl 8) or second
                PidReading(pid, raw, raw / 4.0, "rpm")
            }
            0x0D -> PidReading(pid, a, a.toDouble(), "km/h")
            0x05 -> PidReading(pid, a, (a - 40).toDouble(), "°C")
            0x0F -> PidReading(pid, a, (a - 40).toDouble(), "°C")
            0x11 -> PidReading(pid, a, a * 100.0 / 255.0, "%")
            0x2F -> PidReading(pid, a, a * 100.0 / 255.0, "%")
            0x42 -> {
                val second = b ?: return null
                val raw = (a shl 8) or second
                PidReading(pid, raw, raw / 1000.0, "V")
            }
            else -> PidReading(pid, a, a.toDouble(), "raw")
        }
    }

    fun decodeDtc(first: Int, second: Int): String {
        require(first in 0..255 && second in 0..255)
        val family = listOf('P', 'C', 'B', 'U')[(first ushr 6) and 0x03]
        val digit2 = (first ushr 4) and 0x03
        val digit3 = first and 0x0F
        val digit4 = (second ushr 4) and 0x0F
        val digit5 = second and 0x0F
        return "$family$digit2" +
            "0123456789ABCDEF"[digit3] +
            "0123456789ABCDEF"[digit4] +
            "0123456789ABCDEF"[digit5]
    }

    fun decodeDtcPayload(payload: ByteArray): List<String> {
        require(payload.size % 2 == 0) { "DTC payload must contain complete byte pairs" }
        return payload.asList().chunked(2).mapNotNull { pair ->
            val a = pair[0].toInt() and 0xFF
            val b = pair[1].toInt() and 0xFF
            if (a == 0 && b == 0) null else decodeDtc(a, b)
        }.distinct()
    }

    private inline fun <T> List<T>.indexOfFirstIndexed(predicate: (Int, T) -> Boolean): Int {
        for (i in indices) if (predicate(i, this[i])) return i
        return -1
    }
}

data class UdsNegativeResponse(
    val requestedService: Int,
    val nrc: Int
)

sealed class UdsResult {
    data class Positive(val responseService: Int, val payload: ByteArray) : UdsResult()
    data class Negative(val response: UdsNegativeResponse) : UdsResult()
}

object UdsDecoder {
    /** Input must already be reassembled from ISO-TP frames. */
    fun parse(payload: ByteArray, requestedService: Int): UdsResult {
        require(payload.isNotEmpty()) { "Empty UDS payload" }
        val sid = payload[0].toInt() and 0xFF

        if (sid == 0x7F) {
            require(payload.size >= 3) { "Malformed UDS negative response" }
            val originalSid = payload[1].toInt() and 0xFF
            val nrc = payload[2].toInt() and 0xFF
            require(originalSid == requestedService) { "Negative response SID mismatch" }
            return UdsResult.Negative(UdsNegativeResponse(originalSid, nrc))
        }

        val expectedPositiveSid = (requestedService + 0x40) and 0xFF
        require(sid == expectedPositiveSid) {
            "Unexpected UDS SID 0x%02X; expected 0x%02X".format(sid, expectedPositiveSid)
        }
        return UdsResult.Positive(sid, payload.copyOfRange(1, payload.size))
    }
}
