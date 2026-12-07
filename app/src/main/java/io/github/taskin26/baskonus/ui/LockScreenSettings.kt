package io.github.taskin26.baskonus.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import io.github.taskin26.baskonus.LockScreen
import io.github.taskin26.baskonus.Repository

/** Profil ekranındaki "kilit ekranında aç" ayarı ve izin adımları. */
@Composable
fun LockScreenSettings(repository: Repository) {
    val context = LocalContext.current
    var enabled by remember { mutableStateOf(repository.openWhenLocked) }
    var overlay by remember { mutableStateOf(LockScreen.canDrawOverlays(context)) }
    var xiaomi by remember { mutableStateOf(LockScreen.hasXiaomiPermissions(context)) }
    LifecycleResumeEffect(Unit) { // Ayarlardan dönünce yenile
        overlay = LockScreen.canDrawOverlays(context)
        xiaomi = LockScreen.hasXiaomiPermissions(context)
        onPauseOrDispose { }
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Kilit ekranında aç", style = MaterialTheme.typography.titleMedium)
                Text(
                    "Ekran kapalıyken biri konuşunca konuşma ekranı açılır, kilidi açmadan cevap verirsin.",
                    style = MaterialTheme.typography.bodySmall
                )
            }
            Switch(checked = enabled, onCheckedChange = { enabled = it; repository.openWhenLocked = it })
        }
        if (enabled && !overlay) {
            Text("Listeden Bas Konuş'u seçip izni aç.", style = MaterialTheme.typography.bodySmall)
            Button(onClick = { LockScreen.requestOverlay(context) }, modifier = Modifier.fillMaxWidth()) {
                Text("Üstte gösterme izni ver")
            }
        }
        if (enabled && !xiaomi) {
            Text(
                "Xiaomi'de şu iki izni de aç: \"Kilit ekranında göster\" ve " +
                    "\"Arka planda çalışırken yeni pencere aç\".",
                style = MaterialTheme.typography.bodySmall
            )
            OutlinedButton(
                onClick = { LockScreen.requestXiaomiPermissions(context) },
                modifier = Modifier.fillMaxWidth()
            ) { Text("Xiaomi izinlerini aç") }
        }
        if (enabled && overlay && xiaomi) {
            Text("✓ İzinler tamam", color = MaterialTheme.colorScheme.primary)
        }
    }
}

/** İzinler eksikse ana ekranda bir kez kapatılabilen öneri. */
@Composable
fun LockScreenTip(repository: Repository, onSetup: () -> Unit) {
    val context = LocalContext.current
    var visible by remember { mutableStateOf(false) }
    LifecycleResumeEffect(Unit) {
        visible = repository.openWhenLocked && !repository.lockTipDismissed && !LockScreen.isReady(context)
        onPauseOrDispose { }
    }
    if (!visible) return
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)
    ) {
        Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp)) {
            Text("Ekran kapalıyken de hemen cevap ver", style = MaterialTheme.typography.titleMedium)
            Text("Konuşma gelince ekranın açılması için izin gerekiyor.", style = MaterialTheme.typography.bodySmall)
            Row {
                TextButton(onClick = onSetup) { Text("Ayarla") }
                TextButton(onClick = { repository.lockTipDismissed = true; visible = false }) { Text("Gerek yok") }
            }
        }
    }
}
