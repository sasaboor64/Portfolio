package com.redemption.tvremote

import android.content.SharedPreferences
import com.redemption.tvremote.protocol.PanasonicAc

/**
 * Panasonic AC over infrared. IR is one-way, so the app keeps the AC's state itself (like the
 * physical remote does) and sends the complete state with every change.
 */
class AcController(private val prefs: SharedPreferences, private val ir: IrBlaster) {

    var model: PanasonicAc.Model
        get() = runCatching { PanasonicAc.Model.valueOf(prefs.getString(K_MODEL, null)!!) }.getOrDefault(PanasonicAc.Model.DKE)
        set(v) = prefs.edit().putString(K_MODEL, v.name).apply()

    var state: PanasonicAc.State
        get() = load()
        private set(v) = save(v)

    val available get() = ir.available

    /** The current remote type supports horizontal (side-to-side) swing. */
    val hasSwingH get() = model == PanasonicAc.Model.DKE || model == PanasonicAc.Model.RKR

    /** Stores [new] and, if [send], transmits it. Returns false if the IR send failed. */
    fun update(new: PanasonicAc.State, send: Boolean): Result<Unit> {
        state = new
        if (!send) return Result.success(Unit)
        return runCatching { ir.transmit(PanasonicAc.CARRIER_HZ, PanasonicAc.pattern(PanasonicAc.encode(new, model))) }
    }

    private fun load(): PanasonicAc.State {
        val p = prefs.getString(K_STATE, null)?.split(",") ?: return PanasonicAc.State()
        return runCatching {
            PanasonicAc.State(
                power = p[0] == "1",
                mode = PanasonicAc.Mode.valueOf(p[1]),
                temp = p[2].toInt(),
                fan = PanasonicAc.Fan.valueOf(p[3]),
                swing = PanasonicAc.Swing.valueOf(p[4]),
                quiet = p[5] == "1",
                powerful = p[6] == "1",
                swingH = p.getOrNull(7)?.let { PanasonicAc.SwingH.valueOf(it) } ?: PanasonicAc.SwingH.AUTO,
            )
        }.getOrDefault(PanasonicAc.State())
    }

    private fun save(s: PanasonicAc.State) {
        val b = { v: Boolean -> if (v) "1" else "0" }
        prefs.edit().putString(K_STATE, listOf(b(s.power), s.mode.name, s.temp, s.fan.name, s.swing.name, b(s.quiet), b(s.powerful), s.swingH.name).joinToString(",")).apply()
    }

    companion object {
        private const val K_MODEL = "ac_model"
        private const val K_STATE = "ac_state"
    }
}
