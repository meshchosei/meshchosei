package com.meshcore.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import com.meshcore.desktop.mcp.StdioProxy
import com.meshcore.desktop.settings.PreferencesSettings
import com.meshcore.desktop.ui.AboutScreen
import com.meshcore.desktop.ui.AiBridgeScreen
import com.meshcore.desktop.ui.OtaScreen
import com.meshcore.desktop.ui.PasswordScreen
import com.meshcore.desktop.ui.RepeaterClockScreen
import com.meshcore.desktop.ui.AiConfirmDialog
import com.meshcore.desktop.ui.BackupScreen
import com.meshcore.desktop.ui.CliScreen
import com.meshcore.desktop.ui.CompanionInfoScreen
import com.meshcore.desktop.ui.ConnectionScreen
import com.meshcore.desktop.ui.LogScreen
import com.meshcore.desktop.ui.NeighborsScreen
import com.meshcore.desktop.ui.RemoteLoginScreen
import com.meshcore.desktop.ui.RepeaterConfigScreen
import com.meshcore.desktop.ui.Screen
import com.meshcore.desktop.ui.SettingsScreen
import com.meshcore.desktop.ui.Sidebar
import com.meshcore.desktop.ui.StatusChip
import com.meshcore.desktop.ui.HeaderBadge
import com.meshcore.desktop.ui.headerBadges
import com.meshcore.desktop.ui.color
import com.meshcore.repeater.i18n.I18n
import com.meshcore.repeater.i18n.LanguageCode
import com.meshcore.repeater.i18n.tr
import com.meshcore.repeater.model.ThemeMode
import com.meshcore.repeater.ui.theme.BauhausTheme
import com.meshcore.repeater.ui.theme.LocalBauhausColors
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import com.meshcore.desktop.settings.LinuxSystemThemeDetector
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.awt.Dimension
import java.util.Locale

fun main(args: Array<String>) {
    val settings = PreferencesSettings()
    if ("--mcp-stdio" in args) { StdioProxy.run(settings); return }
    if ("--version" in args) { println("meshchosei ${AppVersion.NAME}"); return }
    if ("--selftest" in args) { kotlin.system.exitProcess(SelfTest.run(network = "--net" in args)) }

    I18n.init(); I18n.initDesktopExtras()
    I18n.language = LanguageCode.effective(settings.language, Locale.getDefault().language)
    val app = AppController(settings)
    app.start()

    application {
        val windowState = rememberWindowState(size = DpSize(1200.dp, 760.dp), position = WindowPosition(Alignment.Center))
        // Während eines Firmware-Flashs nicht einfach beenden – erst nachfragen
        var askClose by remember { mutableStateOf(false) }
        Window(
            onCloseRequest = { if (app.flash.running.value) askClose = true else { app.shutdown(); exitApplication() } },
            state = windowState,
            title = Platform.windowTitle(AppVersion.NAME),
            icon = painterResource("meshchosei.png")
        ) {
            window.minimumSize = Dimension(1024, 640)
            var theme by remember { mutableStateOf(settings.themeMode) }
            // Windows: keine Linux-Erkennung (D-Bus/gsettings) – dort liefert isSystemInDarkTheme() das System-Design
            val systemDark = rememberLinuxSystemDark(enabled = theme == "SYSTEM" && Platform.linux, window = window)
            val mode = runCatching { ThemeMode.valueOf(theme) }.getOrDefault(ThemeMode.DARK).let { m ->
                // „System“: Linux-Erkennung (Portal → gsettings → xfconf); nur ohne Ergebnis isSystemInDarkTheme()
                if (m == ThemeMode.SYSTEM && systemDark != null) (if (systemDark) ThemeMode.DARK else ThemeMode.LIGHT) else m
            }
            // Farbpalette (Android: LocalBauhausPalette) – gespeichert in den Einstellungen, live umschaltbar
            val palette = remember { mutableStateOf(settings.palette) }
            CompositionLocalProvider(com.meshcore.repeater.ui.theme.LocalBauhausPalette provides palette) {
            BauhausTheme(themeMode = mode) {
                // Ohne Surface/Scaffold wäre LocalContentColor = Color.Black: jedes Text() ohne eigene Farbe wäre im
                // Dunkelmodus schwarz auf Carbon. Deshalb Standard-Schriftfarbe = onBackground (hell im Dark Mode).
                CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onBackground) {
                    AppRoot(app, window, theme) { theme = it; settings.themeMode = it }
                    if (askClose) com.meshcore.desktop.ui.FlashCloseDialog(
                        onQuit = { askClose = false; app.shutdown(); exitApplication() },
                        onStay = { askClose = false },
                        stillRunning = app.flash.running
                    )
                    com.meshcore.desktop.ui.FirstStartDisclaimer(settings, onQuit = { app.shutdown(); exitApplication() })
                    // v2.0: Update-Hinweis nur bei neuerer GitHub-Version, erst nach bestätigtem Haftungsausschluss
                    LaunchedEffect(Unit) {
                        if (!com.meshcore.desktop.update.UpdateNotifier.autoCheckEnabled()) return@LaunchedEffect
                        while (!settings.disclaimerAccepted) kotlinx.coroutines.delay(500)
                        app.updates.checkOnStart()
                    }
                    val update by app.updates.available.collectAsState()
                    update?.let { com.meshcore.desktop.ui.UpdateAvailableDialog(it, onLater = { app.updates.dismiss() }, onSkip = { app.updates.skip() }) }
                }
            }
            }
        }
    }
}

@Composable
fun AppRoot(app: AppController, window: java.awt.Frame, theme: String, onThemeChange: (String) -> Unit) {
    val s by app.session.state.collectAsState()
    val bridge by app.bridge.status.collectAsState()
    // MESHCHOSEI_START_SCREEN=AI_BRIDGE o. ä.: Startansicht für Tests/Screenshots
    var selected by remember { mutableStateOf(System.getenv("MESHCHOSEI_START_SCREEN")?.let { n -> Screen.values().firstOrNull { it.name == n } } ?: Screen.CONNECTION) }
    var bridgeEnabled by remember { mutableStateOf(app.settings.bridgeEnabled) }
    // Automatischer Screen-Wechsel nach Verbinden/Login (AutoReadController)
    val nav by app.autoRead.navigation.collectAsState()
    val flashing by app.flash.running.collectAsState()
    // Während eines Flashs keine automatische Navigation (die Anfrage wird verworfen)
    LaunchedEffect(nav) { nav?.let { if (!flashing) selected = it; app.autoRead.consumeNavigation() } }
    val otaHold by app.otaHold.collectAsState()
    val screen = Screen.effective(selected, s, otaHold, flashing)
    val bc = LocalBauhausColors.current

    Row(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        Sidebar(s, screen, bridge, bridgeEnabled, flashLock = flashing, onSelect = { if (!flashing) selected = it }, onBridgeToggle = { bridgeEnabled = it; app.setBridgeEnabled(it) })
        Box(Modifier.width(1.dp).fillMaxHeight().background(MaterialTheme.colorScheme.outline))
        Column(Modifier.weight(1f).fillMaxHeight().padding(horizontal = 24.dp, vertical = 18.dp)) {
            // Kopfzeile des Inhalts: Titel mit Bereichsfarbe + Status-Chips
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.width(6.dp).height(34.dp).background(screen.section.color()))
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(tr(screen.title), fontSize = 24.sp, fontWeight = FontWeight.Bold)
                    Text(tr(screen.subtitle), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                // Verbindungsstatus („Nicht verbunden“, „Verbunden (ZephCore)“ …) – früher unter dem Logo im Seitenmenü
                // Höchstens drei ruhige Status-Badges, keine Namen (die stehen in den Screens selbst)
                headerBadges(s, bridge.running).forEachIndexed { i, b ->
                    if (i > 0) Spacer(Modifier.width(8.dp))
                    StatusChip(tr(b.label), when (b) { HeaderBadge.NODE -> bc.cobalt; HeaderBadge.REPEATER -> bc.successGreen; HeaderBadge.BRIDGE -> bc.ochre })
                }
            }
            Spacer(Modifier.height(18.dp))
            Box(Modifier.fillMaxWidth().weight(1f)) {
                when (screen) {
                    Screen.CONNECTION -> ConnectionScreen(app)
                    Screen.LOG -> LogScreen(app)
                    Screen.AI_BRIDGE -> AiBridgeScreen(app)
                    Screen.SETTINGS -> SettingsScreen(app, theme, onThemeChange)
                    Screen.COMPANION_INFO -> CompanionInfoScreen(app)
                    Screen.COMPANION_CONFIG -> com.meshcore.desktop.ui.CompanionConfigScreen(app)
                    Screen.REMOTE_LOGIN -> RemoteLoginScreen(app)
                    Screen.REPEATER_CONFIG -> RepeaterConfigScreen(app, onOpenMap = { selected = Screen.POSITION })
                    Screen.NEIGHBORS -> NeighborsScreen(app)
                    Screen.CLI -> CliScreen(app)
                    Screen.BACKUP -> BackupScreen(app, window)
                    Screen.ABOUT -> AboutScreen(app)
                    Screen.POSITION -> com.meshcore.desktop.ui.PositionScreen(app)
                    Screen.CLOCK -> RepeaterClockScreen(app)
                    Screen.PASSWORDS -> PasswordScreen(app)
                    Screen.ANTENNA -> com.meshcore.desktop.ui.AntennaScreen(app)
                    Screen.OTA -> OtaScreen(app, window)
                }
            }
        }
    }
    AiConfirmDialog(app.confirmations, window)
    com.meshcore.desktop.ui.PinDialog(com.meshcore.desktop.transport.BleTransport.pairing, window)
}

/**
 * Dunkel-Status des Linux-Desktops für „Design: System“: Abfrage beim Start, alle 3 s und sofort bei Fokusgewinn
 * des Fensters, damit ein Wechsel im Desktop ohne Neustart greift. null = keine Quelle hat geantwortet.
 */
@Composable
fun rememberLinuxSystemDark(enabled: Boolean, window: java.awt.Window): Boolean? {
    val detector = remember { LinuxSystemThemeDetector() }
    var dark by remember { mutableStateOf<Boolean?>(null) }
    var focusTick by remember { mutableStateOf(0) }
    DisposableEffect(window) {
        val l = object : java.awt.event.WindowAdapter() {
            override fun windowGainedFocus(e: java.awt.event.WindowEvent?) { focusTick++ }
        }
        window.addWindowFocusListener(l)
        onDispose { window.removeWindowFocusListener(l) }
    }
    LaunchedEffect(enabled, focusTick) {
        if (!enabled) return@LaunchedEffect
        while (true) {
            dark = withContext(Dispatchers.IO) { detector.isDark() }
            delay(3_000L)
        }
    }
    return if (enabled) dark else null
}
