package com.redemption.tvremote.protocol

import java.net.ServerSocket
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

class AtombergTest {

    // ---------------------------------------------------------------- infrared

    /** Raw captures of an original Atomberg remote (MIT, dasshubham762/atomberg-integration). */
    private val captures = mapOf(
        "POWER" to "JgBQAAABH44TERMREhISERMSEhISEhESEzUSNRMRExIRNhI1EzUSNRM1EhISEhETEjUTERIREzYRExE2EzQTNRISEjYRNhMREgAFQAABHkcTAA0F",
        "SPEED_1" to "JgBUAAUACa8AAR6PEhITERIRExETEhISEhIREhI1EzUTERMREjYSNRI2EjUTNRI2ERISNhISEhETERM1EhISEhI1ExETNBM2ETYSEhMABT0AASFHEgANBQ==",
        "SPEED_2" to "JgBsAAQAAocEAAUeCAACkx0ACh4HAAKQCgAFDAkABPsAAR+PEhITERIRExETEhISERMREhI2EjUTERITETYSNRM0EzUSExESEhISEhI1ExETERM1EjUSNhI1EzQTEhI2ETYTERIABUEAAR5IEQANBQ==",
        "SPEED_3" to "JgCGAAUABRYEAAfeFAAExxIABQQVAAoZBAAC4RoOBwAMgAQACgUEAAKHBAAFHgUAAocTAAo3BQAEBwABH44TEhISERMREhMRExETERIREzYRNhISEhISNRM0EzYRNhISEjUTERM1EhISEhETETYTNBMREzUSEhI1EzUSNRMREwAFQAABH0cSAA0F",
        "SPEED_4" to "JgBkAAUABz4HAAoWBwACtQABH44SEhMREhISERMSEhISEhETETYTNBMRExESNhI1EzUSNRM1EjYREhISEjYSERMREzUSEhISEjUTNRIREzYRNhISEgAFQAABH0cTAAv1AAEfRxMADQU=",
        "SPEED_5" to "JgBQAAABH48SEhISEhIRExIRExETERMREjYSNRMRExETNBM2ETYSNRMRExESEhI2EhIREhISEjYSNRM1EjYREhI2EjUTNRISEgAFQAABH0cTAA0F",
        "BOOST" to "JgBYAAYABRMEAArMAAEfjhMRExETEhISERISEhISExESNRM1EhISEhI1EzUSNRM1EjYRNhM0EzUSEhISEhISNRMRExESEhISEjYRNhM0ExETAAVAAAEeSBIADQU=",
        "SLEEP" to "JgBQAAABH44TERMRExETERISEhISEhISETYTNBMRExETNRI2ETYSNRMREzQTNhE2EhITERISEjUTNRISEhIRExE2EzQTNRISEgAFQAABHkcTAA0F",
        "TIMER" to "JgBQAAABHZASEhISEhETERMRExIREhISEjYSNRMREhISNhI1EjYSNRMREjYSNRISEzQTERMSEjUSNhESExETNRIREzYRNhISEwAFPwABH0cSAA0F",
        "LIGHT" to "JgBsAAQACE8EAAKIBgAKQQQAAoYEAAUdBAAChwUAB8EFAAvcBgADBwABHpARExESExETERMREhETEhISETYTNRIRExETNhE2EjUTNRI1EzUSNRISEjYSERMREzUSEhISEhISNRMREzUSNRISEgANBQ==",
    )

    /** Finds the NEC frame in raw durations and returns its 32-bit value (LSB-first). */
    private fun necValue(d: IntArray): Long {
        val i = d.indices.first { it % 2 == 0 && d[it] in 8500..10000 && d[it + 1] in 4000..5000 }
        var v = 0L
        for (bit in 0 until 32) if (d[i + 3 + bit * 2] > 1000) v = v or (1L shl bit)
        return v
    }

    @Test fun cleanSignalsCarryExactlyWhatTheOriginalRemoteSends() {
        for (b in AtombergIr.Button.entries) {
            val original = necValue(AtombergIr.decodeBroadlink(captures.getValue(b.name)))
            assertEquals("$b", original, necValue(b.pattern))
            assertEquals(AtombergIr.ADDRESS.toLong(), original and 0xFFFF)
        }
    }

    @Test fun cleanSignalsSuitEveryPhonesIrHardware() {
        for (b in AtombergIr.Button.entries) {
            val p = b.pattern
            assertTrue("$b must start with the NEC leader", p[0] == 9000 && p[1] == 4500)
            assertTrue("$b has an odd number of entries (ends on a pulse)", p.size % 2 == 1)
            assertTrue("$b durations must be positive and under 65.5 ms", p.all { it in 1..65_535 })
            assertTrue("$b is short", p.sum() < 200_000)
        }
        // The raw recordings broke that rule (stray pulses and >65 ms silences):
        assertTrue(captures.values.any { cap -> AtombergIr.decodeBroadlink(cap).any { it > 65_535 } })
    }

    @Test fun broadlinkDecodingHandlesLongDurations() {
        // header 26 00 len=5 00, then: 0x10, [00 01 00] = 256 ticks, 0x20
        val packet = byteArrayOf(0x26, 0, 5, 0, 0x10, 0, 1, 0, 0x20)
        val p = AtombergIr.decodeBroadlink(packet)
        assertEquals(listOf((16 * 32.84).toInt(), (256 * 32.84).toInt(), (32 * 32.84).toInt()), p.toList())
    }

    @Test fun speedsMapToRemoteButtons() {
        assertEquals(AtombergIr.Button.SPEED_1, AtombergIr.speedButton(1))
        assertEquals(AtombergIr.Button.SPEED_5, AtombergIr.speedButton(5))
        assertEquals(AtombergIr.Button.BOOST, AtombergIr.speedButton(6))
    }

    // ---------------------------------------------------------------- cloud (fake server)

    data class Req(val method: String, val path: String, val apiKey: String?, val auth: String?, val body: String)

    private lateinit var server: ServerSocket
    private val requests = CopyOnWriteArrayList<Req>()
    private var clock = 1_000_000L
    private var tokenCount = 0

    private fun jwt(exp: Long): String {
        val enc = Base64.getUrlEncoder().withoutPadding()
        return enc.encodeToString("{\"alg\":\"none\"}".toByteArray()) + "." +
            enc.encodeToString("{\"exp\":$exp}".toByteArray()) + ".sig"
    }

    @Before fun start() {
        server = ServerSocket(0)
        thread(isDaemon = true) {
            while (!server.isClosed) {
                val sock = runCatching { server.accept() }.getOrNull() ?: break
                sock.use { s ->
                    val input = s.getInputStream().buffered()
                    fun line(): String {
                        val sb = StringBuilder()
                        while (true) { val c = input.read(); if (c < 0 || c == '\n'.code) break; if (c != '\r'.code) sb.append(c.toChar()) }
                        return sb.toString()
                    }
                    val (method, path) = line().split(" ").let { it[0] to it[1] }
                    val headers = HashMap<String, String>()
                    while (true) { val l = line(); if (l.isEmpty()) break; val i = l.indexOf(':'); headers[l.substring(0, i).lowercase()] = l.substring(i + 1).trim() }
                    val len = headers["content-length"]?.toInt() ?: 0
                    val body = ByteArray(len).also { var r = 0; while (r < len) r += input.read(it, r, len - r) }.toString(Charsets.UTF_8)
                    requests.add(Req(method, path, headers["x-api-key"], headers["authorization"], body))
                    val (status, reply) = respond(path, headers["x-api-key"], headers["authorization"])
                    val bytes = reply.toByteArray()
                    s.getOutputStream().apply {
                        write("HTTP/1.1 $status X\r\nContent-Type: application/json\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n".toByteArray())
                        write(bytes); flush()
                    }
                }
            }
        }
    }

    @After fun stop() = server.close()

    private fun respond(path: String, key: String?, auth: String?): Pair<Int, String> {
        if (key != "KEY") return 401 to """{"status":"Error","message":"Invalid API key"}"""
        if (path == "/v1/get_access_token") {
            if (auth != "Bearer REFRESH") return 401 to """{"status":"Error","message":"Invalid refresh token"}"""
            tokenCount++
            return 200 to """{"status":"Success","message":{"access_token":"${jwt(clock + 3600)}"}}"""
        }
        if (auth?.startsWith("Bearer ey") != true) return 401 to """{"status":"Error","message":"Unauthorized"}"""
        return when {
            path == "/v1/get_list_of_devices" -> 200 to """{"status":"Success","message":{"devices_list":[
                {"device_id":"abc123","name":"Living room fan","series":"R2","model":"Renesa Halo","color":"White"}]}}"""
            path.startsWith("/v1/get_device_state") -> 200 to """{"status":"Success","message":{"device_state":[
                {"device_id":"abc123","is_online":true,"power":true,"led":false,"sleep_mode":false,
                 "last_recorded_speed":3,"timer_hours":0,"timer_time_elapsed_mins":0}]}}"""
            path == "/v1/send_command" -> 200 to """{"status":"Success","message":"Command sent"}"""
            else -> 404 to """{"status":"Error","message":"Not found"}"""
        }
    }

    private fun cloud(key: String = "KEY", refresh: String = "REFRESH") =
        AtombergCloud(key, refresh, "http://127.0.0.1:${server.localPort}") { clock }

    @Test fun listsFansAndReadsState() {
        val c = cloud()
        val fans = c.fans()
        assertEquals(listOf(AtombergCloud.Fan("abc123", "Living room fan", "R2", "Renesa Halo")), fans)
        assertFalse(fans[0].dimmable)
        val s = c.state("abc123")
        assertTrue(s.power); assertEquals(3, s.speed); assertFalse(s.light)
        assertEquals(1, tokenCount) // the access token was reused
        assertEquals("KEY", requests.last().apiKey)
    }

    @Test fun sendsCommandsAsTheApiExpects() {
        val c = cloud()
        c.power("abc123", true)
        c.speed("abc123", 9) // clamped to 6 (boost)
        c.light("abc123", true)
        c.timer("abc123", 4)
        val cmds = requests.filter { it.path == "/v1/send_command" }.map { JSONObject(it.body) }
        assertTrue(cmds.all { it.getString("device_id") == "abc123" && requests.last().method == "POST" })
        assertTrue(cmds[0].getJSONObject("command").getBoolean("power"))
        assertEquals(6, cmds[1].getJSONObject("command").getInt("speed"))
        assertTrue(cmds[2].getJSONObject("command").getBoolean("led"))
        assertEquals(4, cmds[3].getJSONObject("command").getInt("timer"))
    }

    @Test fun renewsTheAccessTokenWhenItExpires() {
        val c = cloud()
        c.power("abc123", true)
        clock += 7200 // token expired
        c.power("abc123", false)
        assertEquals(2, tokenCount)
    }

    @Test fun badCredentialsGiveAClearError() {
        for (c in listOf(cloud(key = "WRONG"), cloud(refresh = "WRONG"))) {
            try { c.fans(); fail() } catch (e: AtombergCloud.AtombergException) {
                assertTrue(e.message, e.message!!.contains("rejected the API key or refresh token"))
            }
        }
    }
}
