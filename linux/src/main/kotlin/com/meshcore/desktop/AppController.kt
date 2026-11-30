package com.meshcore.desktop

import com.meshcore.desktop.mcp.BridgeServer
import com.meshcore.desktop.mcp.ConfirmationBroker
import com.meshcore.desktop.mcp.McpDispatcher
import com.meshcore.desktop.mcp.McpTools
import com.meshcore.desktop.mcp.WriteGuard
import com.meshcore.desktop.mcp.WritePolicy
import com.meshcore.desktop.session.DeviceSession
import com.meshcore.desktop.settings.DesktopSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Verdrahtet Sitzung, Schreibschutz, MCP-Tools und Brücken-Server (eine Instanz pro App). */
class AppController(val settings: DesktopSettings, sessionOverride: DeviceSession? = null) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    /** [sessionOverride]: Tests setzen eine Sitzung mit simuliertem Gerät ein. */
    val session = sessionOverride ?: DeviceSession(settings, scope)
    val confirmations = ConfirmationBroker()

    private val _writePolicy = MutableStateFlow(runCatching { WritePolicy.valueOf(settings.writePolicy) }.getOrDefault(WritePolicy.CONFIRM))
    val writePolicy: StateFlow<WritePolicy> = _writePolicy

    val autoRead = AutoReadController(session, scope) { settings.autoRead }
    val guard = WriteGuard(policy = { _writePolicy.value }, prompt = confirmations)
    val tools = McpTools(session, guard)
    val bridge = BridgeServer(McpDispatcher(tools)) { settings.bridgeToken }
    /** Update-Prüfung gegen GitHub „latest release“ (v2.0): beim Start (Main.kt) und unter „Über“. */
    val updates = com.meshcore.desktop.update.UpdateNotifier(settings, AppVersion.NAME)

    /** Läuft ein Firmware-Update (Bootloader/Laufwerk)? Hält den OTA-Screen offen, obwohl der Repeater getrennt ist. */
    val otaHold = MutableStateFlow(false)
    /** Gewollter Neustart in Bootloader/UF2/OTA: Statustext für den OTA-Screen (null = kein Übergang). */
    val otaRebooting = MutableStateFlow<com.meshcore.desktop.session.Txt?>(null)
    /** UF2-/DFU-Flash im App-Scope – überlebt Seitenwechsel; [FirmwareFlashController.running] sperrt Menü und Schließen. */
    val flash = com.meshcore.desktop.session.FirmwareFlashController(session, scope, otaRebooting)

    /** Anonymisierter Debug-Bericht für „Fehler melden“ (nur auf Klick, nie automatisch gesendet). */
    fun buildDebugReport(): String = com.meshcore.desktop.session.DesktopDebugReport.build(
        com.meshcore.desktop.session.DesktopDebugReport.Input(
            generatedAt = java.time.ZonedDateTime.now().format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm z")),
            appVersion = AppVersion.NAME,
            os = listOf(System.getProperty("os.name"), System.getProperty("os.version"), System.getProperty("os.arch")).joinToString(" "),
            java = "${System.getProperty("java.version")} (${System.getProperty("java.vendor")})",
            desktop = listOfNotNull(System.getenv("XDG_CURRENT_DESKTOP"), System.getenv("XDG_SESSION_TYPE")).joinToString(" / ").ifBlank { "—" },
            language = settings.language, theme = "${settings.themeMode} / ${settings.palette.name}",
            bluetooth = runCatching { com.meshcore.desktop.transport.Ble.backend.statusText() }.getOrDefault("kein Bluetooth"),
            bridgeRunning = bridge.status.value.running,
            state = session.state.value,
            diagnostics = autoRead.state.value.diagnostics,
            logs = session.logs(500),
            knownSecrets = listOf(settings.bridgeToken) + settings.savedPasswords()
        )
    )

    fun setWritePolicy(p: WritePolicy) { _writePolicy.value = p; settings.writePolicy = p.name }

    fun setBridgeEnabled(on: Boolean) {
        settings.bridgeEnabled = on
        if (on) bridge.start(settings.bridgePort) else { confirmations.denyAll(); bridge.stop() }
    }

    fun start() { autoRead.attach(); if (settings.bridgeEnabled) bridge.start(settings.bridgePort) }

    fun shutdown() {
        flash.cancel()
        autoRead.cancel(silent = true)
        confirmations.denyAll()
        com.meshcore.desktop.transport.Ble.backend.shutdown()
        bridge.stop()
        session.close()
        if (Platform.linux) com.meshcore.desktop.settings.LinuxSystemThemeDetector.close()
    }
}
