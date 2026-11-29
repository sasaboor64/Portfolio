package com.redemption.tvremote.protocol

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TvIrTest {

    /** Decodes one SIRC frame back to (command, device). */
    private fun decodeSirc(p: IntArray, start: Int = 0): Pair<Int, Int> {
        assertEquals(2400, p[start])
        var cmd = 0; var dev = 0
        for (i in 0 until 12) {
            assertEquals(600, p[start + 1 + i * 2])
            val bit = if (p[start + 2 + i * 2] == 1200) 1 else 0
            if (i < 7) cmd = cmd or (bit shl i) else dev = dev or (bit shl (i - 7))
        }
        return cmd to dev
    }

    @Test fun sonyPowerIsSircCommand21Device1SentThreeTimes() {
        val code = TvIr.Brand.SONY.powerToggle()
        assertEquals(40_000, code.carrierHz)
        val p = code.pattern
        val frameLen = 1 + 12 * 2 // header + 12 (space, mark) pairs
        assertEquals(frameLen * 3 + 2, p.size) // three frames, two gaps between them
        assertEquals(21 to 1, decodeSirc(p, 0))
        assertEquals(21 to 1, decodeSirc(p, frameLen + 1))
        assertEquals(21 to 1, decodeSirc(p, 2 * (frameLen + 1)))
        // Frames start 45 ms apart.
        assertEquals(45_000, p.take(frameLen + 1).sum())
        assertTrue(p.size % 2 == 1) // ends on a mark, as ConsumerIrManager expects
    }

    @Test fun sonyHasDiscreteOnAndOff() {
        assertEquals(46 to 1, decodeSirc(TvIr.Brand.SONY.powerOn()!!.pattern))
        assertEquals(47 to 1, decodeSirc(TvIr.Brand.SONY.powerOff()!!.pattern))
        assertNull(TvIr.Brand.LG.powerOn())
    }

    private fun decode32(p: IntArray): Long {
        var v = 0L
        for (i in 0 until 32) v = (v shl 1) or (if (p[3 + i * 2] > 1000) 1L else 0L)
        return v
    }

    @Test fun samsungAndLgEncodeTheirPowerCodes() {
        val samsung = TvIr.Brand.SAMSUNG.powerToggle()
        assertEquals(38_000, samsung.carrierHz)
        assertEquals(listOf(4500, 4500), samsung.pattern.take(2))
        assertEquals(0xE0E040BFL, decode32(samsung.pattern))
        assertEquals(67, samsung.pattern.size)

        val lg = TvIr.Brand.LG.powerToggle()
        assertEquals(listOf(9000, 4500), lg.pattern.take(2))
        assertEquals(0x20DF10EFL, decode32(lg.pattern))
    }
}
