package com.github.gwx90.revenera.privacy

import android.app.Activity
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricManager.Authenticators.BIOMETRIC_WEAK
import android.hardware.biometrics.BiometricManager.Authenticators.DEVICE_CREDENTIAL
import android.hardware.biometrics.BiometricPrompt
import android.os.CancellationSignal
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import com.github.gwx90.revenera.feature.settings.AuthResult
import kotlin.coroutines.resume
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext

private const val METHODS = BIOMETRIC_WEAK or DEVICE_CREDENTIAL

internal suspend fun authenticateDevice(activity: Activity): AuthResult = withContext(Dispatchers.Main.immediate) {
    if (activity.isFinishing || activity.isDestroyed) return@withContext AuthResult.CANCELLED
    val manager = activity.getSystemService(BiometricManager::class.java)
    if (manager?.canAuthenticate(METHODS) != BiometricManager.BIOMETRIC_SUCCESS) {
        return@withContext AuthResult.UNAVAILABLE
    }
    val prompt = BiometricPrompt.Builder(activity)
        .setTitle("验证身份")
        .setAllowedAuthenticators(METHODS)
        .build()
    val signal = CancellationSignal()
    val lifecycle = (activity as? LifecycleOwner)?.lifecycle
    val observer = object : DefaultLifecycleObserver {
        override fun onStop(owner: LifecycleOwner) = signal.cancel()
    }
    lifecycle?.addObserver(observer)
    try {
        suspendCancellableCoroutine { result ->
            result.invokeOnCancellation { signal.cancel() }
            prompt.authenticate(signal, activity.mainExecutor, object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(value: BiometricPrompt.AuthenticationResult) {
                    if (result.isActive) result.resume(if (signal.isCanceled) AuthResult.CANCELLED else AuthResult.SUCCESS)
                }

                // A non-matching scan is retriable. Only terminal errors close the system prompt.
                override fun onAuthenticationError(code: Int, message: CharSequence) {
                    if (!result.isActive) return
                    result.resume(when (code) {
                        BiometricPrompt.BIOMETRIC_ERROR_USER_CANCELED,
                        BiometricPrompt.BIOMETRIC_ERROR_CANCELED -> AuthResult.CANCELLED
                        BiometricPrompt.BIOMETRIC_ERROR_NO_BIOMETRICS,
                        BiometricPrompt.BIOMETRIC_ERROR_HW_NOT_PRESENT,
                        BiometricPrompt.BIOMETRIC_ERROR_HW_UNAVAILABLE,
                        BiometricPrompt.BIOMETRIC_ERROR_NO_DEVICE_CREDENTIAL -> AuthResult.UNAVAILABLE
                        else -> AuthResult.FAILED
                    })
                }
            })
        }
    } finally {
        lifecycle?.removeObserver(observer)
    }
}
