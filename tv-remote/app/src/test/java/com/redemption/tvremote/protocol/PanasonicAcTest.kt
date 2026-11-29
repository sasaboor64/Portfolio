package com.redemption.tvremote.protocol

import com.redemption.tvremote.protocol.PanasonicAc.Fan
import com.redemption.tvremote.protocol.PanasonicAc.Mode
import com.redemption.tvremote.protocol.PanasonicAc.Model
import com.redemption.tvremote.protocol.PanasonicAc.State
import com.redemption.tvremote.protocol.PanasonicAc.Swing
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Expected messages are real captures published with IRremoteESP8266's tests
 * (ir_Panasonic_test.cpp), e.g. issue #1024 for the DKE remote.
 */
class PanasonicAcTest {
    private fun hex(vararg b: Int) = b

    @Test fun dkeHeat25MatchesARealRemote() {
        val expected = hex(0x02, 0x20, 0xE0, 0x04, 0x00, 0x00, 0x00, 0x06, 0x02, 0x20, 0xE0, 0x04, 0x00, 0x4F, 0x32, 0x80,
            0xAF, 0x0D, 0x00, 0x06, 0x60, 0x00, 0x00, 0x01, 0x00, 0x06, 0x30)
        val got = PanasonicAc.encode(State(power = true, mode = Mode.HEAT, temp = 25), Model.DKE)
        assertArrayEquals(expected, got)
    }

    @Test fun jkeCool25OffMatchesARealRemote() {
        val expected = hex(0x02, 0x20, 0xE0, 0x04, 0x00, 0x00, 0x00, 0x06, 0x02, 0x20, 0xE0, 0x04, 0x00, 0x30, 0x32, 0x80,
            0xAF, 0x00, 0x00, 0x06, 0x60, 0x00, 0x00, 0x80, 0x00, 0x06, 0x83)
        assertArrayEquals(expected, PanasonicAc.encode(State(power = false, mode = Mode.COOL, temp = 25), Model.JKE))
    }

    @Test fun ckpPowerfulAndQuietMatchRealRemotes() {
        val powerful = hex(0x02, 0x20, 0xE0, 0x04, 0x00, 0x00, 0x00, 0x06, 0x02, 0x20, 0xE0, 0x04, 0x00, 0x4E, 0x2E, 0x80,
            0xAF, 0x00, 0x00, 0x0E, 0xE0, 0x11, 0x00, 0x01, 0x00, 0x06, 0xB7)
        val quiet = hex(0x02, 0x20, 0xE0, 0x04, 0x00, 0x00, 0x00, 0x06, 0x02, 0x20, 0xE0, 0x04, 0x00, 0x4E, 0x2E, 0x80,
            0xAF, 0x00, 0x00, 0x0E, 0xE0, 0x30, 0x00, 0x01, 0x00, 0x06, 0xD6)
        val base = State(power = false, mode = Mode.HEAT, temp = 23)
        assertArrayEquals(powerful, PanasonicAc.encode(base.copy(powerful = true), Model.CKP))
        assertArrayEquals(quiet, PanasonicAc.encode(base.copy(quiet = true), Model.CKP))
    }

    @Test fun dkePowerfulAndQuietUseTheBitsARealAcReads() {
        // On a real DKE-type AC the documented quiet/powerful bits were reversed (user report):
        // powerful = byte 21 bit 0, quiet = bit 5, like CKP.
        val powerful = PanasonicAc.encode(State(power = true, powerful = true), Model.DKE)
        val quiet = PanasonicAc.encode(State(power = true, quiet = true), Model.DKE)
        assertEquals(0x01, powerful[21])
        assertEquals(0x20, quiet[21])
        assertEquals(PanasonicAc.checksum(powerful), powerful[26])
    }

    @Test fun horizontalSwingGoesInByte17OnRemotesThatHaveIt() {
        for (h in PanasonicAc.SwingH.entries) {
            val b = PanasonicAc.encode(State(power = true, swingH = h), Model.DKE)
            assertEquals(h.code, b[17] and 0x0F)
            assertEquals(PanasonicAc.checksum(b), b[26])
        }
        assertEquals(PanasonicAc.SwingH.FULL_LEFT.code, PanasonicAc.encode(State(swingH = PanasonicAc.SwingH.FULL_LEFT), Model.RKR)[17] and 0x0F)
        // JKE and CKP remotes have no horizontal vane setting: byte 17 is left alone.
        assertEquals(0x00, PanasonicAc.encode(State(swingH = PanasonicAc.SwingH.LEFT), Model.JKE)[17])
    }

    @Test fun fieldsLandWhereTheProtocolSays() {
        val b = PanasonicAc.encode(State(power = true, mode = Mode.COOL, temp = 18, fan = Fan.HIGH, swing = Swing.P2), Model.DKE)
        assertEquals(1, b[13] and 1)
        assertEquals(3, (b[13] shr 4) and 7)
        assertEquals(18, (b[14] shr 1) and 0x1F)
        assertEquals(Fan.HIGH.code + 3, b[16] shr 4)
        assertEquals(2, b[16] and 0xF)
        assertEquals(PanasonicAc.checksum(b), b[26])
        // Temperature is clamped to the AC's range; fan-only mode always sends 27 °C.
        assertEquals(30, (PanasonicAc.encode(State(temp = 40), Model.DKE)[14] shr 1) and 0x1F)
        assertEquals(27, (PanasonicAc.encode(State(mode = Mode.FAN, temp = 18), Model.DKE)[14] shr 1) and 0x1F)
    }

    @Test fun irPatternHasTwoSectionsWithCorrectTimings() {
        val bytes = PanasonicAc.encode(State(power = true), Model.DKE)
        val p = PanasonicAc.pattern(bytes)
        assertEquals(2 + 8 * 8 * 2 + 1 + 1 + 2 + 19 * 8 * 2 + 1, p.size)
        assertEquals(listOf(3456, 1728), p.take(2))
        val gapAt = 2 + 128 + 1
        assertEquals(10_000, p[gapAt])
        assertEquals(listOf(3456, 1728), p.slice(gapAt + 1..gapAt + 2))
        assertTrue(p.size % 2 == 1 && p.sum() < 2_000_000)
        // Decode section 2 back to bytes and compare.
        val decoded = (0 until 19).map { byte ->
            (0 until 8).sumOf { bit -> if (p[gapAt + 3 + (byte * 8 + bit) * 2 + 1] == 1296) 1 shl bit else 0 }
        }
        assertEquals(bytes.drop(8), decoded)
    }
}
