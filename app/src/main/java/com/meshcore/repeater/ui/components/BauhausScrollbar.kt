package com.meshcore.repeater.ui.components

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.meshcore.repeater.ui.theme.BauhausCornerShape
import com.meshcore.repeater.ui.theme.LocalBauhausColors
import kotlin.math.roundToInt

/** Rechenregeln der Scroll-Leiste (v2.0), rein und unit-getestet. Alle Werte in px. */
object ScrollbarRules {
    /** Lage des Schiebers: (Abstand von oben, Höhe); null = nichts zu scrollen → keine Leiste. */
    fun thumb(viewportPx: Float, maxScrollPx: Float, valuePx: Float, minThumbPx: Float): Pair<Float, Float>? {
        if (maxScrollPx <= 0f || viewportPx <= 0f) return null
        val content = viewportPx + maxScrollPx
        val size = (viewportPx * viewportPx / content).coerceAtLeast(minThumbPx).coerceAtMost(viewportPx)
        val offset = (viewportPx - size) * (valuePx.coerceIn(0f, maxScrollPx) / maxScrollPx)
        return offset to size
    }

    /** Ziehen am Schieber um [dyPx] → Scroll-Weg im Inhalt (der Schieber folgt dem Finger 1:1). */
    fun scrollForDrag(dyPx: Float, viewportPx: Float, thumbPx: Float, maxScrollPx: Float): Float {
        val track = viewportPx - thumbPx
        return if (track <= 0f) 0f else dyPx * maxScrollPx / track
    }
}

/**
 * Dezente, gut sichtbare vertikale Scroll-Leiste im Bauhaus-Stil für [state] (z. B. Seitenmenüs, v2.0). Erscheint nur,
 * wenn der Inhalt höher als der sichtbare Bereich ist. Schmaler eckiger Schieber am rechten Rand; per Ziehen bedienbar
 * (Berührfläche 16 dp, beim Ziehen breiter und in Kobaltblau). Als Overlay über den Scrollbereich legen:
 * `Box { Column(Modifier.hintedVerticalScroll(state)) { … }; BauhausScrollbar(state, Modifier.align(Alignment.CenterEnd)) }`.
 */
@Composable
fun BauhausScrollbar(state: ScrollState, modifier: Modifier = Modifier) {
    val density = LocalDensity.current
    val bColors = LocalBauhausColors.current
    var heightPx by remember { mutableFloatStateOf(0f) }
    var dragging by remember { mutableStateOf(false) }
    val minThumb = with(density) { 32.dp.toPx() }
    val thumbWidth by animateDpAsState(if (dragging) 6.dp else 4.dp, label = "scrollbarWidth")
    Box(
        modifier
            .fillMaxHeight()
            .width(16.dp)
            .onSizeChanged { heightPx = it.height.toFloat() }
            .semantics { contentDescription = "Scroll-Leiste" }
            .pointerInput(state) {
                detectVerticalDragGestures(
                    onDragStart = { dragging = true },
                    onDragEnd = { dragging = false },
                    onDragCancel = { dragging = false }
                ) { change, dy ->
                    val t = ScrollbarRules.thumb(heightPx, state.maxValue.toFloat(), state.value.toFloat(), minThumb) ?: return@detectVerticalDragGestures
                    change.consume()
                    state.dispatchRawDelta(ScrollbarRules.scrollForDrag(dy, heightPx, t.second, state.maxValue.toFloat()))
                }
            }
    ) {
        val t = ScrollbarRules.thumb(heightPx, state.maxValue.toFloat(), state.value.toFloat(), minThumb) ?: return@Box
        Box(
            Modifier
                .align(Alignment.TopEnd)
                .padding(end = 3.dp)
                .offset { IntOffset(0, t.first.roundToInt()) }
                .width(thumbWidth)
                .height(with(density) { t.second.toDp() })
                .background(
                    if (dragging) bColors.cobalt else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f),
                    BauhausCornerShape
                )
        )
    }
}

