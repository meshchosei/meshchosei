package com.meshcore.desktop.mcp

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicLong

/**
 * Schreibschutz der KI-Brücke: Keine KI darf versehentlich einen (Remote-)Repeater aussperren.
 *
 * Stufen ([WritePolicy], im Menü wählbar):
 *  - READ_ONLY: alle steuernden/schreibenden Tools werden abgelehnt.
 *  - CONFIRM (Standard): jede steuernde/schreibende Aktion braucht eine Bestätigung in der App.
 *  - ALLOW: normale Aktionen laufen ohne Rückfrage – KRITISCHE ([Risk.CRITICAL]) brauchen trotzdem immer eine
 *    Bestätigung.
 * Unabhängig von der Stufe:
 *  - [Risk.FORBIDDEN] wird nie ausgeführt (privater Schlüssel, Admin-Passwort, ungültige Variablennamen/Werte).
 *  - Höchstens [maxWritesPerMinute] Schreibaktionen pro Minute (Schutz vor Endlosschleifen einer KI).
 *  - Unbeantwortete Rückfragen gelten nach [confirmTimeoutMs] als abgelehnt.
 */
enum class WritePolicy { READ_ONLY, CONFIRM, ALLOW }

enum class Risk { NORMAL, CRITICAL, FORBIDDEN }

/** Eine von der KI angefragte Aktion, wie sie in der Bestätigung angezeigt wird. */
data class WriteRequest(
    val tool: String,
    val summary: String,
    val risk: Risk,
    val warning: String? = null,
    val remote: Boolean = false
)

sealed class GuardDecision {
    object Allowed : GuardDecision()
    data class Denied(val reason: String) : GuardDecision()
}

/** Fragt den Menschen (Dialog in der App). */
fun interface ConfirmationPrompt {
    suspend fun confirm(request: WriteRequest): Boolean
}

class WriteGuard(
    private val policy: () -> WritePolicy,
    private val prompt: ConfirmationPrompt,
    private val confirmTimeoutMs: Long = 90_000L,
    private val maxWritesPerMinute: Int = 20,
    private val clock: () -> Long = System::currentTimeMillis
) {
    private val recent = ArrayDeque<Long>()

    suspend fun authorize(req: WriteRequest): GuardDecision {
        if (req.risk == Risk.FORBIDDEN) return GuardDecision.Denied(req.warning ?: "Diese Aktion ist über die KI-Brücke grundsätzlich gesperrt.")
        val p = policy()
        if (p == WritePolicy.READ_ONLY) return GuardDecision.Denied("KI-Brücke steht auf „Nur lesen“ – steuernde Tools sind in meshchōsei gesperrt.")
        synchronized(recent) {
            val now = clock()
            while (recent.isNotEmpty() && now - recent.first() > 60_000L) recent.removeFirst()
            if (recent.size >= maxWritesPerMinute) return GuardDecision.Denied("Zu viele Schreibaktionen ($maxWritesPerMinute/min) – bitte kurz warten.")
        }
        val needsConfirm = p == WritePolicy.CONFIRM || req.risk == Risk.CRITICAL
        if (needsConfirm) {
            val ok = withTimeoutOrNull(confirmTimeoutMs) { prompt.confirm(req) } ?: return GuardDecision.Denied("Keine Bestätigung in meshchōsei (Zeitüberschreitung) – Aktion verworfen.")
            if (!ok) return GuardDecision.Denied("In meshchōsei abgelehnt.")
        }
        synchronized(recent) { recent.addLast(clock()) }
        return GuardDecision.Allowed
    }

    companion object {
        /** Gültiger Variablenname (wie MeshCoreBackup.KEY_RE). */
        private val KEY_RE = Regex("""^[a-z0-9][a-z0-9_.]*$""")
        /** Niemals über die KI-Brücke: Identität und Admin-Zugang. */
        val FORBIDDEN_KEYS = setOf("prv.key", "password", "admin.password")
        /**
         * Kritisch – kann einen Remote-Repeater unerreichbar machen oder das Netz stören: Funkparameter (Repeater wechselt
         * die Frequenz und ist danach über den Companion nicht mehr erreichbar), Sendeleistung, Weiterleitung,
         * Gastzugang, Pfad-Hash-Modus.
         */
        val CRITICAL_KEYS = setOf("radio", "freq", "bw", "sf", "cr", "tx", "repeat", "allow.read.only", "guest.password", "path.hash.mode", "rxduty", "af")
        const val MAX_VALUE_LEN = 120

        fun classifySetParam(key: String, value: String, remote: Boolean): WriteRequest {
            val k = key.trim().lowercase()
            val v = value.trim()
            val summary = "set $k $v"
            return when {
                !KEY_RE.matches(k) -> WriteRequest("set_repeater_param", summary, Risk.FORBIDDEN, "Ungültiger Variablenname „$key“.", remote)
                k in FORBIDDEN_KEYS -> WriteRequest("set_repeater_param", "set $k •••", Risk.FORBIDDEN, "„$k“ darf über die KI-Brücke nie geändert werden.", remote)
                k in com.meshcore.desktop.session.RepeaterValueRules.READ_ONLY -> WriteRequest("set_repeater_param", summary, Risk.FORBIDDEN, "„$k“ ist nur lesbar – dafür gibt es kein „set“.", remote)
                v.isEmpty() || v.length > MAX_VALUE_LEN || v.any { it == '\n' || it == '\r' || it.code < 0x20 } ->
                    WriteRequest("set_repeater_param", summary, Risk.FORBIDDEN, "Ungültiger Wert (leer, zu lang oder Steuerzeichen).", remote)
                k in CRITICAL_KEYS -> WriteRequest(
                    "set_repeater_param", summary, Risk.CRITICAL,
                    when {
                        k in setOf("radio", "freq", "bw", "sf", "cr") && remote -> "Achtung: Der Remote-Repeater wechselt die Funkparameter und ist danach über diesen Companion vermutlich NICHT mehr erreichbar."
                        k == "repeat" -> "Weiterleitung des Repeaters wird geändert."
                        else -> "Kritischer Parameter."
                    }, remote
                )
                else -> WriteRequest("set_repeater_param", summary, Risk.NORMAL, null, remote)
            }
        }
    }
}

/** Offene Rückfrage, die die Oberfläche anzeigt. */
data class PendingConfirmation(val id: Long, val request: WriteRequest, val createdAtMs: Long, internal val answer: CompletableDeferred<Boolean>)

/** Verbindet den [WriteGuard] mit dem Bestätigungsdialog der App. */
class ConfirmationBroker : ConfirmationPrompt {
    private val ids = AtomicLong(1)
    private val _pending = MutableStateFlow<List<PendingConfirmation>>(emptyList())
    val pending: StateFlow<List<PendingConfirmation>> = _pending

    override suspend fun confirm(request: WriteRequest): Boolean {
        val pc = PendingConfirmation(ids.getAndIncrement(), request, System.currentTimeMillis(), CompletableDeferred())
        _pending.update { it + pc }
        try {
            return pc.answer.await()
        } finally {
            _pending.update { l -> l.filterNot { it.id == pc.id } }
        }
    }

    fun answer(id: Long, approved: Boolean) {
        _pending.value.firstOrNull { it.id == id }?.answer?.complete(approved)
    }

    fun denyAll() { _pending.value.forEach { it.answer.complete(false) } }
}
