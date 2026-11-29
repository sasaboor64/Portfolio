package com.redemption.tvremote.protocol

/**
 * Panasonic air-conditioner infrared protocol (the 216-bit "PANASONIC_AC" family).
 *
 * Written from the protocol as documented by the IRremoteESP8266 project
 * (github.com/crankyoldgit/IRremoteESP8266, ir_Panasonic.*): timings, byte layout and
 * checksum. Each press sends the AC's complete state, so the app works like the real remote.
 *
 * Message: 27 bytes, sent as two sections (bytes 0–7, a 10 ms gap, bytes 8–26), each with a
 * 3456/1728 µs header, bits LSB-first as a 432 µs mark plus a 1296 µs (1) or 432 µs (0)
 * space, and a closing 432 µs mark. Carrier 36.7 kHz.
 *  - byte 13: bit 0 power, bits 4–6 mode
 *  - byte 14: bits 1–5 temperature (°C)
 *  - byte 16: high nibble fan speed (+3), low nibble vertical swing
 *  - byte 17: low nibble horizontal swing (some remotes)
 *  - byte 21: quiet / powerful bits (positions differ by remote)
 *  - byte 26: checksum = 0xF4 + sum of bytes 0–25
 */
object PanasonicAc {
    const val CARRIER_HZ = 36_700
    const val MIN_TEMP = 16
    const val MAX_TEMP = 30
    private const val FAN_MODE_TEMP = 27

    enum class Mode(val code: Int, val label: String) {
        AUTO(0, "Auto"), COOL(3, "Cool"), DRY(2, "Dry"), FAN(6, "Fan"), HEAT(4, "Heat")
    }

    /** Fan speed 1 (min) … 5 (max), or auto. */
    enum class Fan(val code: Int, val label: String) {
        AUTO(7, "Auto"), MIN(0, "1"), LOW(1, "2"), MED(2, "3"), HIGH(3, "4"), MAX(4, "5")
    }

    /** Vertical vane: auto swing or a fixed position from highest (1) to lowest (5). */
    enum class Swing(val code: Int, val label: String) {
        AUTO(0xF, "Swing"), P1(1, "1"), P2(2, "2"), P3(3, "3"), P4(4, "4"), P5(5, "5")
    }

    /** Horizontal vanes (side to side), on ACs/remotes that have them. */
    enum class SwingH(val code: Int, val label: String) {
        AUTO(0xD, "Swing"), FULL_LEFT(0x9, "◀◀"), LEFT(0xA, "◀"), MIDDLE(0x6, "Mid"), RIGHT(0xB, "▶"), FULL_RIGHT(0xC, "▶▶")
    }

    /**
     * Remote families. Each starts from a message captured from a real remote, so bytes the
     * protocol docs don't explain are exactly what that remote sends.
     */
    enum class Model(val label: String, val remotes: String, internal val template: IntArray) {
        DKE("DKE", "A75C3704, A75C2616-1, PN1122V · most CS-…KE/PKR/DKW models", intArrayOf(
            0x02, 0x20, 0xE0, 0x04, 0x00, 0x00, 0x00, 0x06, 0x02, 0x20, 0xE0, 0x04, 0x00, 0x4E, 0x32, 0x80, 0xAF, 0x0D,
            0x00, 0x06, 0x60, 0x00, 0x00, 0x01, 0x00, 0x06, 0x00)),
        JKE("JKE", "A75C3747 · CS-YW…MKD", intArrayOf(
            0x02, 0x20, 0xE0, 0x04, 0x00, 0x00, 0x00, 0x06, 0x02, 0x20, 0xE0, 0x04, 0x00, 0x30, 0x32, 0x80, 0xAF, 0x00,
            0x00, 0x06, 0x60, 0x00, 0x00, 0x80, 0x00, 0x06, 0x00)),
        CKP("CKP", "A75C2311 · CS-ME…CKPG", intArrayOf(
            0x02, 0x20, 0xE0, 0x04, 0x00, 0x00, 0x00, 0x06, 0x02, 0x20, 0xE0, 0x04, 0x00, 0x4E, 0x2E, 0x80, 0xAF, 0x00,
            0x00, 0x0E, 0xE0, 0x10, 0x00, 0x01, 0x00, 0x06, 0x00)),
        NKE("NKE", "NKE series", intArrayOf(
            0x02, 0x20, 0xE0, 0x04, 0x00, 0x00, 0x00, 0x06, 0x02, 0x20, 0xE0, 0x04, 0x00, 0x00, 0x32, 0x80, 0xAF, 0x06,
            0x00, 0x0E, 0xE0, 0x00, 0x00, 0x81, 0x00, 0x00, 0x00)),
        RKR("RKR", "CS-Z…RKR", intArrayOf(
            0x02, 0x20, 0xE0, 0x04, 0x00, 0x00, 0x00, 0x06, 0x02, 0x20, 0xE0, 0x04, 0x00, 0x08, 0x32, 0x80, 0xAF, 0x0D,
            0x00, 0x0E, 0xE0, 0x00, 0x00, 0x89, 0x00, 0x00, 0x00));

        /** Horizontal vane control exists on these remotes. */
        internal val hasSwingH get() = this == DKE || this == RKR
        /**
         * Which bit of byte 21 is "powerful" (the other is "quiet"). CKP and RKR use bit 0 for
         * powerful per IRremoteESP8266; a real DKE-type AC was also observed to (user report,
         * Nov 2026: the documented layout had the two reversed).
         */
        internal val swappedQuiet get() = this == CKP || this == RKR || this == DKE
    }

    data class State(
        val power: Boolean = false,
        val mode: Mode = Mode.COOL,
        val temp: Int = 24,
        val fan: Fan = Fan.AUTO,
        val swing: Swing = Swing.AUTO,
        val swingH: SwingH = SwingH.AUTO,
        val quiet: Boolean = false,
        val powerful: Boolean = false,
    )

    /** The 27-byte message for [state] on a [model] remote. */
    fun encode(state: State, model: Model): IntArray {
        val b = model.template.copyOf()
        b[13] = (b[13] and 0x0E) or (state.mode.code shl 4) or (if (state.power) 1 else 0)
        val temp = if (state.mode == Mode.FAN) FAN_MODE_TEMP else state.temp.coerceIn(MIN_TEMP, MAX_TEMP)
        b[14] = (b[14] and 0xC1) or (temp shl 1)
        b[16] = ((state.fan.code + 3) shl 4) or state.swing.code
        if (model.hasSwingH) b[17] = (b[17] and 0xF0) or state.swingH.code
        val quietBit = if (model.swappedQuiet) 5 else 0
        val powerfulBit = if (model.swappedQuiet) 0 else 5
        b[21] = b[21] and ((1 shl quietBit) or (1 shl powerfulBit)).inv()
        if (state.quiet && !state.powerful) b[21] = b[21] or (1 shl quietBit)
        if (state.powerful) b[21] = b[21] or (1 shl powerfulBit)
        b[26] = checksum(b)
        return b
    }

    fun checksum(b: IntArray): Int = (0xF4 + (0..25).sumOf { b[it] }) and 0xFF

    /** On/off durations (µs) for ConsumerIrManager.transmit, both sections in one pattern. */
    fun pattern(bytes: IntArray): IntArray {
        val out = ArrayList<Int>(440)
        fun section(from: Int, to: Int) {
            out += 3456; out += 1728
            for (i in from until to) for (bit in 0 until 8) {
                out += 432
                out += if ((bytes[i] shr bit) and 1 == 1) 1296 else 432
            }
            out += 432
        }
        section(0, 8)
        out += 10_000
        section(8, 27)
        return out.toIntArray()
    }
}
