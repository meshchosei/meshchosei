package com.meshcore.desktop.update

import com.meshcore.desktop.settings.DesktopSettings
import com.meshcore.repeater.service.UpdateCheck
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext

/**
 * Unaufdringliche Update-Prüfung der Desktop-App (v2.0): beim Start einmal im Hintergrund (4 s Timeout) und auf Wunsch
 * unter „Über“. Grundlage ist dieselbe Logik wie in der Android-App ([UpdateCheck], SemVer `2.0` < `2.0.1` < `2.1`).
 *
 * - Offline, Timeout oder kaputte Antwort: still nichts (beim Start), unter „Über“ nur ein ruhiger Hinweis.
 * - Der Hinweis erscheint nur, wenn GitHub eine **neuere** Version als die installierte meldet.
 * - „Später“ blendet ihn für diesen Start aus; „Diese Version überspringen“ merkt sich den Tag dauerhaft
 *   (eine noch neuere Version erscheint wieder).
 * - `MESHCHOSEI_NO_UPDATE_CHECK=1` schaltet die automatische Prüfung ab (CI, Selbsttest, Screenshots).
 */
class UpdateNotifier(
    private val settings: DesktopSettings,
    private val localVersion: String,
    private val fetch: () -> UpdateCheck.ReleaseInfo? = { UpdateCheck.fetchLatest(TIMEOUT_MS, USER_AGENT) },
) {
    enum class Result { NEWER, UP_TO_DATE, UNREACHABLE }

    private val _available = MutableStateFlow<UpdateCheck.ReleaseInfo?>(null)
    /** Neuere Version, die gerade angezeigt werden soll (null = kein Hinweis). */
    val available: StateFlow<UpdateCheck.ReleaseInfo?> = _available

    /** Beim Start: neuere, nicht übersprungene Version → [available]. Fehler bleiben still. */
    suspend fun checkOnStart(): Result = check(respectSkipped = true)

    /** Unter „Über“: zeigt eine neuere Version auch dann, wenn sie früher übersprungen wurde. */
    suspend fun checkNow(): Result = check(respectSkipped = false)

    private suspend fun check(respectSkipped: Boolean): Result {
        val info = withContext(Dispatchers.IO) { runCatching { fetch() }.getOrNull() } ?: return Result.UNREACHABLE
        val newer = UpdateCheck.newerRelease(info, localVersion) ?: return Result.UP_TO_DATE
        if (!(respectSkipped && settings.get(SKIPPED_KEY) == newer.tagName)) _available.value = newer
        return Result.NEWER
    }

    fun dismiss() { _available.value = null }

    fun skip() { _available.value?.let { settings.put(SKIPPED_KEY, it.tagName) }; _available.value = null }

    companion object {
        const val TIMEOUT_MS = 4_000
        const val USER_AGENT = "meshchosei-update-check (Desktop)"
        const val SKIPPED_KEY = "update_skipped_tag"

        fun autoCheckEnabled(env: Map<String, String> = System.getenv()): Boolean = env["MESHCHOSEI_NO_UPDATE_CHECK"] != "1"

        /**
         * Release-Notes (GitHub-Markdown) für die ruhige Anzeige als Text: Überschriften-#, Fett-**, Inline-Code-`
         * und Codeblock-Zäune entfernen, Listenpunkte als „•“; höchstens [maxLines] Zeilen.
         */
        fun plainNotes(md: String, maxLines: Int = 40): String {
            val lines = md.replace("\r", "").lines()
                .filterNot { it.trim().startsWith("```") }
                .map { l ->
                    var t = l.trimEnd()
                    t = t.replace(Regex("^#{1,6}\\s*"), "")
                    t = t.replace(Regex("^(\\s*)[-*]\\s+"), "$1• ")
                    t.replace("**", "").replace("`", "")
                }
                .dropWhile { it.isBlank() }
            val compact = lines.fold(mutableListOf<String>()) { acc, l -> if (!(l.isBlank() && acc.lastOrNull()?.isBlank() == true)) acc += l; acc }
            val cut = compact.take(maxLines)
            return (cut.joinToString("\n").trimEnd() + if (compact.size > maxLines) "\n…" else "")
        }
    }
}
