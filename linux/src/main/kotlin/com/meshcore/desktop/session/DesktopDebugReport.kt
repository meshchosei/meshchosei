package com.meshcore.desktop.session

import com.meshcore.repeater.service.DebugReportBuilder

/**
 * Anonymisierter Debug-Bericht für „Fehler melden“ (Linux). Baut auf dem Geheimnis-Filter der Android-App auf
 * ([DebugReportBuilder.sanitize]: Passwörter, `prv.key`, lange Hex-Ketten, bekannte Geheimnisse) und anonymisiert
 * zusätzlich, was einen Nutzer oder Standort verraten kann:
 *  - Node-/Repeater-Namen → `<Node-1>`, `<Node-2>` … (gleicher Name = gleicher Platzhalter)
 *  - Public-Keys/Key-Präfixe (≥ 12 Hex) → erste 4 Hex + `…`
 *  - Bluetooth-MAC-Adressen → `XX:XX:XX:XX:XX:CF` (nur das letzte Byte bleibt zur Unterscheidung)
 *  - Koordinaten (`set lat/lon`, `get lat/lon`-Antworten, Dezimalgrade) → `[POS]`
 *  - Home-Verzeichnis → `~`
 * Der KI-Brücken-Token und gespeicherte Passwörter kommen als [Input.knownSecrets] und werden wörtlich geschwärzt.
 * Rein und unit-getestet (DesktopDebugReportTest). Der Bericht wird nur auf Klick erzeugt und nie gesendet.
 */
object DesktopDebugReport {
    const val ISSUES_URL = DebugReportBuilder.ISSUES_URL

    data class Input(
        val generatedAt: String,
        val appVersion: String,
        val os: String,
        val java: String,
        val desktop: String,
        val language: String,
        val theme: String,
        val bluetooth: String,
        val bridgeRunning: Boolean,
        val state: SessionState,
        val diagnostics: Map<String, String> = emptyMap(),
        val logs: List<LogEntry> = emptyList(),
        val knownSecrets: Collection<String> = emptyList(),
        val homeDir: String? = System.getProperty("user.home"),
        val maxLogLines: Int = 60
    )

    private val MAC = Regex("""(?i)\b([0-9a-f]{2}[:_-]){5}([0-9a-f]{2})\b""")
    private val HEX_ID = Regex("""(?i)\b[0-9a-f]{12,}\b""")
    private val COORD_CMD = Regex("""(?i)\b((?:set|get)\s+(?:lat|lon))\b(.*)$""")
    private val DECIMAL_DEG = Regex("""(?<![\w.])-?\d{1,3}\.\d{4,}(?![\w.])""")

    /** Namen der bekannten Nodes (Companion, Ziel-Repeater, Kontakte, gelesener `name`) – längste zuerst ersetzen. */
    fun knownNames(s: SessionState): List<String> =
        (listOfNotNull(s.companion?.name, s.target?.name, s.repeaterConfig["name"],
            // BLE-Gerätename im Port („MeshCore-Andreas (AA:BB:…)“) enthält oft den Node-Namen
            s.portLabel?.takeIf { s.transport == com.meshcore.desktop.transport.TransportKind.BLE }?.substringBefore(" (")) + s.contacts.map { it.name })
            .map { it.trim() }.filter { it.length >= 3 }.distinct().sortedByDescending { it.length }

    /** Eine Zeile anonymisieren (nach dem Geheimnis-Filter). */
    fun anonymize(text: String, names: List<String>, home: String?): String {
        var t = text
        names.forEachIndexed { i, n -> t = t.replace(n, "<Node-${i + 1}>") }
        t = MAC.replace(t) { m -> "XX:XX:XX:XX:XX:" + m.groupValues[2].uppercase() }
        t = HEX_ID.replace(t) { m -> m.value.take(4) + "…" }
        t = t.lines().joinToString("\n") { line -> COORD_CMD.find(line)?.let { m -> line.replaceRange(m.range, m.groupValues[1] + " [POS]") } ?: line }
        t = DECIMAL_DEG.replace(t, "[POS]")
        if (!home.isNullOrBlank() && home.length > 1) t = t.replace(home, "~")
        return t
    }

    fun build(i: Input): String {
        val s = i.state
        val names = knownNames(s)
        val secrets = i.knownSecrets.filter { it.length >= 3 }
        fun clean(text: String) = anonymize(DebugReportBuilder.sanitize(text, secrets), names, i.homeDir)
        fun v(text: String?) = clean(text?.ifBlank { null } ?: "—")
        // Protokoll: Funkverkehr (LoRa) weglassen, Geheimnis-Abfragen samt Antwort schwärzen (Android-Logik)
        val relevant = i.logs.filter { it.category != LogEntry.Category.LORA }.takeLast(i.maxLogLines)
        val sanitized = DebugReportBuilder.sanitizeLog(relevant.map { DebugReportBuilder.LogLine(it.text, it.direction == LogEntry.Direction.OUT) }, secrets)
        val fmt = java.text.SimpleDateFormat("HH:mm:ss")
        val logLines = relevant.zip(sanitized).map { (e, l) -> "${fmt.format(java.util.Date(e.timeMs))} ${e.category.name.take(3)} ${anonymize(l.text, names, i.homeDir)}" }

        val sb = StringBuilder()
        sb.appendLine("# meshchōsei Debug-Bericht (${com.meshcore.desktop.Platform.label})")
        sb.appendLine()
        sb.appendLine("_Lokal erstellt am ${i.generatedAt}. Anonymisiert: Namen → `<Node-n>`, Schlüssel gekürzt, MAC/Koordinaten maskiert, Passwörter/Token → `${DebugReportBuilder.REDACTED}`. Bitte vor dem Absenden prüfen._")
        sb.appendLine()
        sb.appendLine("## App & System")
        sb.appendLine("- meshchōsei: ${v(i.appVersion)} (${com.meshcore.desktop.Platform.label}-Desktop)")
        sb.appendLine("- Betriebssystem: ${v(i.os)}")
        sb.appendLine("- Java-Runtime: ${v(i.java)}")
        sb.appendLine("- Desktop: ${v(i.desktop)}")
        sb.appendLine("- Sprache / Design: ${v(i.language)} / ${v(i.theme)}")
        sb.appendLine("- Bluetooth: ${v(i.bluetooth)}")
        sb.appendLine("- KI-Brücke: ${if (i.bridgeRunning) "an" else "aus"}")
        sb.appendLine()
        sb.appendLine("## Verbindung")
        sb.appendLine("- Status: ${if (s.connected) "verbunden" else "getrennt"} · Rolle: ${s.role} · Transport: ${s.transport ?: "—"}")
        sb.appendLine("- Port: ${v(s.portLabel)}")
        s.lastError?.let { sb.appendLine("- Letzter Fehler: ${clean(it)}") }
        sb.appendLine()
        sb.appendLine("## Companion-Node")
        val c = s.companion
        if (c == null) sb.appendLine("- nicht verbunden")
        else {
            sb.appendLine("- Modell: ${v(c.model)}")
            sb.appendLine("- Firmware: ${v(s.companionFirmware ?: DebugReportBuilder.firmwareType(c.firmwareVersion ?: ""))} ${v(c.firmwareVersion)}")
            sb.appendLine("- Build-Datum: ${v(c.buildDate)} · Protokoll: ${c.protocolVersion ?: "—"}")
            sb.appendLine("- Uhr-Abweichung: ${s.companionClockSkewSecs?.let { "$it s" } ?: "—"}")
        }
        sb.appendLine()
        sb.appendLine("## Repeater")
        if (!s.repeaterActive) sb.appendLine("- nicht aktiv (weder USB direkt noch eingeloggt)")
        else {
            sb.appendLine("- Zugang: ${if (s.role == DeviceRole.DIRECT_REPEATER) "USB direkt" else "Remote-Admin über Companion"}")
            val board = i.diagnostics["board"] ?: s.board
            sb.appendLine("- Board: ${v(board)}")
            com.meshcore.repeater.model.BoardDatabase.match(board)?.let { sb.appendLine("- Hardware: ${it.displayName} · ${it.mcu} · ${it.transceiver}") }
            val ver = i.diagnostics["ver"] ?: s.firmware
            sb.appendLine("- Firmware: ${DebugReportBuilder.firmwareType(ver)} ${v(ver)}")
            i.diagnostics["get bootloader.ver"]?.let { sb.appendLine("- Bootloader: ${v(it)}") }
        }
        sb.appendLine()
        sb.appendLine("## Protokoll (letzte ${logLines.size} Zeilen, ohne Funkverkehr)")
        sb.appendLine("```")
        if (logLines.isEmpty()) sb.appendLine("(leer)") else logLines.forEach { sb.appendLine(it.replace("```", "ˋˋˋ")) }
        sb.appendLine("```")
        return sb.toString().trimEnd() + "\n"
    }
}
