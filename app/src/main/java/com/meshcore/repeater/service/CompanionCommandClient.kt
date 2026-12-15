package com.meshcore.repeater.service

import com.meshcore.repeater.model.CompanionConfigChange
import com.meshcore.repeater.model.CompanionConfigRules
import com.meshcore.repeater.model.CompanionNodeInfo
import com.meshcore.repeater.model.CompanionWriteResult
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Schreibt Einstellungen des Companion-Nodes (Menü „Node-Konfiguration“ und MCP `set_companion_config`, Android v2.0).
 * Gleicher Ablauf wie Desktop v2.0 (`DeviceSession.setCompanionConfig`): je Feld ein Binärbefehl, danach auf
 * RESP_OK/RESP_ERR warten; zum Schluss SELF_INFO neu lesen. Ohne Android-Abhängigkeiten (JVM-Unit-Tests).
 *
 * Das ViewModel leitet eingehende Antworten weiter ([onOk], [onError], [onDisabled], [onPrivateKey], [onSelfInfo]).
 * Befehle laufen nacheinander (Mutex) – so ordnet sich jede OK/ERR-Antwort dem laufenden Befehl zu.
 */
class CompanionCommandClient(
    private val send: (ByteArray) -> Unit,
    private val info: () -> CompanionNodeInfo?,
    private val log: (String) -> Unit = {},
    private val timeoutMs: Long = 4000L,
    private val pathHashConfirmMs: Long = 4000L,
) {
    /** Ergebnis eines Schlüssel-Exports. [Key.bytes] nur kurz anzeigen, nie speichern oder protokollieren. */
    sealed class KeyExport {
        class Key(val bytes: ByteArray) : KeyExport()
        object Disabled : KeyExport()
        data class Error(val code: Int) : KeyExport()
        object Timeout : KeyExport()
    }

    private val mutex = Mutex()
    @Volatile private var ack: CompletableDeferred<Int?>? = null
    @Volatile private var keyReply: CompletableDeferred<KeyExport>? = null
    @Volatile private var selfInfoReply: CompletableDeferred<Unit>? = null

    @Volatile private var awaitingSent = false

    /** RESP_CODE_SENT: true = gehört zu einer laufenden Direktnachricht (nicht zum Login). */
    fun onSent(): Boolean {
        if (!awaitingSent) return false
        awaitingSent = false
        ack?.complete(null)
        return true
    }

    /** Läuft gerade ein Befehl dieses Clients? (Dann gehört ein RESP_OK/RESP_ERR zu ihm.) */
    val busy: Boolean get() = ack != null || keyReply != null

    fun onOk() { ack?.complete(null) }
    fun onError(code: Int) { ack?.complete(code); keyReply?.complete(KeyExport.Error(code)) }
    fun onDisabled() { keyReply?.complete(KeyExport.Disabled); ack?.complete(CODE_DISABLED) }
    fun onSelfInfo() { selfInfoReply?.complete(Unit) }

    /** RESP_PRIVATE_KEY: nur an einen wartenden Export übergeben. false = nicht angefordert (verwerfen). */
    fun onPrivateKey(frame: ByteArray): Boolean {
        val r = keyReply ?: return false
        r.complete(KeyExport.Key(CompanionProtocol.parsePrivateKey(frame) ?: ByteArray(0)))
        return true
    }

    /** Befehl senden und auf OK (→ null) bzw. ERR (→ Fehlertext) warten; Zeitüberschreitung = „keine Antwort“. */
    suspend fun command(frame: ByteArray, label: String, waitMs: Long = timeoutMs, expectSent: Boolean = false): String? = mutex.withLock {
        val d = CompletableDeferred<Int?>()
        ack = d
        awaitingSent = expectSent
        log("> [Companion] $label")
        try {
            send(frame)
            val r = withTimeoutOrNull(waitMs) { d.await() }
            when {
                r == null && !d.isCompleted -> "keine Antwort vom Companion"
                r == null -> null
                r == CODE_DISABLED -> "in dieser Firmware deaktiviert"
                else -> "Fehler ${CompanionProtocol.errorName(r)} (Code $r)"
            }.also { log("[Companion] $label: ${it ?: "OK"}") }
        } finally { ack = null; awaitingSent = false }
    }

    /** SELF_INFO neu anfordern (APP_START) und kurz darauf warten. */
    suspend fun refreshSelfInfo(waitMs: Long = 3000L) {
        val r = CompletableDeferred<Unit>()
        selfInfoReply = r
        send(RepeaterProtocol.buildAppStartFrame())
        withTimeoutOrNull(waitMs) { r.await() }
        selfInfoReply = null
    }

    /**
     * Pfad-Hash-Modus setzen (`[0x3D][0x00][Modus]`) und über DEVICE_INFO bestätigen – manche Firmwares antworten auf
     * den Befehl nicht mit OK, melden den neuen Modus aber in DEVICE_INFO.
     */
    suspend fun setPathHashMode(mode: Int): Boolean = mutex.withLock {
        log("> [Companion] Pfad-Hash-Modus → $mode")
        send(CompanionProtocol.buildSetPathHashModeFrame(mode))
        delay(300)
        send(RepeaterProtocol.buildDeviceQueryFrame())
        (withTimeoutOrNull(pathHashConfirmMs) { while (info()?.pathHashMode != mode) delay(50); true } ?: false)
            .also { ok -> log(if (ok) "[Companion] Pfad-Hash-Modus ist jetzt $mode" else "[Companion] Pfad-Hash-Modus nicht bestätigt (Firmware ohne Unterstützung?)") }
    }

    /** Alle angegebenen Felder schreiben (Reihenfolge und Formate wie Desktop). */
    suspend fun apply(change: CompanionConfigChange): CompanionWriteResult {
        val info = info()
        val problems = CompanionConfigRules.validate(change, info)
        if (problems.isNotEmpty()) return CompanionWriteResult(problems.map { "Eingabe" to it })
        if (change.isEmpty) return CompanionWriteResult("Keine Änderung angegeben")
        val out = mutableListOf<Pair<String, String?>>()
        change.name?.let { out += "Name" to command(CompanionProtocol.buildSetAdvertNameFrame(it), "Name → „${it.trim()}“") }
        change.radio?.let { r -> out += "Funkprofil" to command(CompanionProtocol.buildSetRadioParamsFrame(r.freqMhz, r.bwKhz, r.sf, r.cr), "Funkprofil → ${r.label}") }
        change.txPowerDbm?.let { p -> out += "Sendeleistung" to command(CompanionProtocol.buildSetTxPowerFrame(p, info?.maxTxPowerDbm), "Sendeleistung → $p dBm") }
        if (change.lat != null && change.lon != null)
            out += "Position" to command(CompanionProtocol.buildSetAdvertLatLonFrame(change.lat, change.lon), "Position → %.6f, %.6f".format(java.util.Locale.US, change.lat, change.lon))
        if (change.manualAddContacts != null || change.telemetryChanged) {
            // CMD_SET_OTHER_PARAMS setzt alle Felder – nicht geänderte aus SELF_INFO übernehmen
            val (b0, l0, e0) = CompanionProtocol.telemetryModesOf(info?.telemetryModes ?: 0)
            val tel = CompanionProtocol.telemetryByte(change.telemetryBase ?: b0, change.telemetryLoc ?: l0, change.telemetryEnv ?: e0)
            val manual = change.manualAddContacts ?: (info?.manualAddContacts == true)
            out += (if (change.telemetryChanged) "Telemetrie" else "Kontakt-Verhalten") to command(
                CompanionProtocol.buildSetOtherParamsFrame(manual, tel, info?.advertLocPolicy ?: 0, info?.multiAcks ?: 0),
                listOfNotNull(change.manualAddContacts?.let { if (it) "Kontakte nur manuell hinzufügen" else "Kontakte automatisch hinzufügen" },
                    if (change.telemetryChanged) "Telemetrie teilen → Akku ${tel and 3}, Standort ${(tel shr 2) and 3}, Sensoren ${(tel shr 4) and 3}" else null).joinToString(" · "))
        }
        change.autoaddConfig?.let { cfg ->
            out += "Auto-Add" to command(CompanionProtocol.buildSetAutoaddConfigFrame(cfg, info?.autoaddMaxHops ?: 0), "Auto-Add-Typen → 0x%02X".format(cfg))
            if (out.last().second == null) send(CompanionProtocol.buildGetAutoaddConfigFrame())
        }
        // PIN nie ins Protokoll schreiben
        change.devicePin?.let { pin -> out += "BLE-PIN" to command(CompanionProtocol.buildSetDevicePinFrame(pin), "BLE-PIN ändern") }
        change.pathHashMode?.let { m -> out += "Pfad-Hash-Modus" to (if (setPathHashMode(m)) null else "nicht bestätigt (Firmware ohne Unterstützung?)") }
        refreshSelfInfo()
        return CompanionWriteResult(out)
    }

    /** `CMD_EXPORT_PRIVATE_KEY` – die Antwort wird nie protokolliert. MeshCore baut den Export oft ohne (→ Disabled). */
    suspend fun exportPrivateKey(): KeyExport = mutex.withLock {
        val r = CompletableDeferred<KeyExport>()
        keyReply = r
        log("> [Companion] Privaten Schlüssel exportieren (Antwort wird nicht protokolliert)")
        try {
            send(CompanionProtocol.buildExportPrivateKeyFrame())
            (withTimeoutOrNull(timeoutMs) { r.await() } ?: KeyExport.Timeout).also { res ->
                log("[Companion] Schlüssel-Export: " + when (res) {
                    is KeyExport.Key -> if (res.bytes.size == CompanionProtocol.PRV_KEY_SIZE) "erhalten" else "unvollständig"
                    KeyExport.Disabled -> "in dieser Firmware deaktiviert"
                    is KeyExport.Error -> "Fehler ${CompanionProtocol.errorName(res.code)}"
                    KeyExport.Timeout -> "keine Antwort"
                })
            }
        } finally { keyReply = null }
    }

    /** `CMD_IMPORT_PRIVATE_KEY` – ändert die Identität (Public Key). Danach SELF_INFO neu lesen. */
    suspend fun importPrivateKey(key: ByteArray): CompanionWriteResult {
        if (key.size != CompanionProtocol.PRV_KEY_SIZE) return CompanionWriteResult(listOf("Eingabe" to "Privater Schlüssel muss 64 Byte (128 Hex-Zeichen) lang sein"))
        val err = command(CompanionProtocol.buildImportPrivateKeyFrame(key), "Privaten Schlüssel importieren (Schlüssel nicht protokolliert)", 8000L)
        if (err == null) refreshSelfInfo()
        return CompanionWriteResult(listOf("Privater Schlüssel" to err))
    }

    suspend fun sendAdvert(flood: Boolean): CompanionWriteResult =
        CompanionWriteResult(listOf("Advert" to command(CompanionProtocol.buildSendSelfAdvertFrame(flood), if (flood) "Advert senden (Flood)" else "Advert senden (Zero-Hop)")))

    companion object {
        /** Interner Code für RESP_DISABLED (0x0F) – kein echter RESP_ERR-Code. */
        const val CODE_DISABLED = -15
    }
}
