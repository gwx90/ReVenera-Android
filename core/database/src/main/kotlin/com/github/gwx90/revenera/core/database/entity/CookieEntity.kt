package com.github.gwx90.revenera.core.database.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index

/** Persistent cookie row backing the OkHttp CookieJar. */
@Entity(
    tableName = "cookies",
    primaryKeys = ["name", "domain", "path"],
    indices = [Index(value = ["domain"], name = "idx_cookies_domain")],
)
data class CookieEntity(
    @ColumnInfo(name = "name") val name: String,
    @ColumnInfo(name = "value") val value: String,
    @ColumnInfo(name = "domain") val domain: String,
    @ColumnInfo(name = "path", defaultValue = "'/'") val path: String = "/",
    /** Epoch milliseconds; null = session cookie. */
    @ColumnInfo(name = "expires") val expires: Long? = null,
    @ColumnInfo(name = "secure", defaultValue = "0") val secure: Boolean = false,
    @ColumnInfo(name = "http_only", defaultValue = "0") val httpOnly: Boolean = false,
)
