package com.meshcore.desktop.transport

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicLong

/*
 * BLE-Kopplung direkt in der App (ohne bluetoothctl).
 *
 * Ablauf: meshchōsei registriert beim ersten BLE-Zugriff einen eigenen BlueZ-Agenten (org.bluez.Agent1,
 * Fähigkeit "KeyboardOnly") als Standard-Agent. Verlangt ein Node beim Pair()/Connect() eine PIN, ruft BlueZ den
 * Agenten auf einem D-Bus-Thread auf; der Agent blockiert dort, bis der Mensch im Bauhaus-PIN-Dialog bestätigt
 * oder abbricht ([PairingBroker]), und gibt die PIN an BlueZ zurück. Danach läuft die Verbindung normal weiter.
 *
 * Aufgeteilt in testbare Logik ([PairingAgentLogic], [PairingBroker]) und den dünnen D-Bus-Adapter
 * ([BluezPairingAgent] in BluezAgentAdapter.kt).
 */

enum class PairingKind {
    /** 6-stelliger Passkey (MeshCore/ZephCore-Standard, BlueZ RequestPasskey). */
    PASSKEY,
    /** Legacy-PIN-Code (BlueZ RequestPinCode, 1–16 Zeichen). */
    PIN_CODE,
    /** Zahlenvergleich: angezeigten Code bestätigen (RequestConfirmation). */
    CONFIRM,
    /** Nur anzeigen: Code am Node eingeben (DisplayPasskey/DisplayPinCode) – blockiert nicht. */
    DISPLAY
}

data class PairingRequest(
    val id: Long,
    val kind: PairingKind,
    val deviceAddress: String,
    val deviceName: String,
    /** Bei CONFIRM/DISPLAY: der anzuzeigende Code (6-stellig mit führenden Nullen). */
    val code: String? = null,
    val createdAtMs: Long = System.currentTimeMillis()
)

sealed class PairingAnswer {
    data class Secret(val value: String) : PairingAnswer()
    object Confirmed : PairingAnswer()
    /** Abbruch durch den Menschen, durch BlueZ (Cancel) oder Zeitüberschreitung. */
    data class Cancelled(val reason: String) : PairingAnswer()
}

/** Verbindet den Agenten mit dem PIN-Dialog der Oberfläche. Ein Request zur Zeit (BlueZ koppelt sequentiell). */
class PairingBroker(private val timeoutMs: Long = 90_000L) {
    private val ids = AtomicLong(1)
    private val _current = MutableStateFlow<PairingRequest?>(null)
    val current: StateFlow<PairingRequest?> = _current
    @Volatile private var pending: Pair<Long, CompletableFuture<PairingAnswer>>? = null
    @Volatile var lastOutcome: PairingAnswer? = null
        private set

    /** Blockiert den aufrufenden (D-Bus-)Thread bis zur Antwort. */
    fun ask(kind: PairingKind, address: String, name: String, code: String? = null): PairingAnswer {
        val req = PairingRequest(ids.getAndIncrement(), kind, address, name, code)
        val f = CompletableFuture<PairingAnswer>()
        synchronized(this) {
            pending?.second?.complete(PairingAnswer.Cancelled("ersetzt durch neue Anfrage"))
            pending = req.id to f
            _current.value = req
        }
        val answer = try { f.get(timeoutMs, TimeUnit.MILLISECONDS) }
            catch (_: TimeoutException) { PairingAnswer.Cancelled("Zeitüberschreitung") }
            catch (_: InterruptedException) { PairingAnswer.Cancelled("unterbrochen") }
        synchronized(this) { if (pending?.first == req.id) { pending = null; _current.value = null } }
        lastOutcome = answer
        return answer
    }

    /** Reine Anzeige (DisplayPasskey): kein Warten, Dialog verschwindet mit [dismiss] oder nächstem Request. */
    fun show(address: String, name: String, code: String) {
        synchronized(this) {
            if (pending == null) _current.value = PairingRequest(ids.getAndIncrement(), PairingKind.DISPLAY, address, name, code)
        }
    }

    fun answer(id: Long, a: PairingAnswer) {
        val p = pending
        if (p != null && p.first == id) p.second.complete(a)
        else if (_current.value?.id == id) _current.value = null   // DISPLAY schließen
    }

    /** BlueZ hat abgebrochen (Agent1.Cancel) oder die App beendet sich. */
    fun cancel(reason: String) {
        pending?.second?.complete(PairingAnswer.Cancelled(reason))
        if (_current.value?.kind == PairingKind.DISPLAY) _current.value = null
    }

    /** Vor einem neuen Kopplungsversuch: altes Ergebnis vergessen. */
    fun resetOutcome() { lastOutcome = null }

    fun dismiss() { if (_current.value?.kind == PairingKind.DISPLAY) _current.value = null }
}

/** Fehler, die der D-Bus-Adapter in org.bluez.Error.Rejected / .Canceled übersetzt. */
class PairingRejected(msg: String) : Exception(msg)
class PairingCanceled(msg: String) : Exception(msg)

/**
 * Fachlogik des Agenten, ohne D-Bus-Typen. [nameOf] löst eine BlueZ-Gerätepfad-Adresse in einen Anzeigenamen auf.
 */
class PairingAgentLogic(private val broker: PairingBroker, private val nameOf: (String) -> String? = { null }) {

    fun requestPasskey(devicePath: String): Long {
        val (addr, name) = describe(devicePath)
        return when (val a = broker.ask(PairingKind.PASSKEY, addr, name)) {
            is PairingAnswer.Secret -> parsePasskey(a.value) ?: throw PairingRejected("Ungültige PIN (6 Ziffern erwartet)")
            is PairingAnswer.Cancelled -> throw PairingCanceled(a.reason)
            PairingAnswer.Confirmed -> throw PairingRejected("Keine PIN eingegeben")
        }
    }

    fun requestPinCode(devicePath: String): String {
        val (addr, name) = describe(devicePath)
        return when (val a = broker.ask(PairingKind.PIN_CODE, addr, name)) {
            is PairingAnswer.Secret -> a.value.trim().takeIf { isValidPinCode(it) } ?: throw PairingRejected("Ungültiger PIN-Code (1–16 Zeichen)")
            is PairingAnswer.Cancelled -> throw PairingCanceled(a.reason)
            PairingAnswer.Confirmed -> throw PairingRejected("Kein PIN-Code eingegeben")
        }
    }

    fun requestConfirmation(devicePath: String, passkey: Long) {
        val (addr, name) = describe(devicePath)
        when (val a = broker.ask(PairingKind.CONFIRM, addr, name, formatPasskey(passkey))) {
            PairingAnswer.Confirmed, is PairingAnswer.Secret -> Unit
            is PairingAnswer.Cancelled -> throw PairingRejected("Nicht bestätigt: ${a.reason}")
        }
    }

    fun displayPasskey(devicePath: String, passkey: Long) {
        val (addr, name) = describe(devicePath)
        broker.show(addr, name, formatPasskey(passkey))
    }

    fun cancel() = broker.cancel("von BlueZ abgebrochen")

    private fun describe(devicePath: String): Pair<String, String> {
        val addr = addressFromPath(devicePath)
        return addr to (nameOf(addr)?.takeIf { it.isNotBlank() } ?: addr)
    }

    companion object {
        /** `/org/bluez/hci0/dev_AA_BB_CC_DD_EE_FF` → `AA:BB:CC:DD:EE:FF`. */
        fun addressFromPath(path: String): String =
            path.substringAfterLast("/").removePrefix("dev_").replace('_', ':').uppercase()

        /** BLE-Passkey: genau 6 Ziffern, 000000–999999. */
        fun parsePasskey(s: String): Long? = s.trim().takeIf { Regex("^\\d{6}$").matches(it) }?.toLong()

        fun isValidPinCode(s: String): Boolean = s.length in 1..16 && s.all { it.code in 0x21..0x7E }

        fun formatPasskey(v: Long): String = "%06d".format(v.coerceIn(0, 999_999))
    }
}
