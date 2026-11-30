package com.redemption.screenview.adb

import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.DataInputStream
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.math.BigInteger
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.Signature
import java.security.interfaces.RSAPublicKey
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * A small client for the Android Debug Bridge (ADB) wire protocol, the same connection
 * `adb connect <tv-ip>` uses. Enough for running commands and reading their output:
 * CNXN / AUTH handshake, then OPEN / OKAY / WRTE / CLSE streams, several at once.
 *
 * Protocol reference: AOSP system/core/adb/protocol.txt (Apache 2.0).
 */

/** The phone's ADB key. The TV asks once whether to trust it ("Allow USB debugging?"). */
class AdbKey(private val privateKey: PrivateKey, val publicKey: RSAPublicKey) {

    /**
     * Signs the 20-byte AUTH token the way adbd verifies it: RSA PKCS#1 v1.5 over a SHA-1
     * DigestInfo whose "digest" is the token itself.
     */
    fun sign(token: ByteArray): ByteArray =
        Signature.getInstance("NONEwithRSA").run {
            initSign(privateKey)
            update(SHA1_DIGEST_INFO + token)
            sign()
        }

    /** The public key in adbd's format: base64 of the android_pubkey struct, a name, a NUL. */
    fun androidPublicKey(name: String = "screenview@phone"): ByteArray =
        (Base64.getEncoder().encodeToString(encodeAndroidPubKey(publicKey)) + " " + name + "\u0000").toByteArray()

    companion object {
        private val SHA1_DIGEST_INFO = byteArrayOf(
            0x30, 0x21, 0x30, 0x09, 0x06, 0x05, 0x2b, 0x0e, 0x03, 0x02, 0x1a, 0x05, 0x00, 0x04, 0x14,
        )

        fun generate(): AdbKey {
            val kp = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
            return AdbKey(kp.private, kp.public as RSAPublicKey)
        }

        /** Loads the key from [dir], creating it on first use. */
        fun loadOrCreate(dir: File): AdbKey {
            val priv = File(dir, "adbkey.pk8"); val pub = File(dir, "adbkey.x509")
            if (priv.exists() && pub.exists()) runCatching {
                val kf = KeyFactory.getInstance("RSA")
                return AdbKey(
                    kf.generatePrivate(PKCS8EncodedKeySpec(priv.readBytes())),
                    kf.generatePublic(X509EncodedKeySpec(pub.readBytes())) as RSAPublicKey,
                )
            }
            val key = generate()
            runCatching {
                dir.mkdirs()
                priv.writeBytes(key.privateKey.encoded)
                pub.writeBytes(key.publicKey.encoded)
            }
            return key
        }

        /**
         * struct { u32 len_words; u32 n0inv; u8 n[256] (LE); u8 rr[256] (LE); u32 e; }
         * where n0inv = -1/n mod 2^32 and rr = (2^2048)^2 mod n.
         */
        fun encodeAndroidPubKey(key: RSAPublicKey): ByteArray {
            val n = key.modulus
            val words = 64
            val r32 = BigInteger.ONE.shiftLeft(32)
            val n0inv = n.mod(r32).modInverse(r32).negate().mod(r32)
            val rr = BigInteger.ONE.shiftLeft(words * 32).pow(2).mod(n)
            return ByteBuffer.allocate(4 + 4 + 256 + 256 + 4).order(ByteOrder.LITTLE_ENDIAN).apply {
                putInt(words)
                putInt(n0inv.toLong().toInt())
                put(littleEndian(n, 256))
                put(littleEndian(rr, 256))
                putInt(key.publicExponent.toInt())
            }.array()
        }

        private fun littleEndian(v: BigInteger, size: Int): ByteArray {
            val be = v.toByteArray()
            val out = ByteArray(size)
            for (i in 0 until minOf(size, be.size)) out[i] = be[be.size - 1 - i]
            return out
        }
    }
}

class AdbException(message: String) : IOException(message)

class AdbConnection private constructor(
    private val socket: Socket,
    private val input: DataInputStream,
    private val output: OutputStream,
    /** Max payload the device accepts per message. */
    val maxData: Int,
    /** What the device said about itself, e.g. "device::ro.product.name=…;ro.product.model=BRAVIA…". */
    val banner: String,
) : Closeable {

    private val nextId = AtomicInteger(1)
    private val streams = ConcurrentHashMap<Int, Stream>()
    @Volatile var closed = false
        private set

    private inner class Stream(val localId: Int) {
        @Volatile var remoteId = 0
        val opened = LinkedBlockingQueue<Boolean>()
        val data = LinkedBlockingQueue<ByteArray>()
    }

    private val reader = Thread({ readLoop() }, "adb-reader").apply { isDaemon = true; start() }

    private fun readLoop() {
        try {
            while (!closed) {
                val m = readMessage(input)
                val s = streams[m.arg1] ?: continue
                when (m.command) {
                    OKAY -> if (s.remoteId == 0) { s.remoteId = m.arg0; s.opened.offer(true) }
                    WRTE -> {
                        s.data.offer(m.payload)
                        send(OKAY, s.localId, s.remoteId)
                    }
                    CLSE -> {
                        if (s.remoteId == 0) s.opened.offer(false) // refused to open
                        s.data.offer(EOF)
                        streams.remove(s.localId)
                        if (s.remoteId != 0) runCatching { send(CLSE, s.localId, s.remoteId) }
                    }
                }
            }
        } catch (e: Exception) {
            if (!closed) close()
        } finally {
            streams.values.forEach { it.opened.offer(false); it.data.offer(EOF) }
        }
    }

    private fun send(command: Int, arg0: Int, arg1: Int, payload: ByteArray = ByteArray(0)) {
        val msg = encodeMessage(command, arg0, arg1, payload)
        synchronized(output) { output.write(msg); output.flush() }
    }

    /** Runs [service] (e.g. "shell:ls" or "exec:screencap -p") and returns everything it outputs. */
    fun run(service: String, timeoutMs: Long = 20_000): ByteArray {
        if (closed) throw AdbException("Not connected")
        val s = Stream(nextId.getAndIncrement())
        streams[s.localId] = s
        send(OPEN, s.localId, 0, (service + "\u0000").toByteArray())
        val ok = s.opened.poll(timeoutMs, TimeUnit.MILLISECONDS)
            ?: throw AdbException("TV did not answer").also { streams.remove(s.localId) }
        if (!ok) throw AdbException("TV refused: $service")
        val out = ByteArrayOutputStream()
        val deadline = System.currentTimeMillis() + timeoutMs
        while (true) {
            val left = deadline - System.currentTimeMillis()
            val chunk = s.data.poll(maxOf(left, 1), TimeUnit.MILLISECONDS)
                ?: throw AdbException("Timed out: $service").also {
                    streams.remove(s.localId); runCatching { send(CLSE, s.localId, s.remoteId) }
                }
            if (chunk === EOF) break
            out.write(chunk)
        }
        return out.toByteArray()
    }

    /** Text output of a shell command (newlines normalised). */
    fun shell(command: String, timeoutMs: Long = 20_000): String =
        run("shell:$command", timeoutMs).toString(Charsets.UTF_8).replace("\r\n", "\n")

    /** Raw binary output of a command, without terminal processing (screencap PNGs etc.). */
    fun exec(command: String, timeoutMs: Long = 20_000): ByteArray = run("exec:$command", timeoutMs)

    override fun close() {
        closed = true
        runCatching { socket.close() }
    }

    companion object {
        const val CNXN = 0x4e584e43
        const val AUTH = 0x48545541
        const val OPEN = 0x4e45504f
        const val OKAY = 0x59414b4f
        const val CLSE = 0x45534c43
        const val WRTE = 0x45545257
        const val AUTH_TOKEN = 1
        const val AUTH_SIGNATURE = 2
        const val AUTH_RSAPUBLICKEY = 3
        /** Protocol version without checksum-less mode, so old and new TVs both accept it. */
        const val VERSION = 0x01000000
        const val MAX_PAYLOAD = 256 * 1024
        private val EOF = ByteArray(0)

        class Message(val command: Int, val arg0: Int, val arg1: Int, val payload: ByteArray)

        fun encodeMessage(command: Int, arg0: Int, arg1: Int, payload: ByteArray): ByteArray =
            ByteBuffer.allocate(24 + payload.size).order(ByteOrder.LITTLE_ENDIAN).apply {
                putInt(command); putInt(arg0); putInt(arg1)
                putInt(payload.size)
                putInt(payload.sumOf { it.toInt() and 0xFF }) // byte sum, checked by older adbd
                putInt(command xor -1)
                put(payload)
            }.array()

        fun readMessage(input: DataInputStream): Message {
            val header = ByteArray(24)
            input.readFully(header)
            val b = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
            val command = b.int; val arg0 = b.int; val arg1 = b.int; val len = b.int
            b.int // checksum (not verified)
            val magic = b.int
            if (magic != command xor -1) throw AdbException("Corrupt ADB message")
            if (len < 0 || len > 16 * 1024 * 1024) throw AdbException("Bad ADB payload length")
            val payload = ByteArray(len)
            input.readFully(payload)
            return Message(command, arg0, arg1, payload)
        }

        /**
         * Connects and authenticates. If the TV doesn't know this phone yet, it shows
         * "Allow USB debugging?"; [onApprovalNeeded] is called and we wait up to
         * [approvalTimeoutMs] for the user to accept on the TV.
         */
        fun connect(
            host: String, port: Int = 5555, key: AdbKey,
            onApprovalNeeded: () -> Unit = {}, approvalTimeoutMs: Int = 60_000,
        ): AdbConnection {
            val socket = Socket()
            try {
                socket.connect(InetSocketAddress(host, port), 5000)
                socket.tcpNoDelay = true
                socket.soTimeout = 10_000
                val input = DataInputStream(socket.getInputStream().buffered())
                val output = socket.getOutputStream()
                fun send(c: Int, a0: Int, a1: Int, p: ByteArray) { output.write(encodeMessage(c, a0, a1, p)); output.flush() }

                send(CNXN, VERSION, MAX_PAYLOAD, "host::\u0000".toByteArray())
                var signed = false
                var offeredKey = false
                while (true) {
                    val m = readMessage(input)
                    when (m.command) {
                        CNXN -> {
                            socket.soTimeout = 0
                            return AdbConnection(socket, input, output, m.arg1, m.payload.toString(Charsets.UTF_8).trimEnd('\u0000'))
                        }
                        AUTH -> if (m.arg0 == AUTH_TOKEN) {
                            if (!signed) {
                                signed = true
                                send(AUTH, AUTH_SIGNATURE, 0, key.sign(m.payload))
                            } else if (!offeredKey) {
                                // The TV doesn't know our key: offer it; the TV asks the user.
                                offeredKey = true
                                send(AUTH, AUTH_RSAPUBLICKEY, 0, key.androidPublicKey())
                                socket.soTimeout = approvalTimeoutMs
                                onApprovalNeeded()
                            } else {
                                throw AdbException("The TV did not accept this phone")
                            }
                        }
                        else -> {} // ignore anything else during the handshake
                    }
                }
            } catch (e: java.net.SocketTimeoutException) {
                runCatching { socket.close() }
                throw AdbException("No answer from the TV. Was \"Allow\" tapped on the TV?")
            } catch (e: Exception) {
                runCatching { socket.close() }
                throw e
            }
        }
    }
}
