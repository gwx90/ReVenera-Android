package com.github.gwx90.revenera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BuildConfigTest {
    @Test
    fun debugVariantUsesSupportedEditionAndConfiguredArtwork() {
        assertTrue(BuildConfig.REVENERA_EDITION in setOf("foss", "fcm"))

        val configuredDragonIcon = requireNotNull(System.getProperty("reveneraDragonIcon")) {
            "Gradle must inject reveneraDragonIcon into the unit test JVM"
        }
        assertEquals(configuredDragonIcon.toBoolean(), BuildConfig.REVENERA_DRAGON_ICON)
    }
}
