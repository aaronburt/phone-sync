package app.phonesync

import java.net.HttpURLConnection
import java.net.URL
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

object Seal {
    private const val NONCE_BYTES = 12
    private const val TAG_BITS = 128
    private val random = SecureRandom()

    fun seal(key: String, context: ByteArray, plain: ByteArray): ByteArray {
        val nonce = ByteArray(NONCE_BYTES).also { random.nextBytes(it) }
        return sealWith(key, nonce, context, plain)
    }

    fun sealWith(key: String, nonce: ByteArray, context: ByteArray, plain: ByteArray): ByteArray =
        nonce + cipher(Cipher.ENCRYPT_MODE, key, nonce, context).doFinal(plain)

    fun open(key: String, context: ByteArray, sealed: ByteArray): ByteArray {
        require(sealed.size > NONCE_BYTES)
        val nonce = sealed.copyOfRange(0, NONCE_BYTES)
        return cipher(Cipher.DECRYPT_MODE, key, nonce, context).doFinal(sealed, NONCE_BYTES, sealed.size - NONCE_BYTES)
    }

    fun replyContext(request: ByteArray): ByteArray = "reply ".toByteArray() + request.copyOfRange(0, NONCE_BYTES)

    fun post(connection: HttpURLConnection, key: String, path: String, plain: ByteArray, configure: () -> Unit = {}): ByteArray {
        val time = System.currentTimeMillis()
        val body = seal(key, "$path $time".toByteArray(), plain)
        connection.requestMethod = "POST"
        connection.doOutput = true
        connection.connectTimeout = 3000
        connection.readTimeout = 3000
        configure()
        connection.setFixedLengthStreamingMode(body.size)
        connection.setRequestProperty("Content-Type", "application/octet-stream")
        connection.setRequestProperty("X-Time", time.toString())
        connection.outputStream.use { it.write(body) }
        return body
    }

    fun connect(pc: Pc, path: String): HttpURLConnection = URL("http://${pc.host}:${pc.port}$path").openConnection() as HttpURLConnection

    private fun cipher(mode: Int, key: String, nonce: ByteArray, context: ByteArray): Cipher {
        val secret = ByteArray(key.length / 2) { key.substring(2 * it, 2 * it + 2).toInt(16).toByte() }
        return Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(mode, SecretKeySpec(secret, "AES"), GCMParameterSpec(TAG_BITS, nonce))
            updateAAD(context)
        }
    }
}
