package com.meshcore.repeater.mcp

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicLong

/** Eine von der KI angefragte schreibende Aktion, wie sie im Bestätigungsdialog auf dem Smartphone erscheint. */
data class McpWriteRequest(val tool: String, val summary: String, val critical: Boolean = false, val warning: String? = null)

/** Offene Rückfrage, die die Oberfläche anzeigt. */
class PendingMcpConfirmation(val id: Long, val request: McpWriteRequest, val createdAtMs: Long, internal val answer: CompletableDeferred<Boolean>)

/** Verbindet den [McpWriteGuard] mit dem Bestätigungsdialog der App. */
class McpConfirmationBroker {
    private val ids = AtomicLong(1)
    private val _pending = MutableStateFlow<List<PendingMcpConfirmation>>(emptyList())
    val pending: StateFlow<List<PendingMcpConfirmation>> = _pending

    suspend fun confirm(request: McpWriteRequest): Boolean {
        val pc = PendingMcpConfirmation(ids.getAndIncrement(), request, System.currentTimeMillis(), CompletableDeferred())
        _pending.update { it + pc }
        try {
            return pc.answer.await()
        } finally {
            _pending.update { l -> l.filterNot { it.id == pc.id } }
        }
    }

    fun answer(id: Long, approved: Boolean) { _pending.value.firstOrNull { it.id == id }?.answer?.complete(approved) }
    fun denyAll() { _pending.value.forEach { it.answer.complete(false) } }
}

/**
 * Schreibschutz der Android-Brücke (v2.0). Standard: nur lesende Tools. Mit dem Schalter „Schreibende Werkzeuge“
 * braucht trotzdem **jede** schreibende Aktion eine Bestätigung auf dem Smartphone-Bildschirm (keine Stufe ohne
 * Rückfrage). Zusätzlich höchstens [maxWritesPerMinute] Schreibaktionen pro Minute; unbeantwortete Rückfragen gelten
 * nach [confirmTimeoutMs] als abgelehnt.
 */
class McpWriteGuard(
    private val writesEnabled: () -> Boolean,
    private val confirm: suspend (McpWriteRequest) -> Boolean,
    private val confirmTimeoutMs: Long = 90_000L,
    private val maxWritesPerMinute: Int = 20,
    private val clock: () -> Long = System::currentTimeMillis
) {
    private val recent = ArrayDeque<Long>()

    /** null = erlaubt, sonst Ablehnungsgrund. */
    suspend fun authorize(req: McpWriteRequest): String? {
        if (!writesEnabled()) return "Schreibende MCP-Werkzeuge sind in meshchōsei (Android) nicht freigegeben – nur lesender Zugriff."
        synchronized(recent) {
            val now = clock()
            while (recent.isNotEmpty() && now - recent.first() > 60_000L) recent.removeFirst()
            if (recent.size >= maxWritesPerMinute) return "Zu viele Schreibaktionen ($maxWritesPerMinute/min) – bitte kurz warten."
        }
        val ok = withTimeoutOrNull(confirmTimeoutMs) { confirm(req) } ?: return "Keine Bestätigung auf dem Smartphone (Zeitüberschreitung) – Aktion verworfen."
        if (!ok) return "Auf dem Smartphone abgelehnt."
        synchronized(recent) { recent.addLast(clock()) }
        return null
    }
}
