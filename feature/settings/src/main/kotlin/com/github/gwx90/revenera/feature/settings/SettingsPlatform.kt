package com.github.gwx90.revenera.feature.settings

import android.app.Activity
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class AuthResult { SUCCESS, CANCELLED, UNAVAILABLE, FAILED }

data class IconOption(val id: String, val name: String, val selected: Boolean)

private val noIcons = MutableStateFlow(emptyList<IconOption>()).asStateFlow()

/** App binding owns the flavor, system prompts, launcher aliases and log redaction. */
interface SettingsPlatform {
    val versionName: String
    val versionCode: Long
    val edition: String
    val skipUpdateCheck: Boolean get() = edition == "foss"
    suspend fun redactedLogs(maxBytes: Int): String

    suspend fun authenticate(activity: Activity): AuthResult = AuthResult.UNAVAILABLE

    val dragonIconSupported: Boolean get() = false
    /** Only unlocked choices. Publish the new selection after the alias switch succeeds. */
    val icons: StateFlow<List<IconOption>> get() = noIcons
    suspend fun selectIcon(id: String) { throw UnsupportedOperationException() }
}
