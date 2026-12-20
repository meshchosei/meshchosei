package com.meshcore.desktop.session

import com.meshcore.desktop.settings.DesktopSettings
import com.meshcore.desktop.transport.BleTransport
import com.meshcore.desktop.transport.PortInfo
import com.meshcore.desktop.transport.SerialTransport
import com.meshcore.desktop.transport.Transport
import com.meshcore.desktop.transport.TransportKind
import com.meshcore.desktop.transport.TransportListener
import com.meshcore.repeater.model.CompanionConfigChange
import com.meshcore.repeater.model.CompanionConfigRules
import com.meshcore.repeater.model.CompanionMessageRules
import com.meshcore.repeater.model.CompanionSendRules
import com.meshcore.repeater.model.CompanionNodeInfo
import com.meshcore.repeater.model.CompanionWriteResult
import com.meshcore.repeater.model.LiveRepeater
import com.meshcore.repeater.model.LiveScanRules
import com.meshcore.repeater.model.LiveScanState
import com.meshcore.repeater.model.MeshContact
import com.meshcore.repeater.model.FilterDialect
import com.meshcore.repeater.model.FilterDialects
import com.meshcore.repeater.service.CliReplyTag
import com.meshcore.repeater.service.CompanionProtocol
import com.meshcore.repeater.service.MeshCoreBackup
import com.meshcore.repeater.service.QuerySpec
import com.meshcore.repeater.service.RepeaterProtocol
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.nio.charset.StandardCharsets

/**
 * Geräte-Sitzung der Desktop-App: eine physische Verbindung (USB oder BLE) samt Protokoll-Logik.
 * Nutzt unverändert die gemeinsamen Bausteine der Android-App (RepeaterProtocol, CompanionProtocol, CliReplyTag,
 * QuerySpec, MeshCoreBackup). Regeln wie in STYLE_GUIDE §3:
 *  - Erkennung nach dem Verbinden: zuerst Klartext "ver" (direkter Repeater antwortet), sonst binäres APP_START.
 *  - Streng sequentiell: immer nur EIN CLI-Befehl unterwegs ([queryMutex]); Remote-Befehle tragen ein Tag "xy|",
 *    verspätete Antworten fremder Tags werden verworfen.
 *  - Login gilt erst mit PUSH_LOGIN_SUCCESS (RESP_CODE_SENT heißt nur „unterwegs“).
 */
class DeviceSession(
    private val settings: DesktopSettings,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
    /** Mindest-Wartezeit auf eine Login-Antwort (Tests verkürzen sie). */
    private val loginMinTimeoutMs: Long = LOGIN_DEFAULT_MS,
    /** Wartezeit je Handshake-Versuch (Tests verkürzen sie). */
    private val handshakeWaitMs: Long = HANDSHAKE_WAIT_MS,
    /** Erzeugt den physischen Transport (austauschbar für Tests). */
    private val transportFactory: (TransportKind, String, Int, String?) -> Transport = { kind, id, baud, name ->
        when (kind) {
            TransportKind.USB_SERIAL -> SerialTransport(id, baud)
            TransportKind.BLE -> com.meshcore.desktop.transport.Ble.backend.createTransport(id, name ?: id)
        }
    }
) : MeshBackend {

    private val _state = MutableStateFlow(SessionState())
    override val state: StateFlow<SessionState> = _state

    private val lock = Any()
    private var transport: Transport? = null
    private val queryMutex = Mutex()
    private val logBuffer = ArrayDeque<LogEntry>()

    // laufende Abfrage
    private var pending: PendingQuery? = null
    private var tagSeq = 0
    private var directReplySeen = false
    private var lastCompanionCmd: Byte? = null
    private var deviceQuerySent = false
    private var contactsDone: CompletableDeferred<Unit>? = null
    private var loginResult: CompletableDeferred<Boolean>? = null
    private var loginTimeoutMs = 0L
    private var syncInFlightSinceMs = 0L
    private var backlogRequested = false
    private var drainingBacklog = false

    private class PendingQuery(
        val command: String,
        val validator: (String) -> Boolean,
        val multiLine: Boolean,
        val tag: String?,
        val result: CompletableDeferred<CliResult> = CompletableDeferred(),
        val lines: MutableList<String> = mutableListOf(),
        @Volatile var lastLineMs: Long = 0L
    )

    // ------------------------------------------------------------------ Ports & Verbindung

    override fun listPorts(includeBle: Boolean, bleScanMs: Int): List<PortInfo> {
        val usb = try { SerialTransport.listPorts() } catch (e: Throwable) { log(LogEntry.Direction.SYSTEM, "USB-Ports nicht lesbar: ${e.message}"); emptyList() }
        if (!includeBle) return usb
        val ble = try { com.meshcore.desktop.transport.Ble.backend.scan(bleScanMs) } catch (e: Throwable) { log(LogEntry.Direction.SYSTEM, "BLE-Scan fehlgeschlagen: ${e.message ?: e.javaClass.simpleName}"); emptyList() }
        return usb + ble
    }

    override suspend fun connect(kind: TransportKind, id: String, baudRate: Int, displayName: String?): SessionState {
        disconnect()
        val t: Transport = transportFactory(kind, id, baudRate, displayName)
        _state.value = SessionState(connecting = true, transport = kind, portLabel = t.label)
        log(LogEntry.Direction.SYSTEM, "Verbinde ${t.label} …")
        try {
            withContext(Dispatchers.IO) { t.open(listener) }
        } catch (e: Throwable) {
            // Versuch beendet: Status sofort zurück auf „getrennt“ (Verbinden-Button wieder frei), klare Meldung
            runCatching { t.close() }
            val msg = e.message ?: e.javaClass.simpleName
            val detail = (e as? com.meshcore.desktop.transport.BleConnectException)?.bluezError?.let { " [BlueZ: $it]" } ?: ""
            log(LogEntry.Direction.SYSTEM, "Verbindung fehlgeschlagen: $msg$detail")
            _state.value = SessionState(lastError = msg)
            return _state.value
        }
        synchronized(lock) { transport = t; directReplySeen = false; deviceQuerySent = false; channelsRequested = false; backlogRequested = false; drainingBacklog = false }
        _state.update { it.copy(connecting = true, connected = true) }
        log(LogEntry.Direction.SYSTEM, "Verbunden: ${t.label}")
        t.info.takeIf { it.isNotEmpty() }?.let { log(LogEntry.Direction.SYSTEM, it) }
        detectRole(kind)
        _state.update { it.copy(connecting = false) }
        return _state.value
    }

    /** Wie Android (v1.25): erst Klartext-"ver", dann APP_START; BLE ist immer Companion. */
    private suspend fun detectRole(kind: TransportKind) {
        if (kind == TransportKind.BLE) { startCompanion(); return }
        for (waitMs in listOf(200L, 1200L, 1800L)) {
            delay(waitMs)
            if (!_state.value.connected || _state.value.role == DeviceRole.COMPANION) break
            val r = queryMutex.withLock { query("ver", timeoutMs = 1500L, direct = true) }
            // Ein Companion (ZephCore-Text-Banner) beantwortet "ver" im Text-Modus ebenfalls – kein Direkt-Repeater
            if (_state.value.role == DeviceRole.COMPANION) break
            if (r.ok || directReplySeen) {
                _state.update { it.copy(role = DeviceRole.DIRECT_REPEATER, firmware = r.reply ?: it.firmware, loginStatus = "USB direkt", connecting = false) }
                log(LogEntry.Direction.SYSTEM, "Direkt per USB verbundener Repeater erkannt")
                readBoard()
                detectFilterDialect(r.reply.takeIf { r.ok })
                return
            }
            if (_state.value.role == DeviceRole.COMPANION) break
            sendFrame(RepeaterProtocol.buildAppStartFrame())
            delay(600L)
            if (_state.value.role == DeviceRole.COMPANION) break
        }
        if (_state.value.role == DeviceRole.UNKNOWN && _state.value.connected) {
            log(LogEntry.Direction.SYSTEM, "Keine Antwort vom Gerät (nur Debug-USB oder kein MeshCore-Node?)")
            _state.update { it.copy(lastError = "USB-Timeout: keine Antwort vom Gerät") }
        }
    }

    private suspend fun readBoard() {
        val b = runCli("board", 3000L)
        if (b.ok) _state.update { it.copy(board = b.reply!!) }
    }

    /** Wie Android: ab 1.19.1 (oder bei unbekannter Version) per `dmc ver` klären, ob der DMC-Filter `dmc` heißt. */
    private suspend fun detectFilterDialect(ver: String?) {
        if (!FilterDialects.shouldProbe(ver)) return
        val target = _state.value.target
        val r = runCli(FilterDialects.CMD_PROBE)
        val dialect = FilterDialects.detect(ver, r.reply, timedOut = r.reply == null)
        // Inzwischen getrennt oder anderer Repeater gewählt: Ergebnis verwerfen
        _state.update { if (it.repeaterActive && it.target == target) it.copy(filterDialect = dialect) else it }
    }

    private fun startCompanion() {
        if (_state.value.role == DeviceRole.DIRECT_REPEATER) return
        _state.update { it.copy(role = DeviceRole.COMPANION, loginStatus = "Companion verbunden", connecting = false) }
        startHandshake(resetFirst = false)
    }

    // ------------------------------------------------------------------ Companion-Handshake (tolerant)

    @Volatile private var framesSinceHandshake = 0
    @Volatile private var selfInfoSeen = false
    private var handshakeJob: kotlinx.coroutines.Job? = null

    /**
     * Companion-Handshake mit Wiederholung: `CMD_DEVICE_QUERY` (so öffnet auch der offizielle Client eine Sitzung),
     * dann `CMD_APP_START`; bis zu [HANDSHAKE_ATTEMPTS] Versuche à [HANDSHAKE_WAIT_MS]. Jedes Binärpaket gilt als
     * Lebenszeichen – fehlt nur SELF_INFO (verzögert, anderes Format), wird trotzdem abgeschlossen und die Kontaktliste
     * angefordert. [resetFirst]: vorher DTR-Reset (ZephCore-Text-Sitzung verlassen).
     */
    private fun startHandshake(resetFirst: Boolean) {
        handshakeJob?.cancel()
        handshakeJob = scope.launch {
            if (resetFirst) {
                log(LogEntry.Direction.SYSTEM, "ZephCore-Companion im Text-Modus – DTR-Reset, Wechsel in den Binär-Modus")
                kotlinx.coroutines.withContext(Dispatchers.IO) { runCatching { transport?.resetSession() } }
            }
            framesSinceHandshake = 0; selfInfoSeen = false
            for (attempt in 1..HANDSHAKE_ATTEMPTS) {
                if (!_state.value.connected) return@launch
                if (attempt > 1) {
                    log(LogEntry.Direction.SYSTEM, "Companion-Handshake: Versuch $attempt/$HANDSHAKE_ATTEMPTS")
                    transport?.fallbackWrites()?.let { log(LogEntry.Direction.SYSTEM, it) }
                }
                sendFrame(RepeaterProtocol.buildDeviceQueryFrame())
                delay(150)
                sendFrame(RepeaterProtocol.buildAppStartFrame())
                val until = System.currentTimeMillis() + handshakeWaitMs
                while (!selfInfoSeen && System.currentTimeMillis() < until) delay(50)
                if (selfInfoSeen) break
            }
            finishHandshake()
        }
    }

    private fun finishHandshake() {
        val fw = _state.value.companionFirmware
        when {
            selfInfoSeen || framesSinceHandshake > 0 -> {
                if (!selfInfoSeen) log(LogEntry.Direction.SYSTEM, "Companion antwortet ohne SELF_INFO ($framesSinceHandshake Pakete) – Handshake trotzdem abgeschlossen")
                _state.update { it.copy(loginStatus = if (fw != null) "Verbunden ($fw)" else "Companion verbunden", lastError = null) }
                if (_state.value.contacts.isEmpty() && !_state.value.contactsLoading) requestContacts()
                scope.launch { delay(500); syncCompanionClock() }
            }
            else -> {
                log(LogEntry.Direction.SYSTEM, "Companion antwortet nicht im Binär-Modus")
                transport?.info?.takeIf { it.isNotEmpty() }?.let { log(LogEntry.Direction.SYSTEM, it) }
                val msg = if (_state.value.transport == TransportKind.BLE) MSG_BLE_NO_REPLY else MSG_USB_NO_REPLY
                _state.update { it.copy(loginStatus = "Companion antwortet nicht", lastError = msg) }
            }
        }
    }

    override fun disconnect() {
        val t = synchronized(lock) { transport.also { transport = null } } ?: return
        try { t.close() } catch (_: Exception) {}
        pending?.result?.complete(CliResult(pending!!.command, null, "Verbindung getrennt"))
        loginResult?.complete(false)
        log(LogEntry.Direction.SYSTEM, "Getrennt")
        channelsRequested = false
        _state.value = SessionState()
        _liveScan.value = LiveScanState()
    }

    private val listener = object : TransportListener {
        override fun onFrame(payload: ByteArray) = synchronized(lock) { handleFrame(payload) }
        override fun onLine(line: String) = synchronized(lock) { handleLine(line) }
        override fun onLinkLost(reason: String) {
            synchronized(lock) { transport = null }
            pending?.result?.complete(CliResult(pending!!.command, null, reason))
            loginResult?.complete(false)
            log(LogEntry.Direction.SYSTEM, "Verbindung verloren: $reason")
            _state.value = SessionState(lastError = reason)
            _liveScan.value = LiveScanState()
        }
    }

    private fun sendFrame(frame: ByteArray) {
        if (frame.isNotEmpty()) lastCompanionCmd = frame[0]
        transport?.sendFrame(frame)
    }

    // ------------------------------------------------------------------ Eingehende Daten

    private fun handleFrame(data: ByteArray) {
        if (data.isEmpty()) return
        if (_state.value.role == DeviceRole.DIRECT_REPEATER) return   // Störbytes eines direkten Repeaters
        framesSinceHandshake++
        if (_state.value.role == DeviceRole.UNKNOWN) {
            _state.update { it.copy(role = DeviceRole.COMPANION, loginStatus = "Companion verbunden", connecting = false) }
            log(LogEntry.Direction.SYSTEM, "Companion-Node erkannt")
        }
        when (data[0]) {
            RepeaterProtocol.PACKET_SELF_INFO -> {
                selfInfoSeen = true
                val ci = CompanionProtocol.parseSelfInfo(data, _state.value.companion ?: CompanionNodeInfo())
                if (ci == null) log(LogEntry.Direction.IN, "[Companion] SELF_INFO in unerwartetem Format: ${rawHex(data)}")
                _state.update { it.copy(companion = ci ?: it.companion, companionPosition = CompanionProtocol.parseSelfInfoPosition(data) ?: it.companionPosition) }
                log(LogEntry.Direction.IN, "[Companion] SELF_INFO ${ci?.name ?: ""}")
                selfInfoReply?.complete(Unit)
                // Nach einer Einstellungsänderung nur SELF_INFO neu lesen – nicht erneut alle Kontakte laden
                if (selfInfoRefreshOnly) selfInfoRefreshOnly = false else requestContacts()
            }
            RepeaterProtocol.PACKET_DEVICE_INFO -> {
                val ci = CompanionProtocol.parseDeviceInfo(data, _state.value.companion ?: CompanionNodeInfo())
                if (ci == null) log(LogEntry.Direction.IN, "[Companion] DEVICE_INFO in unerwartetem Format: ${rawHex(data)}")
                val family = ci?.let { firmwareFamily(it.firmwareVersion, it.model, it.buildDate) } ?: _state.value.companionFirmware
                _state.update { it.copy(companion = ci ?: it.companion, companionFirmware = family,
                    loginStatus = if (family != null && it.loginStatus == "Companion verbunden") "Verbunden ($family)" else it.loginStatus) }
                log(LogEntry.Direction.IN, "[Companion] DEVICE_INFO ${ci?.model ?: ""} ${ci?.firmwareVersion ?: ""}".trimEnd())
                sendFrame(byteArrayOf(CMD_GET_BATT_AND_STORAGE))
                if (!channelsRequested) {
                    channelsRequested = true
                    scope.launch { delay(250); sendFrame(CompanionProtocol.buildGetAutoaddConfigFrame()) }
                    requestChannelNames(ci?.maxChannels)
                }
            }
            CompanionProtocol.RESP_CURR_TIME -> CompanionProtocol.parseCurrTime(data)?.let { secs -> clockReply?.complete(secs) }
            RESP_BATT_AND_STORAGE -> parseBatteryMv(data)?.let { mv ->
                _state.update { it.copy(companionBatteryMv = mv) }
                log(LogEntry.Direction.IN, "[Companion] Akku $mv mV")
            }
            RepeaterProtocol.PACKET_CONTACT_START -> _state.update { it.copy(contacts = emptyList(), contactsLoading = true) }
            RepeaterProtocol.PACKET_CONTACT -> RepeaterProtocol.parseContactFrame(data)?.let { c ->
                _state.update { s -> s.copy(contacts = (s.contacts.filterNot { it.pubKeyHex == c.pubKeyHex } + c).sortedWith(contactOrder)) }
            }
            RepeaterProtocol.PACKET_CONTACT_END -> {
                _state.update { it.copy(contactsLoading = false) }
                log(LogEntry.Direction.IN, "[Companion] ${_state.value.contacts.size} Kontakte")
                contactsDone?.complete(Unit)
                if (!deviceQuerySent) { deviceQuerySent = true; sendFrame(RepeaterProtocol.buildDeviceQueryFrame()) }
                // Einmal je Verbindung: Nachrichten abholen, die schon vor dem Verbinden im Companion lagen
                if (!backlogRequested) { backlogRequested = true; drainingBacklog = true; requestNextMessage(false) }
            }
            RepeaterProtocol.PACKET_SENT -> if (awaitingSent) {
                awaitingSent = false
                companionAck?.complete(null)
            } else if (_state.value.loggingIn && data.size >= 10) {
                val est = RepeaterProtocol.getLe32(data, 6)
                loginTimeoutMs = (est + 4000L).coerceIn(loginMinTimeoutMs, maxOf(loginMinTimeoutMs, LOGIN_MAX_MS))
                log(LogEntry.Direction.IN, "[Login] vom Companion gesendet (${if (data[1].toInt() != 0) "Flood" else "Direct"}), geschätzt $est ms – warte bis ${loginTimeoutMs / 1000} s auf Antwort")
                _state.update { it.copy(loginStatus = "Login unterwegs…") }
            }
            RepeaterProtocol.PUSH_LOGIN_SUCCESS, RepeaterProtocol.PUSH_LOGIN_FAIL -> {
                val forTarget = isForTarget(data)
                log(LogEntry.Direction.IN, CompanionPushDecoder.describe(data, ::contactNameFor)!! + if (forTarget) "" else " – nicht vom gewählten Repeater, ignoriert")
                if (forTarget) loginResult?.complete(data[0] == RepeaterProtocol.PUSH_LOGIN_SUCCESS)
            }
            RepeaterProtocol.PUSH_MSG_WAITING -> { log(LogEntry.Direction.IN, CompanionPushDecoder.describe(data)!!); requestNextMessage(true) }
            RepeaterProtocol.PACKET_NO_MORE_MESSAGES -> { syncInFlightSinceMs = 0L; drainingBacklog = false }
            RepeaterProtocol.PACKET_CONTACT_MSG_V3 -> { onContactMessage(data); RepeaterProtocol.parseContactMsgV3(data)?.let { (p, txt, _) -> onRemoteText(p, txt) }; requestNextMessage(false) }
            RepeaterProtocol.PACKET_CONTACT_MSG_V2 -> { onContactMessage(data); RepeaterProtocol.parseContactMsgV2(data)?.let { (p, txt) -> onRemoteText(p, txt) }; requestNextMessage(false) }
            CompanionProtocol.RESP_CHANNEL_MSG, CompanionProtocol.RESP_CHANNEL_MSG_V3 -> {
                CompanionProtocol.parseCompanionMessage(data)?.let(::storeMessage)
                    ?: log(LogEntry.Direction.IN, "[Kanal] Nachricht in unerwartetem Format: ${rawHex(data)}", LogEntry.Category.LORA)
                requestNextMessage(false)
            }
            0x1B.toByte() -> requestNextMessage(false)
            CompanionProtocol.RESP_AUTOADD_CONFIG -> CompanionProtocol.parseAutoaddConfig(data)?.let { (cfg, hops) ->
                _state.update { it.copy(companion = (it.companion ?: CompanionNodeInfo()).copy(autoaddConfig = cfg, autoaddMaxHops = hops)) }
                autoaddReply?.complete(Unit)
            }
            // Privater Schlüssel: nur an den wartenden Export übergeben – NIE protokollieren oder im Zustand ablegen
            CompanionProtocol.RESP_PRIVATE_KEY -> { privateKeyReply?.complete(KeyExport.Key(CompanionProtocol.parsePrivateKey(data) ?: ByteArray(0))) ?: log(LogEntry.Direction.IN, "[Companion] privater Schlüssel empfangen (nicht angefordert, verworfen)") }
            CompanionProtocol.RESP_DISABLED -> {
                privateKeyReply?.complete(KeyExport.Disabled)
                companionAck?.complete(-15)
                log(LogEntry.Direction.IN, "[Companion] Funktion in dieser Firmware deaktiviert")
            }
            CompanionProtocol.RESP_CHANNEL_INFO -> CompanionProtocol.parseChannelInfo(data)?.let { (idx, name) ->
                if (name.isNotBlank()) _state.update { it.copy(channelNames = it.channelNames + (idx to name)) }
            }
            RepeaterProtocol.PACKET_CLI_REPLY -> {
                val r = String(data, 1, data.size - 1, StandardCharsets.UTF_8).trimEnd('\u0000', '\r', '\n')
                log(LogEntry.Direction.IN, "[Companion] $r", LogEntry.Category.CLI)
                deliver(r)
            }
            RepeaterProtocol.PACKET_OK -> companionAck?.complete(null)
            RepeaterProtocol.PACKET_ERROR -> {
                val code = if (data.size > 1) data[1].toInt() and 0xFF else -1
                companionAck?.complete(code)
                privateKeyReply?.complete(KeyExport.Error(code))
                log(LogEntry.Direction.IN, "[Fehler] Code=$code (${CompanionProtocol.errorName(code)}) auf ${CompanionProtocol.commandName(lastCompanionCmd)}")
                if (_state.value.loggingIn && CompanionProtocol.errorBelongsToLogin(lastCompanionCmd)) loginResult?.complete(false)
            }
            CompanionProtocol.PUSH_CODE_CONTROL_DATA -> {
                log(LogEntry.Direction.IN, CompanionPushDecoder.describe(data, ::contactNameFor)!!)
                val st = _liveScan.value
                if (st.tag != 0L) CompanionProtocol.parseDiscoverResponse(data, st.tag)?.let { r -> onNearby(r, "Suchantwort") }
            }
            NearbyRepeaters.PUSH_LOG_RX_DATA -> {
                CompanionPushDecoder.describe(data, ::contactNameFor)?.let { log(LogEntry.Direction.IN, it) }
                NearbyRepeaters.fromRxLog(data)?.let { onNearby(it, null) }
            }
            NEW_ADVERT -> {
                log(LogEntry.Direction.IN, CompanionPushDecoder.describe(data, ::contactNameFor)!!)
                // Kontakt-Frame mit anderem Code: wie PACKET_CONTACT auswerten und in die Liste übernehmen
                RepeaterProtocol.parseContactFrame(data.copyOf().also { it[0] = RepeaterProtocol.PACKET_CONTACT })?.let { c ->
                    _state.update { st -> st.copy(contacts = (st.contacts.filterNot { it.pubKeyHex == c.pubKeyHex } + c).sortedWith(contactOrder)) }
                }
            }
            else -> CompanionPushDecoder.describe(data, ::contactNameFor)?.let { log(LogEntry.Direction.IN, it) }
                ?: log(LogEntry.Direction.IN, "[Companion] unbekanntes Paket 0x%02X: %s".format(data[0].toInt() and 0xFF, rawHex(data)))
        }
    }

    /** Kontaktname zu einem Public-Key-Präfix (hex) für die Push-Dekodierung. */
    private fun contactNameFor(prefixHex: String): String? {
        val p = prefixHex.take(12).lowercase()
        if (p.length < 6) return null
        return _state.value.contacts.firstOrNull { it.pubKeyHex.lowercase().startsWith(p) }?.name
    }

    private fun isForTarget(data: ByteArray): Boolean {
        val t = _state.value.target ?: return false
        if (data.size < 8 || t.pubKey.size < 6) return true
        return data.copyOfRange(2, 8).contentEquals(t.pubKey.copyOfRange(0, 6))
    }

    private fun requestNextMessage(fromPush: Boolean) {
        val now = System.currentTimeMillis()
        if (fromPush && syncInFlightSinceMs != 0L && now - syncInFlightSinceMs < 3000L) return
        syncInFlightSinceMs = now
        sendFrame(RepeaterProtocol.buildSyncNextMessageFrame())
    }

    // ------------------------------------------------------------------ Companion: Nachrichten (passiv)

    @Volatile private var channelsRequested = false

    /** Kanalnamen einlesen (CMD_GET_CHANNEL je Index; nur Name, nie der Schlüssel). Höchstens 16 Kanäle. */
    private fun requestChannelNames(maxChannels: Int?) {
        val n = (maxChannels ?: 8).coerceIn(1, 16)
        scope.launch {
            for (i in 0 until n) {
                if (!_state.value.companionActive) return@launch
                sendFrame(CompanionProtocol.buildGetChannelFrame(i))
                delay(120)
            }
        }
    }

    /** Direktnachricht (0x07/0x10) mit Text speichern – CLI-Antworten von Repeatern (txt_type 1) nicht. */
    private fun onContactMessage(data: ByteArray) {
        val m = CompanionProtocol.parseCompanionMessage(data) ?: return
        if (m.txtType != CompanionProtocol.TXT_TYPE_CLI_DATA) storeMessage(m)
    }

    /** Entschlüsselte Nachricht im Verlauf ablegen und ins LoRa-Protokoll schreiben. */
    private fun storeMessage(m: com.meshcore.repeater.model.CompanionMessage) {
        _state.update { it.copy(messages = (it.messages + m).takeLast(MAX_MESSAGES)) }
        log(LogEntry.Direction.IN, describeMessage(m, _state.value.channelNames, ::contactNameFor), LogEntry.Category.LORA)
    }

    override fun clearCompanionMessages() { _state.update { it.copy(messages = emptyList()) } }

    // ------------------------------------------------------------------ Companion: Einstellungen schreiben

    @Volatile private var companionAck: CompletableDeferred<Int?>? = null
    /** true = der laufende Befehl wird mit RESP_CODE_SENT statt RESP_OK beantwortet (Direktnachricht). */
    @Volatile private var awaitingSent = false
    @Volatile private var selfInfoReply: CompletableDeferred<Unit>? = null
    @Volatile private var selfInfoRefreshOnly = false
    private val companionCmdMutex = kotlinx.coroutines.sync.Mutex()

    /** Binärkommando senden und auf OK (null) bzw. ERR (Fehlercode) warten; null-Ergebnis bei Timeout = „keine Antwort“. */
    private suspend fun companionCommand(frame: ByteArray, label: String, timeoutMs: Long = 4000L, expectSent: Boolean = false): String? = companionCmdMutex.withLock {
        val ack = CompletableDeferred<Int?>()
        companionAck = ack
        awaitingSent = expectSent
        log(LogEntry.Direction.OUT, "[Companion] $label")
        sendFrame(frame)
        val r = withTimeoutOrNull(timeoutMs) { ack.await() }
        companionAck = null
        awaitingSent = false
        when {
            r == null && !ack.isCompleted -> "keine Antwort vom Companion"
            r == null -> null
            r == -15 -> "in dieser Firmware deaktiviert"
            else -> "Fehler ${CompanionProtocol.errorName(r)} (Code $r)"
        }.also { err -> log(LogEntry.Direction.SYSTEM, "[Companion] $label: ${err ?: "OK"}") }
    }

    /** SELF_INFO neu anfordern (APP_START), ohne die Kontaktliste erneut zu laden. */
    private suspend fun refreshSelfInfo() {
        val r = CompletableDeferred<Unit>()
        selfInfoReply = r; selfInfoRefreshOnly = true
        sendFrame(RepeaterProtocol.buildAppStartFrame())
        if (withTimeoutOrNull(3000L) { r.await() } == null) selfInfoRefreshOnly = false
        selfInfoReply = null
    }

    override suspend fun refreshCompanionSettings() {
        if (!_state.value.companionActive) return
        refreshSelfInfo()
        refreshCompanionInfo()
    }

    override suspend fun setCompanionConfig(change: CompanionConfigChange): CompanionWriteResult {
        val s = _state.value
        if (!s.companionActive) return CompanionWriteResult("Kein Companion-Node verbunden")
        val info = s.companion
        val problems = CompanionConfigRules.validate(change, info)
        if (problems.isNotEmpty()) return CompanionWriteResult(problems.map { "Eingabe" to it })
        if (change.isEmpty) return CompanionWriteResult("Keine Änderung angegeben")
        val out = mutableListOf<Pair<String, String?>>()
        change.name?.let { out += "Name" to companionCommand(CompanionProtocol.buildSetAdvertNameFrame(it), "Name → „${it.trim()}“") }
        change.radio?.let { r -> out += "Funkprofil" to companionCommand(CompanionProtocol.buildSetRadioParamsFrame(r.freqMhz, r.bwKhz, r.sf, r.cr), "Funkprofil → ${r.label}") }
        change.txPowerDbm?.let { p -> out += "Sendeleistung" to companionCommand(CompanionProtocol.buildSetTxPowerFrame(p, info?.maxTxPowerDbm), "Sendeleistung → $p dBm") }
        if (change.lat != null && change.lon != null)
            out += "Position" to companionCommand(CompanionProtocol.buildSetAdvertLatLonFrame(change.lat, change.lon), "Position → %.6f, %.6f".format(java.util.Locale.US, change.lat, change.lon))
        if (change.manualAddContacts != null || change.telemetryChanged) {
            // CMD_SET_OTHER_PARAMS setzt alle Felder – nicht geänderte aus SELF_INFO übernehmen
            val (b0, l0, e0) = CompanionProtocol.telemetryModesOf(info?.telemetryModes ?: 0)
            val tel = CompanionProtocol.telemetryByte(change.telemetryBase ?: b0, change.telemetryLoc ?: l0, change.telemetryEnv ?: e0)
            val manual = change.manualAddContacts ?: (info?.manualAddContacts == true)
            out += (if (change.telemetryChanged) "Telemetrie" else "Kontakt-Verhalten") to companionCommand(
                CompanionProtocol.buildSetOtherParamsFrame(manual, tel, info?.advertLocPolicy ?: 0, info?.multiAcks ?: 0),
                listOfNotNull(change.manualAddContacts?.let { if (it) "Kontakte nur manuell hinzufügen" else "Kontakte automatisch hinzufügen" },
                    if (change.telemetryChanged) "Telemetrie teilen → Akku ${tel and 3}, Standort ${(tel shr 2) and 3}, Sensoren ${(tel shr 4) and 3}" else null).joinToString(" · "))
        }
        change.autoaddConfig?.let { cfg ->
            out += "Auto-Add" to companionCommand(CompanionProtocol.buildSetAutoaddConfigFrame(cfg, info?.autoaddMaxHops ?: 0), "Auto-Add-Typen → 0x%02X".format(cfg))
            if (out.last().second == null) _state.update { it.copy(companion = it.companion?.copy(autoaddConfig = cfg)) }
        }
        // PIN nie ins Protokoll schreiben
        change.devicePin?.let { pin -> out += "BLE-PIN" to companionCommand(CompanionProtocol.buildSetDevicePinFrame(pin), "BLE-PIN ändern") }
        change.pathHashMode?.let { m -> out += "Pfad-Hash-Modus" to (if (setCompanionPathHashMode(m)) null else "nicht bestätigt (Firmware ohne Unterstützung?)") }
        refreshSelfInfo()
        return CompanionWriteResult(out)
    }

    // ------------------------------------------------------------------ Companion: privater Schlüssel (nur Oberfläche, nie MCP)

    /** Ergebnis eines Schlüssel-Exports. [Key.bytes] nur kurz in der Oberfläche anzeigen, nie speichern oder protokollieren. */
    sealed class KeyExport {
        class Key(val bytes: ByteArray) : KeyExport()
        object Disabled : KeyExport()
        data class Error(val code: Int) : KeyExport()
        object Timeout : KeyExport()
    }

    @Volatile private var privateKeyReply: CompletableDeferred<KeyExport>? = null
    @Volatile private var autoaddReply: CompletableDeferred<Unit>? = null

    /**
     * `CMD_EXPORT_PRIVATE_KEY`. Absichtlich **nicht** Teil von [MeshBackend] – die KI-Brücke kann den Schlüssel so
     * strukturell nicht abrufen. MeshCore baut den Export oft ohne ENABLE_PRIVATE_KEY_EXPORT (→ [KeyExport.Disabled]).
     */
    suspend fun exportCompanionPrivateKey(): KeyExport = companionCmdMutex.withLock {
        if (!_state.value.companionActive) return@withLock KeyExport.Error(-1)
        val r = CompletableDeferred<KeyExport>()
        privateKeyReply = r
        log(LogEntry.Direction.OUT, "[Companion] Privaten Schlüssel exportieren (Antwort wird nicht protokolliert)")
        sendFrame(CompanionProtocol.buildExportPrivateKeyFrame())
        val res = withTimeoutOrNull(4000L) { r.await() } ?: KeyExport.Timeout
        privateKeyReply = null
        log(LogEntry.Direction.SYSTEM, "[Companion] Schlüssel-Export: " + when (res) {
            is KeyExport.Key -> if (res.bytes.size == CompanionProtocol.PRV_KEY_SIZE) "erhalten" else "unvollständig"
            KeyExport.Disabled -> "in dieser Firmware deaktiviert"; is KeyExport.Error -> "Fehler ${CompanionProtocol.errorName(res.code)}"
            KeyExport.Timeout -> "keine Antwort"
        })
        res
    }

    /**
     * `CMD_IMPORT_PRIVATE_KEY` – ändert die Identität (Public Key) des Nodes. Danach SELF_INFO und Kontakte neu lesen.
     * Ebenfalls nicht Teil von [MeshBackend].
     */
    suspend fun importCompanionPrivateKey(key: ByteArray): CompanionWriteResult {
        if (!_state.value.companionActive) return CompanionWriteResult("Kein Companion-Node verbunden")
        if (key.size != CompanionProtocol.PRV_KEY_SIZE) return CompanionWriteResult(listOf("Eingabe" to "Privater Schlüssel muss 64 Byte (128 Hex-Zeichen) lang sein"))
        val err = companionCommand(CompanionProtocol.buildImportPrivateKeyFrame(key), "Privaten Schlüssel importieren (Schlüssel nicht protokolliert)", 8000L)
        if (err == null) { refreshSelfInfo(); refreshContacts() }
        return CompanionWriteResult(listOf("Privater Schlüssel" to err))
    }

    override suspend fun sendCompanionAdvert(flood: Boolean): CompanionWriteResult {
        if (!_state.value.companionActive) return CompanionWriteResult("Kein Companion-Node verbunden")
        return CompanionWriteResult(listOf("Advert" to companionCommand(CompanionProtocol.buildSendSelfAdvertFrame(flood), if (flood) "Advert senden (Flood)" else "Advert senden (Zero-Hop)")))
    }

    override suspend fun sendCompanionMessage(target: CompanionSendRules.Target, text: String): CompanionWriteResult {
        if (!_state.value.companionActive) return CompanionWriteResult("Kein Companion-Node verbunden")
        val now = System.currentTimeMillis() / 1000L
        val (to, err) = when (target) {
            is CompanionSendRules.Target.Channel ->
                target.name to companionCommand(CompanionProtocol.buildChannelTextFrame(target.index, text, now), "Kanalnachricht an ${target.name}")
            is CompanionSendRules.Target.Direct -> {
                // RESP_CODE_SENT käme auch auf den Login – beides gleichzeitig wäre nicht zuzuordnen
                if (_state.value.loggingIn) return CompanionWriteResult("Login läuft gerade – bitte kurz warten.")
                target.contact.name to companionCommand(CompanionProtocol.buildDirectTextFrame(target.contact.pubKey, text, now), "Direktnachricht an ${target.contact.name}", expectSent = true)
            }
            is CompanionSendRules.Target.Invalid -> return CompanionWriteResult(target.reason)
        }
        if (err == null) log(LogEntry.Direction.OUT, "[LoRa] $to: $text", LogEntry.Category.LORA)
        return CompanionWriteResult(listOf("Nachricht" to err))
    }

    private fun contactByHex(pubKeyHex: String): MeshContact? =
        _state.value.contacts.firstOrNull { it.pubKeyHex.equals(pubKeyHex.trim(), ignoreCase = true) }

    override suspend fun resetContactPath(pubKeyHex: String): CompanionWriteResult {
        if (!_state.value.companionActive) return CompanionWriteResult("Kein Companion-Node verbunden")
        val c = contactByHex(pubKeyHex) ?: return CompanionWriteResult("Kontakt nicht gefunden")
        val err = companionCommand(CompanionProtocol.buildResetPathFrame(c.pubKey), "Pfad zurücksetzen: ${c.name}")
        if (err == null) _state.update { st -> st.copy(contacts = st.contacts.map { if (it.pubKeyHex == c.pubKeyHex) it.copy(outPathLen = -1) else it }) }
        return CompanionWriteResult(listOf("Pfad" to err))
    }

    override suspend fun removeContact(pubKeyHex: String): CompanionWriteResult {
        if (!_state.value.companionActive) return CompanionWriteResult("Kein Companion-Node verbunden")
        val c = contactByHex(pubKeyHex) ?: return CompanionWriteResult("Kontakt nicht gefunden")
        val err = companionCommand(CompanionProtocol.buildRemoveContactFrame(c.pubKey), "Kontakt löschen: ${c.name}")
        if (err == null) _state.update { st -> st.copy(contacts = st.contacts.filterNot { it.pubKeyHex == c.pubKeyHex },
            target = st.target?.takeIf { it.pubKeyHex != c.pubKeyHex }) }
        return CompanionWriteResult(listOf("Kontakt" to err))
    }

    private fun onRemoteText(prefix: ByteArray, txt: String) {
        val t = _state.value.target
        val fromTarget = t == null || t.pubKey.size < 6 || t.pubKey.copyOfRange(0, 6).contentEquals(prefix)
        val (tag, body) = CliReplyTag.split(txt)
        if (!CompanionMessageRules.routeToCli(drainingBacklog, pending?.tag, txt)) return
        log(LogEntry.Direction.IN, "[${RepeaterProtocol.bytesToHex(prefix, 4)}${tag?.let { " #$it" } ?: ""}] $body", LogEntry.Category.CLI)
        if (!fromTarget) return
        val p = pending ?: return
        when (CliReplyTag.classify(txt, p.tag)) {
            CliReplyTag.Match.CURRENT -> deliver(body)
            CliReplyTag.Match.UNTAGGED -> if (p.tag == null) deliver(txt)
            CliReplyTag.Match.STALE -> log(LogEntry.Direction.SYSTEM, "verspätete Antwort #$tag verworfen", LogEntry.Category.CLI)
        }
    }

    private fun handleLine(line: String) {
        // USB direkt: Zeilen sind CLI-Echo/-Antworten; vor der Rollen-Erkennung (Banner, Handshake) System
        log(LogEntry.Direction.IN, line, if (_state.value.role == DeviceRole.DIRECT_REPEATER || pending != null) LogEntry.Category.CLI else LogEntry.Category.SYSTEM)
        if (_state.value.role != DeviceRole.COMPANION && line.contains("Companion")) {
            // Klartext-Banner eines Companions über USB (ZephCore: "=== ZephCore Companion ===") – die Sitzung ist
            // damit als Text-CLI gestartet und liefert keine Binärantworten → DTR-Reset, dann Binär-Handshake.
            val family = firmwareFamily(line)
            _state.update { it.copy(role = DeviceRole.COMPANION, companionFirmware = family ?: it.companionFirmware, loginStatus = "Companion erkannt – Handshake…", connecting = false) }
            log(LogEntry.Direction.SYSTEM, "Companion-Node erkannt${family?.let { " ($it)" } ?: ""}")
            pending?.result?.complete(CliResult(pending!!.command, null, "Companion statt Repeater"))
            startHandshake(resetFirst = true)
            return
        }
        if (_state.value.role == DeviceRole.COMPANION) return   // Textzeilen eines Companions sind keine CLI-Antworten
        val raw = line.trim()
        val isArrow = raw.startsWith("->")
        if (isArrow) directReplySeen = true
        val p = pending ?: return
        // USB-direkt: Echo des Befehls ignorieren; Antworten kommen als "  -> > wert"
        if (raw.equals(p.command, ignoreCase = true)) return
        if (p.multiLine && p.lines.isNotEmpty()) { p.lines += raw.removePrefix("->").trim().removePrefix(">").trim(); p.lastLineMs = System.currentTimeMillis(); return }
        if (!isArrow && !raw.startsWith(">") && directReplySeen) return
        deliver(raw.removePrefix("->").trim())
    }

    /** Antworttext (ggf. mehrzeilig) dem laufenden Befehl zuordnen. */
    private fun deliver(text: String) {
        val p = pending ?: return
        if (p.result.isCompleted) return
        val parts = text.split('\n').map { it.trimEnd('\r').trim().removePrefix(">").trim() }.filter { it.isNotEmpty() && !it.equals(p.command, true) }
        if (parts.isEmpty()) return
        val first = parts.first()
        when {
            QuerySpec.isErrorReply(first) -> p.result.complete(CliResult(p.command, first, "Fehlerantwort: $first"))
            p.multiLine -> { p.lines += parts; p.lastLineMs = System.currentTimeMillis() }
            p.validator(first) -> p.result.complete(CliResult(p.command, first))
            else -> log(LogEntry.Direction.SYSTEM, "ignoriert (passt nicht zu \"${p.command}\"): $first", LogEntry.Category.CLI)
        }
    }

    // ------------------------------------------------------------------ CLI-Abfragen

    override suspend fun runCli(command: String, timeoutMs: Long?): CliResult = runCliFrom(command, timeoutMs, CliSource.APP)

    /** Befehl aus der CLI-Konsole (im Transkript als „Konsole“ markiert). */
    suspend fun runConsoleCommand(command: String, timeoutMs: Long? = null): CliResult {
        val c = command.trim()
        if (c.isEmpty() || '\n' in c || '\r' in c) return CliResult(c, null, "Ungültiger Befehl")
        return runCliFrom(c, timeoutMs, CliSource.CONSOLE)
    }

    private suspend fun runCliFrom(command: String, timeoutMs: Long?, source: CliSource): CliResult {
        // `set guest.password ` (mit Leerzeichen) = Gast-Passwort löschen – das Leerzeichen gehört zum Befehl
        val cmd = command.trim().let { if (it == "set guest.password") "$it " else it }
        require(cmd.isNotEmpty() && '\n' !in cmd && '\r' !in cmd) { "Ungültiger Befehl" }
        val ex = recordCli(cmd, source)
        val r = if (!_state.value.repeaterActive && !(_state.value.companionActive && _state.value.target == null)) {
            CliResult(cmd, null, "Kein Repeater aktiv (USB direkt verbinden oder über Companion einloggen)")
        } else queryMutex.withLock { query(cmd, timeoutMs) }
        finishCli(ex, r)
        return r
    }

    // ------------------------------------------------------------------ CLI-Konsole (Transkript)

    private val _cliTranscript = MutableStateFlow<List<CliExchange>>(emptyList())
    /** Befehle und Antworten der CLI – getrennt vom System-/Funkprotokoll, Passwörter geschwärzt. */
    val cliTranscript: StateFlow<List<CliExchange>> = _cliTranscript
    private val cliIds = java.util.concurrent.atomic.AtomicLong(1)

    private fun recordCli(cmd: String, source: CliSource): CliExchange {
        val e = CliExchange(cliIds.getAndIncrement(), System.currentTimeMillis(), RepeaterAdminRules.redact(cmd), source, _state.value.repeaterName)
        _cliTranscript.update { (it + e).takeLast(CLI_TRANSCRIPT_MAX) }
        return e
    }

    private fun finishCli(e: CliExchange, r: CliResult) {
        val done = e.copy(reply = r.reply?.let(RepeaterAdminRules::redact), error = r.error?.let(RepeaterAdminRules::redact), done = true,
            durationMs = System.currentTimeMillis() - e.timeMs)
        _cliTranscript.update { l -> l.map { if (it.id == e.id) done else it } }
    }

    fun clearCliTranscript() { _cliTranscript.value = emptyList() }

    /** Muss unter [queryMutex] laufen. */
    private suspend fun query(cmd: String, timeoutMs: Long? = null, direct: Boolean = false): CliResult {
        val s = _state.value
        val remote = !direct && s.role == DeviceRole.COMPANION && s.target != null
        val tag = if (remote) CliReplyTag.tagFor(tagSeq++) else null
        val wire = tag?.let { CliReplyTag.wrap(it, cmd) }
        val p = PendingQuery(cmd, QuerySpec.validatorFor(cmd), QuerySpec.isMultiLine(cmd), if (wire != null) tag else null)
        synchronized(lock) { pending = p }
        val timeout = timeoutMs ?: if (remote) REMOTE_TIMEOUT_MS else LOCAL_TIMEOUT_MS
        try {
            when {
                direct || s.role == DeviceRole.DIRECT_REPEATER -> { log(LogEntry.Direction.OUT, cmd, LogEntry.Category.CLI); transport?.sendLine(cmd) }
                remote -> {
                    val t = s.target!!
                    log(LogEntry.Direction.OUT, "[→ ${t.name}${p.tag?.let { " #$it" } ?: ""}] $cmd", LogEntry.Category.CLI)
                    sendFrame(RepeaterProtocol.buildRemoteCliFrame(t.pubKey.copyOfRange(0, minOf(6, t.pubKey.size)), wire ?: cmd))
                }
                else -> { log(LogEntry.Direction.OUT, "[Companion] $cmd", LogEntry.Category.CLI); sendFrame(RepeaterProtocol.buildLocalCliFrame(cmd)) }
            }
            val deadline = System.currentTimeMillis() + timeout
            while (System.currentTimeMillis() < deadline) {
                if (p.result.isCompleted) return p.result.await()
                // mehrzeilig: nach erster Zeile 700 ms (lokal) bzw. 2 s (LoRa) Ruhe abwarten
                if (p.multiLine && p.lines.isNotEmpty() && System.currentTimeMillis() - p.lastLineMs > (if (remote) 2000L else 700L)) {
                    return CliResult(cmd, p.lines.joinToString("\n"))
                }
                delay(40)
            }
            if (p.multiLine && p.lines.isNotEmpty()) return CliResult(cmd, p.lines.joinToString("\n"))
            log(LogEntry.Direction.SYSTEM, "Timeout: \"$cmd\" (${timeout / 1000} s)", LogEntry.Category.CLI)
            return CliResult(cmd, null, "Timeout nach ${timeout / 1000} s")
        } finally {
            synchronized(lock) { if (pending === p) pending = null }
        }
    }

    // ------------------------------------------------------------------ Companion: Kontakte & Login

    private fun requestContacts() {
        if (_state.value.contactsLoading) return
        _state.update { it.copy(contactsLoading = true) }
        sendFrame(RepeaterProtocol.buildGetContactsFrame())
    }

    override suspend fun refreshContacts(): List<MeshContact> {
        if (!_state.value.companionActive) return emptyList()
        val done = CompletableDeferred<Unit>()
        synchronized(lock) { contactsDone = done; _state.update { it.copy(contactsLoading = false) }; requestContacts() }
        withTimeoutOrNull(10_000L) { done.await() }
        return _state.value.contacts
    }

    override suspend fun refreshCompanionInfo() {
        if (!_state.value.companionActive) return
        sendFrame(RepeaterProtocol.buildDeviceQueryFrame())
        delay(300)
        sendFrame(byteArrayOf(CMD_GET_BATT_AND_STORAGE))
    }

    @Volatile private var clockReply: CompletableDeferred<Long>? = null

    /**
     * Uhr des Companions lesen und – wenn sie nachgeht – auf die echte Zeit stellen (CMD_GET/SET_DEVICE_TIME, wie die
     * offizielle App beim Verbinden). Grund: Remote-Logins tragen die Companion-Zeit; der Repeater ignoriert Logins mit
     * einem Zeitstempel ≤ dem zuletzt gespeicherten (Replay-Schutz) – ohne Antwort. true = Uhr stimmt (jetzt).
     */
    suspend fun syncCompanionClock(nowSecs: () -> Long = { System.currentTimeMillis() / 1000 }): Boolean {
        if (!_state.value.companionActive) return false
        val reply = CompletableDeferred<Long>()
        clockReply = reply
        sendFrame(CompanionProtocol.buildGetDeviceTimeFrame())
        val before = withTimeoutOrNull(1500L) { reply.await() }
        clockReply = null
        val now = nowSecs()
        if (!CompanionProtocol.clockNeedsSync(before, now)) {
            _state.update { it.copy(companionClockSkewSecs = before!! - now) }
            return true
        }
        sendFrame(CompanionProtocol.buildSetDeviceTimeFrame(now))
        delay(200)
        val check = CompletableDeferred<Long>()
        clockReply = check
        sendFrame(CompanionProtocol.buildGetDeviceTimeFrame())
        val after = withTimeoutOrNull(1500L) { check.await() }
        clockReply = null
        val ok = after != null && !CompanionProtocol.clockNeedsSync(after, nowSecs())
        _state.update { it.copy(companionClockSkewSecs = after?.let { a -> a - nowSecs() }) }
        log(LogEntry.Direction.SYSTEM, "Uhr des Companions ${if (ok) "gestellt" else "nicht bestätigt"}: " +
            "${before?.let { java.time.Instant.ofEpochSecond(it) } ?: "unbekannt"} → ${after?.let { java.time.Instant.ofEpochSecond(it) } ?: "?"}")
        return ok
    }

    /**
     * Pfad-Hash-Modus des Companions setzen (`[0x3D][0x00][Modus]`, MeshCore/ZephCore gleich) und per DEVICE_INFO
     * bestätigen. true = Companion meldet den neuen Modus.
     */
    suspend fun setCompanionPathHashMode(mode: Int): Boolean {
        if (!_state.value.companionActive) return false
        log(LogEntry.Direction.OUT, "[Companion] Pfad-Hash-Modus → $mode")
        sendFrame(CompanionProtocol.buildSetPathHashModeFrame(mode))
        delay(300)
        sendFrame(RepeaterProtocol.buildDeviceQueryFrame())
        val ok = withTimeoutOrNull(4000L) {
            while (_state.value.companion?.pathHashMode != mode) delay(50)
            true
        } ?: false
        log(LogEntry.Direction.SYSTEM, if (ok) "Pfad-Hash-Modus des Companions ist jetzt $mode" else "Pfad-Hash-Modus nicht bestätigt (Firmware ohne Unterstützung?)")
        return ok
    }

    fun findContact(nameOrKey: String): MeshContact? {
        val q = nameOrKey.trim().lowercase()
        if (q.isEmpty()) return null
        val cs = _state.value.contacts.filter { it.isRepeater }
        return cs.firstOrNull { it.pubKeyHex.lowercase() == q }
            ?: cs.filter { it.pubKeyHex.lowercase().startsWith(q) && q.length >= 4 }.singleOrNull()
            ?: cs.firstOrNull { it.name.equals(nameOrKey.trim(), ignoreCase = true) }
    }

    fun selectTarget(contact: MeshContact?) {
        _state.update { it.copy(target = contact, filterDialect = FilterDialect.LEGACY, loggedIn = false, loggingIn = false, loginStatus = if (contact == null) "Companion verbunden" else "Repeater gewählt", repeaterConfig = emptyMap(), neighbors = emptyList()) }
    }

    // ------------------------------------------------------------------ Repeater in der Nähe (Live-Suche)

    private val _liveScan = MutableStateFlow(LiveScanState())
    /** Direkt (0 Hops) gehörte Repeater: Suchantworten und Zero-Hop-Adverts in Echtzeit, stärkstes Signal zuerst. */
    val liveScan: StateFlow<LiveScanState> = _liveScan
    private val liveRng = java.security.SecureRandom()

    /** Neue Live-Suche (Zero-Hop-Discover über den Companion). false = kein Companion verbunden. */
    fun startLiveScan(): Boolean {
        if (!_state.value.companionActive) return false
        var tag = 0L
        while (tag == 0L) tag = liveRng.nextInt().toLong() and 0xFFFFFFFFL
        // Bisherige Treffer bleiben sichtbar (Echtzeit-Liste); die neue Suche aktualisiert sie
        _liveScan.update { it.copy(scanning = true, tag = tag, startedAtMs = System.currentTimeMillis()) }
        log(LogEntry.Direction.SYSTEM, "[Mesh] Live-Suche nach Repeatern in Reichweite (Zero-Hop)…")
        sendFrame(CompanionProtocol.buildDiscoverRepeatersFrame(tag))
        scope.launch {
            delay(LiveScanRules.SCAN_WINDOW_MS)
            if (_liveScan.value.tag == tag) _liveScan.update { it.copy(scanning = false) }
        }
        return true
    }

    /** Liste leeren; spätere Antworten der alten Suche werden verworfen. */
    fun clearLiveScan() { _liveScan.value = LiveScanState() }

    private fun onNearby(r: LiveRepeater, source: String?) {
        val known = LiveScanRules.findKnown(r, _state.value.contacts)
        val isNew = _liveScan.value.results.none { LiveScanRules.sameKey(it.pubKeyHex, r.pubKeyHex) }
        _liveScan.update { it.copy(results = NearbyRepeaters.merge(it.results, r)) }
        if (isNew) log(LogEntry.Direction.SYSTEM, "[Mesh] Repeater in Reichweite: ${LiveScanRules.displayName(r, known)} (${r.pubKeyHex.take(8)}) · " +
            LiveScanRules.formatSnr(r.snr, decimalComma = false) + " · RSSI ${r.rssi} dBm" + (source?.let { " · $it" } ?: " · Advert"))
    }

    /**
     * Live-Treffer in den Repeater-Login übernehmen. Ein unbekannter Repeater wird zuerst im Companion angelegt
     * (CMD_ADD_UPDATE_CONTACT, Pfad unbekannt → Flood) – sonst lehnt der Companion CMD_SEND_LOGIN ab (wie Android).
     */
    fun selectLiveRepeater(r: LiveRepeater): MeshContact {
        val known = LiveScanRules.findKnown(r, _state.value.contacts)
        val contact = LiveScanRules.toContact(r, known)
        if (known == null) {
            sendFrame(CompanionProtocol.buildAddRepeaterContactFrame(r.pubKey, contact.name))
            _state.update { st -> st.copy(contacts = (st.contacts + contact).sortedWith(contactOrder)) }
            log(LogEntry.Direction.SYSTEM, "[Mesh] Repeater ${contact.name} als Kontakt im Companion angelegt")
        }
        selectTarget(contact)
        return contact
    }

    // ------------------------------------------------------------------ Repeater: Uhrzeit & Passwörter

    /**
     * Position speichern: `set lat …`, dann `set lon …` (6 Nachkommastellen), streng nacheinander. Schlägt `set lat`
     * fehl, wird `set lon` nicht mehr gesendet. Danach werden lat/lon neu gelesen. Rückgabe: alle Antworten.
     */
    suspend fun saveRepeaterPosition(lat: Double, lon: Double): List<CliResult> {
        val out = ArrayList<CliResult>()
        for (cmd in PositionRules.commands(lat, lon)) {
            val r = runCli(cmd)
            out += r
            if (!r.ok) break
        }
        if (out.all { it.ok }) readRepeaterConfig(listOf("lat", "lon"))
        return out
    }

    /** Repeater-Uhr auf PC-Zeit stellen (`time <epoch>`, nur vorwärts). */
    suspend fun syncRepeaterClock(nowSecs: Long = System.currentTimeMillis() / 1000): CliResult =
        runCli(RepeaterAdminRules.timeCommand(nowSecs))

    /**
     * Admin-Passwort ändern (`password <neu>`). Ist für den eingeloggten Remote-Repeater ein Passwort gespeichert,
     * wird es mitgeändert – sonst schlüge der nächste Login fehl.
     */
    suspend fun changeAdminPassword(newPassword: String): CliResult {
        RepeaterAdminRules.checkPassword(newPassword)?.let { return CliResult("password", null, it) }
        val r = runCli(RepeaterAdminRules.adminPasswordCommand(newPassword))
        if (r.ok && RepeaterAdminRules.passwordChanged(r.reply)) {
            _state.value.target?.takeIf { _state.value.role == DeviceRole.COMPANION && hasSavedPassword(it) }?.let {
                settings.setPassword(it.pubKeyHex, newPassword)
                log(LogEntry.Direction.SYSTEM, "Gespeichertes Passwort für ${it.name} aktualisiert")
            }
        }
        return r
    }

    /** Gast-Passwort setzen; leer = Gastzugang aus. */
    suspend fun changeGuestPassword(newPassword: String): CliResult {
        RepeaterAdminRules.checkPassword(newPassword, allowEmpty = true)?.let { return CliResult("set guest.password", null, it) }
        return runCli(RepeaterAdminRules.guestPasswordCommand(newPassword))
    }

    fun hasSavedPassword(contact: MeshContact) = settings.password(contact.pubKeyHex) != null

    override suspend fun loginRepeater(nameOrKey: String, password: String?, remember: Boolean): SessionState {
        if (!_state.value.companionActive) { _state.update { it.copy(lastError = "Kein Companion verbunden") }; return _state.value }
        val c = findContact(nameOrKey) ?: run {
            _state.update { it.copy(lastError = "Repeater \"$nameOrKey\" nicht in der Kontaktliste des Companions") }; return _state.value
        }
        val pw = password ?: settings.password(c.pubKeyHex) ?: ""
        if (remember && password != null) settings.setPassword(c.pubKeyHex, password)
        selectTarget(c)
        val result = CompletableDeferred<Boolean>()
        synchronized(lock) { loginResult = result; loginTimeoutMs = loginMinTimeoutMs }
        _state.update { it.copy(loggingIn = true, loginStatus = "Login gesendet…", lastError = null) }
        // Uhr des Companions zuerst stellen: der Repeater verwirft Logins mit altem Zeitstempel still (Replay-Schutz)
        syncCompanionClock()
        val loginFrame = RepeaterProtocol.buildLoginFrame(c.pubKey, pw)
        log(LogEntry.Direction.OUT, "[Login → ${c.name}] CMD_SEND_LOGIN gesendet (${loginFrame.size} B, ungeteilt, über ${if (_state.value.transport == TransportKind.BLE) "BLE" else "USB"})")
        sendFrame(loginFrame)
        val start = System.currentTimeMillis()
        var ok: Boolean? = null
        while (ok == null && System.currentTimeMillis() - start < loginTimeoutMs) {
            ok = withTimeoutOrNull(200L) { result.await() }
        }
        synchronized(lock) { loginResult = null }
        return when (ok) {
            true -> {
                _state.update { it.copy(loggingIn = false, loggedIn = true, loginStatus = "Eingeloggt", lastError = null) }
                log(LogEntry.Direction.SYSTEM, "Admin-Login bestätigt: ${c.name}")
                scope.launch {
                    val r = runCli("ver")
                    if (r.ok) _state.update { it.copy(firmware = r.reply!!) }
                    detectFilterDialect(r.reply.takeIf { r.ok })
                }
                _state.value
            }
            false -> {
                log(LogEntry.Direction.SYSTEM, "Login abgelehnt: ${c.name} (Passwort falsch oder Fehler des Companions)")
                _state.update { it.copy(loggingIn = false, loginStatus = "Login abgelehnt", lastError = "Login abgelehnt (Passwort?)") }; _state.value
            }
            null -> {
                log(LogEntry.Direction.SYSTEM, "Login-Timeout nach ${loginTimeoutMs / 1000} s: keine Antwort von ${c.name}")
                _state.update { it.copy(loggingIn = false, loginStatus = "Login-Timeout", lastError = "Keine Login-Antwort (Reichweite/Pfad?)") }; _state.value
            }
        }
    }

    // ------------------------------------------------------------------ Repeater-Daten

    override suspend fun readRepeaterConfig(keys: List<String>?): Map<String, String> {
        val wanted = (keys ?: DEFAULT_CONFIG_KEYS).map { it.trim() }.filter { it.isNotEmpty() && it !in SECRET_KEYS }
        val out = LinkedHashMap<String, String>()
        for (k in wanted) {
            if (!_state.value.repeaterActive) break
            val r = runCli("get $k")
            if (r.ok) out[k] = r.reply!!
        }
        if (out.isNotEmpty()) _state.update { it.copy(repeaterConfig = it.repeaterConfig + out, configReadAtMs = System.currentTimeMillis()) }
        return out
    }

    override suspend fun readNeighbors(): List<Neighbor> {
        val r = runCli("neighbors")
        val list = if (r.ok) parseNeighbors(r.reply!!) else emptyList()
        if (r.ok) _state.update { it.copy(neighbors = list) }
        return list
    }

    /** Backup des aktiven Repeaters (nie des Companions), siehe [RepeaterBackup]. */
    override suspend fun exportBackupJson(): String = RepeaterBackup.export(this)

    // ------------------------------------------------------------------ Protokoll

    private fun log(dir: LogEntry.Direction, text: String, category: LogEntry.Category = LogEntry.categoryOf(text)) {
        synchronized(logBuffer) {
            logBuffer.addLast(LogEntry(System.currentTimeMillis(), dir, RepeaterAdminRules.redact(text), category))
            while (logBuffer.size > 2000) logBuffer.removeFirst()
        }
        _logVersion.value++
    }
    private val _logVersion = MutableStateFlow(0L)
    /** Zähler, der bei jedem neuen Protokolleintrag steigt (für die Oberfläche). */
    val logVersion: StateFlow<Long> = _logVersion

    override fun logs(limit: Int): List<LogEntry> = synchronized(logBuffer) { logBuffer.toList().takeLast(limit.coerceIn(1, 2000)) }

    fun clearLogs() { synchronized(logBuffer) { logBuffer.clear() }; _logVersion.value++ }

    fun close() = disconnect()

    companion object {
        /** MeshCore companion_radio/MyMesh.cpp: CMD_GET_BATT_AND_STORAGE (20) → RESP_CODE_BATT_AND_STORAGE (12). */
        const val CMD_GET_BATT_AND_STORAGE: Byte = 0x14
        const val RESP_BATT_AND_STORAGE: Byte = 0x0C

        /** `[0x0C][millivolts uint16 LE][used_kb uint32][total_kb uint32]` → mV (0 = nicht messbar → null). */
        fun parseBatteryMv(f: ByteArray): Int? {
            if (f.size < 3 || f[0] != RESP_BATT_AND_STORAGE) return null
            val mv = (f[1].toInt() and 0xFF) or ((f[2].toInt() and 0xFF) shl 8)
            return mv.takeIf { it > 0 }
        }

        /** PUSH_CODE_NEW_ADVERT (MeshCore/ZephCore): neuer Kontakt im Kontakt-Frame-Format. */
        const val NEW_ADVERT: Byte = 0x8A.toByte()
        const val MSG_USB_NO_REPLY = "Companion antwortet nicht (Binär-Modus) – Kabel neu stecken oder Node neu starten."
        const val MSG_BLE_NO_REPLY = "Companion antwortet nicht über BLE – evtl. veraltete Kopplung (z. B. nach Firmware-Update): Kopplung zurücksetzen und neu verbinden."
        const val HANDSHAKE_ATTEMPTS = 3
        const val HANDSHAKE_WAIT_MS = 2500L

        /** "ZephCore"/"MeshCore" aus Banner, Firmware-Version, Modell oder Build-Datum (Groß-/Kleinschreibung egal). */
        fun firmwareFamily(vararg texts: String?): String? {
            val t = texts.filterNotNull().joinToString(" ").lowercase()
            return when { "zephcore" in t || "zeph" in t -> "ZephCore"; "meshcore" in t -> "MeshCore"; else -> null }
        }

        fun rawHex(b: ByteArray, max: Int = 64): String =
            b.take(max).joinToString(" ") { "%02x".format(it) } + if (b.size > max) " … (${b.size} Byte)" else " (${b.size} Byte)"

        const val LOCAL_TIMEOUT_MS = 4000L
        const val CLI_TRANSCRIPT_MAX = 500
        const val REMOTE_TIMEOUT_MS = 15_000L
        const val LOGIN_DEFAULT_MS = 12_000L
        const val LOGIN_MAX_MS = 45_000L

        /** Standard-Auswahl für `get_repeater_config` (über LoRa ist jeder Wert eine eigene Funk-Abfrage). */
        val DEFAULT_CONFIG_KEYS = listOf("name", "radio", "tx", "repeat", "advert.interval", "flood.advert.interval", "flood.max", "lat", "lon", "owner.info")
        /** Werden nie gelesen oder ausgegeben – weder in der Oberfläche-Tabelle noch über die KI-Brücke. */
        val SECRET_KEYS = setOf("prv.key", "guest.password", "password")

        private val contactOrder = compareByDescending<MeshContact> { it.isRepeater }.thenBy { it.name.lowercase() }

        /** Siehe [NeighborsParser] (USB-Direkt-Konsole und LoRa-Antwort). */
        fun parseNeighbors(reply: String): List<Neighbor> = NeighborsParser.parse(reply)

        const val MAX_MESSAGES = 500

        /** Protokollzeile, z. B. `[Kanal 0 · Public] Anna: Guten Morgen · 3 Hops · SNR +6.5 dB`. */
        fun describeMessage(m: com.meshcore.repeater.model.CompanionMessage, channels: Map<Int, String>, nameOf: (String) -> String?): String {
            val route = if (m.direct) "direkt" else "${m.hops ?: "?"} ${if (m.hops == 1) "Hop" else "Hops"}"
            val snr = m.snr?.let { " · SNR %+.1f dB".format(java.util.Locale.US, it) } ?: ""
            val head = if (m.channel) "[Kanal ${m.channelIdx}${channels[m.channelIdx]?.let { " · $it" } ?: ""}]"
                else "[Direkt von ${m.senderPrefix?.let { p -> nameOf(p)?.let { "$it ($p)" } ?: p } ?: "?"}]"
            return "$head ${m.text} · $route$snr"
        }
    }
}
