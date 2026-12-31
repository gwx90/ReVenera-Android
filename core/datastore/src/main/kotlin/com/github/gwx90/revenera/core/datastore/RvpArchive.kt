package com.github.gwx90.revenera.core.datastore

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.Signature
import java.security.interfaces.RSAPublicKey
import java.security.spec.RSAKeyGenParameterSpec
import java.security.spec.X509EncodedKeySpec
import java.util.zip.CRC32
import kotlinx.coroutines.CancellationException

internal const val MAX_RVP_BYTES = 32 * 1024
internal data class VerifiedPackage(val manifest: HomeManifest, val fingerprint: String, val digest: String)

private fun sha256(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).toHexString()

internal fun verifyPackage(bytes: ByteArray): VerifiedPackage {
    try {
        checkPackage(bytes.size <= MAX_RVP_BYTES, "模块包超过 32 KiB")
        val (manifest, publicKey, signature) = contents(bytes)
        val key = KeyFactory.getInstance("RSA").generatePublic(X509EncodedKeySpec(publicKey)) as RSAPublicKey
        checkPackage(key.modulus.bitLength() == 3072 && key.publicExponent == RSAKeyGenParameterSpec.F4 &&
            key.encoded.contentEquals(publicKey), "发布者公钥不符合要求")
        val valid = Signature.getInstance("SHA256withRSA").run {
            initVerify(key)
            update("ReVenera RVP v1\u0000".encodeToByteArray())
            update(manifest)
            verify(signature)
        }
        checkPackage(valid, "模块签名验证失败")
        return VerifiedPackage(parseHomeManifest(manifest), sha256(publicKey), sha256(manifest))
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (problem: HomePackageProblem) {
        throw problem
    } catch (_: Exception) {
        throw HomePackageProblem("模块包损坏、未签名或格式不受支持")
    }
}

// The signed profile is a fixed three-file STORED ZIP. No extraction, decompressor or path resolution.
// Match both headers for every entry, including offsets, sizes and CRC. Reject hidden/trailing data.
private fun contents(bytes: ByteArray): List<ByteArray> {
    val zip = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
    fun u16() = zip.short.toInt() and 0xffff
    fun take(n: Int) = ByteArray(n).also { zip.get(it) }
    fun checkLengthsAndAttributes(expected: String, central: Boolean) {
        checkPackage(u16() == expected.length && u16() == 0)
        if (central) {
            checkPackage(u16() == 0 && u16() == 0) // comment and disk number
            u16() // internal attributes
            val attributes = zip.int
            checkPackage(attributes and 0x10 == 0 && (attributes ushr 28) in listOf(0, 8))
        }
    }
    data class Entry(val path: String, val offset: Int, val fields: ByteArray, val data: ByteArray)
    fun entry(path: String, limit: Int): Entry {
        val offset = zip.position()
        checkPackage(zip.int == 0x04034b50, "请选择带发布者签名的 .rvp 模块包")
        val start = zip.position()
        u16() // minimum ZIP version
        val flags = u16()
        checkPackage((flags == 0 || flags == 0x800) && u16() == 0, "模块包只支持未压缩的声明文件")
        zip.int // time and date
        val crc = zip.int
        val size = zip.int
        checkPackage(size in 1..limit && size == zip.int)
        val fields = bytes.copyOfRange(start, zip.position())
        checkLengthsAndAttributes(path, false)
        checkPackage(take(path.length).contentEquals(path.encodeToByteArray()))
        val body = take(size)
        checkPackage(CRC32().apply { update(body) }.value.toInt() == crc)
        return Entry(path, offset, fields, body)
    }
    val files = listOf(entry("manifest.json", 16 * 1024), entry("publisher.der", 512), entry("signature.bin", 384))
    val directory = zip.position()
    for (file in files) {
        checkPackage(zip.int == 0x02014b50)
        u16() // creator version
        checkPackage(take(file.fields.size).contentEquals(file.fields))
        checkLengthsAndAttributes(file.path, true)
        checkPackage(zip.int == file.offset && take(file.path.length).contentEquals(file.path.encodeToByteArray()))
    }
    val directorySize = zip.position() - directory
    checkPackage(zip.int == 0x06054b50 && zip.int == 0 && u16() == files.size && u16() == files.size &&
        zip.int == directorySize && zip.int == directory && u16() == 0 && !zip.hasRemaining())
    return files.map { it.data }
}
