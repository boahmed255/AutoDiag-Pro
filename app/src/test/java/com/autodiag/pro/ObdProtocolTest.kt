package com.autodiag.pro

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import org.junit.Test

class ObdProtocolTest {

    @Test
    fun parsesTwoByteRpmPid() {
        val value = ObdProtocol.parseMode01("SEARCHING... 41 0C 1A F8", "0C", 2)
        assertEquals(6904, value?.raw)
    }

    @Test
    fun decodesStoredTroubleCodesAndSkipsPadding() {
        assertEquals(
            listOf("P0133", "P0302"),
            ObdProtocol.decodeDtc("43 01 33 03 02 00 00", "43")
        )
    }

    @Test
    fun decodesSupportedPidBitmap() {
        assertEquals(
            listOf(1, 32),
            ObdProtocol.decodeSupportedPids("41 00 80 00 00 01", "00")
        )
    }

    @Test
    fun rejectsUnsupportedOrMalformedPidBitmap() {
        assertEquals(emptyList<Int>(), ObdProtocol.decodeSupportedPids("NO DATA", "00"))
        assertEquals(emptyList<Int>(), ObdProtocol.decodeSupportedPids("41 00 80", "00"))
    }

    @Test
    fun parsesVinFromSingleFrameResponse() {
        assertEquals(
            "1HGCM82633A004521",
            ObdProtocol.parseVin("49 02 01 31 48 47 43 4D 38 32 36 33 33 41 30 30 34 35 32 31")
        )
    }

    @Test
    fun parsesVinAcrossIsoTpConsecutiveFrames() {
        assertEquals(
            "1HGCM82633A004521",
            ObdProtocol.parseVin("49 02 01 31 48 47 43 4D 38 32 36 33 33 21 41 30 30 34 35 22 32 31")
        )
    }

    @Test
    fun rejectsIncompleteVin() {
        assertNull(ObdProtocol.parseVin("49 02 01 31 48 47 43"))
    }
}

class DtcDecoderLanguageTest {

    @Test
    fun englishDtcDescriptionDoesNotMixArabicText() {
        val description = DtcDecoder.describe("P0300", arabic = false)
        assertTrue(description.contains("Random/Multiple Cylinder Misfire"))
        assertFalse(description.contains("اختلال"))
    }

    @Test
    fun arabicDtcDescriptionUsesArabicText() {
        val description = DtcDecoder.describe("P0300", arabic = true)
        assertTrue(description.contains("اختلال احتراق"))
        assertFalse(description.contains("Random/Multiple"))
    }
}
