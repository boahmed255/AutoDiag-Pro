package com.autodiag.pro.core.obd

import com.autodiag.pro.core.model.DtcSystem

object ObdFrameParser {
    /** Normalizes ELM text and extracts hexadecimal bytes while preserving the original payload. */
    fun bytes(raw: String): ParseResult<List<Int>> {
        val cleaned = raw.lineSequence()
            .map { it.substringBefore('>').trim() }
            .filterNot { it.isBlank() || it.startsWith("SEARCHING", true) || it.startsWith("AT", true) }
            .joinToString(" ")
        val tokens = cleaned.split(Regex("[\\s:]+")).filter { it.isNotBlank() }
        if (tokens.any { it.equals("NO DATA", true) || it.contains("ERROR", true) }) {
            return ParseResult.Error("Adapter returned no usable data", raw)
        }
        val parsed = tokens.mapNotNull { token ->
            val normalized = token.removePrefix("0x").removePrefix("0X")
            normalized.takeIf { it.length == 2 && it.all { ch -> ch.digitToIntOrNull(16) != null } }
                ?.toInt(16)
        }
        return when {
            parsed.isEmpty() -> ParseResult.Error("No hexadecimal bytes found", raw)
            parsed.size < tokens.size -> ParseResult.Partial(parsed, listOf("Some non-byte tokens were ignored"), raw)
            else -> ParseResult.Success(parsed, raw)
        }
    }

    fun decodeDtc(a: Int, b: Int): String {
        val systems = listOf('P', 'C', 'B', 'U')
        val system = systems[(a shr 6) and 0x03]
        val digit2 = (a shr 4) and 0x03
        val digit3 = a and 0x0F
        return "$system$digit2" + digit3.toString(16).uppercase() +
            ((b shr 4) and 0x0F).toString(16).uppercase() +
            (b and 0x0F).toString(16).uppercase()
    }

    /** Parses Mode 03/07/0A payload bytes after the positive response header. */
    fun parseDtcs(raw: String, status: com.autodiag.pro.core.model.DtcStatus): ParseResult<List<Pair<String, DtcSystem>>> {
        val byteResult = bytes(raw)
        val data = when (byteResult) {
            is ParseResult.Success -> byteResult.value
            is ParseResult.Partial -> byteResult.value
            is ParseResult.Error -> return byteResult
        }
        val headerIndex = data.indexOfFirst { it == 0x43 || it == 0x47 || it == 0x4A }
        if (headerIndex < 0) return ParseResult.Error("Expected positive DTC response header", raw)
        val payload = data.drop(headerIndex + 1)
        val codes = payload.chunked(2).mapNotNull { pair ->
            if (pair.size < 2 || (pair[0] == 0 && pair[1] == 0)) null
            else decodeDtc(pair[0], pair[1])
        }.map { code ->
            val system = when (code.first()) {
                'P' -> DtcSystem.POWERTRAIN
                'C' -> DtcSystem.CHASSIS
                'B' -> DtcSystem.BODY
                'U' -> DtcSystem.NETWORK
                else -> DtcSystem.UNKNOWN
            }
            code to system
        }
        return if (byteResult is ParseResult.Partial)
            ParseResult.Partial(codes, byteResult.warnings, raw)
        else ParseResult.Success(codes, raw)
    }

    /** Common Mode 01 PID decoders; unsupported PIDs return null rather than guessing. */
    fun decodePid(pid: Int, a: Int, b: Int = 0, c: Int = 0, d: Int = 0): Double? = when (pid) {
        0x0C -> ((a * 256 + b) / 4.0) // RPM
        0x0D -> a.toDouble() // km/h
        0x05 -> a - 40.0 // coolant °C
        0x0F -> a - 40.0 // intake °C
        0x11 -> a * 100.0 / 255.0 // throttle %
        0x10 -> (a * 256 + b) / 100.0 // MAF g/s
        0x06 -> (a - 128) * 100.0 / 128.0 // STFT bank 1 %
        0x0B -> a.toDouble() // MAP kPa
        0x42 -> (a * 256 + b) / 1000.0 // control module voltage
        else -> null
    }
}
