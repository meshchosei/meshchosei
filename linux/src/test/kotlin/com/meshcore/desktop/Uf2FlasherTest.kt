package com.meshcore.desktop

import com.meshcore.desktop.session.Uf2Flasher
import com.meshcore.desktop.session.Uf2Flasher.Progress
import com.meshcore.desktop.session.Uf2Flasher.Result
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

/** UF2-Laufwerk erkennen (INFO_UF2.TXT in /media, /run/media, /mnt) und .uf2 direkt flashen (Kopieren, force/sync, Abmelden). */
class Uf2FlasherTest {
    @get:Rule val tmp = TemporaryFolder()

    private val info = "UF2 Bootloader 0.9.2 lib/nrfx (v2.0.0) lib/tinyusb (0.12.0-145-g9775e7691)\r\n" +
        "Model: Seeed Wio Tracker L1\r\nBoard-ID: nRF52840-WioL1-v1\r\nDate: Dec 12 2024\r\n"

    private fun drive(vararg path: String, text: String = info): File =
        tmp.newFolder(*path).also { File(it, "INFO_UF2.TXT").writeText(text) }

    @Test fun parsesModelBoardIdAndBootloaderLine() {
        val d = Uf2Flasher.parseInfo(File("/media/x/WIO"), info)
        assertEquals("Seeed Wio Tracker L1", d.model)
        assertEquals("nRF52840-WioL1-v1", d.boardId)
        assertTrue(d.bootloader!!.startsWith("UF2 Bootloader 0.9.2"))
        assertEquals("Seeed Wio Tracker L1 · Board-ID nRF52840-WioL1-v1", d.label)
        // Fehlende/leere Felder, andere Schreibweise
        val e = Uf2Flasher.parseInfo(File("/mnt/NRF52BOOT"), "model:  RAK4631 \nBoard-ID:\n")
        assertEquals("RAK4631", e.model); assertNull(e.boardId); assertNull(e.bootloader)
        assertEquals("NRF52BOOT", Uf2Flasher.parseInfo(File("/mnt/NRF52BOOT"), "").label)
    }

    @Test fun probeNeedsInfoFileInRoot() {
        val ok = drive("a", "WIO")
        val nested = tmp.newFolder("b", "STICK", "sub"); File(nested, "INFO_UF2.TXT").writeText(info)
        assertEquals("nRF52840-WioL1-v1", Uf2Flasher.probe(ok)!!.boardId)
        assertNull(Uf2Flasher.probe(nested.parentFile))
        assertNull(Uf2Flasher.probe(File(tmp.root, "fehlt")))
    }

    private fun esc(f: File) = f.absolutePath.replace(" ", "\\040")

    @Test fun scansFatMountsUnderMediaRunMediaAndMnt() {
        org.junit.Assume.assumeTrue("/proc/mounts gibt es nur unter Linux", Platform.linux)
        val media = File(tmp.root, "media"); val runMedia = File(tmp.root, "run/media"); val mnt = File(tmp.root, "mnt")
        val wio = drive("media", "andreas", "WIO BOOT")
        val stick = tmp.newFolder("media", "andreas", "USBSTICK")
        val rak = drive("run", "media", "andreas", "RAK4631", text = "Model: RAK4631\nBoard-ID: nRF52840-RAK4631\n")
        val t1000 = drive("mnt", "NRF52BOOT", text = "Board-ID: nRF52840-T1000-E\n")
        val mounts = "/dev/sda1 / ext4 rw 0 0\n" +
            "/dev/sdb ${esc(wio)} vfat rw,nosuid 0 0\n/dev/sdc ${esc(stick)} vfat rw 0 0\n" +
            "/dev/sdd ${esc(rak)} msdos rw 0 0\n/dev/sde ${esc(t1000)} vfat rw 0 0\n" +
            "/dev/sdf ${esc(wio)} vfat rw 0 0\n"                                 // doppelt eingehängt → einmal
        val found = Uf2Flasher.scan(mounts, listOf(media, runMedia, mnt))
        assertEquals(listOf("WIO BOOT", "RAK4631", "NRF52BOOT"), found.map { it.root.name })
        assertEquals("nRF52840-RAK4631", found.first { it.root.name == "RAK4631" }.boardId)
        assertTrue(Uf2Flasher.scan("", listOf(media)).isEmpty())
    }

    /** Netz-/FUSE-Freigaben (z. B. /mnt/bunker) und normale Datenträger werden nie angefasst – auch nicht mit INFO_UF2.TXT. */
    @Test fun ignoresNetworkFuseAndNonFatMounts() {
        org.junit.Assume.assumeTrue("/proc/mounts gibt es nur unter Linux", Platform.linux)
        val mnt = File(tmp.root, "mnt")
        val bunker = drive("mnt", "bunker")                     // läge eine INFO_UF2.TXT dort – trotzdem ignorieren
        val ext = drive("mnt", "daten")
        val outside = drive("home", "x")
        val mounts = "sshfs#nas: ${esc(bunker)} fuse.sshfs rw 0 0\n/dev/sdg ${esc(ext)} ext4 rw 0 0\n/dev/sdh ${esc(outside)} vfat rw 0 0\n"
        assertTrue(Uf2Flasher.scan(mounts, listOf(mnt)).isEmpty())
        assertEquals(listOf("/media/u/WIO BOOT"), Uf2Flasher.fatMounts("/dev/sdb /media/u/WIO\\040BOOT vfat rw 0 0", listOf(File("/media"))).map { it.path })
        // Präfix muss ein ganzer Pfadteil sein: /mediaX gehört nicht zu /media
        assertTrue(Uf2Flasher.fatMounts("/dev/sdb /mediaX/a vfat rw 0 0", listOf(File("/media"))).isEmpty())
    }

    @Test fun initialDirectoryPrefersLastThenDownloads() {
        val home = tmp.newFolder("home")
        assertEquals(home, Uf2Flasher.initialDirectory(null, home))
        val dl = File(home, "Downloads").also { it.mkdirs() }
        assertEquals(dl, Uf2Flasher.initialDirectory(null, home))
        assertEquals(dl, Uf2Flasher.initialDirectory("/gibt/es/nicht", home))
        val last = tmp.newFolder("fw")
        assertEquals(last, Uf2Flasher.initialDirectory(last.absolutePath, home))
    }

    private fun uf2File(size: Int): File = File(tmp.root, "fw.uf2").also { f -> f.writeBytes(ByteArray(size) { (it * 31 + 7).toByte() }) }

    @Test fun flashCopiesSyncsAndWaitsUntilDriveUnmounts() = runBlocking {
        val d = drive("media", "u", "WIO")
        val src = uf2File(512 * 100)
        val syncs = AtomicInteger(); val polls = AtomicInteger()
        val events = mutableListOf<Progress>()
        val res = Uf2Flasher.flash(src, d, onProgress = { events += it }, sync = { syncs.incrementAndGet() },
            // Laufwerk meldet sich nach dem 3. Blick ab (Bootloader schreibt Flash und startet neu)
            isMounted = { polls.incrementAndGet() < 3 }, pollMs = 1, chunk = 4096)
        assertEquals(Result.Done, res)
        assertArrayEquals(src.readBytes(), File(d, "firmware.uf2").readBytes())
        assertEquals(1, syncs.get())
        val copies = events.filterIsInstance<Progress.Copying>()
        assertEquals(0L, copies.first().written)
        assertEquals(src.length(), copies.last().written)
        assertEquals(100, copies.last().percent)
        assertEquals(copies.map { it.written }.sorted(), copies.map { it.written })
        // Reihenfolge: Kopieren → Sync → Warten auf Neustart
        assertEquals(listOf(Progress.Syncing, Progress.WaitingForReboot), events.filter { it !is Progress.Copying })
        assertTrue(events.indexOf(Progress.Syncing) > events.indexOf(copies.last()))
    }

    @Test fun flashReportsStillMountedWhenBootloaderIgnoresFile() = runBlocking {
        val d = drive("media", "u", "WIO")
        val res = Uf2Flasher.flash(uf2File(1024), d, sync = {}, isMounted = { true }, rebootTimeoutMs = 20, pollMs = 5)
        assertEquals(Result.StillMounted, res)
    }

    @Test fun flashFailsCleanlyWhenDriveIsGoneOrFileEmpty() = runBlocking {
        val gone = File(tmp.root, "media/u/WEG")
        val r = Uf2Flasher.flash(uf2File(2048), gone, sync = {}, isMounted = { false })
        assertTrue(r is Result.Failed && r.reason.plain().contains("verschwunden"))
        val empty = File(tmp.root, "leer.uf2").also { it.writeBytes(ByteArray(0)) }
        assertTrue(Uf2Flasher.flash(empty, drive("x"), sync = {}) is Result.Failed)
    }

    // ---------------------------------------------------------------- udisksctl: Bootloader-Laufwerk selbst einhängen

    /** Echte `lsblk -J -p`-Struktur: interne NVMe (EFI, vfat, gemountet), USB-Bootloader ungemountet, USB-Stick, RP2040. */
    private val lsblk = """{"blockdevices":[
      {"name":"/dev/nvme0n1","label":null,"fstype":null,"mountpoint":null,"tran":"nvme","hotplug":false,"rm":false,"children":[
        {"name":"/dev/nvme0n1p1","label":"EFIBOOT","fstype":"vfat","mountpoint":null,"tran":"nvme","hotplug":false,"rm":false}]},
      {"name":"/dev/sda","label":"NRF52BOOT","fstype":"vfat","mountpoint":null,"tran":"usb","hotplug":true,"rm":true},
      {"name":"/dev/sdb","label":null,"fstype":null,"mountpoint":null,"tran":"usb","hotplug":true,"rm":true,"children":[
        {"name":"/dev/sdb1","label":"FTHRCBOOT","fstype":"vfat","mountpoint":null,"tran":null,"hotplug":true,"rm":true}]},
      {"name":"/dev/sdc","label":"USBSTICK","fstype":"vfat","mountpoint":null,"tran":"usb","hotplug":true,"rm":true},
      {"name":"/dev/sdd","label":"RPI-RP2","fstype":"vfat","mountpoint":"/media/u/RPI-RP2","tran":"usb","hotplug":true,"rm":true},
      {"name":"/dev/sde","label":"XIAO-SENSE","fstype":"ext4","mountpoint":null,"tran":"usb","hotplug":true,"rm":true}
    ]}"""

    @Test fun findsOnlyUnmountedUsbBootloaderDrives() {
        val d = Uf2Flasher.unmountedBootDevices(lsblk)
        // interne EFI-Partition (auch mit *BOOT) nie; Stick ohne Bootloader-Namen nie; schon gemountet nie; kein FAT nie
        assertEquals(listOf("/dev/sda" to "NRF52BOOT", "/dev/sdb1" to "FTHRCBOOT"), d.map { it.device to it.label })
        assertTrue(Uf2Flasher.isBootLabel("RPI-RP2")); assertTrue(Uf2Flasher.isBootLabel("xiao-sense")); assertTrue(Uf2Flasher.isBootLabel("T1000BOOT"))
        assertFalse(Uf2Flasher.isBootLabel("DATEN")); assertFalse(Uf2Flasher.isBootLabel(null))
        assertTrue(Uf2Flasher.unmountedBootDevices("kein json").isEmpty())
    }

    @Test fun parsesUdisksctlOutput() {
        assertEquals("/media/andreas/NRF52BOOT", Uf2Flasher.parseUdisksMount("Mounted /dev/sda at /media/andreas/NRF52BOOT\n"))
        assertEquals("/run/media/u/WIO BOOT", Uf2Flasher.parseUdisksMount("Mounted /dev/sdb1 at /run/media/u/WIO BOOT."))
        assertNull(Uf2Flasher.parseUdisksMount("Error mounting /dev/sda: GDBus.Error:org.freedesktop.UDisks2.Error.NotAuthorized"))
    }

    @Test fun autoMountRunsUdisksctlWithoutUserInteractionAndRemembersFailures() {
        val cmds = mutableListOf<List<String>>()
        val run: (List<String>) -> Pair<Int, String>? = { c ->
            cmds += c
            when {
                c[0] == "lsblk" -> 0 to lsblk
                c.contains("/dev/sda") -> 0 to "Mounted /dev/sda at /media/u/NRF52BOOT."
                else -> 1 to "Error mounting /dev/sdb1: NotAuthorized"
            }
        }
        val failed = mutableSetOf<String>()
        assertEquals(listOf(File("/media/u/NRF52BOOT")), Uf2Flasher.autoMountBootDevices(run, failed))
        assertEquals(listOf("udisksctl", "mount", "-b", "/dev/sda", "--no-user-interaction"), cmds[1])
        assertEquals(setOf("/dev/sdb1"), failed)
        // nächster Durchlauf: gescheitertes Gerät nicht erneut (kein Versuch alle 2 s)
        cmds.clear(); Uf2Flasher.autoMountBootDevices(run, failed)
        assertFalse(cmds.any { "/dev/sdb1" in it })
        // abgezogen → vergessen → nach erneutem Anstecken wieder versucht
        Uf2Flasher.autoMountBootDevices({ c -> if (c[0] == "lsblk") 0 to "{\"blockdevices\":[]}" else null }, failed)
        assertTrue(failed.isEmpty())
        // ohne lsblk/udisksctl: nichts passiert
        assertTrue(Uf2Flasher.autoMountBootDevices({ null }, mutableSetOf()).isEmpty())
    }
}
