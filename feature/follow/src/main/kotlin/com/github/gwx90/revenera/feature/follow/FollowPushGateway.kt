package com.github.gwx90.revenera.feature.follow

import android.net.Uri
import androidx.activity.result.contract.ActivityResultContract
import com.github.gwx90.revenera.core.model.DynamicEntry
import com.github.gwx90.revenera.core.model.DynamicResult
import com.github.gwx90.revenera.core.model.FollowCapabilities
import com.github.gwx90.revenera.core.model.FollowMode
import com.github.gwx90.revenera.core.model.FollowSource
import com.github.gwx90.revenera.core.model.FollowSubscription
import com.github.gwx90.revenera.core.model.FollowTestResult
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first

/** Non-secret state. A new pair always issues a fresh, opaque installation id. */
data class FollowConnection(
    val installation: String? = null,
    val unifiedPushActive: Boolean = false,
)

/** Retain the original one-shot invitation and its deadline until confirmation. */
class FollowPairing(val endpoint: String, val confirm: suspend (googleServices: Uri?) -> String)

data class FollowSyncResult(
    val changes: Map<FollowSource, Map<String, Long>>, // confirmed updates in epoch seconds
    val failedSources: Set<FollowSource> = emptySet(),
    val expiredSources: Set<FollowSource> = emptySet(),
)

/** Implemented by each app flavor. Credentials and transport stay behind this boundary. */
interface FollowPushGateway {
    val serverMode: FollowMode
    val connection: Flow<FollowConnection>
    val scanner: ActivityResultContract<Unit, String?>

    /** An unreadable pairing must not be mistaken for an unpaired device during source changes. */
    suspend fun pairedInstallation(): String? = connection.first().installation

    fun parseInvite(raw: String): FollowPairing
    suspend fun sendTest(installation: String): FollowTestResult = FollowTestResult.UNAVAILABLE

    suspend fun capabilities(installation: String): FollowCapabilities =
        FollowCapabilities(FollowSource.entries.mapTo(linkedSetOf()) { it.key }, false)

    suspend fun syncDynamic(installation: String, revision: Long, entries: List<DynamicEntry>): DynamicResult =
        DynamicResult(revision, emptySet(), emptyMap(), emptyMap())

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
    fun notifySessionExpired() {}
}
