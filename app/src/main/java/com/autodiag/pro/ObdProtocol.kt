package com.autodiag.pro

/**
 * Pure OBD-II / ELM327 protocol helpers.
 * Kept independent of Android UI and transport so Bluetooth and Wi-Fi
 * can share the exact same parsing and validation rules.
 */
object ObdProtocol {

    data class PidValue(
        val pid: String,
        val bytes: List<Int>,
        val raw: Int
    )

    fun normalizeHex(response: String): String =
        response.uppercase().replace(Regex("[^0-9A-F]"), "")

    /**
     * Finds a positive Mode 01 response (41 + PID) and decodes its data bytes.
     * Returns null for NO DATA, malformed, negative or incomplete responses.
     */
    fun parseMode01(response: String, pid: String, byteCount: Int = 1): PidValue? {
        require(pid.matches(Regex("[0-9A-Fa-f]{2}")))
        require(byteCount in 1..4)
        val marker = "41" + pid.uppercase()
        val clean = normalizeHex(response)
        val index = clean.indexOf(marker)
        if (index < 0) return null
        val start = index + marker.length
        val end = start + byteCount * 2
        if (end > clean.length) return null
        val bytes = (start until end step 2).map { clean.substring(it, it + 2).toIntOrNull(16) ?: return null }
        val raw = bytes.fold(0) { acc, value -> (acc shl 8) or value }
        return PidValue(pid.uppercase(), bytes, raw)
    }

    fun decodeMode01(response: String, marker: String): Int? {
        if (!marker.startsWith("41") || marker.length != 4) return null
        val pid = marker.substring(2)
        val byteCount = if (pid in setOf("0C", "10", "42")) 2 else 1
        return parseMode01(response, pid, byteCount)?.raw
    }

    /**
     * Decodes Mode 03/07/0A payloads. DTC bytes are decoded in pairs;
     * 0000 padding is ignored and duplicate codes are removed.
     */
    fun decodeDtc(response: String, positiveMode: String): List<String> {
        val marker = positiveMode.uppercase()
        if (marker !in setOf("43", "47", "4A")) return emptyList()
        val clean = normalizeHex(response)
        val index = clean.indexOf(marker)
        if (index < 0) return emptyList()
        val payload = clean.substring(index + marker.length)
        val codes = mutableListOf<String>()
        var offset = 0
        while (offset + 4 <= payload.length) {
            val a = payload.substring(offset, offset + 2).toIntOrNull(16) ?: break
            val b = payload.substring(offset + 2, offset + 4).toIntOrNull(16) ?: break
            offset += 4
            if (a == 0 && b == 0) continue
            val family = listOf("P", "C", "B", "U")[(a shr 6) and 0x03]
            val digit = (a shr 4) and 0x03
            codes += String.format("%s%d%02X%02X", family, digit, a and 0x0F, b)
        }
        return codes.distinct()
    }

    /** Parses ISO-TP multi-frame Mode 09 PID 02 VIN responses. */
    fun parseVin(response: String): String? {
        val tokens = response.uppercase().split(Regex("[^0-9A-F]+")).filter { it.isNotBlank() }
        val bytes = mutableListOf<Int>()
        var i = 0
        while (i + 2 < tokens.size) {
            if (tokens[i] == "49" && tokens[i + 1] == "02") {
                i += 3 // Skip ISO-TP frame sequence byte.
                while (i < tokens.size && tokens[i] != "49") {
                    tokens[i].toIntOrNull(16)?.let { bytes.add(it) }
                    i++
                }
            } else i++
        }
        val vin = bytes.mapNotNull { it.takeIf { b -> b in 0x20..0x7E }?.toChar() }
            .joinToString("").filter { it.isLetterOrDigit() }
        return vin.takeIf { it.length == 17 }
    }

    fun isElmNegativeResponse(response: String): Boolean {
        val upper = response.uppercase()
        return listOf("NO DATA", "UNABLE TO CONNECT", "CAN ERROR", "BUS INIT", "STOPPED", "?")
            .any { upper.contains(it) }
    }
}
