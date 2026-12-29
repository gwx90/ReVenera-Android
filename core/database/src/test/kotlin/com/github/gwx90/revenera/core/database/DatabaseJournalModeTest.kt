package com.github.gwx90.revenera.core.database

import android.app.ActivityManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.github.gwx90.revenera.core.database.di.DatabaseModule
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * The cold/hot split depends on WAL: page progress is a single-row write that
 * must never block readers. Room's AUTOMATIC mode can degrade to TRUNCATE on
 * low-RAM devices, so both cases assert the production builder explicitly.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class DatabaseJournalModeTest {

    private fun journalMode(database: ReVeneraDatabase): String =
        database.openHelper.readableDatabase.query("PRAGMA journal_mode").use { cursor ->
            cursor.moveToFirst()
            cursor.getString(0)
        }

    @Test
    fun productionDatabaseUsesWal() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val database = DatabaseModule.provideDatabase(context)
        try {
            assertEquals("wal", journalMode(database).lowercase())
        } finally {
            database.close()
        }
    }

    @Test
    fun lowRamDeviceStillUsesWal() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        shadowOf(context.getSystemService(ActivityManager::class.java)).setIsLowRamDevice(true)
        val database = DatabaseModule.provideDatabase(context)
        try {
            assertEquals("wal", journalMode(database).lowercase())
        } finally {
            database.close()
        }
    }
}
