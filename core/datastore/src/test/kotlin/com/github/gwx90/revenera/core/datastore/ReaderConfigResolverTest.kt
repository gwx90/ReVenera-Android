package com.github.gwx90.revenera.core.datastore

import com.github.gwx90.revenera.core.model.ReaderMode
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReaderConfigResolverTest {

    private val resolver = ReaderConfigResolver()

    private val global = AppSettings(
        deviceId = "device-1",
        readerMode = ReaderMode.GALLERY_LEFT_TO_RIGHT,
        preloadImageCount = 4,
        enablePageAnimation = true,
        readerScrollSpeed = 1.0f,
    )

    private fun deviceLayer(enabled: Boolean = true) = global.copy(
        deviceSpecificSettings = mapOf(
            "device-1" to mapOf(
                "enabled" to JsonPrimitive(enabled),
                AppSettingsKeys.PRELOAD_IMAGE_COUNT to JsonPrimitive(8),
                AppSettingsKeys.READER_SCROLL_SPEED to JsonPrimitive(2.5f),
            ),
        ),
    )

    private fun withComic(
        settings: AppSettings,
        enabled: Boolean = true,
        layer: Map<String, kotlinx.serialization.json.JsonElement> = mapOf(
            AppSettingsKeys.READER_MODE to JsonPrimitive("continuousTopToBottom"),
        ),
    ) = settings.copy(
        comicSpecificSettings = mapOf(
            "42@picacg" to (layer + (AppSettingsStore.ENABLED to JsonPrimitive(enabled))),
        ),
    )

    @Test
    fun globalValueAppliesWhenNoLayerIsEnabled() {
        assertEquals(
            4,
            resolver.resolveInt(global, "42", "picacg", AppSettingsKeys.PRELOAD_IMAGE_COUNT, 4),
        )
        assertEquals(
            "galleryLeftToRight",
            resolver.resolveString(global, null, null, AppSettingsKeys.READER_MODE, "galleryLeftToRight"),
        )
        assertFalse(resolver.hasComicOverrides(global, "42", "picacg"))
        assertFalse(resolver.hasDeviceOverrides(global))
    }

    @Test
    fun comicLayerBeatsDeviceLayerBeatsGlobal() {
        val settings = withComic(deviceLayer())
        // comic overrides mode only...
        assertEquals(
            "continuousTopToBottom",
            resolver.resolveString(
                settings, "42", "picacg", AppSettingsKeys.READER_MODE, "galleryLeftToRight",
            ),
        )
        // ...the device layer still supplies preload count...
        assertEquals(
            8,
            resolver.resolveInt(settings, "42", "picacg", AppSettingsKeys.PRELOAD_IMAGE_COUNT, 4),
        )
        // ...and the global setting remains for everything else.
        assertTrue(
            resolver.resolveBoolean(settings, "42", "picacg", AppSettingsKeys.ENABLE_PAGE_ANIMATION, true),
        )
        assertEquals(
            2.5f,
            resolver.resolveFloat(settings, "42", "picacg", AppSettingsKeys.READER_SCROLL_SPEED, 1.0f),
            0.0001f,
        )
        assertTrue(resolver.hasComicOverrides(settings, "42", "picacg"))
        assertTrue(resolver.hasDeviceOverrides(settings))
    }

    @Test
    fun disabledDeviceLayerFallsBackToGlobal() {
        val settings = withComic(deviceLayer(enabled = false), enabled = false)
        assertEquals(
            4,
            resolver.resolveInt(settings, "42", "picacg", AppSettingsKeys.PRELOAD_IMAGE_COUNT, 4),
        )
        assertEquals(
            "galleryLeftToRight",
            resolver.resolveString(
                settings, "42", "picacg", AppSettingsKeys.READER_MODE, "galleryLeftToRight",
            ),
        )
    }

    @Test
    fun enabledDeviceLayerAppliesWhenComicLayerIsDisabled() {
        val settings = withComic(deviceLayer(), enabled = false)
        assertEquals(
            8,
            resolver.resolveInt(settings, "42", "picacg", AppSettingsKeys.PRELOAD_IMAGE_COUNT, 4),
        )
        assertEquals(
            "galleryLeftToRight",
            resolver.resolveString(
                settings, "42", "picacg", AppSettingsKeys.READER_MODE, "galleryLeftToRight",
            ),
        )
    }

    @Test
    fun comicKeyNeedsBothParts() {
        assertEquals("1@local", resolver.comicKey("1", "local"))
        assertEquals(null, resolver.comicKey(null, "local"))
        assertEquals(null, resolver.comicKey("1", ""))
    }
}
