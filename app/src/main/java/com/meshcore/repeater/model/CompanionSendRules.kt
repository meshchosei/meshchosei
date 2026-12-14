package com.meshcore.repeater.model

/**
 * Regeln für das Senden von Kanal- und Direktnachrichten über die MCP-Brücke (`send_companion_message`),
 * gemeinsam für Android und Desktop. Rein und unit-getestet.
 */
object CompanionSendRules {
    /** Obergrenze in Zeichen (Unicode-Codepunkte, ein Emoji zählt als eins). */
    const val MAX_CHARS = 120

    /** Firmware `MAX_TEXT_LEN` (MeshCore/ZephCore): Byte UTF-8, bei Kanälen einschließlich „Node-Name: “. */
    const val MAX_TEXT_BYTES = 160

    /** Längster Node-Name (Byte) – Annahme, solange der eigene Name noch nicht bekannt ist. */
    private const val MAX_NAME_BYTES = 31

    private const val TYPE_CHAT = 1
    private const val TYPE_ROOM = 3

    /**
     * Grund für die Ablehnung oder null. Zu lange Texte werden nie gekürzt: Die Firmware würde Kanalnachrichten
     * stillschweigend abschneiden.
     */
    fun textProblem(text: String, channel: Boolean, nodeName: String?): String? {
        if (text.isBlank()) return "Nachrichtentext ist leer."
        if (text.any { it.isISOControl() }) return "Nachrichtentext darf keine Zeilenumbrüche oder Steuerzeichen enthalten."
        val chars = text.codePointCount(0, text.length)
        if (chars > MAX_CHARS) return "Nachricht zu lang: $chars Zeichen, erlaubt sind höchstens $MAX_CHARS."
        val prefix = if (!channel) 0 else (nodeName?.takeIf { it.isNotEmpty() }?.toByteArray(Charsets.UTF_8)?.size ?: MAX_NAME_BYTES) + 2
        val bytes = text.toByteArray(Charsets.UTF_8).size
        val max = MAX_TEXT_BYTES - prefix
        if (bytes > max) return "Nachricht zu lang: $bytes Byte (UTF-8), erlaubt sind hier höchstens $max Byte" +
            (if (channel) " (der Node stellt seinen Namen voran)." else ".")
        return null
    }

    sealed class Target {
        data class Channel(val index: Int, val name: String) : Target()
        data class Direct(val contact: MeshContact) : Target()
        data class Invalid(val reason: String) : Target()
    }

    /**
     * Ziel bestimmen: genau eines von [channel] (Name wie „#test“ oder Index) und [recipient] (Kontaktname oder
     * Public-Key-Anfang, mind. 4 Hex-Zeichen). Mehrdeutige Angaben werden abgelehnt statt geraten.
     */
    fun resolve(channel: String?, recipient: String?, channelNames: Map<Int, String>, contacts: List<MeshContact>): Target {
        val ch = channel?.trim().orEmpty()
        val to = recipient?.trim().orEmpty()
        if (ch.isEmpty() == to.isEmpty()) return Target.Invalid("Genau eines angeben: „channel“ (Kanal) oder „recipient“ (Direktnachricht).")
        return if (ch.isNotEmpty()) resolveChannel(ch, channelNames) else resolveContact(to, contacts)
    }

    private fun resolveChannel(ch: String, names: Map<Int, String>): Target {
        val known = names.toSortedMap().entries.joinToString(", ") { "${it.value} (${it.key})" }.ifEmpty { "keine" }
        val byName = names.filterValues { it.equals(ch, ignoreCase = true) }.keys
        if (byName.size > 1) return Target.Invalid("Kanalname „$ch“ ist mehrfach belegt – bitte den Index angeben (${byName.sorted().joinToString()}).")
        val idx = byName.singleOrNull() ?: ch.toIntOrNull()?.takeIf { it in names }
            ?: return Target.Invalid("Kanal „$ch“ ist auf dem Node nicht eingerichtet. Bekannte Kanäle: $known.")
        return Target.Channel(idx, names.getValue(idx))
    }

    private fun resolveContact(to: String, contacts: List<MeshContact>): Target {
        var hits = contacts.filter { it.name.equals(to, ignoreCase = true) }
        if (hits.isEmpty() && to.length >= 4 && to.all { it.isDigit() || it.lowercaseChar() in 'a'..'f' })
            hits = contacts.filter { it.pubKeyHex.startsWith(to, ignoreCase = true) }
        if (hits.isEmpty()) return Target.Invalid("Kontakt „$to“ ist dem Node nicht bekannt (siehe get_companion_contacts).")
        val usable = hits.filter { it.type == TYPE_CHAT || it.type == TYPE_ROOM }
        if (usable.isEmpty()) return Target.Invalid("„$to“ ist kein Chat- oder Room-Kontakt – Direktnachrichten dorthin sind gesperrt.")
        val c = usable.singleOrNull() ?: return Target.Invalid(
            "„$to“ ist mehrdeutig – bitte den Public-Key-Anfang angeben: ${usable.joinToString(", ") { "${it.name} (${it.pubKeyHex.take(12)})" }}.")
        return Target.Direct(c)
    }
}
