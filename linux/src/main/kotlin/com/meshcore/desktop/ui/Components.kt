package com.meshcore.desktop.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.meshcore.repeater.i18n.tr
import com.meshcore.repeater.ui.theme.BauhausCornerShape
import com.meshcore.repeater.ui.theme.LocalBauhausColors
import kotlinx.coroutines.delay

/** Bauhaus-Karte: 1-dp-Kontur, 2-dp-Ecken, optional farbige 4-dp-Kante links (Bereichsfarbe). */
@Composable
fun BauhausCard(
    modifier: Modifier = Modifier,
    title: String? = null,
    edge: Color? = null,
    trailing: (@Composable () -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    // Keine IntrinsicSize-Messung: Karten enthalten auch LazyColumn (SubcomposeLayout) – die 4-dp-Kante wird
    // deshalb per drawBehind über die volle Kartenhöhe gemalt statt als eigene Box mit fillMaxHeight.
    Column(
        modifier
            .background(MaterialTheme.colorScheme.surface, BauhausCornerShape)
            .border(1.dp, MaterialTheme.colorScheme.outline, BauhausCornerShape)
            .then(if (edge != null) Modifier.edgeStripe(edge, 4.dp) else Modifier)
            .padding(start = if (edge != null) 20.dp else 16.dp, top = 16.dp, end = 16.dp, bottom = 16.dp)
    ) {
        if (title != null || trailing != null) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (title != null) Text(title.uppercase(), style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold,
                    letterSpacing = 1.2.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
                trailing?.invoke()
            }
            Spacer(Modifier.height(10.dp))
        }
        content()
    }
}

/** Farbige Bauhaus-Kante links über die volle Höhe – ohne Intrinsic-Messung (sicher mit Lazy-Listen im Inhalt). */
fun Modifier.edgeStripe(color: Color, width: Dp): Modifier = drawBehind {
    drawRect(color, topLeft = Offset.Zero, size = Size(width.toPx(), size.height))
}

@Composable
fun KeyValueRow(key: String, value: String?, mono: Boolean = false) {
    Row(Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
        Text(key, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.width(170.dp), fontSize = 13.sp)
        SelectionContainer {
            Text(value?.takeIf { it.isNotBlank() } ?: "—", fontSize = 13.sp, fontFamily = if (mono) FontFamily.Monospace else FontFamily.Default)
        }
    }
}

/** Kleiner Status-Chip (quadratischer Punkt + Text). */
@Composable
fun StatusChip(text: String, color: Color, filled: Boolean = true) {
    Row(
        Modifier.border(1.dp, color, BauhausCornerShape).background(if (filled) color.copy(alpha = 0.14f) else Color.Transparent, BauhausCornerShape)
            .padding(horizontal = 8.dp, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(Modifier.size(8.dp).background(color))
        Spacer(Modifier.width(6.dp))
        Text(text, fontSize = 12.sp, fontWeight = FontWeight.Medium)
    }
}

/** Monospace-Block mit Kopieren-Button (MCP-Konfigurationen, Token, JSON). */
@Composable
fun CopyBlock(label: String, text: String, display: String = text) {
    val clipboard = LocalClipboardManager.current
    var copied by remember { mutableStateOf(false) }
    LaunchedEffect(copied) { if (copied) { delay(1500); copied = false } }
    Column(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(label, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
            if (copied) Text(tr("Kopiert"), fontSize = 12.sp, color = LocalBauhausColors.current.successGreen)
            IconButton(onClick = { clipboard.setText(AnnotatedString(text)); copied = true }, modifier = Modifier.size(30.dp)) {
                Icon(Icons.Default.ContentCopy, contentDescription = tr("Kopieren"), modifier = Modifier.size(16.dp))
            }
        }
        Box(
            Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceVariant, BauhausCornerShape)
                .border(1.dp, MaterialTheme.colorScheme.outline, BauhausCornerShape).padding(10.dp)
                .horizontalScroll(rememberScrollState())
        ) {
            SelectionContainer { Text(display, fontFamily = FontFamily.Monospace, fontSize = 12.sp, lineHeight = 17.sp) }
        }
    }
}

@Composable
fun HintText(text: String, color: Color = MaterialTheme.colorScheme.onSurfaceVariant) {
    Text(text, fontSize = 12.sp, color = color, lineHeight = 17.sp)
}

@Composable
fun ColumnScope.Gap(h: Int = 12) = Spacer(Modifier.height(h.dp))

val CardSpacing = Arrangement.spacedBy(14.dp)

/** Einheitliche Desktop-Höhe für Textfelder und Aktions-Buttons (STYLE_GUIDE §6.12). */
val CONTROL_HEIGHT = 40.dp

/**
 * Kompaktes Bauhaus-Textfeld (40 dp hoch, Innenabstand 12/8 dp) – ersetzt `OutlinedTextField`, dessen Material-3-
 * Mindesthöhe von 56 dp auf dem Desktop klobig wirkt. Gleiche Parameter wie OutlinedTextField; die Beschriftung sitzt
 * beim Tippen im Rahmen (Outlined-Stil).
 */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
fun CompactTextField(
    value: androidx.compose.ui.text.input.TextFieldValue,
    onValueChange: (androidx.compose.ui.text.input.TextFieldValue) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    readOnly: Boolean = false,
    textStyle: androidx.compose.ui.text.TextStyle = MaterialTheme.typography.bodyMedium,
    label: (@Composable () -> Unit)? = null,
    placeholder: (@Composable () -> Unit)? = null,
    isError: Boolean = false,
    visualTransformation: androidx.compose.ui.text.input.VisualTransformation = androidx.compose.ui.text.input.VisualTransformation.None,
    keyboardOptions: androidx.compose.foundation.text.KeyboardOptions = androidx.compose.foundation.text.KeyboardOptions.Default,
    keyboardActions: androidx.compose.foundation.text.KeyboardActions = androidx.compose.foundation.text.KeyboardActions.Default,
    singleLine: Boolean = true,
    shape: androidx.compose.ui.graphics.Shape = BauhausCornerShape,
) {
    val interaction = androidx.compose.runtime.remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
    val colors = androidx.compose.material3.OutlinedTextFieldDefaults.colors()
    val textColor = when { !enabled -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f); isError -> MaterialTheme.colorScheme.error; else -> MaterialTheme.colorScheme.onSurface }
    androidx.compose.foundation.text.BasicTextField(
        value = value, onValueChange = onValueChange,
        modifier = modifier.height(CONTROL_HEIGHT),
        enabled = enabled, readOnly = readOnly, singleLine = singleLine, maxLines = if (singleLine) 1 else Int.MAX_VALUE,
        textStyle = textStyle.merge(androidx.compose.ui.text.TextStyle(color = textColor)),
        cursorBrush = androidx.compose.ui.graphics.SolidColor(if (isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary),
        visualTransformation = visualTransformation, keyboardOptions = keyboardOptions, keyboardActions = keyboardActions,
        interactionSource = interaction,
        decorationBox = { inner ->
            androidx.compose.material3.OutlinedTextFieldDefaults.DecorationBox(
                value = value.text, innerTextField = inner, enabled = enabled, singleLine = singleLine,
                visualTransformation = visualTransformation, interactionSource = interaction, isError = isError,
                label = label?.let { l -> { androidx.compose.runtime.CompositionLocalProvider(androidx.compose.material3.LocalTextStyle provides MaterialTheme.typography.bodyMedium) { l() } } },
                placeholder = placeholder, colors = colors,
                contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                container = { androidx.compose.material3.OutlinedTextFieldDefaults.ContainerBox(enabled, isError, interaction, colors, shape) }
            )
        }
    )
}

/** String-Variante von [CompactTextField]. */
@Composable
fun CompactTextField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    readOnly: Boolean = false,
    textStyle: androidx.compose.ui.text.TextStyle = MaterialTheme.typography.bodyMedium,
    label: (@Composable () -> Unit)? = null,
    placeholder: (@Composable () -> Unit)? = null,
    isError: Boolean = false,
    visualTransformation: androidx.compose.ui.text.input.VisualTransformation = androidx.compose.ui.text.input.VisualTransformation.None,
    keyboardOptions: androidx.compose.foundation.text.KeyboardOptions = androidx.compose.foundation.text.KeyboardOptions.Default,
    keyboardActions: androidx.compose.foundation.text.KeyboardActions = androidx.compose.foundation.text.KeyboardActions.Default,
    singleLine: Boolean = true,
    shape: androidx.compose.ui.graphics.Shape = BauhausCornerShape,
) {
    // TextFieldValue intern halten, damit die Cursorposition beim Tippen erhalten bleibt
    var tfv by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(androidx.compose.ui.text.input.TextFieldValue(value)) }
    val shown = if (tfv.text == value) tfv else tfv.copy(text = value, selection = androidx.compose.ui.text.TextRange(value.length))
    CompactTextField(shown, { v -> tfv = v; if (v.text != value) onValueChange(v.text) }, modifier, enabled, readOnly, textStyle, label, placeholder,
        isError, visualTransformation, keyboardOptions, keyboardActions, singleLine, shape)
}

/** SNR-Farbe (Nachbarn, Repeater in Reichweite): ≥ 5 dB grün, ≥ −5 dB ocker, sonst rot; unbekannt grau. */
@Composable
fun snrColor(snr: Double?): Color = when {
    snr == null -> MaterialTheme.colorScheme.onSurfaceVariant
    snr >= 5 -> LocalBauhausColors.current.successGreen
    snr >= -5 -> LocalBauhausColors.current.ochre
    else -> LocalBauhausColors.current.signalRed
}
