package com.meshcore.repeater.ui.components

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color

/**
 * Desktop-Gegenstück zu Androids `ScrollHint.kt` (dort an `LocalConfiguration` gebunden): auf dem Desktop gibt es
 * Scrollbalken und Mausrad, ein Wisch-Hinweis ist nicht nötig – nur das Scrollen selbst. Damit lassen sich gemeinsame
 * Composables wie `DisclaimerDialog` unverändert mitkompilieren.
 */
@Suppress("UNUSED_PARAMETER")
fun Modifier.hintedVerticalScroll(state: ScrollState, always: Boolean = false, fadeColor: Color? = null): Modifier = verticalScroll(state)
