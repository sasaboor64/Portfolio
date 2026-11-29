package com.redemption.tvremote.protocol

import java.util.Base64

/**
 * Infrared codes for Atomberg ceiling fans (Renesa, Aris, Erica, Halo… remotes).
 *
 * The remote uses the standard NEC protocol: address 0xF300 and one command byte per
 * button. The command values were read from raw captures of an original Atomberg remote
 * published in the MIT-licensed Home Assistant integration by Shubham Das
 * (github.com/dasshubham762/atomberg-integration, atomberg_ir_codes.py; Copyright (c)
 * Shubham Das, MIT License). Those captures are kept in the unit tests to prove each
 * generated signal carries the same address and command.
 *
 * Signals are generated cleanly rather than replaying the captures: the recordings also
 * hold stray pulses and silences longer than 65 ms from the capture device, which some
 * phones' IR hardware rejects or garbles.
 */
object AtombergIr {
    const val CARRIER_HZ = 38_000
    const val ADDRESS = 0xF300

    enum class Button(val command: Int) {
        POWER(0x91),
        SPEED_1(0x8B), SPEED_2(0x90), SPEED_3(0x8A), SPEED_4(0x93), SPEED_5(0x88),
        BOOST(0x8F),
        SLEEP(0x8E),
        TIMER(0x96),
        LIGHT(0x97),
        ;

        /** On/off durations in microseconds, starting with "on", as ConsumerIrManager.transmit wants. */
        val pattern: IntArray by lazy { nec(ADDRESS, command) }
    }

    /** Speed 1–5 buttons, and boost for speed 6 (as on the physical remote). */
    fun speedButton(speed: Int): Button = when (speed.coerceIn(1, 6)) {
        1 -> Button.SPEED_1; 2 -> Button.SPEED_2; 3 -> Button.SPEED_3
        4 -> Button.SPEED_4; 5 -> Button.SPEED_5; else -> Button.BOOST
    }

    /**
     * NEC frame (extended 16-bit address): 9 ms mark + 4.5 ms space, then 32 bits LSB-first
     * (address low byte, address high byte, command, inverted command) as a 560 µs mark plus
     * a 1690 µs (1) or 560 µs (0) space, a 560 µs stop mark, then one NEC repeat signal
     * (9 ms + 2.25 ms + 560 µs) starting 108 ms after the frame, like a quick press.
     */
    fun nec(address: Int, command: Int): IntArray {
        val value = (address and 0xFF) or ((address shr 8 and 0xFF) shl 8) or
            ((command and 0xFF) shl 16) or (((command and 0xFF) xor 0xFF) shl 24)
        val out = ArrayList<Int>(72)
        out += 9000; out += 4500
        for (bit in 0 until 32) {
            out += 560
            out += if ((value ushr bit) and 1 == 1) 1690 else 560
        }
        out += 560
        out += 108_000 - out.sum() // gap until the repeat signal (frames are 108 ms apart)
        out += 9000; out += 2250; out += 560
        return out.toIntArray()
    }

    /** Decodes a Broadlink IR packet (base64) to microsecond durations. Used by the tests. */
    fun decodeBroadlink(packet: ByteArray, tickUs: Double = 32.84): IntArray {
        require(packet.size >= 4) { "Packet too short" }
        val end = minOf(256 * (packet[3].toInt() and 0xFF) + (packet[2].toInt() and 0xFF) + 4, packet.size)
        val out = ArrayList<Int>()
        var i = 4
        while (i < end) {
            var chunk = packet[i++].toInt() and 0xFF
            if (chunk == 0) {
                if (i + 1 >= packet.size) break
                chunk = 256 * (packet[i].toInt() and 0xFF) + (packet[i + 1].toInt() and 0xFF)
                i += 2
            }
            out += (chunk * tickUs).toInt()
        }
        return out.toIntArray()
    }

    fun decodeBroadlink(base64: String) = decodeBroadlink(Base64.getDecoder().decode(base64))
}
