package com.meshcore.repeater.i18n

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.json.JSONObject
import java.util.Locale

/*
 * Desktop-Gegenstück zu app/src/main/java/com/meshcore/repeater/i18n/I18n.kt (gleiche Paket- und Funktionsnamen,
 * damit die gemeinsam kompilierten Dateien wie MeshCoreBackup.kt unverändert `tr(...)` aufrufen können).
 * Unterschied: i18n.json kommt aus dem Klassenpfad statt aus Android-Assets (Gradle kopiert die Android-Datei).
 */

/** Reine Sprachcode-Normalisierung (identisch zur Android-App). */
object LanguageCode {
    val SUPPORTED = listOf("de", "en", "nl", "fr")

    fun effective(selected: String?, systemLang: String): String {
        val sel = selected?.trim().orEmpty().takeUnless { it.equals("system", ignoreCase = true) }.orEmpty()
        return sel.ifBlank { systemLang }.lowercase(Locale.ROOT).take(2).let { if (it in SUPPORTED) it else "en" }
    }
}

object I18n {
    /** "de", "en", "nl" oder "fr" – Compose-State, Texte aktualisieren sich beim Sprachwechsel sofort. */
    var language: String by mutableStateOf(systemLanguage())
    private var table: Map<String, Array<String>> = emptyMap()   // de -> [en, nl, fr]

    fun systemLanguage(): String = LanguageCode.effective("", Locale.getDefault().language)

    fun init() {
        if (table.isNotEmpty()) return
        table = try {
            val json = I18n::class.java.getResourceAsStream("/i18n.json")?.use { it.readBytes().toString(Charsets.UTF_8) } ?: "{}"
            parse(json)
        } catch (_: Exception) { emptyMap() }
    }

    /** Zusätzliche Desktop-Texte (Datei desktop-i18n.json) ergänzen die gemeinsame Tabelle. */
    fun initDesktopExtras() {
        val extra = try {
            I18n::class.java.getResourceAsStream("/desktop-i18n.json")?.use { it.readBytes().toString(Charsets.UTF_8) }?.let(::parse)
        } catch (_: Exception) { null } ?: return
        table = table + extra
    }

    private fun parse(json: String): Map<String, Array<String>> {
        val o = JSONObject(json)
        return buildMap {
            for (k in o.keys()) {
                val a = o.getJSONArray(k)
                put(k, Array(3) { i -> a.optString(i, k) })
            }
        }
    }

    fun translate(de: String): String {
        val idx = when (language) { "en" -> 0; "nl" -> 1; "fr" -> 2; else -> return de }
        return table[de]?.get(idx)?.takeIf { it.isNotEmpty() } ?: de
    }
}

/** Übersetzt [de] in die aktive App-Sprache und setzt {0}, {1} … ein. Unbekannte Texte bleiben unverändert. */
fun tr(de: String, vararg args: Any?): String {
    var s = I18n.translate(de)
    args.forEachIndexed { i, a -> s = s.replace("{$i}", a?.toString() ?: "") }
    return s
}
