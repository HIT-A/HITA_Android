package cn.limpu.hita.data.source.web.evaluation

import java.math.BigInteger
import java.nio.charset.StandardCharsets
import java.security.KeyFactory
import java.security.spec.RSAPublicKeySpec
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec

/** 深圳麦可思评教 MyCOS 加密与编码工具（纯 JVM，兼容 Android API 26+ 与本地单测）。 */
internal object TeachingEvaluationCrypto {
    private const val AES_KEY = "nfZYwnW2ppQc3CXr"
    private const val PAYLOAD_SUFFIX = "d^PrEK&c"

    fun encryptPayload(jsonString: String): String {
        val plain = (jsonString + PAYLOAD_SUFFIX).toByteArray(StandardCharsets.UTF_8)
        val cipher = Cipher.getInstance("AES/ECB/PKCS5Padding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(AES_KEY.toByteArray(StandardCharsets.UTF_8), "AES"))
        return Base64.getEncoder().encodeToString(cipher.doFinal(plain))
    }

    fun decryptPayload(base64Ciphertext: String): String {
        val cipherBytes = Base64.getMimeDecoder().decode(base64Ciphertext.trim())
        val cipher = Cipher.getInstance("AES/ECB/PKCS5Padding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(AES_KEY.toByteArray(StandardCharsets.UTF_8), "AES"))
        val decoded = String(cipher.doFinal(cipherBytes), StandardCharsets.UTF_8)
        return if (decoded.endsWith(PAYLOAD_SUFFIX)) decoded.dropLast(PAYLOAD_SUFFIX.length) else decoded
    }

    /**
     * MyCOS `AuthKey`：RSAES-PKCS1-v1_5 分块（块长 - 11）加密后，按前端 BigInt.js 的 16 位字小写 hex
     * 格式化，每块之间以空格分隔。
     */
    fun rsaEncryptHex(plaintext: String, exponentHex: String, modulusHex: String): String {
        val exponent = parseHexBigInteger(exponentHex) ?: throw IllegalArgumentException("invalid exponent")
        val modulus = parseHexBigInteger(modulusHex) ?: throw IllegalArgumentException("invalid modulus")
        val key = KeyFactory.getInstance("RSA").generatePublic(RSAPublicKeySpec(modulus, exponent))
        val cipher = Cipher.getInstance("RSA/ECB/PKCS1Padding")
        cipher.init(Cipher.ENCRYPT_MODE, key)
        val blockSize = (modulus.bitLength() + 7) / 8
        val chunkSize = blockSize - 11
        require(chunkSize > 0) { "RSA key too small" }

        val bytes = plaintext.toByteArray(StandardCharsets.UTF_8)
        val blocks = ArrayList<String>()
        var offset = 0
        do {
            val end = minOf(offset + chunkSize, bytes.size)
            val encrypted = cipher.doFinal(bytes, offset, end - offset)
            blocks.add(formatBigIntHex(encrypted))
            offset = end
        } while (offset < bytes.size)
        return blocks.joinToString(" ")
    }

    internal fun formatBigIntHex(bytes: ByteArray): String {
        val padded = if (bytes.size % 2 != 0) byteArrayOf(0) + bytes else bytes
        val words = ArrayList<Int>(padded.size / 2)
        var i = 0
        while (i < padded.size) {
            val word = ((padded[i].toInt() and 0xFF) shl 8) or (padded[i + 1].toInt() and 0xFF)
            words.add(word)
            i += 2
        }
        var first = 0
        while (first < words.size - 1 && words[first] == 0) first++
        return words.subList(first, words.size).joinToString("") { "%04x".format(it) }
    }

    private fun parseHexBigInteger(raw: String): BigInteger? {
        val trimmed = raw.trim().removePrefix("0x").removePrefix("0X").trimStart('0')
        if (trimmed.isEmpty()) return BigInteger.ZERO
        if (trimmed.any { it.digitToIntOrNull(16) == null }) return null
        return BigInteger(trimmed, 16)
    }

    /** 对应 JS `encodeURIComponent(decodeURIComponent(token))`（`+` 不转为空格）。 */
    fun encodeSSOTokenForUserContext(rawToken: String): String {
        val decoded = percentDecode(rawToken)
        return percentEncodeUnreserved(decoded)
    }

    internal fun percentDecode(value: String): String {
        val bytes = java.io.ByteArrayOutputStream()
        var i = 0
        while (i < value.length) {
            val ch = value[i]
            if (ch == '%' && i + 2 < value.length) {
                val hi = value[i + 1].digitToIntOrNull(16)
                val lo = value[i + 2].digitToIntOrNull(16)
                if (hi != null && lo != null) {
                    bytes.write((hi shl 4) or lo)
                    i += 3
                    continue
                }
            }
            val charBytes = ch.toString().toByteArray(StandardCharsets.UTF_8)
            bytes.write(charBytes, 0, charBytes.size)
            i++
        }
        return String(bytes.toByteArray(), StandardCharsets.UTF_8)
    }

    private fun percentEncodeUnreserved(value: String): String {
        val bytes = value.toByteArray(StandardCharsets.UTF_8)
        val sb = StringBuilder(bytes.size * 3)
        val allowed = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_.!~*'()"
        val hex = "0123456789ABCDEF".toCharArray()
        for (b in bytes) {
            val c = b.toInt() and 0xFF
            val ch = c.toChar()
            if (allowed.contains(ch)) sb.append(ch) else sb.append('%').append(hex[c shr 4]).append(hex[c and 0x0F])
        }
        return sb.toString()
    }

    fun stripHTML(raw: String): String {
        var text = raw
            .replace(Regex("(?i)<br\\s*/?>"), "\n")
            .replace(Regex("(?i)</p\\s*>"), "\n")
            .replace(Regex("<[^>]+>"), "")
        val entities = listOf(
            "&nbsp;" to " ", "&amp;" to "&", "&lt;" to "<", "&gt;" to ">",
            "&quot;" to "\"", "&#39;" to "'", "&ldquo;" to "“", "&rdquo;" to "”",
        )
        for ((entity, replacement) in entities) text = text.replace(entity, replacement)
        return text.replace(Regex("\n{3,}"), "\n\n").trim()
    }
}
