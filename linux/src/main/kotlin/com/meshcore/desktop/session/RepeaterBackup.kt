package com.meshcore.desktop.session

import com.meshcore.desktop.AppVersion
import com.meshcore.repeater.service.MeshCoreBackup
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.time.Instant
import java.util.Date
import java.util.Locale

/**
 * Backup & Restore des **Repeaters** (nie des Companion-Nodes):
 *  - Ziel ist immer der per USB direkt verbundene bzw. per Remote-Admin eingeloggte Repeater ([target]).
 *    Ohne aktiven Repeater wird nichts gelesen oder geschrieben – insbesondere läuft kein Befehl als lokale
 *    Companion-CLI.
 *  - Remote: Der per `get public.key` gelesene Schlüssel muss zum eingeloggten Repeater passen, sonst Abbruch.
 *  - JSON = MeshCore-/PEmesh-Format (`vars`, `regions`) plus Block `meta` (Name, Public Key, Board, Firmware,
 *    Zeitstempel, Verbindungsart). Ältere Leser ignorieren `meta`. Privater Schlüssel nie, Gast-Passwort als "XXX".
 *  - Restore: Diff gegen die aktuellen Repeater-Werte, nur Abweichungen werden gesendet (Funk/Leistung zuletzt).
 */
object RepeaterBackup {

    data class Target(val name: String, val pubKeyHex: String?, val remote: Boolean, val via: String?) {
        val shortKey: String get() = pubKeyHex?.take(12)?.lowercase() ?: "—"
    }

    fun target(s: SessionState): Target? = when {
        !s.repeaterActive -> null
        s.role == DeviceRole.COMPANION -> s.target?.let { Target(s.repeaterConfig["name"] ?: it.name, it.pubKeyHex.lowercase(), true, s.companion?.name?.ifBlank { null } ?: s.portLabel) }
        else -> Target(s.repeaterConfig["name"] ?: s.portLabel ?: "Repeater", s.repeaterConfig["public.key"]?.lowercase(), false, s.portLabel)
    }

    private val PUBKEY = Regex("^[0-9a-fA-F]{64}$")

    /** Liest alle Variablen, Regionen und Metadaten vom aktiven Repeater und liefert das JSON-Backup. */
    suspend fun export(b: MeshBackend, nowMs: Long = System.currentTimeMillis(), onProgress: (String) -> Unit = {}): String {
        val t = target(b.state.value) ?: throw IllegalStateException("Kein Repeater aktiv – Backup nur vom per USB verbundenen oder eingeloggten Repeater.")

        suspend fun get(cmd: String): String? {
            val now = target(b.state.value) ?: throw IllegalStateException("Repeater nicht mehr aktiv – Backup abgebrochen.")
            if (t.remote && now.pubKeyHex != t.pubKeyHex) throw IllegalStateException("Repeater hat während des Backups gewechselt – Backup abgebrochen.")
            onProgress(cmd)
            return b.runCli(cmd).takeIf { it.ok }?.reply
        }

        // Identität zuerst: im Remote-Modus muss die Antwort vom eingeloggten Repeater stammen
        val pub = get("get public.key")?.trim()?.takeIf { PUBKEY.matches(it) }?.lowercase()
        if (t.remote && pub != null && t.pubKeyHex != null && pub != t.pubKeyHex) {
            throw IllegalStateException("Public Key der Antwort (${pub.take(12)}…) passt nicht zum eingeloggten Repeater (${t.shortKey}…) – Backup abgebrochen.")
        }
        val firmware = get("ver")
        val board = get("board")

        val vars = LinkedHashMap<String, Any>()
        for (def in MeshCoreBackup.VARS) {
            if (def.sensitivity == MeshCoreBackup.Sensitivity.PRIVATE_KEY) continue
            val reply = get("get ${def.key}") ?: continue
            if (def.sensitivity == MeshCoreBackup.Sensitivity.GUEST_PASSWORD) { vars[def.key] = "XXX"; continue }
            MeshCoreBackup.replyToJson(def, reply)?.let { vars[def.key] = it }
        }
        val region = get("region")
        val (regions, home) = if (region != null) MeshCoreBackup.parseRegionTree(region.lines()) else (null to null)

        val acl = if (!t.remote) get("get acl")?.let { MeshCoreBackup.parseAcl(it.lines()) } else null   // nur per USB lesbar
        val root = JSONObject(MeshCoreBackup.buildJson(vars, regions, home, null, null, acl))
        root.put("meta", JSONObject()
            .put("type", "repeater")
            .put("repeater_name", (vars["name"] as? String) ?: t.name)
            .put("public_key", pub ?: t.pubKeyHex ?: JSONObject.NULL)
            .put("board", board ?: JSONObject.NULL)
            .put("firmware", firmware ?: JSONObject.NULL)
            .put("connection", if (t.remote) "remote_admin" else "usb_direct")
            .put("via", t.via ?: JSONObject.NULL)
            .put("created", Instant.ofEpochMilli(nowMs).toString())
            .put("app", "meshchosei ${AppVersion.NAME} linux"))
        return root.toString(2)
    }

    /** `meshcore-repeater-<Name>-<Key8>-<yyyyMMdd-HHmm>.json` */
    fun fileName(t: Target?, nowMs: Long = System.currentTimeMillis()): String {
        val name = (t?.name ?: "repeater").replace(Regex("[^A-Za-z0-9_-]+"), "_").trim('_').ifEmpty { "repeater" }.take(32)
        val key = t?.pubKeyHex?.take(8)?.let { "-$it" } ?: ""
        return "meshcore-repeater-$name$key-${SimpleDateFormat("yyyyMMdd-HHmm", Locale.ROOT).format(Date(nowMs))}.json"
    }

    // ---------------------------------------------------------------- Restore

    data class DiffRow(val key: String, val current: String?, val new: String, val command: String)

    data class RestorePlan(
        val target: Target,
        /** Geänderte Variablen (Vorschau), in Sende-Reihenfolge. */
        val changes: List<DiffRow>,
        /** Weitere Befehle ohne Variablen-Vergleich (Regionen). */
        val otherCommands: List<String>,
        val unchanged: Int,
        val skippedPlaceholders: List<String>,
        val backupName: String?,
        val backupKey: String?
    ) {
        /** Backup stammt laut `meta` von einem anderen Repeater (Vorlage/Template ist erlaubt, aber Warnung). */
        val fromOtherRepeater: Boolean get() = backupKey != null && target.pubKeyHex != null && !backupKey.equals(target.pubKeyHex, true)
        val commands: List<String> get() {
            val late = setOf("tx", "radio")
            val early = changes.filter { it.key !in late }.map { it.command }
            val tail = listOf("tx", "radio").mapNotNull { k -> changes.firstOrNull { it.key == k }?.command }
            return early + otherCommands + tail
        }
    }

    /**
     * Plant den Restore auf den aktiven Repeater: liest die aktuellen Werte (gecachte Werte aus dem Einlesen werden
     * genutzt, fehlende per `get`) und behält nur Abweichungen. Privater Schlüssel und Gast-Passwort werden nie
     * eingespielt.
     */
    suspend fun planRestore(b: MeshBackend, json: String, onProgress: (String) -> Unit = {}): RestorePlan {
        val t = target(b.state.value) ?: throw IllegalStateException("Kein Repeater aktiv – Restore nur auf den per USB verbundenen oder eingeloggten Repeater.")
        val plan = MeshCoreBackup.parse(json)
        val meta = runCatching { JSONObject(json).optJSONObject("meta") }.getOrNull()
        val cmds = plan.commands(includePrivateKey = false, includeGuestPassword = false)
        val setCmds = cmds.filter { it.startsWith("set ") }
        val current = HashMap(b.state.value.repeaterConfig)
        for (c in setCmds) {
            val key = c.removePrefix("set ").substringBefore(' ')
            if (key !in current) { onProgress("get $key"); b.runCli("get $key").takeIf { it.ok }?.reply?.let { current[key] = it } }
        }
        val (remaining, skipped) = MeshCoreBackup.withoutUnchanged(cmds, current)
        val rows = remaining.filter { it.startsWith("set ") }.map { c ->
            val key = c.removePrefix("set ").substringBefore(' ')
            DiffRow(key, current[key], c.removePrefix("set ").substringAfter(' ', ""), c)
        }
        return RestorePlan(
            target = t,
            changes = rows,
            otherCommands = remaining.filterNot { it.startsWith("set ") },
            unchanged = skipped,
            skippedPlaceholders = plan.vars.filter { it.state != MeshCoreBackup.ItemState.APPLY || it.sensitivity != MeshCoreBackup.Sensitivity.NONE }.map { it.key },
            backupName = meta?.optString("repeater_name")?.ifBlank { null } ?: (JSONObject(json).optJSONObject("vars")?.optString("name")?.ifBlank { null }),
            backupKey = meta?.optString("public_key")?.takeIf { PUBKEY.matches(it) }?.lowercase()
        )
    }

    data class ApplyResult(val ok: List<String>, val failed: List<Pair<String, String>>)

    /** Sendet die Befehle nacheinander an den aktiven Repeater; bricht ab, wenn der Repeater nicht mehr aktiv ist. */
    suspend fun apply(b: MeshBackend, plan: RestorePlan, onProgress: (Int, Int, String) -> Unit = { _, _, _ -> }): ApplyResult {
        val ok = mutableListOf<String>(); val failed = mutableListOf<Pair<String, String>>()
        val cmds = plan.commands
        for ((i, c) in cmds.withIndex()) {
            val now = target(b.state.value)
            if (now == null || (plan.target.pubKeyHex != null && now.pubKeyHex != null && now.pubKeyHex != plan.target.pubKeyHex)) {
                failed += c to "Repeater nicht mehr aktiv"; break
            }
            onProgress(i, cmds.size, c)
            val r = b.runCli(c)
            if (r.ok) ok += c else failed += c to (r.error ?: "keine Antwort")
        }
        return ApplyResult(ok, failed)
    }
}
