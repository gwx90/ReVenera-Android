package com.github.gwx90.revenera.feature.follow

import android.net.Uri
import androidx.activity.result.contract.ActivityResultContract
import com.github.gwx90.revenera.core.model.FollowMode
import com.github.gwx90.revenera.core.model.FollowSource
import kotlinx.coroutines.flow.Flow

/** Non-secret state. A new pair always issues a fresh, opaque installation id. */
data class FollowConnection(
    val installation: String? = null,
    val unifiedPushActive: Boolean = false,
)

/** Retain the original one-shot invitation and its deadline until confirmation. */
class FollowPairing(val endpoint: String, val confirm: suspend (googleServices: Uri?) -> String)

/** Only normalized ids leave the device. */
class FollowSubscription(val ids: List<String>, val token: String)

data class FollowSyncResult(
    val changes: Map<FollowSource, Map<String, Long>>, // confirmed updates in epoch seconds
    val failedSources: Set<FollowSource> = emptySet(),
    val expiredSources: Set<FollowSource> = emptySet(),
)

enum class FollowTestResult { SENT, UNAVAILABLE, RATE_LIMITED, UPSTREAM_FAILED }

/** Implemented by each app flavor. Credentials and transport stay behind this boundary. */
interface FollowPushGateway {
    val serverMode: FollowMode
    val connection: Flow<FollowConnection>
    val scanner: ActivityResultContract<Unit, String?>

    fun parseInvite(raw: String): FollowPairing
    suspend fun sendTest(installation: String): FollowTestResult = FollowTestResult.UNAVAILABLE

    suspend fun sync(
        installation: String,
        sources: Map<FollowSource, FollowSubscription>,
        unifiedPush: Boolean,
    ): FollowSyncResult

    /** Drop the remote subscription. Only an explicit unpair may forget the pairing. */
    suspend fun unsubscribe(installation: String, forget: Boolean)

    /** Explicit local reset after unconfirmed remote removal. Verify the installation, never contact the relay. */
    suspend fun forgetLocal(installation: String)
}

fun interface FollowNotifier {
    fun notifyUpdates(count: Int)
    fun notifyTest() {}
    fun notifySessionExpired(sources: Set<FollowSource>) {}
}
