package io.github.taskin26.baskonus.ui

import android.content.Intent
import android.text.format.DateUtils
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.taskin26.baskonus.ConversationKey
import io.github.taskin26.baskonus.Locator
import io.github.taskin26.baskonus.Repository
import io.github.taskin26.baskonus.VoiceMessage

/** Son 24 saatte bu kişiyle ya da grupta konuşulanlar; yeniden dinlenebilir. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HistorySheet(repository: Repository, key: ConversationKey, onClose: () -> Unit) {
    var items by remember { mutableStateOf<List<VoiceMessage>?>(null) }
    val playingId by repository.playingId.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val list = rememberLazyListState()
    LaunchedEffect(key) { items = repository.history(key).orEmpty() }
    LaunchedEffect(items) { items?.let { if (it.isNotEmpty()) list.scrollToItem(it.size - 1) } }
    ModalBottomSheet(onDismissRequest = onClose) {
        Text(
            "Son 24 saat",
            style = MaterialTheme.typography.titleLarge,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
        )
        val current = items
        when {
            current == null -> Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }
            current.isEmpty() -> Text(
                "Son 24 saatte konuşma yok.",
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 32.dp)
            )
            else -> LazyColumn(state = list, modifier = Modifier.heightIn(max = 480.dp).padding(bottom = 16.dp)) {
                items(current, key = { it.id }) { message ->
                    val time = DateUtils.formatDateTime(context, message.createdAt, DateUtils.FORMAT_SHOW_TIME)
                    ListItem(
                        headlineContent = { Text(message.senderName) },
                        supportingContent = {
                            Text(if (message.lat != null) "📍 Konum • $time" else "${(message.durationMs + 999) / 1000} sn • $time")
                        },
                        trailingContent = {
                            if (message.lat != null && message.lon != null) {
                                TextButton(onClick = {
                                    runCatching {
                                        context.startActivity(Intent(Intent.ACTION_VIEW, Locator.mapUrl(message.lat, message.lon).toUri()))
                                    }
                                }) { Text("Haritada aç") }
                            } else {
                                TextButton(onClick = { repository.toggleMessage(message) }) {
                                    Text(if (playingId == message.id) "Durdur" else "Dinle")
                                }
                            }
                        }
                    )
                    HorizontalDivider()
                }
            }
        }
    }
}
