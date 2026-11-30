package com.redemption.screenview.adb

import com.redemption.screenview.adb.AdbConnection.Companion.AUTH
import com.redemption.screenview.adb.AdbConnection.Companion.CLSE
import com.redemption.screenview.adb.AdbConnection.Companion.CNXN
import com.redemption.screenview.adb.AdbConnection.Companion.OKAY
import com.redemption.screenview.adb.AdbConnection.Companion.OPEN
import com.redemption.screenview.adb.AdbConnection.Companion.WRTE
import java.io.DataInputStream
import java.math.BigInteger
import java.net.ServerSocket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class AdbTest {

    // ---------------------------------------------------------------- the key

    /** Decodes adbd's android_pubkey struct back to (modulus, exponent), checking its fields. */
    private fun decodeAndroidKey(b64: String): Pair<BigInteger, Int> {
        val raw = Base64.getDecoder().decode(b64)
        assertEquals(524, raw.size)
        val bb = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(64, bb.int)
        val n0inv = bb.int.toLong() and 0xFFFFFFFFL
        val nLe = ByteArray(256).also { bb.get(it) }
        val rrLe = ByteArray(256).also { bb.get(it) }
        val e = bb.int
        val n = BigInteger(1, nLe.reversedArray())
        val r32 = BigInteger.ONE.shiftLeft(32)
        // n0inv * n ≡ -1 (mod 2^32), and rr = (2^2048)^2 mod n: what adbd uses for Montgomery math.
        assertEquals(r32 - BigInteger.ONE, (BigInteger.valueOf(n0inv) * n).mod(r32))
        assertEquals(BigInteger.ONE.shiftLeft(2048).pow(2).mod(n), BigInteger(1, rrLe.reversedArray()))
        return n to e
    }

    /** adbd's check: RSA-verify the signature as PKCS#1 v1.5 with a SHA-1 DigestInfo of the token. */
    private fun adbdVerifies(n: BigInteger, e: Int, token: ByteArray, sig: ByteArray): Boolean {
        val m = BigInteger(1, sig).modPow(BigInteger.valueOf(e.toLong()), n).toByteArray().let {
            if (it.size == 256) it else ByteArray(256 - it.size) + it
        }
        val digestInfo = byteArrayOf(0x30, 0x21, 0x30, 0x09, 0x06, 0x05, 0x2b, 0x0e, 0x03, 0x02, 0x1a, 0x05, 0x00, 0x04, 0x14)
        val expectedTail = digestInfo + token
        val sep = 256 - expectedTail.size - 1
        return m[0] == 0.toByte() && m[1] == 1.toByte() && (2 until sep).all { m[it] == 0xFF.toByte() } &&
            m[sep] == 0.toByte() && m.copyOfRange(sep + 1, 256).contentEquals(expectedTail)
    }

    @Test fun publicKeyIsInAdbdsFormat() {
        val key = AdbKey.generate()
        val text = key.androidPublicKey("me@phone").toString(Charsets.UTF_8)
        assertTrue(text.endsWith(" me@phone\u0000"))
        val (n, e) = decodeAndroidKey(text.substringBefore(' '))
        assertEquals(key.publicKey.modulus, n)
        assertEquals(65537, e)
    }

    @Test fun signaturesVerifyTheWayAdbdChecksThem() {
        val key = AdbKey.generate()
        val token = ByteArray(20).also { SecureRandom().nextBytes(it) }
        assertTrue(adbdVerifies(key.publicKey.modulus, 65537, token, key.sign(token)))
        assertTrue(!adbdVerifies(key.publicKey.modulus, 65537, token.reversedArray(), key.sign(token)))
    }

    // ---------------------------------------------------------------- a fake TV (adbd)

    private lateinit var server: ServerSocket
    private val trusted = CopyOnWriteArrayList<Pair<BigInteger, Int>>()
    private val opened = CopyOnWriteArrayList<String>()
    @Volatile private var approvalsShown = 0
    private val bigOutput = ByteArray(1_000_000) { (it * 31).toByte() }

    @Before fun start() {
        server = ServerSocket(0)
        thread(isDaemon = true) {
            while (!server.isClosed) {
                val sock = runCatching { server.accept() }.getOrNull() ?: break
                thread(isDaemon = true) { runCatching { serve(sock) } }
            }
        }
    }

    @After fun stop() = server.close()

    private fun serve(sock: java.net.Socket) = sock.use { s ->
        val input = DataInputStream(s.getInputStream())
        val out = s.getOutputStream()
        fun send(c: Int, a0: Int, a1: Int, p: ByteArray = ByteArray(0)) =
            synchronized(out) { out.write(AdbConnection.encodeMessage(c, a0, a1, p)); out.flush() }

        val cnxn = AdbConnection.readMessage(input)
        assertEquals(CNXN, cnxn.command)
        var token = ByteArray(20).also { SecureRandom().nextBytes(it) }
        send(AUTH, AdbConnection.AUTH_TOKEN, 0, token)
        while (true) {
            val m = AdbConnection.readMessage(input)
            if (m.command != AUTH) continue
            if (m.arg0 == AdbConnection.AUTH_SIGNATURE) {
                if (trusted.any { (n, e) -> adbdVerifies(n, e, token, m.payload) }) break
                token = ByteArray(20).also { SecureRandom().nextBytes(it) }
                send(AUTH, AdbConnection.AUTH_TOKEN, 0, token) // unknown key: ask again
            } else if (m.arg0 == AdbConnection.AUTH_RSAPUBLICKEY) {
                approvalsShown++ // "Allow USB debugging?" on the TV; the user taps Allow
                trusted += decodeAndroidKey(m.payload.toString(Charsets.UTF_8).substringBefore(' '))
                break
            }
        }
        send(CNXN, AdbConnection.VERSION, 4096, "device::ro.product.model=FakeBravia;\u0000".toByteArray())

        // Like real adbd: handle messages as they come, with several streams in flight.
        // Each stream sends its output in 4 KB WRTE chunks, the next one after our OKAY.
        class Out(val local: Int, val data: ByteArray, var off: Int = 0)
        val streams = HashMap<Int, Out>()
        var remoteIds = 100
        fun pump(id: Int) {
            val o = streams[id] ?: return
            if (o.off >= o.data.size) { send(CLSE, id, o.local); streams.remove(id); return }
            val n = minOf(4096, o.data.size - o.off)
            send(WRTE, id, o.local, o.data.copyOfRange(o.off, o.off + n))
            o.off += n
        }
        while (true) {
            val m = AdbConnection.readMessage(input)
            when (m.command) {
                OPEN -> {
                    val service = m.payload.toString(Charsets.UTF_8).trimEnd('\u0000')
                    opened += service
                    val local = m.arg0
                    if (service == "shell:refuse") { send(CLSE, 0, local); continue } // refused: no OKAY
                    val reply: ByteArray = when {
                        service == "shell:getprop ro.product.model" -> "FakeBravia\r\n".toByteArray()
                        service == "exec:screencap -p" -> bigOutput
                        service.startsWith("shell:uiautomator dump") -> SAMPLE_LAYOUT.toByteArray()
                        else -> ByteArray(0)
                    }
                    val id = remoteIds++
                    streams[id] = Out(local, reply)
                    send(OKAY, id, local)
                    pump(id)
                }
                OKAY -> pump(m.arg1) // the phone took our last chunk on stream arg1
                CLSE -> streams.remove(m.arg1)
            }
        }
    }

    @Test fun firstConnectionAsksTheTvThenItIsRemembered() {
        val key = AdbKey.generate()
        var asked = 0
        val first = AdbConnection.connect("127.0.0.1", server.localPort, key, onApprovalNeeded = { asked++ })
        assertEquals(1, asked); assertEquals(1, approvalsShown)
        assertTrue(first.banner.contains("FakeBravia"))
        first.close()

        val second = AdbConnection.connect("127.0.0.1", server.localPort, key, onApprovalNeeded = { asked++ })
        assertEquals("approved phone connects without asking again", 1, asked)
        second.close()
    }

    @Test fun runsCommandsAndReceivesLargeOutputs() {
        val adb = AdbConnection.connect("127.0.0.1", server.localPort, AdbKey.generate())
        val tv = TvScreen(adb)
        assertEquals("FakeBravia", tv.deviceName())
        assertArrayEquals(bigOutput, tv.screenshot()) // 1 MB in 245 chunks with flow control
        val focus = TvScreen.focused(tv.layout()!!)!!
        assertEquals("Stranger Things", focus.label)
        adb.close()
    }

    @Test fun runsSeveralCommandsAtOnce() {
        val adb = AdbConnection.connect("127.0.0.1", server.localPort, AdbKey.generate())
        val results = (1..4).map { thread { assertArrayEquals(bigOutput, adb.exec("screencap -p")) } }
        results.forEach { it.join(20_000) }
        assertEquals(4, opened.count { it == "exec:screencap -p" })
        adb.close()
    }

    @Test fun refusedServicesFailCleanly() {
        val adb = AdbConnection.connect("127.0.0.1", server.localPort, AdbKey.generate())
        try { adb.shell("refuse"); org.junit.Assert.fail() } catch (e: AdbException) {
            assertTrue(e.message!!.contains("refused"))
        }
        assertEquals("FakeBravia", TvScreen(adb).deviceName()) // connection still fine
        adb.close()
    }

    // ---------------------------------------------------------------- layout

    @Test fun findsTheFocusedItemAndWhatATapHits() {
        val nodes = TvScreen.parseLayout(SAMPLE_LAYOUT)!!
        val f = TvScreen.focused(nodes)!!
        assertEquals("Stranger Things", f.label)
        assertEquals(TvScreen.Box(300, 400, 700, 640), f.box)
        assertEquals("Search", TvScreen.nodeAt(nodes, 120, 60)!!.label)
        assertEquals(null, TvScreen.parseLayout("ERROR: could not get idle state."))
    }

    @Test fun textIsEscapedForInputText() {
        assertEquals("'stranger%sthings'", TvScreen.escapeForInputText("stranger things"))
        assertEquals("'50\\%%soff'", TvScreen.escapeForInputText("50% off"))
        assertEquals("'dont'", TvScreen.escapeForInputText("don't"))
    }

    companion object {
        val SAMPLE_LAYOUT = """<?xml version='1.0' encoding='UTF-8' standalone='yes' ?><hierarchy rotation="0">
            <node index="0" text="" class="android.widget.FrameLayout" package="com.google.android.tvlauncher" content-desc="" focusable="false" focused="false" clickable="false" bounds="[0,0][1920,1080]">
              <node index="0" text="" class="android.widget.ImageButton" content-desc="Search" focusable="true" focused="false" clickable="true" bounds="[60,30][180,90]" />
              <node index="1" text="" class="android.widget.LinearLayout" content-desc="" focusable="true" focused="true" clickable="false" bounds="[0,380][1920,700]">
                <node index="0" text="Stranger Things" class="android.widget.FrameLayout" content-desc="" focusable="true" focused="true" clickable="true" bounds="[300,400][700,640]" />
                <node index="1" text="The Crown" class="android.widget.FrameLayout" content-desc="" focusable="true" focused="false" clickable="true" bounds="[720,400][1120,640]" />
              </node>
            </node></hierarchy>"""
    }
}
