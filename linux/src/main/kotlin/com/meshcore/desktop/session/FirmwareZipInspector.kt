package com.meshcore.desktop.session

import org.json.JSONObject
import java.io.File
import java.util.zip.ZipFile

/**
 * Analysiert ein Firmware-`.zip` vor dem nativen USB-Flash ([NordicSerialDfu]): Unterstützt wird nur das
 * **nRF52-DFU-Paket** (`manifest.json` + `.dat` + `.bin`, Legacy-DFU des Adafruit-Bootloaders). Alles andere
 * (z. B. ESP32-Images ohne `manifest.json`) wird mit [UNSUPPORTED] klar abgelehnt.
 */
object FirmwareZipInspector {

    const val UNSUPPORTED = "Nur nRF52-DFU-Pakete (mit manifest.json) und .uf2-Dateien werden direkt unterstützt."

    enum class Kind(val label: String) {
        NRF52_DFU("nRF52 USB-DFU"),
        UNSUPPORTED("Nicht unterstützt"),
    }

    data class NrfInfo(
        /** `application`, `bootloader`, `softdevice` oder `softdevice_bootloader`. */
        val image: String,
        val binFile: String,
        val datFile: String,
        val binBytes: Long,
        val applicationVersion: Long?,
        val deviceType: Int?,
        val softdeviceReq: List<Int>,
        val dfuVersion: Double?,
    ) {
        /** 0xFFFFFFFF = „keine Version“ (Standardwert beim Packen ohne Versionsangabe). */
        val versionText: String? get() = applicationVersion?.takeIf { it != 0xFFFFFFFFL }?.toString()
    }

    data class Inspection(
        val file: File,
        val kind: Kind,
        val entries: List<String>,
        val nrf: NrfInfo? = null,
        /** Ziel-Firmware aus Dateinamen/Manifest (z. B. „wio_tracker_l1_repeater_1.18.2-zephcore“). */
        val firmwareName: String? = null,
        val firmwareVersion: String? = null,
        /** Gründe, warum das Paket nicht geflasht werden kann (übersetzbar). */
        val problems: List<Txt> = emptyList(),
    ) {
        val ok: Boolean get() = kind == Kind.NRF52_DFU && problems.isEmpty()
    }

    sealed class HwCheck {
        object Match : HwCheck()
        /** Board unbekannt – nicht prüfbar. */
        object Unknown : HwCheck()
        data class Mismatch(val message: Txt) : HwCheck()
    }

    // ------------------------------------------------------------------ Analyse

    fun inspect(file: File): Inspection = try {
        ZipFile(file).use { z ->
            val sizes = z.entries().asSequence().filter { !it.isDirectory }.associate { it.name to it.size }
            inspect(file, sizes) { name -> z.getEntry(name)?.let { e -> z.getInputStream(e).use { it.readBytes() } } }
        }
    } catch (e: Exception) {
        Inspection(file, Kind.UNSUPPORTED, emptyList(), problems = listOf(Txt("Kein lesbares ZIP: {0}", e.message ?: e.javaClass.simpleName)))
    }

    /** Kern der Analyse – ohne Dateisystem testbar: [sizes] = Einträge mit Größe, [read] liefert den Inhalt. */
    fun inspect(file: File, sizes: Map<String, Long>, read: (String) -> ByteArray?): Inspection {
        val entries = sizes.keys.sorted()
        val (name, version) = nameAndVersion(file.name)
        val manifest = entries.firstOrNull { base(it).equals("manifest.json", true) }
            ?.let { n -> read(n)?.toString(Charsets.UTF_8)?.let { runCatching { JSONObject(it) }.getOrNull() } }
            ?.optJSONObject("manifest")
            ?: return Inspection(file, Kind.UNSUPPORTED, entries, firmwareName = name, firmwareVersion = version, problems = listOf(Txt(UNSUPPORTED)))
        return inspectNrf(file, entries, sizes, manifest, name, version)
    }

    private fun inspectNrf(file: File, entries: List<String>, sizes: Map<String, Long>, m: JSONObject, name: String?, version: String?): Inspection {
        val problems = mutableListOf<Txt>()
        val image = listOf("application", "softdevice_bootloader", "bootloader", "softdevice").firstOrNull { m.has(it) }
        if (image == null) return Inspection(file, Kind.NRF52_DFU, entries, firmwareName = name, firmwareVersion = version,
            problems = listOf(Txt("manifest.json enthält kein Image (application/bootloader/softdevice)")))
        val img = m.getJSONObject(image)
        val bin = img.optString("bin_file"); val dat = img.optString("dat_file")
        fun present(n: String) = n.isNotEmpty() && entries.any { it == n || base(it) == n }
        if (!present(bin)) problems += Txt("manifest.json verweist auf fehlende Datei „{0}“", bin)
        if (!present(dat)) problems += Txt("manifest.json verweist auf fehlende Datei „{0}“", dat)
        // Bootloader/SoftDevice ersetzen kann ein Board unbrauchbar machen – die App flasht nur die Anwendung
        if (image != "application") problems += Txt("Paket enthält „{0}“ statt einer Anwendung – Bootloader-/SoftDevice-Updates flasht meshchōsei nicht.", image)
        val ip = img.optJSONObject("init_packet_data")
        val appVer = ip?.optLong("application_version", -1)?.takeIf { it >= 0 }
        val sdReq = ip?.optJSONArray("softdevice_req")?.let { a -> (0 until a.length()).map { a.optInt(it) } }.orEmpty()
        val binBytes = sizes.entries.firstOrNull { it.key == bin || base(it.key) == bin }?.value ?: 0L
        if (present(bin) && binBytes <= 0L) problems += Txt("„{0}“ ist leer", bin)
        val info = NrfInfo(image, bin, dat, binBytes, appVer, ip?.optInt("device_type", -1)?.takeIf { it >= 0 }, sdReq,
            m.optDouble("dfu_version").takeIf { !it.isNaN() })
        return Inspection(file, Kind.NRF52_DFU, entries, nrf = info, firmwareName = name,
            firmwareVersion = info.versionText ?: version, problems = problems)
    }

    // ------------------------------------------------------------------ Hardware-Abgleich

    /** Passt das Paket zum verbundenen Board ([boardMcu] aus der BoardDatabase, z. B. „nRF52840“)? */
    fun hardwareCheck(i: Inspection, boardMcu: String?): HwCheck {
        if (i.kind != Kind.NRF52_DFU) return HwCheck.Unknown
        val mcu = boardMcu?.trim()?.takeIf { it.isNotEmpty() && it != "—" } ?: return HwCheck.Unknown
        return if (mcu.contains("nrf52", true)) HwCheck.Match
        else HwCheck.Mismatch(Txt("Das Paket ist für nRF52, angeschlossen ist ein {0}-Board. Nicht flashen!", mcu))
    }

    // ------------------------------------------------------------------ Hilfen

    private fun base(path: String) = path.substringAfterLast('/')

    /** `wio_tracker_l1_repeater_1.18.2-zephcore-BW1_ota.zip` → Name ohne Endung, Version `1.18.2`. */
    fun nameAndVersion(fileName: String): Pair<String?, String?> {
        val stem = fileName.removeSuffix(".zip").removeSuffix(".ZIP").removeSuffix("_ota").ifBlank { null }
        val v = stem?.let { Regex("""(?<![\d.])v?(\d+\.\d+(?:\.\d+)?)""").find(it)?.groupValues?.get(1) }
        return stem to v
    }
}
