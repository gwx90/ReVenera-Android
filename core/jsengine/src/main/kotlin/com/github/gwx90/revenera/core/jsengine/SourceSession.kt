package com.github.gwx90.revenera.core.jsengine

import com.github.gwx90.revenera.core.rustbridge.sourceWrite
import java.util.UUID
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/** Only an opaque scope is exposed to caches. Neither credentials nor a hash
 * of the password are used to identify accounts. */
internal class SourceMount(val key: String, val script: String = "", val runtime: QuickJsRuntime? = null) {
    @Volatile var media: String = ""
    @Volatile var revision: String = UUID.randomUUID().toString()

    // A successful automatic login rotates media and write scopes, but the
    // retry still belongs to this reader's current list and cursor.
    @Volatile var browsing: String = revision

    fun invalidate(preserveBrowsing: Boolean = false) {
        revision = UUID.randomUUID().toString()
        media = revision
        if (!preserveBrowsing) browsing = revision
    }
}

/** Carries the mount through the suspend boundary to the actual JNI invocation.
 * During init and authentication the script sees its own pending changes.
 * Other invocations keep reading the last successfully published state. */
internal class SourceAccess(
    val mount: SourceMount,
    val action: String = "data",
    private val expected: String = mount.revision,
    val cookies: SourceCookies? = null,
    val automaticLogin: Boolean = false,
) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<SourceAccess> {
        // Keep the names in the same atomic .data write so logout also works
        // after restarting. Legacy files without this key remain readable.
        const val SESSION_FIELDS = "__revenera_session_fields_v1"
    }

    val staged get() = action != "data"
    private var scope = mount.media
    fun isCurrent(): Boolean = if (staged) expected == mount.revision else scope == mount.media

    // A call may change its own account. Other in-flight reads keep the
    // earlier scope and can no longer return or mutate that account.
    fun adoptMediaChange() {
        scope = mount.media
    }
    var closed = false
    private val writes = mutableMapOf<String, Any?>()
    private val deleted = mutableSetOf<String>()

    fun change(field: String, value: Any?, remove: Boolean) {
        if (remove) {
            writes.remove(field)
            deleted.add(field)
        } else {
            writes[field] = value
            deleted.remove(field)
        }
    }

    fun plan(accepted: Boolean) = sourceWrite(
        action, expected, mount.revision, accepted, (writes.keys + deleted).toList(),
    )

    fun snapshot(current: Map<String, Any?>, reset: Boolean = false): Map<String, Any?> {
        if (!reset) return (current - deleted) + writes
        val fields = (current[SESSION_FIELDS] as? List<*>).orEmpty().filterIsInstance<String>() - "settings"
        val base = current - fields - SESSION_FIELDS - "account" - "_localStorage"
        val result = (base - deleted) + writes
        val extras = writes.keys - "account" - "_localStorage" - "settings"
        return if (extras.isEmpty() || action == "logout" || action == "expired") result
            else result + (SESSION_FIELDS to extras.toList())
    }
}
