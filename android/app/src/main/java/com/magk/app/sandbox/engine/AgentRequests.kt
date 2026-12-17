package com.magk.app.sandbox.engine

import com.magk.app.sandbox.engine.limits.LimitProfile

/**
 * Changes the assistant may ASK for but never makes itself: switching the engine,
 * the resource profile or the network mode, or rolling the rootfs back. They wait
 * in the Advanced sandbox page until the user approves or denies them.
 */
enum class RequestKind(val id: String) {
    ENGINE("engine"), LIMITS("limits"), NETWORK("network"), ROLLBACK("rollback");

    companion object { fun fromId(id: String?) = entries.firstOrNull { it.id == id } }
}

enum class RequestStatus { PENDING, APPROVED, DENIED }

data class SandboxRequest(
    val id: String,
    val kind: RequestKind,
    val value: String,
    val reason: String,
    val createdAt: Long,
    val status: RequestStatus = RequestStatus.PENDING,
)

object AgentRequests {
    const val MAX_STORED = 30
    const val MAX_REASON = 300

    /** null when valid, otherwise a message the assistant can show the user. */
    fun validate(kind: RequestKind, value: String, snapshotIds: Set<String> = emptySet()): String? = when (kind) {
        RequestKind.ENGINE -> if (SandboxEngine.fromId(value) == null) "engine must be one of: ${SandboxEngine.entries.joinToString { it.id }}" else null
        RequestKind.LIMITS -> if (LimitProfile.fromId(value) == null || value == LimitProfile.CUSTOM.id)
            "profile must be one of: ${LimitProfile.entries.filter { it != LimitProfile.CUSTOM }.joinToString { it.id }}" else null
        RequestKind.NETWORK -> if (NetworkMode.fromId(value) == null) "network must be one of: ${NetworkMode.entries.joinToString { it.id }}" else null
        RequestKind.ROLLBACK -> if (value !in snapshotIds) "unknown snapshot id; list them with: android-sandbox snapshot list" else null
    }
}

/** Persistence for requests (tab separated lines in a [KeyValueStore]). */
class SandboxRequestStore(private val store: KeyValueStore, private val now: () -> Long = System::currentTimeMillis) {
    private val key = "agent_requests"

    fun all(): List<SandboxRequest> = store.getString(key).orEmpty().lineSequence().filter { it.isNotBlank() }.mapNotNull { decode(it) }.toList()

    fun pending(): List<SandboxRequest> = all().filter { it.status == RequestStatus.PENDING }

    fun get(id: String) = all().firstOrNull { it.id == id }

    @Synchronized
    fun add(kind: RequestKind, value: String, reason: String): SandboxRequest {
        val r = SandboxRequest(
            id = "r" + java.lang.Long.toString(now(), 36) + (all().size % 36).toString(36),
            kind = kind, value = value, reason = reason.take(AgentRequests.MAX_REASON), createdAt = now(),
        )
        // a newer pending request of the same kind replaces the older pending one
        val kept = all().filterNot { it.kind == kind && it.status == RequestStatus.PENDING }
        save((kept + r).takeLast(AgentRequests.MAX_STORED))
        return r
    }

    @Synchronized
    fun resolve(id: String, status: RequestStatus): SandboxRequest? {
        val list = all()
        val target = list.firstOrNull { it.id == id && it.status == RequestStatus.PENDING } ?: return null
        val updated = target.copy(status = status)
        save(list.map { if (it.id == id) updated else it })
        return updated
    }

    private fun save(list: List<SandboxRequest>) = store.putString(key, list.joinToString("\n") { encode(it) })

    private fun clean(s: String) = s.replace('\t', ' ').replace('\n', ' ').replace('\r', ' ')
    private fun encode(r: SandboxRequest) = listOf(r.id, r.kind.id, clean(r.value), r.createdAt, r.status.name, clean(r.reason)).joinToString("\t")
    private fun decode(line: String): SandboxRequest? {
        val p = line.split('\t')
        if (p.size < 6) return null
        return runCatching {
            SandboxRequest(p[0], RequestKind.fromId(p[1]) ?: return null, p[2], p[5], p[3].toLong(), RequestStatus.valueOf(p[4]))
        }.getOrNull()
    }
}
