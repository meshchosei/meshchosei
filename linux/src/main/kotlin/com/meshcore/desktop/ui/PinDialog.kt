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
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.meshcore.desktop.transport.PairingAgentLogic
import com.meshcore.desktop.transport.PairingAnswer
import com.meshcore.desktop.transport.PairingBroker
import com.meshcore.desktop.transport.PairingKind
import com.meshcore.repeater.i18n.tr
import com.meshcore.repeater.ui.theme.BauhausCornerShape
import com.meshcore.repeater.ui.theme.LocalBauhausColors
import java.awt.Frame

/**
 * Ruhiger Bauhaus-PIN-Dialog für die BLE-Kopplung (Kobalt = Funk/Info, kein Signalrot). Erscheint, sobald der
 * BlueZ-Agent eine PIN braucht; „Abbrechen“/Esc bricht die Kopplung sauber ab (org.bluez.Error.Canceled).
 */
@Composable
fun PinDialog(broker: PairingBroker, window: Frame?) {
    val req by broker.current.collectAsState()
    val r = req ?: return
    val bc = LocalBauhausColors.current
    var input by remember(r.id) { mutableStateOf("") }
    val focus = remember(r.id) { FocusRequester() }
    LaunchedEffect(r.id) {
        window?.let { it.toFront(); it.requestFocus() }
        if (r.kind == PairingKind.PASSKEY || r.kind == PairingKind.PIN_CODE) runCatching { focus.requestFocus() }
    }
    val valid = when (r.kind) {
        PairingKind.PASSKEY -> PairingAgentLogic.parsePasskey(input) != null
        PairingKind.PIN_CODE -> PairingAgentLogic.isValidPinCode(input)
        else -> true
    }
    fun ok() {
        when (r.kind) {
            PairingKind.PASSKEY, PairingKind.PIN_CODE -> if (valid) broker.answer(r.id, PairingAnswer.Secret(input))
            PairingKind.CONFIRM -> broker.answer(r.id, PairingAnswer.Confirmed)
            PairingKind.DISPLAY -> broker.dismiss()
        }
    }
    fun cancel() = if (r.kind == PairingKind.DISPLAY) broker.dismiss() else broker.answer(r.id, PairingAnswer.Cancelled("vom Benutzer abgebrochen"))

    AlertDialog(
        onDismissRequest = { cancel() },
        shape = BauhausCornerShape,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(12.dp).background(bc.cobalt))
                Spacer(Modifier.width(10.dp))
                Text(tr("BLE-Kopplung"), fontWeight = FontWeight.Bold)
            }
        },
        text = {
            Column(Modifier.fillMaxWidth()) {
                Text(r.deviceName, fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
                Text(r.deviceAddress, fontFamily = FontFamily.Monospace, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.size(14.dp))
                when (r.kind) {
                    PairingKind.PASSKEY, PairingKind.PIN_CODE -> {
                        Text(if (r.kind == PairingKind.PASSKEY) tr("Der Node verlangt seine 6-stellige BLE-PIN.") else tr("Der Node verlangt einen PIN-Code."), fontSize = 13.sp)
                        Spacer(Modifier.size(10.dp))
                        OutlinedTextField(
                            value = input,
                            onValueChange = { v -> input = if (r.kind == PairingKind.PASSKEY) v.filter(Char::isDigit).take(6) else v.filter { it.code in 0x21..0x7E }.take(16) },
                            singleLine = true,
                            label = { Text(if (r.kind == PairingKind.PASSKEY) tr("PIN (6 Ziffern)") else tr("PIN-Code")) },
                            visualTransformation = PasswordVisualTransformation(),
                            keyboardOptions = KeyboardOptions(keyboardType = if (r.kind == PairingKind.PASSKEY) KeyboardType.NumberPassword else KeyboardType.Password),
                            textStyle = MaterialTheme.typography.headlineMedium.copy(fontFamily = FontFamily.Monospace, letterSpacing = 6.sp, textAlign = TextAlign.Center),
                            shape = BauhausCornerShape,
                            colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = bc.cobalt, focusedLabelColor = bc.cobalt, cursorColor = bc.cobalt),
                            modifier = Modifier.fillMaxWidth().focusRequester(focus).onPreviewKeyEvent { e ->
                                if (e.type == KeyEventType.KeyDown && e.key == Key.Enter) { ok(); true } else false
                            }
                        )
                        Spacer(Modifier.size(6.dp))
                        Text(tr("Bei Geräten ohne PIN-Anzeige oft 123456."), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    PairingKind.CONFIRM, PairingKind.DISPLAY -> {
                        Text(if (r.kind == PairingKind.CONFIRM) tr("Stimmt dieser Code mit der Anzeige am Node überein?") else tr("Diesen Code am Node eingeben:"), fontSize = 13.sp)
                        Spacer(Modifier.size(10.dp))
                        Box(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceVariant, BauhausCornerShape).padding(12.dp), contentAlignment = Alignment.Center) {
                            Text(r.code ?: "", fontFamily = FontFamily.Monospace, fontSize = 30.sp, letterSpacing = 6.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }
                Spacer(Modifier.size(10.dp))
                Text(tr("Die Verbindung wird nach der Kopplung automatisch fortgesetzt."), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
        confirmButton = {
            Button(onClick = { ok() }, enabled = valid, shape = BauhausCornerShape,
                colors = ButtonDefaults.buttonColors(containerColor = bc.cobalt, contentColor = Color.White)) {
                Text(if (r.kind == PairingKind.DISPLAY) tr("Schließen") else tr("Bestätigen"), fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = if (r.kind == PairingKind.DISPLAY) null else ({
            OutlinedButton(onClick = { cancel() }, shape = BauhausCornerShape) { Text(tr("Abbrechen")) }
        })
    )
}
