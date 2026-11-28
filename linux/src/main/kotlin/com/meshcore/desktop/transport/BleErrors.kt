package com.meshcore.desktop.transport

import org.freedesktop.dbus.exceptions.DBusExecutionException
import java.io.IOException

enum class BleFailureKind {
    /** Kopplung/Authentifizierung gescheitert: falsche PIN, vom Gerät abgelehnt, abgebrochen, Zeitüberschreitung. */
    AUTH,
    /** Verbindung kam nicht zustande (außer Reichweite, Verbindungsversuch abgebrochen). */
    CONNECT
}

/**
 * Fehler beim BLE-Verbinden. [message] ist ein fester deutscher Text (Schlüssel für `tr`, wird in der Status-Karte
 * übersetzt angezeigt); der technische BlueZ-Fehler steht in [bluezError] (nur fürs Protokoll).
 */
class BleConnectException(val kind: BleFailureKind, val bluezError: String?, message: String) : IOException(message)

object BleErrors {
    const val MSG_AUTH = "BLE-Kopplung fehlgeschlagen (falsche PIN oder vom Gerät abgelehnt)."
    const val MSG_CANCELED = "BLE-Kopplung abgebrochen."
    const val MSG_CONNECT = "BLE-Verbindung fehlgeschlagen (Gerät nicht erreichbar oder Verbindung abgelehnt)."

    private val AUTH_ERRORS = setOf("AuthenticationFailed", "AuthenticationRejected", "AuthenticationCanceled", "AuthenticationTimeout")
    private val CONNECT_ERRORS = setOf("ConnectionAttemptFailed", "ConnectFailed", "NotReady", "NotConnected")
    /** Kein Fehler für unseren Zweck: schon gekoppelt/verbunden. */
    private val HARMLESS = setOf("AlreadyExists", "AlreadyConnected", "InProgress")
    private val NAME_RE = Regex("""org\.bluez\.Error\.(\w+)""")
    private val CLASS_RE = Regex("""^Bluez(\w+)Exception$""")

    /** BlueZ-Fehlername ohne Präfix (z. B. "AuthenticationFailed") aus Exception-Klasse, D-Bus-Typ oder Text. */
    fun errorName(t: Throwable?): String? {
        var e = t
        while (e != null) {
            CLASS_RE.find(e.javaClass.simpleName)?.let { return it.groupValues[1] }
            (e as? DBusExecutionException)?.type?.let { ty -> NAME_RE.find(ty)?.let { return it.groupValues[1] } }
            e.message?.let { m -> NAME_RE.find(m)?.let { return it.groupValues[1] } }
            e = e.cause
        }
        return null
    }

    /** D-Bus-Antwort nicht rechtzeitig (der Mensch tippt noch die PIN) – kein Abbruchgrund. */
    fun isNoReply(t: Throwable?): Boolean {
        var e = t
        while (e != null) {
            val s = ((e as? DBusExecutionException)?.type ?: "") + " " + (e.message ?: "")
            if (s.contains("NoReply") || s.contains("Timeout waiting", true) || s.contains("No reply", true)) return true
            e = e.cause
        }
        return false
    }

    fun isHarmless(t: Throwable?): Boolean = errorName(t) in HARMLESS

    fun classify(name: String?, message: String? = null): BleFailureKind? = when {
        name in AUTH_ERRORS -> BleFailureKind.AUTH
        name in CONNECT_ERRORS -> BleFailureKind.CONNECT
        // "Failed" mit Text: BlueZ meldet fehlende Verschlüsselung/Auth beim GATT-Zugriff so
        message != null && Regex("auth|encrypt|insufficient", RegexOption.IGNORE_CASE).containsMatchIn(message) -> BleFailureKind.AUTH
        name == "Failed" -> BleFailureKind.CONNECT
        else -> null
    }

    /** Wandelt einen BlueZ-Fehler in [BleConnectException] um (null = harmlos bzw. unbekannt). */
    fun toException(t: Throwable): BleConnectException? {
        if (t is BleConnectException) return t
        val name = errorName(t)
        val kind = classify(name, t.message) ?: return null
        val msg = when {
            kind == BleFailureKind.CONNECT -> MSG_CONNECT
            name == "AuthenticationCanceled" -> MSG_CANCELED
            else -> MSG_AUTH
        }
        return BleConnectException(kind, name ?: t.message, msg)
    }
}

/**
 * Ablauf von `Device1.Pair()` mit PIN-Dialog – ohne D-Bus-Typen, damit er testbar ist. Bricht **sofort** ab bei
 * Authentifizierungsfehlern (falsche PIN, abgelehnt, abgebrochen, Timeout) statt bis zum Gesamt-Timeout zu warten.
 * Antwortet BlueZ nicht rechtzeitig (D-Bus-NoReply, weil noch getippt wird), wird auf `Paired` gewartet; ist der
 * Dialog beantwortet und nach [graceAfterAnswerMs] trotzdem nicht gekoppelt, gilt die PIN als falsch.
 */
class PairFlow(
    private val pairCall: () -> Unit,
    private val isPaired: () -> Boolean,
    private val outcome: () -> PairingAnswer?,
    private val promptOpen: () -> Boolean,
    private val sleep: (Long) -> Unit = Thread::sleep,
    private val clock: () -> Long = System::currentTimeMillis,
    private val timeoutMs: Long = 95_000L,
    private val graceAfterAnswerMs: Long = 8_000L
) {
    fun run() {
        var returnedOk = false
        try {
            pairCall()
            returnedOk = true
        } catch (e: Throwable) {
            when {
                BleErrors.isHarmless(e) -> Unit
                BleErrors.isNoReply(e) -> Unit                      // weiter warten, Dialog läuft noch
                else -> throw BleErrors.toException(e) ?: BleConnectException(BleFailureKind.AUTH, BleErrors.errorName(e) ?: e.message, BleErrors.MSG_AUTH)
            }
        }
        val t0 = clock()
        var answeredAt = 0L
        while (!isPaired()) {
            val o = outcome()
            if (o is PairingAnswer.Cancelled) throw BleConnectException(BleFailureKind.AUTH, "AuthenticationCanceled: ${o.reason}", BleErrors.MSG_CANCELED)
            if (o != null && !promptOpen()) {
                if (answeredAt == 0L) answeredAt = clock()
                if (clock() - answeredAt > graceAfterAnswerMs) throw BleConnectException(BleFailureKind.AUTH, "not paired after PIN", BleErrors.MSG_AUTH)
            }
            // Pair() kam ohne Fehler zurück, BlueZ fragte nichts ab, aber nicht gekoppelt → nicht 95 s warten
            if (returnedOk && o == null && !promptOpen() && clock() - t0 > 5_000L) throw BleConnectException(BleFailureKind.AUTH, "not paired", BleErrors.MSG_AUTH)
            if (clock() - t0 > timeoutMs) throw BleConnectException(BleFailureKind.AUTH, "AuthenticationTimeout", BleErrors.MSG_AUTH)
            sleep(200)
        }
    }
}
