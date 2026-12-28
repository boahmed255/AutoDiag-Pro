package com.autodiag.pro.core.obd

import com.autodiag.pro.core.model.DtcStatus
import org.junit.Assert.*
import org.junit.Test

class ObdFrameParserTest {
    @Test fun decodesCommonDtc() {
        val result = ObdFrameParser.parseDtcs("43 01 03 00 00>", DtcStatus.STORED)
        assertTrue(result is ParseResult.Success)
        assertEquals("P0103", (result as ParseResult.Success).value.first().first)
    }

    @Test fun decodesRpmAndCoolant() {
        assertEquals(1726.0, ObdFrameParser.decodePid(0x0C, 0x1A, 0xF8)!!, 0.001)
        assertEquals(60.0, ObdFrameParser.decodePid(0x05, 100)!!, 0.001)
    }

    @Test fun recognizesAdapterErrors() {
        assertEquals(AdapterError.BUFFER_FULL, translateAdapterError("BUFFER FULL"))
        assertEquals(AdapterError.NO_DATA, translateAdapterError("NO DATA"))
    }

    @Test fun preservesRawPayload() {
        val raw = "41 0C 1A F8>"
        val parsed = ObdFrameParser.bytes(raw) as ParseResult.Success
        assertEquals(raw, parsed.rawPayload)
    }
}
