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
