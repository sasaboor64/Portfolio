package com.redemption.tvremote

import android.content.Context
import android.content.SharedPreferences
import android.hardware.ConsumerIrManager
import com.redemption.tvremote.protocol.AtombergCloud
import com.redemption.tvremote.protocol.AtombergIr
import java.util.concurrent.Executors

/**
 * Atomberg fan control: the official Wi-Fi (cloud) API when set up, infrared from the
 * phone's IR blaster otherwise (or when Wi-Fi fails). Callbacks run on a background thread.
 */
class FanController(context: Context, private val prefs: SharedPreferences) {

    enum class Route { WIFI, IR }
    enum class Follow { OFF, ON_WITH_TV, ON_AND_OFF_WITH_TV }

    private val ir = context.getSystemService(Context.CONSUMER_IR_SERVICE) as? ConsumerIrManager
    private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "fan") }
    @Volatile private var cloudClient: AtombergCloud? = null

    val hasIrBlaster: Boolean get() = runCatching { ir?.hasIrEmitter() == true }.getOrDefault(false)

    var apiKey: String?
        get() = prefs.getString(K_API_KEY, null)
        private set(v) = prefs.edit().putString(K_API_KEY, v).apply()
    var refreshToken: String?
        get() = prefs.getString(K_REFRESH, null)
        private set(v) = prefs.edit().putString(K_REFRESH, v).apply()
    val fanId: String? get() = prefs.getString(K_FAN_ID, null)
    val fanName: String get() = prefs.getString(K_FAN_NAME, null) ?: "Atomberg fan"
    val fanSeries: String get() = prefs.getString(K_FAN_SERIES, "") ?: ""
    var useIr: Boolean
        get() = prefs.getBoolean(K_USE_IR, true)
        set(v) = prefs.edit().putBoolean(K_USE_IR, v).apply()
    var follow: Follow
        get() = runCatching { Follow.valueOf(prefs.getString(K_FOLLOW, null)!!) }.getOrDefault(Follow.OFF)
        set(v) = prefs.edit().putString(K_FOLLOW, v.name).apply()

    val wifiReady: Boolean get() = cloud() != null && fanId != null
    val irReady: Boolean get() = useIr && hasIrBlaster
    val configured: Boolean get() = wifiReady || irReady
    /** Route used for the next command. */
    val route: Route? get() = when { wifiReady -> Route.WIFI; irReady -> Route.IR; else -> null }

    val fanInfo: AtombergCloud.Fan?
        get() = fanId?.let { AtombergCloud.Fan(it, fanName, fanSeries, "") }

    private fun cloud(): AtombergCloud? {
        val key = apiKey ?: return null
        val token = refreshToken ?: return null
        cloudClient?.let { return it }
        // Debug builds can point at a test server; release builds always use Atomberg's.
        val url = if (BuildConfig.DEBUG) prefs.getString("debug_atomberg_url", null) else null
        return (if (url != null) AtombergCloud(key, token, url) else AtombergCloud(key, token)).also { cloudClient = it }
    }

    /** Checks the credentials and returns the fans on the account (background thread). */
    fun connectWifi(key: String, token: String, done: (Result<List<AtombergCloud.Fan>>) -> Unit) {
        worker.execute {
            val result = runCatching { AtombergCloud(key.trim(), token.trim()).fans() }
            if (result.isSuccess) {
                apiKey = key.trim(); refreshToken = token.trim(); cloudClient = null
            }
            done(result)
        }
    }

    fun chooseFan(fan: AtombergCloud.Fan) {
        prefs.edit().putString(K_FAN_ID, fan.id).putString(K_FAN_NAME, fan.name).putString(K_FAN_SERIES, fan.series).apply()
    }

    fun forgetWifi() {
        prefs.edit().remove(K_API_KEY).remove(K_REFRESH).remove(K_FAN_ID).remove(K_FAN_NAME).remove(K_FAN_SERIES).apply()
        cloudClient = null
        if (follow != Follow.OFF) follow = Follow.OFF
    }

    fun refreshState(done: (Result<AtombergCloud.State>) -> Unit) {
        val c = cloud(); val id = fanId
        if (c == null || id == null) return
        worker.execute { done(runCatching { c.state(id) }) }
    }

    /**
     * Sends a command. Over Wi-Fi it uses [wifi]; if that fails (or Wi-Fi isn't set up)
     * and infrared is available, it sends [irButton] instead, if the command has one.
     * [done] gets the route used, or the error.
     */
    fun command(
        wifi: ((AtombergCloud, String) -> Unit)?,
        irButton: AtombergIr.Button?,
        done: (Result<Route>) -> Unit,
    ) {
        worker.execute {
            val c = cloud(); val id = fanId
            var wifiError: Throwable? = null
            if (c != null && id != null && wifi != null) {
                val r = runCatching { wifi(c, id) }
                if (r.isSuccess) return@execute done(Result.success(Route.WIFI))
                wifiError = r.exceptionOrNull()
            }
            if (irReady && irButton != null) {
                val r = runCatching { ir!!.transmit(AtombergIr.CARRIER_HZ, irButton.pattern) }
                return@execute done(r.map { Route.IR })
            }
            done(Result.failure(wifiError ?: IllegalStateException(
                if (!configured) "Set up the fan in ⚙ first" else "This needs the Wi-Fi connection")))
        }
    }

    /** Explicit on/off, for "fan follows TV". Wi-Fi only: infrared can only toggle. */
    fun setPower(on: Boolean, done: (Result<Route>) -> Unit) {
        if (!wifiReady) return done(Result.failure(IllegalStateException("Fan follows TV needs the Wi-Fi connection")))
        command({ c, id -> c.power(id, on) }, null, done)
    }

    fun shutdown() = worker.shutdownNow()

    companion object {
        private const val K_API_KEY = "atomberg_api_key"
        private const val K_REFRESH = "atomberg_refresh_token"
        private const val K_FAN_ID = "atomberg_fan_id"
        private const val K_FAN_NAME = "atomberg_fan_name"
        private const val K_FAN_SERIES = "atomberg_fan_series"
        private const val K_USE_IR = "atomberg_use_ir"
        private const val K_FOLLOW = "atomberg_follow_tv"
    }
}
