package com.redemption.tvremote.protocol

/**
 * Infrared power codes for TVs, for phones with an IR blaster. Works even when the TV is
 * fully off and unreachable on the network.
 *
 * - Sony: SIRC 12-bit, 40 kHz, device 1. Power toggle = 21, discrete power on = 46, off = 47.
 * - Samsung: 32-bit "Samsung" protocol, 38 kHz, power toggle 0xE0E040BF.
 * - LG: NEC, 38 kHz, power toggle 0x20DF10EF.
 */
object TvIr {

    class Code(val carrierHz: Int, val pattern: IntArray)

    enum class Brand(val label: String) {
        SONY("Sony / BRAVIA"), SAMSUNG("Samsung"), LG("LG");

        fun powerToggle(): Code = when (this) {
            SONY -> sirc(device = 1, command = 21)
            SAMSUNG -> samsung32(0xE0E040BFL)
            LG -> nec32(0x20DF10EFL)
        }

        /** Discrete on/off where the brand has them (so "turn on" never turns an on TV off). */
        fun powerOn(): Code? = if (this == SONY) sirc(device = 1, command = 46) else null
        fun powerOff(): Code? = if (this == SONY) sirc(device = 1, command = 47) else null
    }

    /**
     * Sony SIRC: 2.4 ms header mark, 0.6 ms spaces, 1.2 ms mark for 1 and 0.6 ms for 0,
     * 7 command bits then [deviceBits] device bits, least significant bit first. Sent
     * [repeats] times, each frame starting 45 ms after the previous one.
     */
    fun sirc(device: Int, command: Int, deviceBits: Int = 5, repeats: Int = 3): Code {
        val bits = (0 until 7).map { (command shr it) and 1 } + (0 until deviceBits).map { (device shr it) and 1 }
        return Code(40_000, buildSirc(bits, repeats))
    }

    private fun buildSirc(bits: List<Int>, repeats: Int): IntArray {
        val frame = ArrayList<Int>()
        frame += 2400 // header mark
        for (b in bits) {
            frame += 600 // space
            frame += if (b == 1) 1200 else 600 // mark
        }
        val out = ArrayList<Int>()
        repeat(repeats) { i ->
            out += frame
            if (i < repeats - 1) out += (45_000 - frame.sum()).coerceAtLeast(600) // space until next frame
        }
        return out.toIntArray()
    }

    /** NEC: 9 ms + 4.5 ms header, 562 µs marks, 562 / 1687 µs spaces, 32 bits sent MSB-first as written. */
    fun nec32(value: Long): Code = Code(38_000, pulseDistance(9000, 4500, value))

    /** Samsung32: like NEC but with a 4.5 ms + 4.5 ms header. */
    fun samsung32(value: Long): Code = Code(38_000, pulseDistance(4500, 4500, value))

    private fun pulseDistance(headerMark: Int, headerSpace: Int, value: Long): IntArray {
        val out = ArrayList<Int>()
        out += headerMark; out += headerSpace
        for (i in 31 downTo 0) {
            out += 562
            out += if ((value shr i) and 1L == 1L) 1687 else 562
        }
        out += 562 // stop mark
        return out.toIntArray()
    }
}
