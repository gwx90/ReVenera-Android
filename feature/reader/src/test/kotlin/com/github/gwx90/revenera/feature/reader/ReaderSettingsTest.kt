package com.github.gwx90.revenera.feature.reader

import com.github.gwx90.revenera.core.datastore.AppSettings
import com.github.gwx90.revenera.core.datastore.AppSettingsKeys as K
import com.github.gwx90.revenera.core.datastore.ReaderConfigResolver
import com.github.gwx90.revenera.core.model.QuickCollectImageMode
import com.github.gwx90.revenera.core.model.ReaderMode
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReaderSettingsTest {
    private val resolver = ReaderConfigResolver()
    private val enabled = mapOf("enabled" to JsonPrimitive(true))
    private val settings = AppSettings(
        deviceId = "phone",
        deviceSpecificSettings = mapOf("phone" to enabled, "tablet" to enabled),
        comicSpecificSettings = mapOf("7@a" to enabled, "7@b" to enabled),
    )

    private fun AppSettings.config(source: String = "a") = resolver.readerConfig(this, "7", source)

    @Test
    fun onlyEditedKeysOverrideAndRemovalRestoresLiveInheritance() {
        val portrait = K.READER_SCREEN_PIC_NUMBER_FOR_PORTRAIT
        val book = settings.editReaderOverride(null, portrait, JsonPrimitive(2))
            .editReaderOverride("7@a", portrait, JsonPrimitive(4))
            .editReaderOverride(null, K.QUICK_COLLECT_IMAGE, JsonPrimitive("Swipe"))
            .editReaderOverride("7@a", K.SHOW_SINGLE_IMAGE_ON_FIRST_PAGE, JsonPrimitive(true))
        assertEquals(4, book.config().portrait)
        assertEquals(2, book.config("b").portrait)
        assertEquals(QuickCollectImageMode.SWIPE, book.config().quickCollect)
        assertEquals(1, book.copy(deviceId = "tablet").config("b").portrait)
        val inherited = book.editReaderOverride("7@a", portrait, null)
            .editReaderOverride(null, portrait, JsonPrimitive(3))
        assertEquals(3, inherited.config().portrait)
        assertTrue(inherited.config().singleFirst)
        assertEquals(1, inherited.editReaderOverride(null, portrait, null).config().portrait)
        assertEquals(2, book.copy(comicSpecificSettings = emptyMap()).config().portrait)
        assertEquals(1, book.copy(deviceSpecificSettings = emptyMap()).config("b").portrait)
    }

    @Test
    fun continuousIsSingleImageAndNumbersRespectReaderLimits() {
        val paged = settings.copy(readerScreenPicNumberForPortrait = 0, readerScreenPicNumberForLandscape = 8)
            .editReaderOverride(null, K.READER_SCROLL_SPEED, JsonPrimitive(0.2f))
        assertEquals(1, paged.config().portrait)
        assertEquals(5, paged.config().landscape)
        assertEquals(0.5f, paged.config().scrollSpeed, 0f)
        val continuous = paged.editReaderOverride("7@a", K.READER_MODE, JsonPrimitive("continuousRightToLeft"))
            .editReaderOverride("7@a", K.READER_SCROLL_SPEED, JsonPrimitive(4f))
        assertEquals(1, continuous.config().landscape)
        assertEquals(3f, continuous.config().scrollSpeed, 0f)
        assertEquals(5, continuous.editReaderOverride("7@a", K.READER_MODE, null).config().landscape)
    }

    @Test
    fun chapterEndRequiresHorizontalGalleryAndClearsOnlyInEditedLayer() {
        val on = settings.copy(showChapterCommentsAtEnd = true)
        ReaderMode.entries.forEach { mode ->
            val expected = mode == ReaderMode.GALLERY_LEFT_TO_RIGHT || mode == ReaderMode.GALLERY_RIGHT_TO_LEFT
            assertEquals(expected, on.copy(readerMode = mode).config().commentsAtEnd)
        }
        val off = on.editReaderOverride("7@a", K.SHOW_CHAPTER_COMMENTS, JsonPrimitive(false))
        assertFalse(off.config().comments)
        assertFalse(off.config().commentsAtEnd)
        assertTrue(off.config("b").commentsAtEnd)
        assertFalse(off.editReaderOverride("7@a", K.SHOW_CHAPTER_COMMENTS, JsonPrimitive(true)).config().commentsAtEnd)
    }

    @Test
    fun scriptAndSwitchIgnoreSyncedOverridesAndNeverWriteToThem() {
        val injected = enabled + mapOf(
            K.ENABLE_CUSTOM_IMAGE_PROCESSING to JsonPrimitive(true),
            K.CUSTOM_IMAGE_PROCESSING to JsonPrimitive("remote"),
        )
        val initial = settings.copy(
            disableSyncFields = "cacheSize",
            deviceSpecificSettings = mapOf("phone" to injected),
            comicSpecificSettings = mapOf("7@a" to injected),
        )
        assertNull(initial.config().script)
        val saved = initial.localProcessing(true, "local")
        assertEquals("local", saved.config().script)
        assertEquals(initial.deviceSpecificSettings, saved.deviceSpecificSettings)
        assertEquals(initial.comicSpecificSettings, saved.comicSpecificSettings)
        assertEquals(setOf("cacheSize", K.ENABLE_CUSTOM_IMAGE_PROCESSING), saved.customSyncExcludedKeys)
        val off = saved.localProcessing(false)
        assertNull(off.config().script)
        assertEquals("local", off.customImageProcessing)
    }
}
