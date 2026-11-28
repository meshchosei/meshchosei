package com.meshcore.desktop

import com.meshcore.desktop.session.DeviceRole
import com.meshcore.desktop.session.DeviceSession
import com.meshcore.desktop.session.MeshBackend
import com.meshcore.desktop.session.SessionState
import com.meshcore.desktop.ui.Screen
import com.meshcore.repeater.service.MeshCoreBackup
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Auslöser, die aus einem Zustandswechsel der Sitzung folgen. */
enum class AutoEvent { COMPANION_CONNECTED, DIRECT_REPEATER_DETECTED, REMOTE_LOGIN_SUCCESS, DISCONNECTED }

/** Ein Schritt des automatischen Einlesens. */
sealed class ReadStep(val label: String) {
    /** Hardware-/Diagnose-Befehl (ver, board, power, …), Ergebnis landet in [AutoReadState.diagnostics]. */
    class Diagnostic(val command: String) : ReadStep(command)
    /** Konfigurationswert per `get <key>` (füllt SessionState.repeaterConfig). */
    class Config(val key: String) : ReadStep("get $key")
}

data class AutoReadState(
    val running: Boolean = false,
    val currentLabel: String = "",
    val done: Int = 0,
    val total: Int = 0,
    val failed: Int = 0,
    val diagnostics: Map<String, String> = emptyMap(),
    val cancelled: Boolean = false,
    val finishedAtMs: Long = 0L
) {
    val progress: Float get() = if (total == 0) 0f else done.toFloat() / total
    /** Grüner Balken nur, solange Funkabfragen laufen – danach ist die Ansicht ruhig. */
    val showProgressBar: Boolean get() = running
    /** Kurzer Abschlusshinweis nur, wenn etwas zu melden ist (Abbruch, Werte ohne Antwort); sonst nichts. */
    val finishedNote: FinishedNote? get() = when {
        running -> null
        cancelled -> FinishedNote.CANCELLED
        finishedAtMs > 0 && failed > 0 -> FinishedNote.SOME_FAILED
        else -> null
    }
    enum class FinishedNote { CANCELLED, SOME_FAILED }
}

/** Reine Regeln (ohne Coroutines) – Unit-getestet. */
object AutoReadRules {
    fun events(prev: SessionState, next: SessionState): List<AutoEvent> = buildList {
        if (prev.connected && !next.connected) add(AutoEvent.DISCONNECTED)
        if (next.companionActive && !prev.companionActive) add(AutoEvent.COMPANION_CONNECTED)
        if (next.connected && next.role == DeviceRole.DIRECT_REPEATER && !(prev.connected && prev.role == DeviceRole.DIRECT_REPEATER)) add(AutoEvent.DIRECT_REPEATER_DETECTED)
        if (next.companionActive && next.loggedIn && !prev.loggedIn) add(AutoEvent.REMOTE_LOGIN_SUCCESS)
    }

    fun screenFor(e: AutoEvent): Screen? = when (e) {
        AutoEvent.COMPANION_CONNECTED -> Screen.COMPANION_INFO
        AutoEvent.DIRECT_REPEATER_DETECTED, AutoEvent.REMOTE_LOGIN_SUCCESS -> Screen.REPEATER_CONFIG
        AutoEvent.DISCONNECTED -> null
    }

    /**
     * Diagnose (Android `HARDWARE_QUERIES` + Uhrzeit). `stats-core/-radio/-packets` beantwortet die Firmware nur lokal
     * (MeshCore/ZephCore CommonCLI: `sender_timestamp == 0`) – deshalb nur über USB direkt.
     */
    val DIAGNOSTICS_COMMON = listOf("ver", "board", "power", "clock", "get bootloader.ver")
    val DIAGNOSTICS_USB_ONLY = listOf("stats-core", "stats-radio", "stats-packets")

    /**
     * Vollständige Repeater-Konfiguration – in USB- und Remote-Modus gleich: alle Backup-Variablen
     * (`MeshCoreBackup.VARS`, ohne Geheimnisse) plus die übrigen Werte des Android-Start-Scans
     * (`BASIC_SETUP_QUERIES`/`HARDWARE_QUERIES`: public.key, dutycycle, leds, gps). Nicht enthalten: Keys, die es in
     * MeshCore/ZephCore nicht gibt (z. B. `public.rx`) – sie kosten über LoRa nur je einen Timeout.
     */
    val CONFIG_KEYS: List<String> = (
        listOf("public.key") +
        MeshCoreBackup.VARS.map { it.key } +
        listOf("dutycycle", "leds", "gps")
    ).distinct().filter { it !in DeviceSession.SECRET_KEYS }

    fun plan(direct: Boolean): List<ReadStep> {
        val diag = DIAGNOSTICS_COMMON + (if (direct) DIAGNOSTICS_USB_ONLY else emptyList())
        return diag.map { ReadStep.Diagnostic(it) } + CONFIG_KEYS.map { ReadStep.Config(it) }
    }
}

/**
 * Automatischer Ablauf nach Verbinden/Login: wechselt den Screen und liest ein, ohne dass jemand „Alle einlesen“
 * drücken muss. Beobachtet die Sitzung – greift also auch, wenn die KI-Brücke verbindet oder einloggt.
 *  - Companion verbunden → Companion-Info (Gerätedaten + Akku anfordern; Kontakte lädt der Handshake ohnehin).
 *  - USB-Direkt-Repeater erkannt → Repeater/Konfiguration + vollständiges Einlesen mit Diagnose (inkl. stats-*).
 *  - Remote-Login erfolgreich → Repeater/Konfiguration + vollständiges Einlesen mit Diagnose (wie USB, ohne stats-*).
 * Abschaltbar ([enabled], Einstellungen). [cancel] bricht das Einlesen sofort ab.
 */
class AutoReadController(
    private val backend: MeshBackend,
    private val scope: CoroutineScope,
    private val enabled: () -> Boolean = { true }
) {
    private val _state = MutableStateFlow(AutoReadState())
    val state: StateFlow<AutoReadState> = _state

    /** Gewünschter Screen-Wechsel; die Oberfläche übernimmt ihn und quittiert mit [consumeNavigation]. */
    private val _navigation = MutableStateFlow<Screen?>(null)
    val navigation: StateFlow<Screen?> = _navigation
    fun consumeNavigation() { _navigation.value = null }

    private var readJob: Job? = null
    private var watchJob: Job? = null

    fun attach(): Job {
        watchJob?.cancel()
        return scope.launch {
            var prev = backend.state.value
            backend.state.collect { next ->
                for (e in AutoReadRules.events(prev, next)) onEvent(e, next)
                prev = next
            }
        }.also { watchJob = it }
    }

    internal fun onEvent(e: AutoEvent, s: SessionState) {
        if (e == AutoEvent.DISCONNECTED) { cancel(silent = true); _state.value = AutoReadState(); return }
        if (!enabled()) return
        AutoReadRules.screenFor(e)?.let { _navigation.value = it }
        when (e) {
            AutoEvent.COMPANION_CONNECTED -> scope.launch {
                delay(800)   // Handshake (SELF_INFO, Kontakte, DEVICE_INFO) zuerst durchlaufen lassen
                backend.refreshCompanionInfo()
            }
            AutoEvent.DIRECT_REPEATER_DETECTED -> startRepeaterRead(direct = true)
            AutoEvent.REMOTE_LOGIN_SUCCESS -> startRepeaterRead(direct = false)
            AutoEvent.DISCONNECTED -> Unit
        }
    }

    /** Einlesen starten (auch per Button „Alle einlesen“). Ein laufendes Einlesen wird ersetzt. */
    fun startRepeaterRead(direct: Boolean = backend.state.value.role == DeviceRole.DIRECT_REPEATER): Job {
        readJob?.cancel()
        val steps = AutoReadRules.plan(direct)
        _state.value = AutoReadState(running = true, total = steps.size, diagnostics = _state.value.diagnostics)
        return scope.launch {
            try {
                for ((i, step) in steps.withIndex()) {
                    if (!backend.state.value.repeaterActive) break
                    _state.update { it.copy(currentLabel = step.label, done = i) }
                    val ok = when (step) {
                        is ReadStep.Diagnostic -> backend.runCli(step.command).let { r ->
                            if (r.ok) _state.update { it.copy(diagnostics = it.diagnostics + (step.command to r.reply!!)) }
                            r.ok
                        }
                        is ReadStep.Config -> backend.readRepeaterConfig(listOf(step.key)).isNotEmpty()
                    }
                    if (!ok) _state.update { it.copy(failed = it.failed + 1) }
                }
                _state.update { it.copy(running = false, done = it.total, currentLabel = "", finishedAtMs = System.currentTimeMillis()) }
            } catch (e: CancellationException) {
                _state.update { it.copy(running = false, cancelled = true, currentLabel = "") }
                throw e
            }
        }.also { readJob = it }
    }

    fun cancel(silent: Boolean = false) {
        readJob?.cancel()
        readJob = null
        if (!silent) _state.update { it.copy(running = false, cancelled = true, currentLabel = "") }
    }
}
