package com.meshcore.desktop.session

import kotlinx.coroutines.delay
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.StandardOpenOption

/**
 * UF2-Bootloader-Laufwerke finden und eine `.uf2`-Datei direkt darauf flashen.
 *
 * Ablauf: Datei blockweise per [FileChannel] kopieren → `force(true)` + `sync` → warten, bis sich das Laufwerk
 * selbst abmeldet (der Bootloader schreibt den Flash und startet neu).
 */
object Uf2Flasher {

    /** Erkanntes UF2-Laufwerk mit den Angaben aus `INFO_UF2.TXT`. */
    data class Uf2Drive(val root: File, val model: String?, val boardId: String?, val bootloader: String?) {
        val label: String get() = listOfNotNull(model, boardId?.let { "Board-ID $it" }).joinToString(" · ").ifEmpty { root.name.ifEmpty { root.path } }
    }

    /** Wurzeln, unter denen Desktop-Umgebungen Wechseldatenträger einhängen. */
    val DEFAULT_ROOTS = listOf(File("/media"), File("/run/media"), File("/mnt"))

    /** `INFO_UF2.TXT` → Model / Board-ID / Bootloader-Zeile (erste Zeile, z. B. „UF2 Bootloader 0.9.2 …“). */
    fun parseInfo(root: File, text: String): Uf2Drive {
        fun field(name: String) = text.lineSequence().map { it.trim() }
            .firstOrNull { it.startsWith("$name:", ignoreCase = true) }?.substringAfter(':')?.trim()?.ifEmpty { null }
        val bl = text.lineSequence().map { it.trim() }.firstOrNull { it.startsWith("UF2 Bootloader", true) }
        return Uf2Drive(root, field("Model"), field("Board-ID"), bl)
    }

    /** Liest `INFO_UF2.TXT` im Stammverzeichnis von [dir]; null, wenn es kein UF2-Laufwerk ist. */
    fun probe(dir: File): Uf2Drive? {
        val info = File(dir, "INFO_UF2.TXT")
        if (!info.isFile) return null
        return parseInfo(dir, runCatching { info.readText() }.getOrDefault(""))
    }

    /** Dateisysteme eines UF2-Bootloader-Laufwerks (FAT12/16). */
    val FAT_TYPES = setOf("vfat", "msdos", "fat")

    /** Oktal-Escapes in `/proc/mounts` (`\040` Leerzeichen, `\011` Tab, `\134` Backslash). */
    private fun unescapeMount(p: String) = Regex("""\\([0-7]{3})""").replace(p) { it.groupValues[1].toInt(8).toChar().toString() }

    /**
     * FAT-Mountpunkte unter [roots] aus `/proc/mounts`. Netz- und FUSE-Freigaben (z. B. `/mnt/bunker`) und normale
     * Datenträger werden nie durchsucht – das hielt früher bei hängender Netzfreigabe die Suche an.
     */
    fun fatMounts(procMounts: String, roots: List<File> = DEFAULT_ROOTS): List<File> = procMounts.lineSequence().mapNotNull { l ->
        val p = l.trim().split(Regex("\\s+"))
        if (p.size < 3 || p[2].lowercase() !in FAT_TYPES) return@mapNotNull null
        val mp = unescapeMount(p[1])
        mp.takeIf { m -> roots.any { r -> m.startsWith(r.path.trimEnd('/') + "/") } }?.let(::File)
    }.distinctBy { it.path }.toList()

    /** Alle eingehängten UF2-Bootloader-Laufwerke (FAT-Mountpunkt mit `INFO_UF2.TXT` im Stammverzeichnis). */
    fun scan(
        procMounts: String = runCatching { File("/proc/mounts").readText() }.getOrDefault(""),
        roots: List<File> = DEFAULT_ROOTS,
    ): List<Uf2Drive> = fatMounts(procMounts, roots).mapNotNull { runCatching { probe(it) }.getOrNull() }

    // ------------------------------------------------------------------ Windows: Laufwerksbuchstaben

    /** Laufwerksbuchstaben, die nach UF2-Laufwerken durchsucht werden (A:/B: Diskette, C: System bleiben außen vor). */
    val WINDOWS_LETTERS = 'D'..'Z'

    /** Windows-Wurzeln `D:\` … `Z:\` aus [roots] (Standard [File.listRoots]). */
    fun windowsDriveRoots(roots: List<File>): List<File> = roots.filter { r ->
        val p = r.path
        p.length in 2..3 && p[1] == ':' && p[0].uppercaseChar() in WINDOWS_LETTERS
    }

    /** UF2-Laufwerke unter Windows: jede Wurzel D:\ … Z:\ mit `INFO_UF2.TXT` – ohne /proc/mounts, lsblk oder udisksctl. */
    fun scanWindows(roots: List<File> = File.listRoots()?.toList().orEmpty()): List<Uf2Drive> =
        windowsDriveRoots(roots).mapNotNull { runCatching { probe(it) }.getOrNull() }

    /** Plattformgerechte Suche: Windows Laufwerksbuchstaben, Linux FAT-Mounts aus /proc/mounts. */
    fun scanSystem(windows: Boolean = com.meshcore.desktop.Platform.windows): List<Uf2Drive> = if (windows) scanWindows() else scan()

    /** Automatisches Einhängen gibt es nur unter Linux (udisks); Windows bindet USB-Laufwerke selbst ein. */
    fun autoMountSystem(failed: MutableSet<String>, windows: Boolean = com.meshcore.desktop.Platform.windows): List<File> =
        if (windows) emptyList() else autoMountBootDevices(failed = failed)

    // ------------------------------------------------------------------ Automatisch einhängen (udisksctl)

    /** Noch nicht eingehängtes Bootloader-Blockgerät (aus `lsblk`). */
    data class BootDevice(val device: String, val label: String)

    /** Bekannte UF2-Bootloader-Laufwerksnamen: Adafruit/nRF52 (`…BOOT`, z. B. NRF52BOOT, FTHR840BOOT, XIAO-SENSE), RP2040 (`RPI-RP2`). */
    fun isBootLabel(label: String?): Boolean {
        val l = label?.trim()?.uppercase() ?: return false
        return l.endsWith("BOOT") || l == "RPI-RP2" || l == "RP2350" || l.startsWith("XIAO")
    }

    /**
     * `lsblk -J -p -o NAME,LABEL,FSTYPE,MOUNTPOINT,TRAN,HOTPLUG,RM` → FAT-Geräte mit Bootloader-Namen, die per USB
     * angeschlossen (bzw. Wechseldatenträger) und noch nicht eingehängt sind. Interne Platten werden nie angefasst.
     */
    fun unmountedBootDevices(lsblkJson: String): List<BootDevice> {
        val out = mutableListOf<BootDevice>()
        fun walk(arr: org.json.JSONArray?, parentUsb: Boolean) {
            if (arr == null) return
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val usb = parentUsb || o.optString("tran") == "usb" || o.optBoolean("hotplug") || o.optBoolean("rm")
                val label = o.optString("label").takeIf { !o.isNull("label") }
                val mounted = !o.isNull("mountpoint") && o.optString("mountpoint").isNotEmpty()
                if (usb && !mounted && o.optString("fstype").lowercase() in FAT_TYPES && isBootLabel(label))
                    out += BootDevice(o.getString("name"), label!!)
                walk(o.optJSONArray("children"), usb)
            }
        }
        runCatching { walk(org.json.JSONObject(lsblkJson).optJSONArray("blockdevices"), false) }
        return out
    }

    /** `udisksctl mount`: „Mounted /dev/sdb at /media/user/NRF52BOOT“ (auch mit Punkt am Ende) → Mountpunkt. */
    fun parseUdisksMount(output: String): String? =
        Regex("""Mounted\s+\S+\s+at\s+(.+?)\.?\s*$""", RegexOption.MULTILINE).find(output.trim())?.groupValues?.get(1)?.trim()

    /** Befehl ausführen (stdout+stderr, Exit-Code); null, wenn das Programm fehlt. */
    val runCommand: (List<String>) -> Pair<Int, String>? = { cmd ->
        runCatching {
            val p = ProcessBuilder(cmd).redirectErrorStream(true).start()
            val text = p.inputStream.bufferedReader().readText()
            if (!p.waitFor(15, java.util.concurrent.TimeUnit.SECONDS)) { p.destroyForcibly(); null } else p.exitValue() to text
        }.getOrNull()
    }

    /**
     * Noch nicht eingehängte Bootloader-Laufwerke ohne root einhängen: `udisksctl mount -b <dev> --no-user-interaction`
     * (Polkit erlaubt das für die angemeldete Sitzung). [failed] merkt gescheiterte Geräte (kein Versuch alle 2 s; nach
     * Abziehen vergessen). Rückgabe: neue Mountpunkte. Fehlt `udisksctl`/`lsblk`, passiert nichts.
     */
    fun autoMountBootDevices(run: (List<String>) -> Pair<Int, String>? = runCommand, failed: MutableSet<String> = mutableSetOf()): List<File> {
        val lsblk = run(listOf("lsblk", "-J", "-p", "-o", "NAME,LABEL,FSTYPE,MOUNTPOINT,TRAN,HOTPLUG,RM"))?.takeIf { it.first == 0 }?.second ?: return emptyList()
        val candidates = unmountedBootDevices(lsblk)
        // Abgezogene Geräte vergessen: nach erneutem Anstecken wieder versuchen
        failed.retainAll(candidates.map { it.device }.toSet())
        return candidates.filter { it.device !in failed }.mapNotNull { d ->
            val r = run(listOf("udisksctl", "mount", "-b", d.device, "--no-user-interaction"))
            val mp = r?.takeIf { it.first == 0 }?.second?.let(::parseUdisksMount)
            if (mp == null) failed += d.device
            mp?.let(::File)
        }
    }

    /** Fortschritt eines Flash-Vorgangs. */
    sealed class Progress {
        data class Copying(val written: Long, val total: Long) : Progress() {
            val percent: Int get() = if (total <= 0) 100 else ((written * 100) / total).toInt()
        }
        object Syncing : Progress()
        object WaitingForReboot : Progress()
    }

    sealed class Result {
        /** Kopiert und Laufwerk hat sich abgemeldet → Repeater startet neu. */
        object Done : Result()
        /** Kopiert, aber das Laufwerk blieb eingehängt (z. B. falsche Familie, der Bootloader ignoriert die Datei). */
        object StillMounted : Result()
        data class Failed(val reason: Txt) : Result()
    }

    /** Ruft das System-`sync` auf (Dateisystempuffer leeren); Fehler werden ignoriert. Windows: `force(true)` genügt. */
    val systemSync: () -> Unit = {
        if (!com.meshcore.desktop.Platform.windows) runCatching { ProcessBuilder("sync").redirectErrorStream(true).start().waitFor() }
    }

    /**
     * Kopiert [uf2] als `firmware.uf2` auf [drive] und wartet danach (bis [rebootTimeoutMs]), bis
     * [isMounted] false meldet. Verschwindet das Laufwerk schon während des Schreibens, gilt das als Erfolg,
     * sofern bereits alles übergeben wurde – der Bootloader startet oft vor dem Schließen neu.
     */
    suspend fun flash(
        uf2: File,
        drive: File,
        onProgress: (Progress) -> Unit = {},
        sync: () -> Unit = systemSync,
        isMounted: (File) -> Boolean = { File(it, "INFO_UF2.TXT").exists() },
        rebootTimeoutMs: Long = 30_000,
        pollMs: Long = 500,
        chunk: Int = 16 * 1024,
    ): Result {
        val total = uf2.length()
        if (total <= 0) return Result.Failed(Txt("Leere Datei"))
        val target = File(drive, "firmware.uf2")
        var written = 0L
        try {
            FileChannel.open(uf2.toPath(), StandardOpenOption.READ).use { src ->
                FileChannel.open(target.toPath(), StandardOpenOption.CREATE, StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING).use { dst ->
                    val buf = ByteBuffer.allocate(chunk)
                    onProgress(Progress.Copying(0, total))
                    while (true) {
                        buf.clear()
                        if (src.read(buf) < 0) break
                        buf.flip()
                        while (buf.hasRemaining()) written += dst.write(buf)
                        onProgress(Progress.Copying(written, total))
                    }
                    onProgress(Progress.Syncing)
                    dst.force(true)
                }
            }
        } catch (e: IOException) {
            // Laufwerk weg, nachdem (fast) alles geschrieben war → Bootloader hat übernommen
            if (!isMounted(drive) && written >= total) return Result.Done
            if (!isMounted(drive)) return Result.Failed(Txt("Laufwerk während des Kopierens verschwunden ({0} %)", written * 100 / total))
            return Result.Failed(Txt("{0}", e.message ?: e.javaClass.simpleName))
        }
        sync()
        onProgress(Progress.WaitingForReboot)
        var waited = 0L
        while (waited < rebootTimeoutMs) {
            if (!isMounted(drive)) return Result.Done
            delay(pollMs); waited += pollMs
        }
        return if (isMounted(drive)) Result.StillMounted else Result.Done
    }

    /** Startverzeichnis der Dateiauswahl: zuletzt genutzt → `~/Downloads` → Home. */
    fun initialDirectory(lastDir: String?, home: File = File(System.getProperty("user.home"))): File =
        lastDir?.let(::File)?.takeIf { it.isDirectory }
            ?: File(home, "Downloads").takeIf { it.isDirectory }
            ?: home
}
