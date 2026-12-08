package io.github.taskin26.baskonus.ui

import android.os.PowerManager
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.taskin26.baskonus.ConversationKey
import io.github.taskin26.baskonus.RadioMode
import io.github.taskin26.baskonus.Repository
import io.github.taskin26.baskonus.Sound
import io.github.taskin26.baskonus.Voice
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

private val QUICK_EMOJIS = listOf(
    "👍", "👎", "👌", "✌️", "🤞", "🤟", "🤙", "👋", "👏", "🙏", "💪", "🤝", "👊", "☝️", "👉", "❤️", "😂", "😍", "😘",
    "😎", "🤔", "😮", "😢", "😡", "😴", "🎉", "🔥", "🌹", "☕", "🍽️", "🚗", "🏠"
)
private val CODE_EMOJIS = listOf(
    "🦅", "🦁", "🐺", "🦊", "🐻", "🐯", "🐬", "🦋", "🐝", "🐓", "🌹", "🌻", "🍀", "⭐", "🌙", "⚡", "🔥", "👑", "💎", "🎸",
    "⚽", "🚐", "🚀", "⚓"
)

/** Dokununca hemen gönderilen emojiler. */
@Composable
fun EmojiBar(enabled: Boolean, onSend: (String) -> Unit) {
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
        QUICK_EMOJIS.forEach { EmojiButton(it, enabled) { onSend(it) } }
    }
}

@Composable
private fun EmojiButton(emoji: String, enabled: Boolean = true, onClick: () -> Unit) {
    Box(
        Modifier.size(48.dp).clip(CircleShape).clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center
    ) { Text(emoji, fontSize = 26.sp) }
}

private object FullDuration : MotionDurationScale {
    override val scaleFactor = 1f
}

/** Gelen ve gönderilen emoji ekranda büyüyerek yükselir. */
@Composable
fun EmojiOverlay(repository: Repository, locked: Boolean = false) {
    val context = LocalContext.current
    val power = remember { context.getSystemService(PowerManager::class.java) }
    val event by repository.emojiEvent.collectAsStateWithLifecycle()
    val progress = remember { Animatable(1f) }
    LaunchedEffect(event?.id) {
        val arrived = event ?: return@LaunchedEffect
        if (locked) { // Ekran yanıp görüntü oturmadan oynamasın
            withTimeoutOrNull(5000) { while (!power.isInteractive) delay(50) }
            delay(600)
        }
        if (!repository.claimEmoji(arrived)) return@LaunchedEffect
        progress.snapTo(0f)
        // Pil tasarrufu animasyonları kapatsa bile emoji görünsün
        withContext(FullDuration) { progress.animateTo(1f, tween(if (locked) 4000 else 2200)) }
    }
    val current = event ?: return
    if (progress.value >= 1f) return
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.graphicsLayer {
                val p = progress.value
                val scale = 0.4f + 0.6f * (p * 6).coerceAtMost(1f)
                scaleX = scale
                scaleY = scale
                translationY = -p * 160.dp.toPx()
                alpha = ((1 - p) * 3).coerceAtMost(1f)
            }
        ) {
            Text(current.emoji, fontSize = 110.sp)
            Surface(shape = CircleShape) { // Yeşil düğmenin üstünde de okunsun
                Text(
                    current.from,
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun FunSheet(repository: Repository, key: ConversationKey, onClose: () -> Unit) {
    val radioMode by repository.radioMode.collectAsStateWithLifecycle()
    val voice by repository.voice.collectAsStateWithLifecycle()
    ModalBottomSheet(onDismissRequest = onClose, sheetState = rememberModalBottomSheetState(true)) {
        Column(
            Modifier.verticalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text("Konuşmaları nasıl duyayım?", style = MaterialTheme.typography.titleMedium)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                RadioMode.entries.forEach {
                    FilterChip(
                        selected = it == radioMode,
                        onClick = { repository.setRadioMode(it) },
                        label = { Text(it.label) }
                    )
                }
            }
            Text("Sesini değiştir", style = MaterialTheme.typography.titleMedium)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Voice.entries.forEach {
                    FilterChip(selected = it == voice, onClick = { repository.setVoice(it) }, label = { Text(it.label) })
                }
            }
            Text("Ses gönder", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 8.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Sound.entries.forEach {
                    OutlinedButton(onClick = { repository.startTalking(key, it) }) { Text(it.label) }
                }
            }
        }
    }
}

/** Profilde kod adı emojisi seçimi. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CodeEmojiPicker(selected: String?, onSelect: (String) -> Unit) {
    Column {
        Text("Kod adı emojin", style = MaterialTheme.typography.titleMedium)
        Text(
            if (selected == null) "Adının önünde herkese görünür." else "$selected seçili. Kaldırmak için yeniden dokun.",
            style = MaterialTheme.typography.bodySmall
        )
        FlowRow {
            CODE_EMOJIS.forEach { emoji ->
                EmojiButton(emoji) { onSelect(if (emoji == selected) "" else emoji) }
            }
        }
    }
}
