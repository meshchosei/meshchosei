package com.meshcore.desktop.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.meshcore.desktop.AppVersion
import com.meshcore.desktop.update.UpdateNotifier
import com.meshcore.repeater.i18n.tr
import com.meshcore.repeater.service.UpdateCheck
import com.meshcore.repeater.ui.components.MeshchoseiLogo
import com.meshcore.repeater.ui.theme.BauhausCornerShape
import com.meshcore.repeater.ui.theme.LocalBauhausColors
import com.meshcore.repeater.ui.components.MeshchoseiColors

/**
 * Ruhiges Bauhaus-Info-Fenster „Neue Version verfügbar (vX.Y)“ (v2.0): Logo, installierte und neue Version, Release-Notes
 * und Links zu Latest Release und README. Erscheint nur, wenn GitHub eine neuere Version meldet.
 */
@Composable
fun UpdateAvailableDialog(info: UpdateCheck.ReleaseInfo, onLater: () -> Unit, onSkip: () -> Unit) {
    val bc = LocalBauhausColors.current
    AlertDialog(
        onDismissRequest = onLater,
        shape = BauhausCornerShape,
        title = null,
        text = {
            Column(Modifier.width(520.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Column(Modifier.fillMaxWidth().background(MeshchoseiColors.Carbon, BauhausCornerShape).padding(vertical = 10.dp),
                    horizontalAlignment = Alignment.CenterHorizontally) {
                    MeshchoseiLogo(emblemSize = 64.dp, fontSize = 16.sp)
                }
                Text(tr("Neue Version verfügbar ({0})", info.displayVersion), fontWeight = FontWeight.Bold, fontSize = 18.sp, color = bc.cobalt)
                Text(tr("Installiert: v{0}", AppVersion.NAME), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                val notes = UpdateNotifier.plainNotes(info.body)
                if (notes.isNotBlank()) {
                    Text(tr("Release-Notes"), fontWeight = FontWeight.SemiBold, fontSize = 12.sp)
                    Box(Modifier.fillMaxWidth().heightIn(max = 260.dp).border(1.dp, MaterialTheme.colorScheme.outline, BauhausCornerShape)) {
                        Text(notes, fontSize = 12.sp, lineHeight = 17.sp, modifier = Modifier.verticalScroll(rememberScrollState()).padding(10.dp))
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                    LinkText(tr("Latest Release"), UpdateCheck.RELEASES_PAGE_URL)
                    LinkText(tr("README"), UpdateCheck.README_URL)
                }
            }
        },
        confirmButton = {
            Button(onClick = { openUrl(UpdateCheck.RELEASES_PAGE_URL); onLater() }, shape = BauhausCornerShape,
                colors = ButtonDefaults.buttonColors(containerColor = bc.cobalt)) { Text(tr("Zum Download"), fontWeight = FontWeight.Bold) }
        },
        dismissButton = {
            Row {
                TextButton(onClick = onSkip, shape = BauhausCornerShape) { Text(tr("Diese Version überspringen")) }
                TextButton(onClick = onLater, shape = BauhausCornerShape) { Text(tr("Später")) }
            }
        }
    )
}

@Composable
private fun LinkText(label: String, url: String) {
    Text(label, color = LocalBauhausColors.current.cobalt, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, textDecoration = TextDecoration.Underline,
        modifier = Modifier.clickable(role = Role.Button) { openUrl(url) }.padding(vertical = 2.dp))
}
