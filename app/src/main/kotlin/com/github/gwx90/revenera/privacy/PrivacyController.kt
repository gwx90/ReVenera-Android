package com.github.gwx90.revenera.privacy

import android.app.Activity
import android.content.ComponentName
import android.content.Intent
import android.provider.MediaStore
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import com.github.gwx90.revenera.core.datastore.AppSettings
import com.github.gwx90.revenera.core.datastore.AppearanceSettings
import com.github.gwx90.revenera.feature.settings.AuthResult
import com.github.gwx90.revenera.push.InviteScanActivity
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.launch

enum class PrivacyState { PENDING, READ_FAILED, LOCKED, AUTHENTICATING, UNLOCKED, UNAVAILABLE, FAILED }

/** One per Activity. Only UNLOCKED permits content, input and consumption of pending routes. */
class PrivacyController internal constructor(
    private val activity: ComponentActivity,
    private val settings: Flow<AppSettings>,
    private val authenticate: suspend (Activity) -> AuthResult = ::authenticateDevice,
) : DefaultLifecycleObserver {
    var appearance by mutableStateOf<AppearanceSettings?>(null)
        private set
    private val current = MutableStateFlow(PrivacyState.PENDING)
    val state = current.asStateFlow()
    private var enabled: Boolean? = null
    private var resumed = false
    private var prompt: Job? = null
    private data class Picker(val requestCode: Int, val scanner: Boolean)
    private var picker: Picker? = null

    init {
        activity.setRecentsScreenshotEnabled(false)
        activity.lifecycle.addObserver(this)
        readSettings()
    }

    // Take the theme and the lock from one DataStore snapshot. Only the first emission has a deadline.
    private fun readSettings() {
        current.value = PrivacyState.PENDING
        activity.lifecycleScope.launch read@{
            val deadline = launch {
                delay(5_000)
                failClosed()
                this@read.cancel()
            }
            settings.catch { failClosed() }.collect { snapshot ->
                ensureActive()
                deadline.cancel()
                appearance = AppearanceSettings.from(snapshot)
                val lock = snapshot.authorizationRequired
                if (lock == enabled) return@collect
                // Enabling the lock in settings already required a successful system prompt.
                val justEnabled = enabled == false && lock && resumed
                enabled = lock
                picker = null
                activity.setRecentsScreenshotEnabled(!lock)
                prompt?.cancel()
                current.value = if (lock && !justEnabled) PrivacyState.LOCKED else PrivacyState.UNLOCKED
                retry()
            }
            deadline.cancel()
            if (current.value == PrivacyState.PENDING) failClosed()
        }
    }

    private fun failClosed() {
        prompt?.cancel()
        picker = null
        enabled = null
        activity.setRecentsScreenshotEnabled(false)
        if (appearance == null) appearance = AppearanceSettings()
        current.value = PrivacyState.READ_FAILED
    }

    override fun onResume(owner: LifecycleOwner) {
        resumed = true
        // Android delivers a matching result before resume. Any outstanding request means a different return path.
        if (picker != null && enabled == true) current.value = PrivacyState.LOCKED
        picker = null
        if (enabled != null) retry()
    }

    override fun onPause(owner: LifecycleOwner) {
        resumed = false
        if (enabled == true && picker == null && current.value == PrivacyState.UNLOCKED) {
            current.value = PrivacyState.LOCKED
        }
    }

    override fun onStop(owner: LifecycleOwner) {
        prompt?.cancel()
        if (enabled == true && picker == null) current.value = PrivacyState.LOCKED
    }

    fun retry() {
        if (current.value == PrivacyState.READ_FAILED) return readSettings()
        if (!resumed || enabled != true || current.value == PrivacyState.UNLOCKED || prompt?.isActive == true) return
        current.value = PrivacyState.AUTHENTICATING
        prompt = activity.lifecycleScope.launch {
            val result = try {
                authenticate(activity)
            } catch (_: SecurityException) {
                AuthResult.UNAVAILABLE
            }
            ensureActive()
            current.value = when (result) {
                AuthResult.SUCCESS -> if (resumed) PrivacyState.UNLOCKED else PrivacyState.LOCKED
                AuthResult.CANCELLED -> PrivacyState.LOCKED
                AuthResult.UNAVAILABLE -> PrivacyState.UNAVAILABLE
                AuthResult.FAILED -> PrivacyState.FAILED
            }
        }
    }

    /** Keep the sheet and its result launcher mounted for one picker or in-app scan. */
    fun beginExternalPickerExemption(intent: Intent, requestCode: Int) {
        if (requestCode < 0 || current.value != PrivacyState.UNLOCKED) return
        val scanner = intent.component == ComponentName(activity, InviteScanActivity::class.java)
        val document = when (intent.action) {
            Intent.ACTION_OPEN_DOCUMENT, Intent.ACTION_OPEN_DOCUMENT_TREE, Intent.ACTION_CREATE_DOCUMENT,
            Intent.ACTION_GET_CONTENT, MediaStore.ACTION_PICK_IMAGES -> true
            else -> false
        }
        picker = if (scanner || document) Picker(requestCode, scanner) else null
    }

    /** Consume once, before the registry can deliver a stale frame to the pairing dialog. */
    fun onActivityResult(requestCode: Int, resultCode: Int = Activity.RESULT_CANCELED): Boolean {
        val pending = picker
        picker = null
        val accepted = when {
            pending != null && requestCode != pending.requestCode -> false
            resultCode == InviteScanActivity.SCANNED -> pending?.scanner == true
            pending?.scanner == true -> resultCode == Activity.RESULT_CANCELED
            else -> true
        }
        if (!accepted && enabled == true && current.value == PrivacyState.UNLOCKED) {
            current.value = PrivacyState.LOCKED
            retry()
        }
        return accepted
    }
}
