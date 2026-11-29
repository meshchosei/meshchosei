package com.meshcore.desktop.ui

import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.meshcore.desktop.AppController
import com.meshcore.desktop.session.EirpRules
import com.meshcore.repeater.i18n.tr
import com.meshcore.repeater.model.AntennaPreset
import com.meshcore.repeater.model.BoardDatabase
import com.meshcore.repeater.ui.components.SegmentButton
import com.meshcore.repeater.ui.theme.BauhausCornerShape
import com.meshcore.repeater.ui.theme.LocalBauhausColors
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/** Antennen- & EIRP-Rechner (aus der Android-App „Hardware & Antenne“): tx, Antennengewinn, Kabeldämpfung → EIRP/ERP vs. Grenzwert. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AntennaScreen(app: AppController) {
    val s by app.session.state.collectAsState()
    val auto by app.autoRead.state.collectAsState()
    val bc = LocalBauhausColors.current
    val scope = rememberCoroutineScope()
    val board = BoardDatabase.match(auto.diagnostics["board"] ?: s.board)

    LaunchedEffect(s.target?.pubKeyHex, s.role) {
        val need = listOf("tx", "radio").filter { s.repeaterConfig[it] == null }
        if (s.repeaterActive && need.isNotEmpty()) app.session.readRepeaterConfig(need)
    }

    val settings = app.settings
    var preset by remember { mutableStateOf(runCatching { AntennaPreset.valueOf(settings.get("eirp_preset") ?: "") }.getOrDefault(AntennaPreset.STOCK_2DBI)) }
    var gainText by remember { mutableStateOf(settings.get("eirp_gain") ?: "2.0") }
    var lossText by remember { mutableStateOf(settings.get("eirp_loss") ?: (board?.defaultPigtailLossDb ?: 0.5).toString()) }
    var lossEdited by remember { mutableStateOf(settings.get("eirp_loss") != null) }
    // Board erst nach dem Öffnen erkannt? Dann dessen Pigtail-Dämpfung übernehmen, solange nichts selbst eingegeben wurde
    LaunchedEffect(board?.id) { if (!lossEdited && board != null) lossText = board.defaultPigtailLossDb.toString() }
    // Eingaben erst beim Verlassen speichern (nicht bei jedem Tastendruck in die Java-Preferences schreiben)
    val gainNow by rememberUpdatedState(gainText); val lossNow by rememberUpdatedState(lossText); val lossTouched by rememberUpdatedState(lossEdited)
    DisposableEffect(Unit) {
        onDispose {
            settings.put("eirp_gain", gainNow)
            if (lossTouched) settings.put("eirp_loss", lossNow)
        }
    }
    val readTx = EirpRules.parseTx(s.repeaterConfig["tx"])
    val readFreq = EirpRules.parseFreqMhz(s.repeaterConfig["radio"])
    var txText by remember(readTx) { mutableStateOf(readTx?.let { if (it % 1.0 == 0.0) it.toInt().toString() else it.toString() } ?: "") }
    var freqText by remember(readFreq) { mutableStateOf(readFreq?.toString() ?: "869.618") }
    var confirmTx by remember { mutableStateOf<Int?>(null) }
    var msg by remember { mutableStateOf<Pair<String, Boolean>?>(null) }

    val tx = EirpRules.parseNumber(txText, -20.0..40.0)
    val gain = if (preset.isCustom) EirpRules.parseNumber(gainText, -10.0..30.0) else preset.gainDbi
    val loss = EirpRules.parseNumber(lossText, 0.0..20.0)
    val freq = EirpRules.parseNumber(freqText, 100.0..3000.0)
    val r = if (tx != null && gain != null && loss != null) EirpRules.calculate(tx, gain, loss, freq, board?.maxTxDbm) else null
    val statusColor = when (r?.compliant) { true -> bc.successGreen; false -> bc.signalRed; null -> bc.ochre }

    Row(horizontalArrangement = CardSpacing) {
        ScrollColumn(Modifier.weight(1f), verticalArrangement = CardSpacing) {
            BauhausCard(title = tr("Sendeleistung & Frequenz"), edge = bc.successGreen) {
                HintText(tr("Vorbelegt mit „get tx“ und „get radio“ des Repeaters; zum Durchrechnen frei änderbar."))
                Gap(8)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(txText, { txText = it }, label = { Text(tr("TX-Leistung (dBm)")) }, singleLine = true, isError = tx == null,
                        shape = BauhausCornerShape, modifier = Modifier.weight(1f))
                    OutlinedTextField(freqText, { freqText = it }, label = { Text(tr("Frequenz (MHz)")) }, singleLine = true, isError = freq == null,
                        shape = BauhausCornerShape, modifier = Modifier.weight(1f))
                }
                if (readTx != null) { Gap(4); HintText(tr("Repeater: tx = {0} dBm · radio = {1}", s.repeaterConfig["tx"] ?: "", s.repeaterConfig["radio"] ?: "—")) }
                board?.let { Gap(4); HintText(tr("Board: {0} · Hardware-Max {1} dBm", it.displayName, "%.0f".format(it.maxTxDbm))) }
            }
            BauhausCard(title = tr("Antenne & Kabeldämpfung"), edge = bc.signalRed) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    EirpRules.PRESETS.forEach { p ->
                        SegmentButton(tr(p.label), preset == p, { preset = p; settings.put("eirp_preset", p.name) }, Modifier)
                    }
                }
                if (preset.note.isNotBlank()) { Gap(4); HintText(tr(preset.note)) }
                Gap(8)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (preset.isCustom) {
                        OutlinedTextField(gainText, { gainText = it }, label = { Text(tr("Antennengewinn (dBi)")) }, singleLine = true,
                            isError = gain == null, shape = BauhausCornerShape, modifier = Modifier.weight(1f))
                    }
                    OutlinedTextField(lossText, { lossText = it; lossEdited = true }, label = { Text(tr("Kabel- & Steckerdämpfung (dB)")) }, singleLine = true,
                        isError = loss == null, shape = BauhausCornerShape, modifier = Modifier.weight(1f))
                }
            }
        }
        ScrollColumn(Modifier.weight(1f), verticalArrangement = CardSpacing) {
            BauhausCard(title = tr("EIRP / ERP & Grenzwert"), edge = statusColor) {
                Text("EIRP = P_TX + G − L   |   ERP = EIRP − 2,15 dB", fontFamily = FontFamily.Monospace, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Gap(8)
                if (r == null) {
                    HintText(tr("Eingaben prüfen (TX, Gewinn, Dämpfung)."), bc.signalRed)
                } else {
                    KeyValueRow("EIRP", "%.1f dBm · %d mW".format(r.eirpDbm, r.eirpMw.roundToInt()), mono = true)
                    KeyValueRow("ERP", "%.1f dBm · %d mW".format(r.erpDbm, r.erpMw.roundToInt()), mono = true)
                    KeyValueRow(tr("Effektiver Gewinn (G − L)"), "%+.1f dB".format(r.gainDbi - r.lossDb), mono = true)
                    Gap(6)
                    val l = r.limit
                    if (l == null) {
                        HintText(tr("Für {0} MHz ist kein Grenzwert hinterlegt (außerhalb der bekannten Teilbänder).", freqText), bc.ochre)
                    } else {
                        KeyValueRow(tr("Teilband"), l.name)
                        KeyValueRow(tr("Grenzwert"), "%.0f dBm ERP · %s mW · Duty-Cycle %s".format(l.erpDbm, "%.0f".format(l.erpMw), l.dutyCycle))
                        KeyValueRow(tr("Max. TX-Einstellung"), tr("{0} dBm", r.maxTxDbm ?: "—"))
                        Gap(6)
                        Text(
                            if (r.compliant == true) tr("✓ Innerhalb des Grenzwerts (Reserve {0} dB).", "%.1f".format(r.marginDb))
                            else tr("⚠ Grenzwert um {0} dB überschritten – TX auf max. {1} dBm reduzieren.", "%.1f".format(-(r.marginDb ?: 0.0)), r.maxTxDbm ?: "—"),
                            color = statusColor, fontWeight = FontWeight.SemiBold, fontSize = 13.sp
                        )
                        val rec = r.maxTxDbm
                        if (rec != null && s.repeaterActive && readTx != null && rec.toDouble() != readTx) {
                            Gap(8)
                            OutlinedButton(onClick = { confirmTx = rec }, shape = BauhausCornerShape, modifier = Modifier.fillMaxWidth()) {
                                Text(tr("TX am Repeater auf {0} dBm setzen", rec))
                            }
                        }
                    }
                }
                msg?.let { (m, err) -> Gap(8); HintText(m, if (err) bc.signalRed else bc.successGreen) }
            }
            BauhausCard(title = tr("Hinweis")) {
                HintText(tr("Gesetzlich zählt die abgestrahlte Leistung (ERP), nicht die Transceiver-Leistung. EU/DE: 869,4–869,65 MHz bis 27 dBm ERP (500 mW, 10 % Duty-Cycle), die übrigen 868-MHz-Teilbänder bis 14 dBm ERP (25 mW). Angaben ohne Gewähr – maßgeblich sind die Vorgaben der BNetzA bzw. der nationalen Behörde."))
            }
        }
    }

    confirmTx?.let { v ->
        AlertDialog(
            onDismissRequest = { confirmTx = null }, shape = BauhausCornerShape,
            title = { Text(tr("TX-Leistung setzen?")) },
            text = { Text(tr("„set tx {0}“ an „{1}“ senden?", v, s.repeaterName)) },
            confirmButton = { TextButton(onClick = {
                confirmTx = null
                scope.launch {
                    val res = app.session.runCli("set tx $v")
                    msg = if (res.ok) { app.session.readRepeaterConfig(listOf("tx")); tr("TX auf {0} dBm gesetzt.", v) to false }
                          else tr("Fehlgeschlagen: {0}", res.reply ?: tr(res.error ?: "?")) to true
                }
            }) { Text(tr("Setzen"), color = bc.signalRed, fontWeight = FontWeight.Bold) } },
            dismissButton = { TextButton(onClick = { confirmTx = null }) { Text(tr("Abbrechen")) } }
        )
    }
}
