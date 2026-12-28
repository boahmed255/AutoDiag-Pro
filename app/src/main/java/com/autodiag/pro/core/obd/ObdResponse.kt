package com.autodiag.pro.core.obd

sealed interface ParseResult<out T> {
    data class Success<T>(val value: T, val rawPayload: String) : ParseResult<T>
    data class Partial<T>(val value: T, val warnings: List<String>, val rawPayload: String) : ParseResult<T>
    data class Error(val reason: String, val rawPayload: String) : ParseResult<Nothing>
}

enum class AdapterError { NO_DATA, BUS_INIT_ERROR, UNABLE_TO_CONNECT, BUFFER_FULL, STOPPED, TIMEOUT, UNKNOWN }

fun translateAdapterError(raw: String): AdapterError {
    val value = raw.uppercase()
    return when {
        "NO DATA" in value -> AdapterError.NO_DATA
        "BUS INIT" in value -> AdapterError.BUS_INIT_ERROR
        "UNABLE TO CONNECT" in value -> AdapterError.UNABLE_TO_CONNECT
        "BUFFER FULL" in value -> AdapterError.BUFFER_FULL
        "STOPPED" in value -> AdapterError.STOPPED
        "TIMEOUT" in value || "NO PROMPT" in value -> AdapterError.TIMEOUT
        else -> AdapterError.UNKNOWN
    }
}
