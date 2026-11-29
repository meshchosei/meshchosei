package com.meshcore.desktop.session

import com.meshcore.desktop.transport.TransportKind
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Firmware-Flash (UF2-Kopie und nRF52-DFU-ZIP) im **App-Scope**: Ein Seitenwechsel oder das Schließen der Ansicht
 * bricht einen laufenden Flash nie ab. Die Oberfläche beobachtet nur [state], [drive] und [running]
 * (StateFlows – Updates aus IO-Threads sind damit sicher).
 *
 * [rebooting]: Statustext „Repeater startet neu…“ für die Firmware-Ansicht (gewollter Verbindungsabbruch).
 */
class FirmwareFlashController(
    private val session: MeshBackend,
    private val scope: CoroutineScope,
    val rebooting: MutableStateFlow<Txt?> = MutableStateFlow(null),
    private val scanDrives: () -> List<Uf2Flasher.Uf2Drive> = { Uf2Flasher.scan() },
    /** Noch nicht eingehängte Bootloader-Laufwerke einhängen (udisksctl); Argument = gescheiterte Geräte. */
    private val autoMount: (MutableSet<String>) -> List<File> = { failed -> Uf2Flasher.autoMountBootDevices(failed = failed) },
    private val listPorts: () -> List<String> = { NordicSerialDfu.systemPorts() },
    private val uf2Flash: suspend (File, File, (Uf2Flasher.Progress) -> Unit) -> Uf2Flasher.Result =
        { f, d, p -> Uf2Flasher.flash(f, d, onProgress = p) },
    private val openDfuPort: (String) -> NordicSerialDfu.Port = { NordicSerialDfu.JSerialPort(it) },
    private val dfuFlash: suspend (NordicSerialDfu.Port, NordicSerialDfu.Image, (NordicSerialDfu.Event) -> Unit) -> Unit =
        { port, img, ev -> NordicSerialDfu.flash(port, img, onEvent = ev) },
    private val touch1200: suspend (String, () -> List<String>) -> String = { p, l -> NordicSerialDfu.touch1200(p, l) },
    private val settleMs: Long = 1500,
) {
    enum class Kind { UF2, DFU }

    data class State(
        /** Laufender Vorgang (null = keiner). */
        val running: Kind? = null,
        /** „In UF2-Bootloader starten“ wartet auf das Laufwerk. */
        val waitingForDrive: Boolean = false,
        val status: Txt? = null,
        val uf2Progress: Uf2Flasher.Progress? = null,
        val percent: Int? = null,
        val log: List<String> = emptyList(),
        /** Ergebnis des letzten Vorgangs je Karte: Text + Fehler? */
        val uf2Result: Pair<Txt, Boolean>? = null,
        val dfuResult: Pair<Txt, Boolean>? = null,
    )

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state
    private val _running = MutableStateFlow(false)
    /** Läuft gerade ein Flash? Sperrt Seitenmenü und Fenster-Schließen. */
    val running: StateFlow<Boolean> = _running

    private val _drive = MutableStateFlow<Uf2Flasher.Uf2Drive?>(null)
    val drive: StateFlow<Uf2Flasher.Uf2Drive?> = _drive
    private val _scanning = MutableStateFlow(false)
    val scanning: StateFlow<Boolean> = _scanning
    private val scanMutex = Mutex()
    /** Geräte, deren Einhängen scheiterte – nicht alle 2 s erneut versuchen. */
    private val mountFailed = mutableSetOf<String>()
    private val _autoMounted = MutableStateFlow<String?>(null)
    /** Zuletzt automatisch eingehängter Mountpunkt (Hinweis in der Oberfläche). */
    val autoMounted: StateFlow<String?> = _autoMounted

    private var job: Job? = null

    /** UF2-Laufwerke suchen – nie parallel: Läuft schon eine Suche, wird auf deren Ergebnis gewartet. */
    suspend fun rescan(): Uf2Flasher.Uf2Drive? {
        if (!scanMutex.tryLock()) { scanMutex.withLock { }; return _drive.value }
        try {
            _scanning.value = true
            var d = withContext(Dispatchers.IO) { runCatching { scanDrives().firstOrNull() }.getOrNull() }
            // Bootloader-Laufwerk da, aber nicht eingehängt? → selbst einhängen (statt Dateimanager)
            if (d == null) {
                val mounted = withContext(Dispatchers.IO) { runCatching { synchronized(mountFailed) { autoMount(mountFailed) } }.getOrDefault(emptyList()) }
                if (mounted.isNotEmpty()) {
                    _autoMounted.value = mounted.first().path
                    d = withContext(Dispatchers.IO) { runCatching { scanDrives().firstOrNull() }.getOrNull() }
                }
            }
            // Während einer UF2-Kopie das Ziel nicht austauschen
            if (_state.value.running != Kind.UF2) _drive.value = d
            return d
        } finally {
            _scanning.value = false
            scanMutex.unlock()
        }
    }

    fun clearUf2Result() = _state.update { it.copy(uf2Result = null) }
    fun clearDfuResult() = _state.update { it.copy(dfuResult = null, log = emptyList()) }

    /** Laufenden Vorgang abbrechen (Knopf „Abbrechen“ bzw. App-Ende nach Rückfrage). */
    fun cancel() { job?.cancel() }

    private fun begin(kind: Kind): Boolean {
        if (_running.value) return false
        _running.value = true
        _state.update { it.copy(running = kind, status = null, percent = null, uf2Progress = null,
            log = if (kind == Kind.DFU) emptyList() else it.log,
            uf2Result = if (kind == Kind.UF2) null else it.uf2Result, dfuResult = if (kind == Kind.DFU) null else it.dfuResult) }
        return true
    }

    private fun end() {
        _state.update { it.copy(running = null, status = null, uf2Progress = null) }
        _running.value = false
        job = null
    }

    private fun log(line: String) = _state.update { it.copy(log = (it.log + line).takeLast(300)) }

    // ------------------------------------------------------------------ UF2-Bootloader starten

    /** `start dfu` an den USB-direkt verbundenen Repeater, dann bis 60 s auf das UF2-Laufwerk warten. */
    fun startUf2Bootloader() {
        if (_running.value || _state.value.waitingForDrive) return
        _state.update { it.copy(waitingForDrive = true, uf2Result = null) }
        rebooting.value = Txt("Repeater startet in den Bootloader/UF2-Modus neu…")
        scope.launch {
            try {
                val r = session.runCli(RepeaterAdminRules.START_DFU, 3000L)
                if (r.reply != null && !RepeaterAdminRules.dfuStarted(r.reply)) {
                    _state.update { it.copy(uf2Result = Txt("Abgelehnt: {0} – Bootloader per Doppel-Reset starten.", r.reply) to true) }
                    rebooting.value = null
                    return@launch
                }
                var tries = 0
                while (rescan() == null && tries++ < 30) delay(2000)
                if (_drive.value == null) _state.update { it.copy(uf2Result = Txt("Kein UF2-Laufwerk erschienen – Reset-Taste zweimal schnell drücken oder USB-Kabel prüfen.") to true) }
                rebooting.value = null
            } finally {
                _state.update { it.copy(waitingForDrive = false) }
            }
        }
    }

    // ------------------------------------------------------------------ UF2 flashen

    fun flashUf2(file: File, drive: Uf2Flasher.Uf2Drive) {
        if (!begin(Kind.UF2)) return
        job = scope.launch {
            try {
                val res = withContext(Dispatchers.IO) { uf2Flash(file, drive.root) { p -> _state.update { it.copy(uf2Progress = p) } } }
                val msg = when (res) {
                    Uf2Flasher.Result.Done -> Txt("Fertig: Das UF2-Laufwerk hat sich abgemeldet, der Repeater startet mit der neuen Firmware neu. Danach neu verbinden und Version prüfen.") to false
                    Uf2Flasher.Result.StillMounted -> Txt("Kopiert, aber das Laufwerk ist noch eingehängt – der Bootloader hat die Datei evtl. abgelehnt (falscher Chip/Board?).") to true
                    is Uf2Flasher.Result.Failed -> Txt("Flashen fehlgeschlagen: {0}", res.reason.render()) to true
                }
                if (res == Uf2Flasher.Result.Done) { _drive.value = null; rebooting.value = Txt("Repeater startet mit der neuen Firmware neu…") }
                _state.update { it.copy(uf2Result = msg) }
            } catch (e: CancellationException) {
                _state.update { it.copy(uf2Result = Txt("Abgebrochen.") to true) }
            } finally {
                end()
            }
        }
    }

    // ------------------------------------------------------------------ nRF52-DFU-ZIP flashen

    /**
     * Bootloader starten (ZephCore USB-direkt: `start dfu`, sonst 1200-bps-Touch), dann [NordicSerialDfu] über [port].
     */
    fun flashDfu(zip: File, nrf: FirmwareZipInspector.NrfInfo, port: String) {
        if (!begin(Kind.DFU)) return
        job = scope.launch {
            var dfuPort: NordicSerialDfu.Port? = null
            try {
                val img = withContext(Dispatchers.IO) { NordicSerialDfu.loadApplication(zip, nrf) }
                rebooting.value = Txt("Repeater startet in den Bootloader/DFU-Modus neu…")
                val before = withContext(Dispatchers.IO) { listPorts().toSet() }
                val s = session.state.value
                val viaSession = s.transport == TransportKind.USB_SERIAL && s.portLabel == port
                val p = if (viaSession && s.role == DeviceRole.DIRECT_REPEATER && s.firmware.contains("zeph", true)) {
                    status(Txt("Sende „start dfu“…"))
                    val r = session.runCli(RepeaterAdminRules.START_DFU, 3000L)
                    log("start dfu → ${r.reply ?: r.error ?: "—"}")
                    withContext(Dispatchers.IO) { session.disconnect() }
                    status(Txt("Warte auf den Bootloader-Port…"))
                    NordicSerialDfu.waitForBootloaderPort(port, before, listPorts)
                } else {
                    if (viaSession) withContext(Dispatchers.IO) { session.disconnect() }
                    status(Txt("1200-bps-Touch → Bootloader…"))
                    touch1200(port, listPorts)
                }
                log(Txt("Bootloader-Port: {0}", p).render())
                delay(settleMs)   // Bootloader-USB hochfahren lassen (TOUCH_RESET_WAIT_TIME der Nordic-Referenz)
                status(Txt("Übertrage…"))
                dfuPort = withContext(Dispatchers.IO) { openDfuPort(p) }
                dfuFlash(dfuPort, img) { e ->
                    when (e) {
                        is NordicSerialDfu.Event.Log -> log(e.txt.render())
                        is NordicSerialDfu.Event.Progress -> _state.update { it.copy(percent = e.percent) }
                    }
                }
                rebooting.value = Txt("Repeater startet mit der neuen Firmware neu…")
                _state.update { it.copy(dfuResult = Txt("Fertig – der Repeater startet mit der neuen Firmware neu. Danach neu verbinden und Version prüfen.") to false) }
            } catch (e: CancellationException) {
                rebooting.value = null
                _state.update { it.copy(dfuResult = Txt("Abgebrochen. Der Bootloader bleibt aktiv – einfach erneut flashen.") to true) }
            } catch (e: NordicSerialDfu.DfuException) {
                rebooting.value = null
                _state.update { it.copy(dfuResult = Txt("Flashen fehlgeschlagen: {0}", e.txt.render()) to true) }
            } catch (e: Exception) {
                rebooting.value = null
                _state.update { it.copy(dfuResult = Txt("Flashen fehlgeschlagen: {0}", e.message ?: e.javaClass.simpleName) to true) }
            } finally {
                withContext(NonCancellable + Dispatchers.IO) { runCatching { dfuPort?.close() } }
                end()
            }
        }
    }

    private fun status(t: Txt) = _state.update { it.copy(status = t) }
}
