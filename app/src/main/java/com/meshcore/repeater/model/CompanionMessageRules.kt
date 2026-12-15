package com.meshcore.repeater.model

import com.meshcore.repeater.service.CliReplyTag
import com.meshcore.repeater.service.CompanionProtocol

/**
 * Verlauf der vom Companion entschlüsselten Kanal-/Direktnachrichten (Android v2.0, gleiche Regeln wie Desktop v2.0).
 * Rein und unit-getestet.
 */
object CompanionMessageRules {
    /** Höchstens so viele Nachrichten je Verbindung (älteste fallen heraus). */
    const val MAX_MESSAGES = 500

    /** Kanalnachrichten immer; Direktnachrichten nur als Text – CLI-Antworten von Repeatern (txt_type 1) nicht. */
    fun shouldStore(m: CompanionMessage): Boolean = m.channel || m.txtType != CompanionProtocol.TXT_TYPE_CLI_DATA

    /**
     * Darf eine Direktnachricht an die Remote-CLI-Auswertung gehen? Während der beim Verbinden gepufferte Bestand
     * abgeholt wird ([backlog]), nur die Antwort auf den gerade laufenden, getaggten Befehl – alte Repeater-Antworten
     * dürfen nichts auslösen.
     */
    fun routeToCli(backlog: Boolean, pendingTag: String?, text: String): Boolean =
        !backlog || (pendingTag != null && CliReplyTag.classify(text, pendingTag) == CliReplyTag.Match.CURRENT)

    fun append(list: List<CompanionMessage>, m: CompanionMessage, max: Int = MAX_MESSAGES): List<CompanionMessage> =
        if (!shouldStore(m)) list else (list + m).takeLast(max)

    enum class Filter { ALL, CHANNEL, DIRECT }

    fun filter(list: List<CompanionMessage>, f: Filter, channelIdx: Int? = null): List<CompanionMessage> = list.filter { m ->
        when (f) { Filter.ALL -> true; Filter.CHANNEL -> m.channel; Filter.DIRECT -> !m.channel } && (channelIdx == null || m.channelIdx == channelIdx)
    }

    /** Überschrift einer Nachricht, z. B. „#0 Public · Anna“ oder „Direkt · Bob (a1b2c3d4e5f6)“. */
    fun header(m: CompanionMessage, channels: Map<Int, String>, nameOf: (String) -> String?): String =
        if (m.channel) "#${m.channelIdx}${channels[m.channelIdx]?.let { " $it" } ?: ""}${m.sender?.let { " · $it" } ?: ""}"
        else "Direkt · " + (m.senderPrefix?.let { p -> nameOf(p)?.let { "$it ($p)" } ?: p } ?: "?")

    /** „direkt“, „1 Hop“, „3 Hops“ und ggf. SNR. */
    fun routeText(m: CompanionMessage): String {
        val route = if (m.direct) "direkt" else "${m.hops ?: "?"} ${if (m.hops == 1) "Hop" else "Hops"}"
        val snr = m.snr?.let { " · SNR %+.1f dB".format(java.util.Locale.US, it) } ?: ""
        return route + snr
    }
}
