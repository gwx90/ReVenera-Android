package com.github.gwx90.revenera.core.common

import com.github.gwx90.revenera.core.common.io.DartStringHash
import com.github.gwx90.revenera.core.common.io.DetectedFormat
import com.github.gwx90.revenera.core.common.io.FileCategory
import com.github.gwx90.revenera.core.common.io.FileMagicDetector
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FileMagicDetectorTest {

    private fun bytes(vararg values: Int): ByteArray = ByteArray(values.size) { values[it].toByte() }

    @Test
    fun detectsImages() {
        assertEquals(DetectedFormat.JPEG, FileMagicDetector.detect(bytes(0xFF, 0xD8, 0xFF, 0xE0, 0x00)))
        assertEquals(
            DetectedFormat.PNG,
            FileMagicDetector.detect(bytes(0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0x00)),
        )
        assertEquals(DetectedFormat.GIF, FileMagicDetector.detect("GIF89a...".toByteArray()))
        assertEquals(DetectedFormat.GIF, FileMagicDetector.detect("GIF87a".toByteArray()))
        assertEquals(DetectedFormat.BMP, FileMagicDetector.detect(bytes(0x42, 0x4D, 0x36, 0x00)))
        val webp = ByteArray(16).also {
            "RIFF".toByteArray().copyInto(it, 0)
            "WEBP".toByteArray().copyInto(it, 8)
        }
        assertEquals(DetectedFormat.WEBP, FileMagicDetector.detect(webp))
        assertEquals(
            DetectedFormat.AVIF,
            FileMagicDetector.detect(
                bytes(0x00, 0x00, 0x00, 0x18, 0x66, 0x74, 0x79, 0x70, 0x61, 0x76, 0x69, 0x66),
            ),
        )
        assertEquals(
            DetectedFormat.HEIF,
            FileMagicDetector.detect(
                bytes(0x00, 0x00, 0x00, 0x18, 0x66, 0x74, 0x79, 0x70, 0x68, 0x65, 0x69, 0x63),
            ),
        )
        assertTrue(FileMagicDetector.isImage(bytes(0xFF, 0xD8, 0xFF)))
    }

    @Test
    fun detectsArchives() {
        assertEquals(DetectedFormat.ZIP, FileMagicDetector.detect(bytes(0x50, 0x4B, 0x03, 0x04, 0x14)))
        assertEquals(DetectedFormat.ZIP, FileMagicDetector.detect(bytes(0x50, 0x4B, 0x05, 0x06)))
        assertEquals(
            DetectedFormat.SEVEN_Z,
            FileMagicDetector.detect(bytes(0x37, 0x7A, 0xBC, 0xAF, 0x27, 0x1C)),
        )
        assertEquals(
            DetectedFormat.RAR,
            FileMagicDetector.detect(bytes(0x52, 0x61, 0x72, 0x21, 0x1A, 0x07, 0x01, 0x00)),
        )
        assertEquals(DetectedFormat.PDF, FileMagicDetector.detect("%PDF-1.7".toByteArray()))
        assertTrue(FileMagicDetector.isArchive("%PDF-1.4".toByteArray()))
        assertEquals("cbz", DetectedFormat.ZIP.comicArchiveExtension)
        assertEquals("cb7", DetectedFormat.SEVEN_Z.comicArchiveExtension)
        assertEquals("cbr", DetectedFormat.RAR.comicArchiveExtension)
    }

    @Test
    fun interceptsHtmlErrorPages() {
        val html = "  \n<!DOCTYPE html><html><head><title>Just a moment...</title></head></html>"
        assertEquals(DetectedFormat.HTML, FileMagicDetector.detect(html.toByteArray()))
        assertTrue(FileMagicDetector.isHtmlErrorPage(html.toByteArray()))
        assertFalse(FileMagicDetector.isHtmlErrorPage(bytes(0xFF, 0xD8, 0xFF)))

        val bomHtml = bytes(0xEF, 0xBB, 0xBF) + "<html><body>blocked</body></html>".toByteArray()
        assertTrue(FileMagicDetector.isHtmlErrorPage(bomHtml))

        assertEquals(DetectedFormat.HTML, FileMagicDetector.detect("<html>".toByteArray()))
        assertFalse(FileMagicDetector.isImage(html.toByteArray()))
    }

    @Test
    fun unknownPayloadsAreNotMistakenForMedia() {
        assertEquals(DetectedFormat.UNKNOWN, FileMagicDetector.detect("plain text".toByteArray()))
        assertEquals(DetectedFormat.UNKNOWN, FileMagicDetector.detect(ByteArray(0)))
        assertEquals(FileCategory.UNKNOWN, DetectedFormat.UNKNOWN.category)
        assertEquals("", DetectedFormat.UNKNOWN.extension)
    }

    @Test
    fun sanitizeFileNameReplacesIllegalCharacters() {
        assertEquals("a_b_c_d_e_f_g_h_i_j", FileMagicDetector.sanitizeFileName("a/b\\c:d*e?f\"g<h>i|j"))
        assertEquals("_", FileMagicDetector.sanitizeFileName(""))
        assertEquals("_", FileMagicDetector.sanitizeFileName("   "))
        assertEquals("name", FileMagicDetector.sanitizeFileName("name..."))
        assertEquals("chapter_01", FileMagicDetector.sanitizeFileName("chapter_01"))
        assertEquals("_ctrl_", FileMagicDetector.sanitizeFileName("\u0001ctrl\u0002"))
        // Chinese and Japanese names are preserved untouched.
        assertEquals("第01话", FileMagicDetector.sanitizeFileName("第01话"))
    }

    @Test
    fun dartStringHashIsStable() {
        assertEquals(0, DartStringHash.hash(""))
        assertNotEquals(DartStringHash.hash("a"), DartStringHash.hash("b"))
        assertEquals(DartStringHash.hash("picacg"), DartStringHash.hash("picacg"))
        assertEquals(0xFFFFFFFFL, DartStringHash.unsignedHash("").or(0xFFFFFFFFL))
        assertTrue(DartStringHash.maskedHash("picacg") in 0 until (1 shl 30))
        assertTrue(DartStringHash.maskedHash("picacg") >= 0)
    }

    @Test fun compatibleAvifBrand() {
        val ftyp = bytes(0,0,0,20) + "ftypmif1".toByteArray() + ByteArray(4) + "avif".toByteArray()
        assertEquals(DetectedFormat.AVIF, FileMagicDetector.detect(ftyp))
        assertEquals(DetectedFormat.HEIF, FileMagicDetector.detect(ftyp,16))
        ftyp[3] = 16
        assertEquals(DetectedFormat.HEIF, FileMagicDetector.detect(ftyp))
    }
}
