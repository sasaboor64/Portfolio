package com.redemption.tvremote.protocol

import java.util.Base64

/**
 * Infrared codes for Atomberg ceiling fans (Renesa, Aris, Erica, Halo… remotes).
 *
 * The codes are raw captures of an original Atomberg remote, stored as Broadlink IR
 * packets, from the MIT-licensed Home Assistant integration by Shubham Das:
 * https://github.com/dasshubham762/atomberg-integration (atomberg_ir_codes.py).
 * Copyright (c) Shubham Das. Permission is hereby granted, free of charge, … (MIT License).
 *
 * Replaying the captured timings reproduces the remote's exact waveform.
 */
object AtombergIr {
    const val CARRIER_HZ = 38_000

    enum class Button(val packet: String) {
        POWER("JgBQAAABH44TERMREhISERMSEhISEhESEzUSNRMRExIRNhI1EzUSNRM1EhISEhETEjUTERIREzYRExE2EzQTNRISEjYRNhMREgAFQAABHkcTAA0F"),
        SPEED_1("JgBUAAUACa8AAR6PEhITERIRExETEhISEhIREhI1EzUTERMREjYSNRI2EjUTNRI2ERISNhISEhETERM1EhISEhI1ExETNBM2ETYSEhMABT0AASFHEgANBQ=="),
        SPEED_2("JgBsAAQAAocEAAUeCAACkx0ACh4HAAKQCgAFDAkABPsAAR+PEhITERIRExETEhISERMREhI2EjUTERITETYSNRM0EzUSExESEhISEhI1ExETERM1EjUSNhI1EzQTEhI2ETYTERIABUEAAR5IEQANBQ=="),
        SPEED_3("JgCGAAUABRYEAAfeFAAExxIABQQVAAoZBAAC4RoOBwAMgAQACgUEAAKHBAAFHgUAAocTAAo3BQAEBwABH44TEhISERMREhMRExETERIREzYRNhISEhISNRM0EzYRNhISEjUTERM1EhISEhETETYTNBMREzUSEhI1EzUSNRMREwAFQAABH0cSAA0F"),
        SPEED_4("JgBkAAUABz4HAAoWBwACtQABH44SEhMREhISERMSEhISEhETETYTNBMRExESNhI1EzUSNRM1EjYREhISEjYSERMREzUSEhISEjUTNRIREzYRNhISEgAFQAABH0cTAAv1AAEfRxMADQU="),
        SPEED_5("JgBQAAABH48SEhISEhIRExIRExETERMREjYSNRMRExETNBM2ETYSNRMRExESEhI2EhIREhISEjYSNRM1EjYREhI2EjUTNRISEgAFQAABH0cTAA0F"),
        BOOST("JgBYAAYABRMEAArMAAEfjhMRExETEhISERISEhISExESNRM1EhISEhI1EzUSNRM1EjYRNhM0EzUSEhISEhISNRMRExESEhISEjYRNhM0ExETAAVAAAEeSBIADQU="),
        SLEEP("JgBQAAABH44TERMRExETERISEhISEhISETYTNBMRExETNRI2ETYSNRMREzQTNhE2EhITERISEjUTNRISEhIRExE2EzQTNRISEgAFQAABHkcTAA0F"),
        TIMER("JgBQAAABHZASEhISEhETERMRExIREhISEjYSNRMREhISNhI1EjYSNRMREjYSNRISEzQTERMSEjUSNhESExETNRIREzYRNhISEwAFPwABH0cSAA0F"),
        LIGHT("JgBsAAQACE8EAAKIBgAKQQQAAoYEAAUdBAAChwUAB8EFAAvcBgADBwABHpARExESExETERMREhETEhISETYTNRIRExETNhE2EjUTNRI1EzUSNRISEjYSERMREzUSEhISEhISNRMREzUSNRISEgANBQ=="),
        ;

        /** On/off durations in microseconds, starting with "on", as ConsumerIrManager.transmit wants. */
        val pattern: IntArray by lazy { decodeBroadlink(Base64.getDecoder().decode(packet)) }
    }

    /** Speed 1–5 buttons, and boost for speed 6 (as on the physical remote). */
    fun speedButton(speed: Int): Button = when (speed.coerceIn(1, 6)) {
        1 -> Button.SPEED_1; 2 -> Button.SPEED_2; 3 -> Button.SPEED_3
        4 -> Button.SPEED_4; 5 -> Button.SPEED_5; else -> Button.BOOST
    }

    /**
     * Broadlink IR packet: byte 0 = 0x26 (IR), byte 1 = repeat, bytes 2–3 = data length
     * (little endian), then one byte per duration in 32.84 µs ticks; a 0 byte means the
     * next two bytes hold a big-endian duration. Durations alternate on/off, starting on.
     */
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
        // Drop a trailing zero-length entry, and make sure the pattern ends on an "on" pulse.
        while (out.isNotEmpty() && out.last() == 0) out.removeAt(out.lastIndex)
        if (out.size % 2 == 0 && out.isNotEmpty()) out.removeAt(out.lastIndex) // final gap isn't transmitted
        return out.toIntArray()
    }
}
