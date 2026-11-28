package com.meshcore.desktop.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.meshcore.desktop.mcp.ConfirmationBroker
import com.meshcore.desktop.mcp.Risk
import com.meshcore.repeater.i18n.tr
import com.meshcore.repeater.ui.theme.BauhausCornerShape
import com.meshcore.repeater.ui.theme.LocalBauhausColors
import kotlinx.coroutines.delay
import java.awt.Frame

/**
 * Rückfrage für eine von der KI angefragte steuernde Aktion. Kritische Aktionen in Signalrot mit Warnung.
 * Das Fenster wird dabei nach vorn geholt. Ablehnen ist der vorausgewählte, sichere Weg (Esc/Klick daneben).
 */
@Composable
fun AiConfirmDialog(broker: ConfirmationBroker, window: Frame?) {
    val pending by broker.pending.collectAsState()
    val pc = pending.firstOrNull() ?: return
    val bc = LocalBauhausColors.current
    val critical = pc.request.risk == Risk.CRITICAL
    val accent = if (critical) bc.signalRed else bc.ochre
    var remaining by remember(pc.id) { mutableStateOf(90) }
    LaunchedEffect(pc.id) {
        window?.let { it.toFront(); it.requestFocus() }
        while (remaining > 0) { delay(1000); remaining = 90 - ((System.currentTimeMillis() - pc.createdAtMs) / 1000).toInt() }
    }
    AlertDialog(
        onDismissRequest = { broker.answer(pc.id, false) },
        shape = BauhausCornerShape,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(12.dp).background(accent))
                Spacer(Modifier.width(10.dp))
                Text(if (critical) tr("KI möchte eine KRITISCHE Aktion ausführen") else tr("KI möchte eine Aktion ausführen"), fontWeight = FontWeight.Bold)
            }
        },
        text = {
            Column {
                Text(tr("Tool: {0}", pc.request.tool), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.size(8.dp))
                Box(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceVariant, BauhausCornerShape).padding(12.dp)) {
                    Text(pc.request.summary, fontFamily = FontFamily.Monospace, fontSize = 14.sp)
                }
                pc.request.warning?.let { Spacer(Modifier.size(10.dp)); Text(tr(it), color = accent, fontWeight = FontWeight.SemiBold) }
                Spacer(Modifier.size(10.dp))
                Text(tr("Ohne Antwort wird die Aktion in {0} s automatisch abgelehnt.", remaining.coerceAtLeast(0)), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (pending.size > 1) Text(tr("{0} weitere Anfragen warten.", pending.size - 1), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
        confirmButton = {
            Button(onClick = { broker.answer(pc.id, true) }, shape = BauhausCornerShape, colors = ButtonDefaults.buttonColors(containerColor = accent, contentColor = if (critical) Color.White else Color(0xFF121316))) {   // dunkle Schrift nur auf Bauhaus-Gelb
                Text(tr("Erlauben"), fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            OutlinedButton(onClick = { broker.answer(pc.id, false) }, shape = BauhausCornerShape) { Text(tr("Ablehnen")) }
        }
    )
}
