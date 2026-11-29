package com.meshcore.desktop.session

import com.meshcore.repeater.i18n.tr

/**
 * Übersetzbare Meldung: deutscher Vorlagentext mit `{0}`, `{1}` … (Schlüssel in desktop-i18n.json) plus Argumente.
 * So bleiben Status- und Fehlermeldungen aus der Logik (UF2, DFU, ZIP-Prüfung) übersetzbar, obwohl sie Dateinamen o. Ä. enthalten.
 */
data class Txt(val de: String, val args: List<Any?> = emptyList()) {
    constructor(de: String, vararg a: Any?) : this(de, a.toList())
    /** In der aktiven App-Sprache. */
    fun render(): String = tr(de, *args.toTypedArray())
    /** Deutsch mit eingesetzten Argumenten (Protokoll, Exception-Text). */
    fun plain(): String = args.foldIndexed(de) { i, s, a -> s.replace("{$i}", a?.toString() ?: "") }
    override fun toString(): String = plain()
}
