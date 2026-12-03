package com.liveStream.app.provider.shortmax

import java.nio.charset.StandardCharsets

internal object ShortMaxCrypto {
    private const val RC4_KEY = "fYT2vs2DbroYnxAG8ku7WEybY39yt4t8"

    fun calculateVefCode(deviceId: String): String {
        val sum = deviceId.sumOf { it.code }
        val a = (sum % 7).toString(16)
        val b = (sum % 11).toString(16)
        val c = (sum % 13).toString(16)
        return "$a$b$c".uppercase()
    }

    fun encryptHex(plaintext: String): String {
        val out = rc4(plaintext.toByteArray(StandardCharsets.UTF_8), RC4_KEY.toByteArray(StandardCharsets.UTF_8))
        val sb = StringBuilder(out.size * 2)
        for (b in out) {
            sb.append(String.format("%02X", b.toInt() and 0xFF))
        }
        return sb.toString()
    }

    fun decryptHex(hex: String): String {
        val clean = hex.trim()
        val len = clean.length
        val data = ByteArray(len / 2)
        var i = 0
        while (i < len) {
            data[i / 2] = ((Character.digit(clean[i], 16) shl 4) + Character.digit(clean[i + 1], 16)).toByte()
            i += 2
        }
        val out = rc4(data, RC4_KEY.toByteArray(StandardCharsets.UTF_8))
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
