package com.meshcore.repeater.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.material3.DrawerDefaults
import androidx.compose.material3.DrawerValue
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.composed
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntOffset
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * Zustand des interaktiven Bauhaus-Drawers (v1.22). Gleiche Oberfläche wie Material `DrawerState`
 * (`isOpen`, `isClosed`, `targetValue`, `open()`, `close()`), damit der Aufrufer unverändert bleibt.
 */
@Stable
class BauhausDrawerState(initiallyOpen: Boolean = false) {
    /** 0 = geschlossen, 1 = offen. */
    internal val fraction = Animatable(if (initiallyOpen) 1f else 0f)

    var currentValue by mutableStateOf(if (initiallyOpen) DrawerValue.Open else DrawerValue.Closed)
        private set
    /** Ziel der laufenden Bewegung bzw. der aktuelle Ruhezustand. */
    var targetValue by mutableStateOf(currentValue)
        private set

    /** Offen oder auf dem Weg dorthin (Zurück-Taste schließt dann sofort). */
    val isOpen: Boolean get() = targetValue == DrawerValue.Open
    val isClosed: Boolean get() = !isOpen

    suspend fun open() = animateTo(DrawerValue.Open)
    suspend fun close() = animateTo(DrawerValue.Closed)

    internal suspend fun animateTo(value: DrawerValue) {
        targetValue = value
        fraction.animateTo(if (value == DrawerValue.Open) 1f else 0f, tween(durationMillis = 220))
        currentValue = value
    }

    /** Während des Ziehens: Position direkt setzen (stoppt eine laufende Animation). */
    internal suspend fun dragTo(f: Float) { fraction.snapTo(f) }

    companion object {
        val Saver = Saver<BauhausDrawerState, Boolean>(save = { it.currentValue == DrawerValue.Open }, restore = { BauhausDrawerState(it) })
    }
}

/**
 * Reservierte Flächen (v1.23): Slider, Slide-to-Confirm und Karte melden ihre Bounds (Root-Koordinaten). Setzt der
 * Finger bei geschlossenem Menü dort auf, übernimmt der Drawer die Geste garantiert nicht – schon ab dem Down-Event,
 * unabhängig davon, wann das Kind konsumiert.
 */
class DrawerGestureExclusions {
    private val rects = HashMap<Any, Rect>()
    internal fun put(key: Any, r: Rect) { rects[key] = r }
    internal fun remove(key: Any) { rects.remove(key) }
    fun contains(p: Offset): Boolean = rects.values.any { it.contains(p) }
}

val LocalDrawerGestureExclusions = staticCompositionLocalOf<DrawerGestureExclusions?> { null }

/** Fläche dieses Elements für die Drawer-Geste reservieren (z. B. Slider-Zeile). */
fun Modifier.excludeFromDrawerGesture(): Modifier = composed {
    val reg = LocalDrawerGestureExclusions.current ?: return@composed this
    val key = remember { Any() }
    DisposableEffect(reg) { onDispose { reg.remove(key) } }
    onGloballyPositioned { reg.put(key, it.boundsInRoot()) }
}

@Composable
fun rememberBauhausDrawerState(): BauhausDrawerState = rememberSaveable(saver = BauhausDrawerState.Saver) { BauhausDrawerState() }

/**
 * Schlanker Modal-Drawer im Aussehen von `ModalNavigationDrawer`: Menü links, abgedunkeltes Scrim daneben
 * (Antippen schließt). Gesten im Pass `Initial` über die ganze Fläche: Eine waagerechte Geste ab 12 dp
 * (|dx| > |dy| · 1,4) übernimmt der Drawer und bewegt das Menü 1:1 mit dem Finger; beim Loslassen rastet es ab
 * 35 % Weg oder bei zügigem Wisch ein. Hat ein Kind-Element die Geste vorher konsumiert (Slider,
 * Slide-to-Confirm, Karte, vertikaler Scroller), bleibt der Drawer unbeteiligt. System-Zurück: `BackHandler`
 * beim Aufrufer.
 */
@Composable
fun BauhausModalDrawer(
    state: BauhausDrawerState,
    drawerContent: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    /** v2.0: optionale rechte Seitenleiste (Wischen von rechts nach links), gespiegelt zum linken Menü. */
    endState: BauhausDrawerState? = null,
    endDrawerContent: (@Composable () -> Unit)? = null,
    content: @Composable BoxScope.() -> Unit
) {
    val scope = rememberCoroutineScope()
    var widthPx by remember { mutableFloatStateOf(0f) }
    var endWidthPx by remember { mutableFloatStateOf(0f) }
    val scrimColor = DrawerDefaults.scrimColor
    val exclusions = remember { DrawerGestureExclusions() }
    var originInRoot by remember { mutableStateOf(Offset.Zero) }
    val hasEnd = endState != null && endDrawerContent != null

    Box(
        modifier
            .fillMaxSize()
            .onGloballyPositioned { originInRoot = it.positionInRoot() }
            .pointerInput(state, endState) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    val startF = state.fraction.value
                    val endF = endState?.fraction?.value ?: 0f
                    val excluded = exclusions.contains(down.position + originInRoot)
                    var childConsumed = false
                    var side: DrawerGesture.Side? = null   // erst festgelegt, wenn eine Seite die Geste übernimmt
                    var observed = false   // erst nach einem beobachteten Main-Pass übernehmen (schneller Wisch auf Slider)
                    val tracker = VelocityTracker()
                    tracker.addPosition(down.uptimeMillis, down.position)
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                        tracker.addPosition(change.uptimeMillis, change.position)
                        val dx = change.position.x - down.position.x
                        val dy = change.position.y - down.position.y
                        val claimed = side
                        if (!change.pressed) {
                            if (claimed != null) {
                                change.consume()
                                val st = if (claimed == DrawerGesture.Side.END) endState!! else state
                                val from = if (claimed == DrawerGesture.Side.END) endF else startF
                                val open = DrawerGesture.settleOpen(from >= 0.5f, st.fraction.value, DrawerGesture.mirror(claimed, tracker.calculateVelocity().x), density)
                                scope.launch { st.animateTo(if (open) DrawerValue.Open else DrawerValue.Closed) }
                            }
                            break
                        }
                        if (claimed == null && observed) {
                            val s0 = DrawerGesture.sideFor(dx, startF, endF, hasEnd)
                            if (s0 != null) {
                                val from = if (s0 == DrawerGesture.Side.END) endF else startF
                                if (DrawerGesture.shouldClaim(DrawerGesture.mirror(s0, dx), dy, density, from, childConsumed, excluded)) side = s0
                            }
                        }
                        val now = side
                        if (now != null) {
                            change.consume()   // Kinder (Scroller, Buttons) bekommen die Geste nicht mehr
                            if (now == DrawerGesture.Side.END) {
                                val f = DrawerGesture.fractionFor(endF, -dx, endWidthPx)
                                scope.launch { endState!!.dragTo(f) }
                            } else {
                                val f = DrawerGesture.fractionFor(startF, dx, widthPx)
                                scope.launch { state.dragTo(f) }
                            }
                        } else {
                            // Nach dem Main-Pass prüfen, ob ein Kind die Bewegung beansprucht hat
                            val final = awaitPointerEvent(PointerEventPass.Final)
                            if (final.changes.any { it.id == down.id && it.isConsumed }) childConsumed = true
                            observed = true
                            if (final.changes.none { it.id == down.id && it.pressed }) break
                        }
                    }
                }
            }
    ) {
        CompositionLocalProvider(LocalDrawerGestureExclusions provides exclusions) { content() }
        val f = maxOf(state.fraction.value, endState?.fraction?.value ?: 0f)
        if (f > 0f) {
            Box(
                Modifier
                    .fillMaxSize()
                    .background(scrimColor.copy(alpha = scrimColor.alpha * f))
                    .pointerInput(state, endState) { detectTapGestures { scope.launch { state.close(); endState?.close() } } }
            )
        }
        Box(
            Modifier
                .fillMaxHeight()
                .onSizeChanged { widthPx = it.width.toFloat() }
                .offset { IntOffset(((state.fraction.value - 1f) * widthPx).roundToInt(), 0) }
        ) { drawerContent() }
        if (hasEnd) {
            Box(
                Modifier
                    .align(Alignment.CenterEnd)
                    .fillMaxHeight()
                    .onSizeChanged { endWidthPx = it.width.toFloat() }
                    .offset { IntOffset(((1f - endState!!.fraction.value) * endWidthPx).roundToInt(), 0) }
            ) { endDrawerContent!!() }
        }
    }
}
