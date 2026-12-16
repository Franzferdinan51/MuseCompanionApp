package dev.musecompanion.muse_companion.service

import dev.musecompanion.muse_companion.data.SettingsStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** The user's answer to an approval prompt (mirrors ApprovalChoice). */
enum class ApprovalChoice { ONCE, SESSION, ALWAYS, DENY }

/** A pending approval prompt for the UI / notification fallback. */
data class ApprovalRequest(
    val id: String,
    val title: String,
    val text: String,
    val toolName: String?,
    val timeoutMs: Long,
    private val deferred: CompletableDeferred<ApprovalChoice> = CompletableDeferred(),
) {
    suspend fun await(): ApprovalChoice = deferred.await()
    fun complete(choice: ApprovalChoice) {
        if (!deferred.isCompleted) deferred.complete(choice)
    }
    val isDone: Boolean get() = deferred.isCompleted
}

/**
 * Port of approval_service.dart: gateway `prompt` messages become
 * approval requests. Choices: allow once / for this session / always
 * (persisted per tool name) / deny. Session and always allowlists
 * auto-approve matching tool prompts without surfacing UI.
 */
class ApprovalManager(private val settings: SettingsStore) {

    private val sessionAllowed = mutableSetOf<String>()
    private val alwaysAllowed = settings.loadAlwaysAllowed().toMutableSet()

    private val _pending = MutableStateFlow<ApprovalRequest?>(null)
    val pending: StateFlow<ApprovalRequest?> = _pending.asStateFlow()

    /** Fired when a request needs the notification fallback. */
    var onNeedsNotification: ((ApprovalRequest) -> Unit)? = null
    /** Fired when a pending request goes away (answered/withdrawn/timeout). */
    var onRequestCleared: ((String) -> Unit)? = null

    fun isPreApproved(toolName: String?): Boolean =
        toolName != null && (toolName in sessionAllowed || toolName in alwaysAllowed)

    fun alwaysAllowedTools(): Set<String> = alwaysAllowed.toSet()

    /**
     * Ask for approval. Returns true when approved. Auto-approves when
     * the tool is on the session/always allowlist.
     */
    suspend fun request(
        id: String,
        title: String,
        text: String,
        toolName: String?,
        ttlSeconds: Int?,
    ): Boolean {
        if (isPreApproved(toolName)) return true
        val timeoutMs = ((ttlSeconds ?: 60).coerceIn(5, 600)) * 1000L
        val req = ApprovalRequest(id, title, text, toolName, timeoutMs)
        _pending.value = req
        onNeedsNotification?.invoke(req)
        val choice = try {
            kotlinx.coroutines.withTimeoutOrNull(timeoutMs) { req.await() }
        } finally {
            if (_pending.value === req) _pending.value = null
            onRequestCleared?.invoke(id)
        } ?: ApprovalChoice.DENY
        return when (choice) {
            ApprovalChoice.ONCE -> true
            ApprovalChoice.SESSION -> {
                if (toolName != null) sessionAllowed += toolName
                true
            }
            ApprovalChoice.ALWAYS -> {
                if (toolName != null) {
                    alwaysAllowed += toolName
                    settings.saveAlwaysAllowed(alwaysAllowed.toSet())
                }
                true
            }
            ApprovalChoice.DENY -> false
        }
    }

    /** Answer the currently pending request (UI dialog / notification). */
    fun answer(choice: ApprovalChoice) {
        _pending.value?.complete(choice)
    }

    /** Withdraw a request by id (gateway prompt.close). */
    fun withdraw(id: String) {
        val current = _pending.value
        if (current != null && current.id == id) current.complete(ApprovalChoice.DENY)
    }
}
