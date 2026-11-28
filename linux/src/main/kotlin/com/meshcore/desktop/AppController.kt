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
class AppController(val settings: DesktopSettings) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val session = DeviceSession(settings, scope)
    val confirmations = ConfirmationBroker()

    private val _writePolicy = MutableStateFlow(runCatching { WritePolicy.valueOf(settings.writePolicy) }.getOrDefault(WritePolicy.CONFIRM))
    val writePolicy: StateFlow<WritePolicy> = _writePolicy

    val autoRead = AutoReadController(session, scope) { settings.autoRead }
    val guard = WriteGuard(policy = { _writePolicy.value }, prompt = confirmations)
    val tools = McpTools(session, guard)
    val bridge = BridgeServer(McpDispatcher(tools)) { settings.bridgeToken }

    /** Läuft ein Firmware-Update (Bootloader/Laufwerk)? Hält den OTA-Screen offen, obwohl der Repeater getrennt ist. */
    val otaHold = MutableStateFlow(false)

    fun setWritePolicy(p: WritePolicy) { _writePolicy.value = p; settings.writePolicy = p.name }

    fun setBridgeEnabled(on: Boolean) {
        settings.bridgeEnabled = on
        if (on) bridge.start(settings.bridgePort) else { confirmations.denyAll(); bridge.stop() }
    }

    fun start() { autoRead.attach(); if (settings.bridgeEnabled) bridge.start(settings.bridgePort) }

    fun shutdown() {
        autoRead.cancel(silent = true)
        confirmations.denyAll()
        com.meshcore.desktop.transport.BleTransport.shutdownPairing()
        bridge.stop()
        session.close()
        com.meshcore.desktop.settings.LinuxSystemThemeDetector.close()
    }
}
