package com.meshcore.desktop.session

import com.meshcore.repeater.model.FilterDialect
import com.meshcore.repeater.service.CliAutocomplete
import com.meshcore.repeater.ui.screens.cliAutocompleteEntries
import java.util.Locale

/**
 * Befehls-Hilfe der Desktop-CLI-Konsole – dieselbe firmware-geprüfte Datenbasis wie die Android-Konsole
 * (`cliHelpCategories` / `cliAutocompleteEntries` aus CliHelpData.kt, Beschreibungen über i18n.json übersetzt).
 * Rein und unit-getestet (CliConsoleRulesTest).
 */
object CliConsoleRules {

    /** Allgemeine Einträge ohne eigenen Hilfe-Eintrag (`get …`/`set …` stehen dort nur je Variable). */
    private val GENERIC = listOf(
        CliAutocomplete.Entry("get <variable>", "get ", false, "Liest eine Variable des Repeaters aus."),
        CliAutocomplete.Entry("set <variable> <wert>", "set ", false, "Setzt eine Variable des Repeaters.")
    )

    private fun keyOf(e: CliAutocomplete.Entry) = e.insertText.trim().lowercase(Locale.ROOT)

    /** Befehle, die auf diesem Gerät sinnvoll sind (USB-only-Befehle nur bei USB direkt). Filter-Befehle bleiben sichtbar. */
    fun available(usbDirect: Boolean, dialect: FilterDialect = FilterDialect.LEGACY): List<CliAutocomplete.Entry> =
        GENERIC + cliAutocompleteEntries.filter { CliAutocomplete.isAvailable(it, supportsBlacklist = true, supportsWhitelist = true, usbDirect = usbDirect) }
            .map { CliAutocomplete.forDialect(it, dialect) }

    /** Vorschläge beim Tippen (Präfix-Treffer zuerst). */
    fun suggest(input: String, usbDirect: Boolean, limit: Int = 8, dialect: FilterDialect = FilterDialect.LEGACY): List<CliAutocomplete.Entry> =
        CliAutocomplete.suggest(input, available(usbDirect, dialect), limit)

    /**
     * Erklärung zum gerade getippten Befehl: der längste bekannte Befehl, mit dem die Eingabe beginnt
     * (`set advert.interval 120` → `set advert.interval <min>`). null = unbekannt.
     */
    fun explain(input: String, usbDirect: Boolean = true, dialect: FilterDialect = FilterDialect.LEGACY): CliAutocomplete.Entry? {
        val q = input.trim().lowercase(Locale.ROOT).replace(Regex("\\s+"), " ")
        if (q.isEmpty()) return null
        return available(usbDirect, dialect).filter { e -> val k = keyOf(e); k.isNotEmpty() && (q == k || q.startsWith("$k ")) }
            .maxByOrNull { keyOf(it).length }
    }

    /** Gefährlich (Neustart, Werksreset, Firmware, privater Schlüssel …)? Dann vor dem Senden nachfragen. */
    fun isDangerous(command: String): Boolean {
        val q = command.trim().lowercase(Locale.ROOT)
        if (q.startsWith("set prv.key")) return true
        // beide Schreibweisen prüfen, damit auch "dmc RESET" nachfragt
        return cliAutocompleteEntries.filter { it.dangerous }.flatMap { listOf(it, CliAutocomplete.forDialect(it, FilterDialect.DMC)) }
            .any { keyOf(it).let { k -> q == k || q.startsWith("$k ") } }
    }

    /**
     * Ruhige Befehlsliste der Hilfe-Spalte: alle auf dem Gerät sinnvollen Befehle in Hilfe-Reihenfolge, jede Syntax nur
     * einmal, gefiltert nach Befehl oder (übersetzter) Beschreibung.
     */
    fun helpList(filter: String, usbDirect: Boolean, dialect: FilterDialect = FilterDialect.LEGACY, translate: (String) -> String = { it }): List<CliAutocomplete.Entry> {
        val f = filter.trim().lowercase(Locale.ROOT)
        return available(usbDirect, dialect).distinctBy { it.syntax }
            .filter { f.isEmpty() || it.syntax.lowercase(Locale.ROOT).contains(f) || translate(it.description).lowercase(Locale.ROOT).contains(f) }
    }

}

/** Befehlsverlauf der Konsole: ↑ ältere, ↓ neuere Befehle, ganz unten wieder die angefangene Eingabe. */
class CliHistory(private val max: Int = 100) {
    private val items = ArrayList<String>()
    private var idx = -1
    private var draft = ""

    val entries: List<String> get() = items

    fun add(cmd: String) {
        val c = cmd.trim(); if (c.isEmpty()) return
        items.remove(c); items.add(c)
        while (items.size > max) items.removeAt(0)
        idx = -1; draft = ""
    }

    /** ↑: vorheriger Befehl (die aktuelle Eingabe wird gemerkt). null = Verlauf leer. */
    fun up(current: String): String? {
        if (items.isEmpty()) return null
        if (idx < 0) { draft = current; idx = items.lastIndex } else if (idx > 0) idx--
        return items[idx]
    }

    /** ↓: nächster Befehl, nach dem neuesten wieder die gemerkte Eingabe. null = nicht im Verlauf. */
    fun down(): String? {
        if (idx < 0) return null
        idx++
        return if (idx > items.lastIndex) { idx = -1; draft } else items[idx]
    }
}
