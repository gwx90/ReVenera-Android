package com.github.gwx90.revenera.core.common.io

/**
 * Flutter backups can store `ComicType` as `sourceKey.hashCode`. The `.venera`
 * and `.picadata` importers reproduce Dart's Jenkins one-at-a-time hash over
 * UTF-16 code units to recover the source key. Persist only the source key.
 *
 * Two entry points are exposed because the VM reports the raw 32-bit hash to
 * `hashCode` and keeps the scheme-masked value for internal tables; the import
 * bridge must be validated against a reference dump from the Flutter build
 * before the mapping table is frozen.
 */
object DartStringHash {

    /** Raw 32-bit Jenkins hash, as a signed Int. */
    fun hash(text: String): Int {
        var hash = 0u
        text.forEach { ch ->
            hash += ch.code.toUInt()
            hash += hash shl 10
            hash = hash xor (hash shr 6)
        }
        hash += hash shl 3
        hash = hash xor (hash shr 11)
        hash += hash shl 15
        return hash.toInt()
    }

    /** Unsigned 32-bit view of [hash]. */
    fun unsignedHash(text: String): Long = hash(text).toLong() and 0xFFFFFFFFL

    /** Smi-scheme masked hash (31 bits) used by VM internal tables. */
    fun maskedHash(text: String): Int = (hash(text).toLong() and 0x3FFFFFFFL).toInt()
}
