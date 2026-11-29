package com.meshcore.repeater.model

/**
 * Eine vom Companion-Node bereits **entschlüsselte** Kanal- oder Direktnachricht aus seiner Offline-Queue
 * (Antwort auf CMD_SYNC_NEXT_MESSAGE: 0x07/0x10 Direkt, 0x08/0x11 Kanal). Rein empfangen – die App sendet nichts.
 *
 * Kanalnachrichten tragen den Absendernamen im Text („Name: Nachricht“, MeshCore-Konvention); [sender]/[body]
 * trennen das, falls vorhanden.
 */
data class CompanionMessage(
    val channel: Boolean,
    /** Kanal-Index (nur Kanalnachrichten). */
    val channelIdx: Int? = null,
    /** 6-Byte-Public-Key-Präfix des Absenders als Hex (nur Direktnachrichten). */
    val senderPrefix: String? = null,
    /** Hops bei Flood-Routing; null = direkt geroutet ([direct]). */
    val hops: Int? = null,
    val direct: Boolean = false,
    /** 0 = Text, 1 = CLI-Daten, 2 = signierter Text. */
    val txtType: Int = 0,
    /** Zeitstempel des Absenders (Unix-Sekunden, Uhr des Absenders – kann falsch gehen). */
    val senderTimestamp: Long = 0L,
    val text: String,
    val snr: Double? = null,
    /** Empfangszeit in der App (Millisekunden). */
    val receivedAtMs: Long = System.currentTimeMillis(),
) {
    val sender: String? get() = if (channel) text.indexOf(": ").takeIf { it in 1..40 }?.let { text.substring(0, it) } else null
    val body: String get() = sender?.let { text.substring(it.length + 2) } ?: text
}
