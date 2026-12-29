package com.github.gwx90.revenera.core.storage

import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder.LITTLE_ENDIAN
import java.util.zip.ZipException
import java.util.zip.ZipFile
import okio.ByteString.Companion.toByteString
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

// Synthetic library exported by ReVenera v1.6.5 (Flutter, FOSS) on Android API 33.
internal fun flutterBackup(): ByteArray =
    checkNotNull(BackupArchiveTest::class.java.getResourceAsStream("/flutter-1.6.5.venera")).use { it.readNBytes(5003) }

class BackupArchiveTest {
    @get:Rule val temp = TemporaryFolder()

    // Host ZipFile accepts this trailer. Android 13/14 calculates CEN from the ordinary END position.
    private fun androidZip(file: File): ZipFile {
        val data = ByteBuffer.wrap(file.inputStream().use { it.readNBytes(5003) }).order(LITTLE_ENDIAN)
        val end = data.limit() - 22
        if (data.getInt(end - data.getInt(end + 12)) != 0x02014b50) throw ZipException("invalid CEN header (bad signature)")
        return ZipFile(file)
    }

    @Test fun androidOpensTheSameNineMembersAfterRemovingOnlyTheRedundantTail() {
        val original = flutterBackup()
        assertEquals("029eff63f8d9dcf4294adfc3efc7948078b643bc57d0f56c622491e545c20f1f", original.toByteString().sha256().hex())
        val expected = original.copyOf(4904) + original.copyOfRange(4980, 5002)
        for (remote in listOf(false, true)) {
            val staged = temp.newFile().apply { writeBytes(original) }
            val dir = temp.newFolder()
            BackupBudget {}.unpack(staged, dir, remote, ::androidZip)
            assertArrayEquals(expected, staged.inputStream().use { it.readNBytes(5003) })
            assertEquals(if (remote) 7 else 9, dir.walk().count { it.isFile })
            assertEquals(!remote, dir.resolve("cookie.db").exists())
            assertEquals(!remote, dir.resolve("comic_source/jm.data").exists())
        }
    }

    @Test fun badCentralDirectoryZip64RecordLocatorOrEndIsNeverRewritten() {
        val fields = listOf(
            4298, // CEN signature
            4904, 4908, 4928, 4944, 4952, // ZIP64 signature, length, count, directory size and offset
            4960, 4968, // locator signature and offset
            4980, 4984, 4992, 4996, 5000, // END signature, disk, size, offset and comment length
        )
        for (field in fields) {
            val bad = flutterBackup()
            bad[field] = (bad[field].toInt() xor 1).toByte()
            val staged = temp.newFile().apply { writeBytes(bad) }
            val failure = ZipException("rejected")
            assertSame(failure, assertThrows(ZipException::class.java) {
                BackupBudget {}.unpack(staged, temp.newFolder(), false) { throw failure }
            })
            assertArrayEquals("field " + field, bad, staged.inputStream().use { it.readNBytes(5003) })
        }
    }

    @Test fun repairedArchiveStillRejectsTraversalOversizeAndCrcMismatch() {
        for ((offset, reason) in listOf(46 to "不安全", 24 to "配额", 16 to "校验")) {
            val bad = flutterBackup()
            val central = ByteBuffer.wrap(bad).order(LITTLE_ENDIAN)
            central.position(4298 + offset)
            when (offset) {
                46 -> central.put("../".toByteArray())
                24 -> central.putInt(MEMBER_LIMIT.toInt() + 1)
                16 -> central.putInt(0)
            }
            val staged = temp.newFile().apply { writeBytes(bad) }
            val failure = assertThrows(IllegalArgumentException::class.java) {
                BackupBudget {}.unpack(staged, temp.newFolder(), false, ::androidZip)
            }
            assertTrue(failure.message.orEmpty().contains(reason))
        }
    }

    @Test fun ordinaryIoFailureIsNotRetried() {
        val staged = temp.newFile().apply { writeBytes(flutterBackup()) }
        var attempts = 0
        assertThrows(IOException::class.java) {
            BackupBudget {}.unpack(staged, temp.newFolder(), false) {
                attempts++
                throw IOException()
            }
        }
        assertEquals(1, attempts)
    }
}
