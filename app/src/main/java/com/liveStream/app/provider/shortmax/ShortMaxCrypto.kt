package com.liveStream.app.provider.shortmax

import android.util.Base64
import java.math.BigInteger
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom

internal object ShortMaxCrypto {
    const val DEFAULT_RC4_KEY = "s3Ya5UaRfwEb2P7B47vNgrVAcAogTCZX"

    private val RSA_MOD_N = BigInteger(
        "d037cc0912f75ca64964bb7bb0c4b6b3ebb3ad3f71a900ad801d463ff8f5af8a" +
            "33d52814910970fac22afe24a250ef3731eec127031522fc2333c119fe0662a8" +
            "988bd0a73214ccbb9a0318aee5133404090a59703129272c8fc9d8def95b0a13" +
            "9dc38202c6aad23b741931e0f1cf234b5ca9d79bb385041ff0e71962e735210d",
        16
    )
    private val RSA_EXP_E = BigInteger.valueOf(65537L)
    private val ALPHANUM = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789"
    private val random = SecureRandom()

    fun generateRandomRc4Key(length: Int = 32): String = buildString(length) {
        repeat(length) { append(ALPHANUM[random.nextInt(ALPHANUM.length)]) }
    }

    fun rsaEncryptPkcs1(text: String): String {
        val msg = text.toByteArray(StandardCharsets.UTF_8)
        val block = ByteArray(128)
        block[0] = 0x00
        block[1] = 0x02
        val psLen = 128 - 3 - msg.size
        for (i in 0 until psLen) {
            block[2 + i] = (random.nextInt(255) + 1).toByte()
        }
        block[2 + psLen] = 0x00
        System.arraycopy(msg, 0, block, 3 + psLen, msg.size)

        val m = BigInteger(1, block)
        val c = m.modPow(RSA_EXP_E, RSA_MOD_N).toByteArray()
        val out = ByteArray(128)
        if (c.size >= 128) {
            System.arraycopy(c, c.size - 128, out, 0, 128)
        } else {
            System.arraycopy(c, 0, out, 128 - c.size, c.size)
        }
        return Base64.encodeToString(out, Base64.NO_WRAP)
    }

    fun md5Hex(input: String): String {
        val digest = MessageDigest.getInstance("MD5").digest(input.toByteArray(StandardCharsets.UTF_8))
        val sb = StringBuilder(digest.size * 2)
        for (b in digest) sb.append(String.format("%02x", b.toInt() and 0xFF))
        return sb.toString()
    }

    fun calculateVefCode(deviceId: String): String {
        val sum = deviceId.sumOf { it.code }
        val a = (sum % 7).toString(16)
        val b = (sum % 11).toString(16)
        val c = (sum % 13).toString(16)
        return "$a$b$c".uppercase()
    }

    fun encryptHex(plaintext: String, key: String = DEFAULT_RC4_KEY): String {
        val out = rc4(plaintext.toByteArray(StandardCharsets.UTF_8), key.toByteArray(StandardCharsets.UTF_8))
        val sb = StringBuilder(out.size * 2)
        for (b in out) {
            sb.append(String.format("%02X", b.toInt() and 0xFF))
        }
        return sb.toString()
    }

    fun decryptHex(hex: String, key: String = DEFAULT_RC4_KEY): String {
        val clean = hex.trim()
        val len = clean.length
        val data = ByteArray(len / 2)
        var i = 0
        while (i < len) {
            data[i / 2] = ((Character.digit(clean[i], 16) shl 4) + Character.digit(clean[i + 1], 16)).toByte()
            i += 2
        }
        val out = rc4(data, key.toByteArray(StandardCharsets.UTF_8))
        return String(out, StandardCharsets.UTF_8)
    }

    private fun rc4(input: ByteArray, key: ByteArray): ByteArray {
        val s = IntArray(256) { it }
        var j = 0
        for (i in 0 until 256) {
            j = (j + s[i] + (key[i % key.size].toInt() and 0xFF)) and 0xFF
            val tmp = s[i]
            s[i] = s[j]
            s[j] = tmp
        }
        val out = ByteArray(input.size)
        var i = 0
        j = 0
        for (k in input.indices) {
            i = (i + 1) and 0xFF
            j = (j + s[i]) and 0xFF
            val tmp = s[i]
            s[i] = s[j]
            s[j] = tmp
            val t = (s[i] + s[j]) and 0xFF
            out[k] = (input[k].toInt() xor s[t]).toByte()
        }
        return out
    }
}
