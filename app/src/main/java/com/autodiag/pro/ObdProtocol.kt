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

    /** Decode the four-byte SAE J1979 supported-PID bitmap for 01 00/20/40/60. */
    fun decodeSupportedPids(response: String, requestedBase: String): List<Int> {
        if (!requestedBase.matches(Regex("[0-9A-Fa-f]{2}"))) return emptyList()
        val base = requestedBase.toIntOrNull(16) ?: return emptyList()
        val clean = normalizeHex(response)
        val marker = "41" + requestedBase.uppercase()
        val index = clean.indexOf(marker)
        if (index < 0) return emptyList()
        val start = index + marker.length
        if (clean.length < start + 8) return emptyList()
        val bitmap = clean.substring(start, start + 8).chunked(2).mapNotNull { it.toIntOrNull(16) }
        if (bitmap.size != 4) return emptyList()
        return buildList {
            bitmap.forEachIndexed { byteIndex, byte ->
                for (bit in 7 downTo 0) {
                    if ((byte and (1 shl bit)) != 0) add(base + byteIndex * 8 + (8 - bit))
                }
            }
        }
    }

    /** Parses ISO-TP multi-frame Mode 09 PID 02 VIN responses, ignoring frame-control bytes. */
    fun parseVin(response: String): String? {
        val tokens = response.uppercase().split(Regex("[^0-9A-F]+"))
            .filter { it.isNotBlank() }
        val bytes = tokens.flatMap { token ->
            if (token.length >= 2 && token.length % 2 == 0) token.chunked(2).mapNotNull { it.toIntOrNull(16) }
            else emptyList()
        }
        val start = (0 until bytes.size - 1).firstOrNull { bytes[it] == 0x49 && bytes[it + 1] == 0x02 }
            ?: return null
        var index = start + 2
        // The first ISO-TP data frame begins with sequence/length byte 01.
        if (index < bytes.size && bytes[index] == 0x01) index++
        val vin = StringBuilder()
        while (index < bytes.size && vin.length < 17) {
            val value = bytes[index++]
            // Skip subsequent ISO-TP consecutive-frame headers (21, 22, ...).
            if (value in 0x21..0x2F || value in 0x10..0x1F) continue
            if (value in 0x30..0x39 || value in 0x41..0x5A) vin.append(value.toChar())
        }
        val result = vin.toString()
        return result.takeIf { it.length == 17 && it.matches(Regex("[A-HJ-NPR-Z0-9]{17}")) }
    }

    fun isElmNegativeResponse(response: String): Boolean {
        val upper = response.uppercase()
        return listOf("NO DATA", "UNABLE TO CONNECT", "CAN ERROR", "BUS INIT", "STOPPED", "?")
            .any { upper.contains(it) }
    }
}
