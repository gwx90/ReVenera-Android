package com.github.gwx90.revenera.core.jsengine

import java.io.ByteArrayOutputStream
import java.nio.charset.Charset
import java.security.GeneralSecurityException
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.interfaces.RSAPrivateKey
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/** Legacy Venera Convert wire format, including null on invalid input. */
internal object JsConvert {
    private val gbk by lazy { Charset.forName("GBK") }
    private val hashes = mapOf("md5" to "MD5", "sha1" to "SHA-1", "sha256" to "SHA-256", "sha512" to "SHA-512")

    fun run(message: Map<*, *>): Any? = try {
        val value = message["value"]
        val encode = message["isEncode"] == true
        when (val type = message["type"].toString()) {
            "utf8", "gbk" -> {
                val charset = if (type == "utf8") Charsets.UTF_8 else gbk
                if (encode) value.toString().toByteArray(charset) else (value as ByteArray).toString(charset)
            }
            "base64" -> if (encode) Base64.getEncoder().encodeToString(value as ByteArray)
                else Base64.getDecoder().decode(value.toString().filterNot(Char::isWhitespace))
            in hashes -> MessageDigest.getInstance(hashes.getValue(type)).digest(value as ByteArray)
            "hmac" -> {
                val hash = hashes.getValue(message["hash"].toString().lowercase()).replace("-", "")
                val mac = Mac.getInstance("Hmac$hash")
                val key = message["key"] as ByteArray
                mac.init(SecretKeySpec(if (key.isEmpty()) byteArrayOf(0) else key, mac.algorithm))
                val digest = mac.doFinal(value as ByteArray)
                if (message["isString"] == true) digest.joinToString("") {
                    (it.toInt() and 0xff).toString(16).padStart(2, '0')
                } else digest
            }
            "aes-ecb", "aes-cbc", "aes-cfb", "aes-ofb" -> aes(type, message, value as ByteArray, encode)
            "rsa" -> if (encode) null else decryptRsa(message["key"].toString(), value as ByteArray)
            else -> value
        }
    } catch (_: GeneralSecurityException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    } catch (_: ClassCastException) {
        null
    } catch (_: NoSuchElementException) {
        null
    }

    private fun aes(type: String, message: Map<*, *>, input: ByteArray, encrypt: Boolean): ByteArray {
        val key = SecretKeySpec(message["key"] as ByteArray, "AES")
        val mode = if (encrypt) Cipher.ENCRYPT_MODE else Cipher.DECRYPT_MODE
        val feedback = type == "aes-cfb" || type == "aes-ofb"
        // The PointyCastle constructors used by js_engine.dart take bytes.
        // Accept explicit bit counts above 16 as well for JS sources using JCA notation.
        val size = if (feedback) {
            val supplied = (message["blockSize"] as? Number)?.toInt() ?: 16
            if (supplied > 16 && supplied % 8 == 0) supplied / 8 else supplied
        } else 16
        require(size in 1..16 && input.size % size == 0)
        val algorithm = type.removePrefix("aes-").uppercase()
        val suffix = if (size == 16) "" else (size * 8).toString()
        val iv = when (type) {
            "aes-ecb" -> null
            "aes-ofb" -> ByteArray(16)
            "aes-cfb" -> (message["iv"] as ByteArray).let {
                if (it.size >= 16) it.copyOf(16) else ByteArray(16 - it.size) + it
            }
            else -> message["iv"] as ByteArray
        }
        val cipher = Cipher.getInstance("AES/$algorithm$suffix/NoPadding")
        if (iv == null) cipher.init(mode, key) else cipher.init(mode, key, IvParameterSpec(iv))
        return cipher.doFinal(input)
    }

    private fun decryptRsa(key: String, input: ByteArray): ByteArray {
        val spec = PKCS8EncodedKeySpec(Base64.getDecoder().decode(key.filterNot(Char::isWhitespace)))
        val privateKey = KeyFactory.getInstance("RSA").generatePrivate(spec) as RSAPrivateKey
        val cipher = Cipher.getInstance("RSA/ECB/PKCS1Padding")
        cipher.init(Cipher.DECRYPT_MODE, privateKey)
        val block = (privateKey.modulus.bitLength() + 7) / 8
        require(input.size % block == 0)
        val result = ByteArrayOutputStream()
        for (offset in input.indices step block) result.write(cipher.doFinal(input, offset, block))
        return result.toByteArray()
    }
}
