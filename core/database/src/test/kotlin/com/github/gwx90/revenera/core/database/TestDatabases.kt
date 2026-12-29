package com.github.gwx90.revenera.core.database

import android.content.Context
import androidx.room.Room
import com.github.gwx90.revenera.core.database.di.DatabaseModule
import androidx.test.core.app.ApplicationProvider

/** Shared in-memory database wiring for the Robolectric tests. */
object TestDatabases {

    fun createInMemory(
        context: Context = ApplicationProvider.getApplicationContext(),
    ): ReVeneraDatabase =
        Room.inMemoryDatabaseBuilder(context, ReVeneraDatabase::class.java)
            .allowMainThreadQueries()
            .addCallback(DatabaseModule.callback(context))
            .build()
}
