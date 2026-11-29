package com.redemption.tvremote.protocol

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.Base64
import org.json.JSONObject

/**
 * Atomberg's official developer cloud API (https://developer.atomberg-iot.com).
 * The user creates their own API key and refresh token; nothing goes through us.
 * Endpoints and fields follow the MIT-licensed Home Assistant integration
 * (github.com/dasshubham762/atomberg-integration, api.py and device.py).
 */
class AtombergCloud(
    private val apiKey: String,
    private val refreshToken: String,
    private val baseUrl: String = "https://api.developer.atomberg-iot.com",
    private val now: () -> Long = { System.currentTimeMillis() / 1000 },
) {
    class AtombergException(message: String) : IOException(message)

    data class Fan(val id: String, val name: String, val series: String, val model: String) {
        /** Brightness control: these series per the reference integration. */
        val dimmable get() = series in setOf("I1", "I5", "M1", "S1", "S2")
        /** Warm / cool / daylight light modes. */
        val colorModes get() = series in setOf("I1", "I5")
    }

    data class State(
        val online: Boolean,
        val power: Boolean,
        val speed: Int,
        val sleep: Boolean,
        val light: Boolean,
        val brightness: Int?,
        val lightMode: String?,
        val timerHours: Int,
    )

    @Volatile private var accessToken: String? = null
    @Volatile private var accessExpires = 0L

    fun fans(): List<Fan> {
        val list = call("/v1/get_list_of_devices").getJSONObject("message").getJSONArray("devices_list")
        return (0 until list.length()).map { i ->
            val d = list.getJSONObject(i)
            Fan(d.getString("device_id"), d.optString("name", "Atomberg fan"), d.optString("series"), d.optString("model"))
        }
    }

    fun state(fanId: String): State {
        val states = call("/v1/get_device_state?device_id=all").getJSONObject("message").getJSONArray("device_state")
        for (i in 0 until states.length()) {
            val s = states.getJSONObject(i)
            if (s.optString("device_id") != fanId) continue
            return State(
                online = s.optBoolean("is_online", true),
                power = s.optBoolean("power"),
                speed = s.optInt("last_recorded_speed", 0),
                sleep = s.optBoolean("sleep_mode"),
                light = s.optBoolean("led"),
                brightness = if (s.has("last_recorded_brightness")) s.optInt("last_recorded_brightness") else null,
                lightMode = s.optString("last_recorded_color").ifEmpty { null },
                timerHours = s.optInt("timer_hours", 0),
            )
        }
        throw AtombergException("Fan not found on this Atomberg account")
    }

    // Commands (same JSON the official API takes).
    fun power(fanId: String, on: Boolean) = send(fanId, JSONObject().put("power", on))
    fun speed(fanId: String, speed: Int) = send(fanId, JSONObject().put("speed", speed.coerceIn(1, 6)))
    fun sleep(fanId: String, on: Boolean) = send(fanId, JSONObject().put("sleep", on))
    /** [index] 0..4 = off, 1 h, 2 h, 3 h, 6 h. */
    fun timer(fanId: String, index: Int) = send(fanId, JSONObject().put("timer", index.coerceIn(0, 4)))
    fun light(fanId: String, on: Boolean) = send(fanId, JSONObject().put("led", on))
    fun brightness(fanId: String, percent: Int) = send(fanId, JSONObject().put("brightness", percent.coerceIn(1, 100)))
    fun lightMode(fanId: String, mode: String) = send(fanId, JSONObject().put("light_mode", mode))

    private fun send(fanId: String, command: JSONObject) {
        val body = JSONObject().put("device_id", fanId).put("command", command)
        call("/v1/send_command", body)
    }

    private fun token(): String {
        accessToken?.let { if (now() < accessExpires - 60) return it }
        val res = request("/v1/get_access_token", null, "Bearer $refreshToken")
        val token = res.getJSONObject("message").getString("access_token")
        accessToken = token
        accessExpires = jwtExpiry(token) ?: (now() + 3600)
        return token
    }

    private fun call(path: String, body: JSONObject? = null): JSONObject =
        try {
            request(path, body, "Bearer ${token()}")
        } catch (e: AtombergException) {
            // Access token rejected (e.g. revoked early): fetch a new one and retry once.
            if (e.message?.contains("401") != true) throw e
            accessToken = null
            request(path, body, "Bearer ${token()}")
        }

    private fun request(path: String, body: JSONObject?, auth: String): JSONObject {
        val conn = URL(baseUrl + path).openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = 8000
            conn.readTimeout = 10000
            conn.setRequestProperty("X-API-Key", apiKey)
            conn.setRequestProperty("Authorization", auth)
            if (body != null) {
                conn.requestMethod = "POST"
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", "application/json")
                conn.outputStream.use { it.write(body.toString().toByteArray()) }
            }
            val status = conn.responseCode
            val text = (if (status in 200..299) conn.inputStream else conn.errorStream)
                ?.bufferedReader()?.use { it.readText() } ?: ""
            val json = runCatching { JSONObject(text) }.getOrNull()
            if (status !in 200..299 || json?.optString("status") != "Success") {
                val msg = json?.opt("message")?.toString()?.take(160) ?: "HTTP $status"
                throw AtombergException(
                    when (status) {
                        401, 403 -> "Atomberg rejected the API key or refresh token ($status)"
                        429 -> "Too many requests to Atomberg; try again in a minute"
                        else -> "Atomberg: $msg"
                    }
                )
            }
            return json
        } finally {
            conn.disconnect()
        }
    }

    private fun jwtExpiry(token: String): Long? = runCatching {
        val payload = token.split(".")[1]
        JSONObject(String(Base64.getUrlDecoder().decode(payload.padEnd((payload.length + 3) / 4 * 4, '=')))).getLong("exp")
    }.getOrNull()

    companion object {
        val TIMER_LABELS = listOf("Off", "1 h", "2 h", "3 h", "6 h")
    }
}
