package com.github.gwx90.revenera.core.model

data class FollowCapabilities(
    val builtIns: Set<String>,
    val dynamicSourcesV1: Boolean,
    val sourceRegistrationV1: Boolean = false,
)

/** Only normalized ids leave the device. Keep credentials out of toString. */
class FollowSubscription(val ids: List<String>, val token: String = "")

enum class FollowTestResult { SENT, UNAVAILABLE, RATE_LIMITED, UPSTREAM_FAILED }

data class FollowScript(val key: String, val version: String, val scriptDigest: String)

data class DynamicEntry(
    val script: FollowScript,
    val ids: List<String>,
    val token: String? = null,
    val cookie: String? = null,
) {
    override fun toString() = "DynamicEntry(key=${script.key}, count=${ids.size})"
}

data class DynamicResult(
    val revision: Long,
    val accepted: Set<String>,
    val changes: Map<String, Map<String, Long>>,
    val issues: Map<String, String>,
)

/** Source lifecycle events after a successful install, removal or sign-in. */
interface FollowSourceRegistration {
    suspend fun onSourceInstalled(sourceKey: String, isFreshInstall: Boolean = true) = Unit
    suspend fun onSourceRemoved(sourceKey: String) = Unit
    suspend fun onSourceAuthenticated(sourceKey: String) = Unit

    object None : FollowSourceRegistration
}

/**
 * Follow-up notification adapters, mirrors `FollowSource` (5 sources).
 * The regexes are copied verbatim from the reference implementation.
 */
enum class FollowSource(
    val key: String,
    val zh: String,
    val en: String,
    val pattern: String,
) {
    PICACG("picacg", "哔卡", "Picacg", "^[a-fA-F0-9]{24}$"),
    COPY("copy_manga", "拷贝漫画", "CopyManga", "^[a-zA-Z0-9_-]{1,150}$"),
    YAMIBO("baihehui", "百合会", "Yamibo", "^[0-9]{1,12}$"),
    JM("jm", "禁漫天堂", "JM", "^(?:[Jj][Mm])?([1-9][0-9]{0,11})$"),
    EHENTAI(
        "ehentai",
        "E-Hentai",
        "E-Hentai",
        "^https?://e-hentai\\.org/g/([1-9][0-9]{0,11}/[0-9a-fA-F]{10})/?$",
    );

    private val regex: Regex by lazy { Regex(pattern) }

    /** True for the two adapters that need a login session token. */
    val usesSession: Boolean get() = this == PICACG || this == COPY

    /** Returns the canonical id, or null when [id] does not match the adapter. */
    fun normalize(id: String): String? {
        val match = regex.find(id) ?: return null
        return when (this) {
            JM, EHENTAI -> match.groupValues[1].lowercase()
            PICACG -> id.lowercase()
            else -> id
        }
    }

    companion object {
        fun fromKey(key: String?): FollowSource? = entries.firstOrNull { it.key == key }
    }
}

/** Pairing invite decoded from a QR code / deep link. */
data class FollowInvite(
    val endpoint: String,
    val pin: String,
    val code: String,
) {
    override fun toString() = "FollowInvite(redacted)"
}

/**
 * Paired self-hosted follow server credentials. Persisted only in
 * noBackupFilesDir, never exported.
 */
data class FollowPair(
    val endpoint: String,
    val secret: String,
    val certPem: String? = null,
    val pin: String? = null,
    val installation: String? = null,
    val poll: Boolean = false,
) {
    override fun toString() = "FollowPair(redacted)"
}

/** Follow sync state machine, mirrors `FollowSyncState`. */
enum class FollowSyncState {
    LOCAL,
    SYNCING,
    SYNCED,
    UNAVAILABLE,
    RETRYING,
    REMOVING,
    REMOVED,
}

enum class FollowMode { LOCAL, SELF_HOSTED, PRIVATE_FCM }

/** Device policy is never inherited from a synced favorites folder. */
data class FollowPreferences(
    val mode: FollowMode = FollowMode.LOCAL,
    val localEnabled: Boolean = false,
    val intervalHours: Int = 6,
    val wifiOnly: Boolean = true,
    val unifiedPush: Boolean = false,
) {
    init { require(intervalHours in 1..24) }
}

/** Projection shared by the check cursor and the list. No tags or source data. */
data class FollowBook(
    val folderName: String,
    val comicId: String,
    val sourceKey: String,
    val addedTime: String,
    val name: String,
    val coverPath: String,
    val lastUpdateTime: String?,
    val hasNewUpdate: Boolean,
    val lastRemoteUpdate: Long?,
    val membershipRevision: Long = 0,
) {
    // Same identity as the favorites page, so both views share pending removals.
    val itemKey: String get() = "${folderName.length}:$folderName${sourceKey.length}:$sourceKey$comicId"
}
