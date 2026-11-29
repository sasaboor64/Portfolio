package com.redemption.tvremote

import android.content.Context
import android.content.SharedPreferences
import android.hardware.ConsumerIrManager
import android.util.Log

/**
 * The phone's IR blaster. Debug builds can enable a fake one (pref "debug_fake_ir") that
 * logs each transmission instead, for testing on emulators without IR hardware.
 */
class IrBlaster(context: Context, private val prefs: SharedPreferences) {
    private val ir = context.getSystemService(Context.CONSUMER_IR_SERVICE) as? ConsumerIrManager
    private val fake get() = BuildConfig.DEBUG && prefs.getBoolean("debug_fake_ir", false)

    val available: Boolean
        get() = fake || runCatching { ir?.hasIrEmitter() == true }.getOrDefault(false)

    fun transmit(carrierHz: Int, pattern: IntArray) {
        if (fake) {
            Log.i("FakeIR", "carrier=$carrierHz count=${pattern.size} first=${pattern.take(6)}")
            return
        }
        (ir ?: throw IllegalStateException("No IR blaster")).transmit(carrierHz, pattern)
    }
}
