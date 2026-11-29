package com.meshcore.desktop.ui

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.ScrollbarStyle
import androidx.compose.foundation.VerticalScrollbar
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import com.meshcore.repeater.ui.theme.BauhausCornerShape
import com.meshcore.repeater.ui.theme.LocalBauhausColors
import kotlinx.coroutines.launch

/** Tasten der Listen-Navigation. */
enum class NavKey { UP, DOWN, PAGE_UP, PAGE_DOWN, HOME, END }

/** Reine Navigationsregel (Unit-getestet): neue Position aus Taste, aktueller Position, Länge und Seitengröße. */
object ListKeyNav {
    fun keyOf(e: KeyEvent): NavKey? = if (e.type != KeyEventType.KeyDown) null else when (e.key) {
        Key.DirectionUp -> NavKey.UP
        Key.DirectionDown -> NavKey.DOWN
        Key.PageUp -> NavKey.PAGE_UP
        Key.PageDown -> NavKey.PAGE_DOWN
        Key.MoveHome -> NavKey.HOME
        Key.MoveEnd -> NavKey.END
        else -> null
    }

    /** [index] = -1: noch nichts gewählt (↓ wählt den ersten, ↑ den letzten Eintrag). */
    fun next(key: NavKey, index: Int, size: Int, pageSize: Int): Int {
        if (size <= 0) return -1
        val page = pageSize.coerceAtLeast(1)
        val i = if (index < 0) (if (key == NavKey.UP || key == NavKey.PAGE_UP) size else -1) else index
        return when (key) {
            NavKey.UP -> i - 1
            NavKey.DOWN -> i + 1
            NavKey.PAGE_UP -> i - page
            NavKey.PAGE_DOWN -> i + page
            NavKey.HOME -> 0
            NavKey.END -> size - 1
        }.coerceIn(0, size - 1)
    }

    /** Pixel-Scrollposition für normale Spalten (Zeile = [lineStepPx], Seite = Sichtbereich minus eine Zeile). */
    fun nextScroll(key: NavKey, value: Int, max: Int, viewport: Int, lineStepPx: Int = 48): Int = when (key) {
        NavKey.UP -> value - lineStepPx
        NavKey.DOWN -> value + lineStepPx
        NavKey.PAGE_UP -> value - (viewport - lineStepPx).coerceAtLeast(lineStepPx)
        NavKey.PAGE_DOWN -> value + (viewport - lineStepPx).coerceAtLeast(lineStepPx)
        NavKey.HOME -> 0
        NavKey.END -> max
    }.coerceIn(0, max.coerceAtLeast(0))
}

/** Bauhaus-Scrollbar: eckig (2 dp), 8 dp breit, im Ruhezustand dezent sichtbar, beim Greifen kräftig. */
@Composable
fun bauhausScrollbarStyle(): ScrollbarStyle = ScrollbarStyle(
    minimalHeight = 32.dp,
    thickness = 8.dp,
    shape = BauhausCornerShape,
    hoverDurationMillis = 150,
    unhoverColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.28f),
    hoverColor = LocalBauhausColors.current.cobalt
)

/** Fokusrahmen: dezente Kobalt-Linie, solange eine Auswahlliste ([KeyboardList]) die Tastatur hat – nicht bei Layout-Spalten. */
private fun Modifier.focusFrame(focused: Boolean, color: Color): Modifier =
    if (focused) border(1.dp, color.copy(alpha = 0.7f), BauhausCornerShape) else this

/**
 * Scrollbare Spalte mit greifbarer Scrollbar rechts und Tastatur: ↑/↓ zeilenweise, Bild↑/↓ seitenweise,
 * Pos1/Ende. Fokus per Klick auf eine freie Stelle oder Tab.
 */
@Composable
fun ScrollColumn(
    modifier: Modifier = Modifier,
    state: ScrollState = rememberScrollState(),
    verticalArrangement: androidx.compose.foundation.layout.Arrangement.Vertical = androidx.compose.foundation.layout.Arrangement.Top,
    content: @Composable ColumnScope.() -> Unit
) {
    val scope = rememberCoroutineScope()
    val fr = remember { FocusRequester() }
    // Nur wenn die Spalte selbst den Fokus hat: ↑/↓/Pos1/Ende aus einem Textfeld darin (z. B. TX im EIRP-Rechner)
    // sollen nicht die ganze Spalte mitscrollen
    var selfFocused by remember { mutableStateOf(false) }
    // Layout-Spalte (Seitenmenü, Screen-Spalten): bleibt fokussierbar für die Tasten, aber ohne sichtbaren Fokusrahmen
    Box(modifier) {
        Column(
            Modifier.fillMaxSize()
                .focusRequester(fr).onFocusChanged { selfFocused = it.isFocused }.focusable()
                .onKeyEvent { e ->
                    if (!selfFocused) return@onKeyEvent false
                    val k = ListKeyNav.keyOf(e) ?: return@onKeyEvent false
                    scope.launch { state.animateScrollTo(ListKeyNav.nextScroll(k, state.value, state.maxValue, state.viewportSize)) }
                    true
                }
                .pointerInput(Unit) { detectTapGestures { fr.requestFocus() } }
                .verticalScroll(state)
                .padding(end = 14.dp),
            verticalArrangement = verticalArrangement,
            content = content
        )
        VerticalScrollbar(rememberScrollbarAdapter(state), Modifier.align(Alignment.CenterEnd).fillMaxHeight(), style = bauhausScrollbarStyle())
    }
}

/** Lazy-Liste ohne Auswahl (Protokoll/CLI): Scrollbar + Tasten scrollen die sichtbaren Zeilen. */
@Composable
fun ScrollLazyList(
    modifier: Modifier = Modifier,
    state: LazyListState = rememberLazyListState(),
    content: LazyListScope.() -> Unit
) {
    val scope = rememberCoroutineScope()
    val fr = remember { FocusRequester() }
    var selfFocused by remember { mutableStateOf(false) }
    // Protokoll/Transkript: fokussierbar für die Tasten, ohne sichtbaren Fokusrahmen
    Box(modifier) {
        LazyColumn(
            state = state,
            modifier = Modifier.fillMaxSize()
                .focusRequester(fr).onFocusChanged { selfFocused = it.isFocused }.focusable()
                .onKeyEvent { e ->
                    if (!selfFocused) return@onKeyEvent false
                    val k = ListKeyNav.keyOf(e) ?: return@onKeyEvent false
                    val n = state.layoutInfo.totalItemsCount
                    val visible = state.layoutInfo.visibleItemsInfo.size
                    val target = ListKeyNav.next(k, state.firstVisibleItemIndex, n, visible - 1)
                    scope.launch { state.scrollToItem(target) }
                    true
                }
                .pointerInput(Unit) { detectTapGestures { fr.requestFocus() } }
                .padding(end = 14.dp),
            content = content
        )
        VerticalScrollbar(rememberScrollbarAdapter(state), Modifier.align(Alignment.CenterEnd).fillMaxHeight(), style = bauhausScrollbarStyle())
    }
}

/**
 * Liste mit Auswahl (Repeater-Konfiguration, Repeater-/Kontaktauswahl, Nachbarn): ↑/↓ bewegt die Auswahl und scrollt
 * mit, Bild↑/↓ seitenweise, Pos1/Ende; Enter ruft [onEnter] (z. B. Bearbeitung rechts fokussieren). Klick wählt aus
 * und gibt der Liste den Tastaturfokus.
 */
@Composable
fun <T> KeyboardList(
    items: List<T>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    key: ((T) -> Any)? = null,
    onEnter: ((Int) -> Unit)? = null,
    state: LazyListState = rememberLazyListState(),
    focusRequester: FocusRequester = remember { FocusRequester() },
    row: @Composable BoxScope.(item: T, selected: Boolean, select: () -> Unit) -> Unit
) {
    val scope = rememberCoroutineScope()
    var focused by remember { mutableStateOf(false) }
    fun moveTo(i: Int) {
        if (i < 0) return
        onSelect(i)
        scope.launch {
            val info = state.layoutInfo.visibleItemsInfo
            val first = info.firstOrNull()?.index ?: 0
            val last = info.lastOrNull()?.index ?: 0
            // nur scrollen, wenn die Auswahl den sichtbaren Bereich verlässt (ruhiges Mitlaufen)
            if (i < first) state.scrollToItem(i) else if (i >= last) state.scrollToItem((i - (last - first) + 1).coerceAtLeast(0))
        }
    }
    Box(modifier.focusFrame(focused, LocalBauhausColors.current.cobalt)) {
        LazyColumn(
            state = state,
            modifier = Modifier.fillMaxSize()
                .focusRequester(focusRequester).onFocusChanged { focused = it.isFocused }.focusable()
                .onKeyEvent { e ->
                    if (e.type == KeyEventType.KeyDown && (e.key == Key.Enter || e.key == Key.NumPadEnter)) {
                        if (selectedIndex in items.indices) { onEnter?.invoke(selectedIndex); return@onKeyEvent onEnter != null }
                        return@onKeyEvent false
                    }
                    val k = ListKeyNav.keyOf(e) ?: return@onKeyEvent false
                    val page = (state.layoutInfo.visibleItemsInfo.size - 1).coerceAtLeast(1)
                    moveTo(ListKeyNav.next(k, selectedIndex, items.size, page))
                    true
                }
                .padding(end = 14.dp)
        ) {
            itemsIndexed(items, key = key?.let { k -> { _: Int, it: T -> k(it) } }) { i, item ->
                Box { row(item, i == selectedIndex) { onSelect(i); focusRequester.requestFocus() } }
            }
        }
        VerticalScrollbar(rememberScrollbarAdapter(state), Modifier.align(Alignment.CenterEnd).fillMaxHeight(), style = bauhausScrollbarStyle())
    }
}
