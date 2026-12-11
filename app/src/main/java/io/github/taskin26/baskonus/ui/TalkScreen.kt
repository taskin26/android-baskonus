package io.github.taskin26.baskonus.ui

import android.Manifest
import android.view.HapticFeedbackConstants
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.taskin26.baskonus.CallActivity
import io.github.taskin26.baskonus.ConversationKey
import io.github.taskin26.baskonus.Kind
import io.github.taskin26.baskonus.Locator
import io.github.taskin26.baskonus.Presence
import io.github.taskin26.baskonus.Relation
import io.github.taskin26.baskonus.Repository
import io.github.taskin26.baskonus.Snapshot
import io.github.taskin26.baskonus.TalkState
import io.github.taskin26.baskonus.Voice

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TalkScreen(
    repository: Repository,
    data: Snapshot,
    key: ConversationKey,
    onTalk: (ConversationKey) -> Unit,
    locked: Boolean = false,
    onBack: () -> Unit
) {
    val contact = data.contacts
        .find { key.kind == Kind.USER && it.person.id == key.id && it.relation == Relation.ACCEPTED }
    val group = data.groups.find { key.kind == Kind.GROUP && it.id == key.id }
    if (contact == null && group == null) {
        LaunchedEffect(Unit) { onBack() } // Kişi veya grup silindi
        return
    }
    val connected by repository.connected.collectAsStateWithLifecycle()
    val talk by repository.talk.collectAsStateWithLifecycle()
    var confirming by remember { mutableStateOf<String?>(null) }
    val voice by repository.voice.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var havingFun by remember { mutableStateOf(false) }
    var addingMember by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf(false) }
    var showingHistory by remember { mutableStateOf(false) }
    val askLocation = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (Locator.isAllowed(context)) repository.sendLocation(key)
    }

    BoxWithConstraints(Modifier.fillMaxSize()) {
    // Bas-konuş dairesi ekran yüksekliğine göre; büyük yazı ve yakınlaştırmada sığmazsa ekran kayar
    val pttSide = (maxHeight * 0.32f).coerceIn(150.dp, 240.dp).coerceAtMost(maxWidth * 0.8f)
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        FlowRow(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            itemVerticalAlignment = Alignment.CenterVertically
        ) {
            TextButton(onClick = onBack) { Text(if (locked) "Kapat" else "‹ Geri", maxLines = 1) }
            Row {
                if (locked) {
                    // Kilitli telefonda kişi ve grup değiştirilemesin
                } else if (contact != null) {
                    TextButton(onClick = { renaming = true }) { Text("Ad ver", maxLines = 1) }
                    TextButton(onClick = { confirming = "remove" }) { Text("Sil", maxLines = 1) }
                    TextButton(onClick = { confirming = "block" }) { Text("Engelle", maxLines = 1) }
                } else {
                    TextButton(onClick = { addingMember = true }) { Text("Kişi ekle", maxLines = 1) }
                    TextButton(onClick = { confirming = "leave" }) { Text("Ayrıl", maxLines = 1) }
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        contact?.let { Avatar(repository, it.person.id, it.person.photo, it.person.name, size = 72.dp) }
        Text(
            contact?.person?.name ?: group!!.name,
            style = MaterialTheme.typography.headlineMedium,
            textAlign = TextAlign.Center
        )
        Text(
            contact?.let { c -> listOfNotNull(c.realName.takeIf { c.renamed }, presenceText(c.person)).joinToString(" · ") }
                ?: group!!.members.joinToString { if (it.id == data.me.id) "Sen" else it.name },
            style = MaterialTheme.typography.bodyLarge,
            textAlign = TextAlign.Center,
            maxLines = 3
        )
        group?.topTalker?.let { top ->
            val name = if (top.userId == data.me.id) "Sen" else group.members.find { it.id == top.userId }?.name
            if (name != null) Text(
                "👑 Haftanın gevezesi: $name (${talkTime(top.ms)})",
                style = MaterialTheme.typography.bodyMedium,
                textAlign = TextAlign.Center
            )
        }
        Spacer(Modifier.height(12.dp))
        Text(
            statusText(connected, talk, key, contact?.person?.presence),
            style = MaterialTheme.typography.titleMedium,
            textAlign = TextAlign.Center,
            minLines = 2
        )
        // Küçük ekranda düğme küçülür, diğer her şey görünür kalır
        Box(Modifier.fillMaxWidth().padding(vertical = 12.dp), contentAlignment = Alignment.Center) {
            PttButton(
                size = pttSide,
                talk = talk,
                enabled = connected,
                onPress = { onTalk(key) },
                onRelease = repository::stopTalking
            )
        }
        VolumeControl(repository)
        Spacer(Modifier.height(8.dp))
        EmojiBar(enabled = connected) { repository.sendEmoji(key, it) }
        if (!locked) FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
            verticalArrangement = Arrangement.spacedBy(4.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            OutlinedButton(onClick = { havingFun = true }) {
                Text(if (voice == Voice.NORMAL) "🎉 Eğlence" else voice.label)
            }
            if (contact != null) {
                OutlinedButton(enabled = connected, onClick = {
                    context.startActivity(CallActivity.startIntent(context, contact.person.id, contact.person.name))
                }) { Text("📹 Ara") }
                OutlinedButton(enabled = connected, onClick = { repository.nudge(key) }) { Text("👉 Dürt") }
            }
        }
        if (!locked) FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
            verticalArrangement = Arrangement.spacedBy(4.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            OutlinedButton(enabled = connected, onClick = {
                if (Locator.isAllowed(context)) repository.sendLocation(key)
                else askLocation.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
            }) { Text("📍 Konumum") }
            OutlinedButton(onClick = { showingHistory = true }) { Text("🕘 Son 24 saat") }
        }
    }
    }
    if (showingHistory) HistorySheet(repository, key) { showingHistory = false }

    if (havingFun) FunSheet(repository, key) { havingFun = false }
    if (renaming && contact != null) RenameDialog(repository, contact) { renaming = false }
    if (addingMember && group != null) {
        val memberIds = group.members.map { it.id }
        PickPeopleDialog(
            title = "Gruba ekle",
            confirm = "Ekle",
            people = data.contacts.filter { it.relation == Relation.ACCEPTED && it.person.id !in memberIds },
            onClose = { addingMember = false }
        ) { ids ->
            ids.firstNotNullOfOrNull { repository.perform("add_member", "groupId" to group.id, "id" to it) }
        }
    }
    confirming?.let { what ->
        val (title, text) = when (what) {
            "remove" -> "Kişi silinsin mi?" to "İkinizin listesinden de kalkar. Sonra yeniden ekleyebilirsin."
            "block" -> "Kişi engellensin mi?" to
                "Sana birebir konuşamaz ve istek gönderemez. Engeli kaldırmak için numarasını yeniden ekle."
            else -> "Gruptan ayrılıyor musun?" to "Yeniden katılmak için bir üyenin seni eklemesi gerekir."
        }
        AlertDialog(
            onDismissRequest = { confirming = null },
            title = { Text(title) },
            text = { Text(text) },
            confirmButton = {
                TextButton(onClick = {
                    confirming = null
                    if (what == "leave") repository.action("leave_group", "groupId" to key.id)
                    else repository.action("remove_contact", "id" to key.id, "block" to (what == "block"))
                }) { Text("Evet") }
            },
            dismissButton = { TextButton(onClick = { confirming = null }) { Text("Vazgeç") } }
        )
    }
}

private fun talkTime(ms: Int) = if (ms < 60_000) "${ms / 1000} sn" else "${ms / 60_000} dk"

private fun statusText(connected: Boolean, talk: TalkState, key: ConversationKey, presence: Presence?) = when {
    !connected -> "Bağlanıyor..."
    talk is TalkState.Hearing && talk.key == key -> "${talk.speaker} konuşuyor"
    talk is TalkState.Hearing -> "${talk.speaker} konuşuyor (${talk.title})"
    talk is TalkState.Requesting -> "Bekle..."
    talk is TalkState.Talking && talk.sound != null -> "${talk.sound.label} gönderiliyor"
    talk is TalkState.Talking && talk.live == 0 -> "Konuş, sesin kaydediliyor. Sonra dinleyebilecek."
    talk is TalkState.Talking && key.kind == Kind.GROUP && talk.missed > 0 ->
        "Konuş, ${talk.live} kişi dinliyor. ${talk.missed} kişi sonra dinleyebilecek."
    talk is TalkState.Talking && key.kind == Kind.GROUP -> "Konuş, ${talk.live} kişi dinliyor"
    talk is TalkState.Talking -> "Konuş, seni duyuyor"
    presence == Presence.OFFLINE || presence == Presence.BUSY -> "Şu an dinlemiyor. Basılı tutup ses bırakabilirsin."
    else -> "Konuşmak için basılı tut"
}

@Composable
private fun VolumeControl(repository: Repository) {
    val percent by repository.volumePercent.collectAsStateWithLifecycle()
    LifecycleResumeEffect(Unit) {
        repository.refreshVolume()
        onPauseOrDispose { }
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        FilledTonalButton(
            onClick = { repository.changeVolume(up = false) },
            enabled = percent > 0,
            modifier = Modifier.semantics { contentDescription = "Sesi azalt" }
        ) { Text("−", style = MaterialTheme.typography.headlineSmall) }
        Text(
            "Ses %$percent",
            style = MaterialTheme.typography.titleMedium,
            textAlign = TextAlign.Center,
            maxLines = 1,
            modifier = Modifier.padding(horizontal = 12.dp)
        )
        FilledTonalButton(
            onClick = { repository.changeVolume(up = true) },
            enabled = percent < Repository.MAX_VOLUME_PERCENT,
            modifier = Modifier.semantics { contentDescription = "Sesi artır" }
        ) { Text("+", style = MaterialTheme.typography.headlineSmall) }
    }
}

@Composable
private fun PttButton(size: Dp, talk: TalkState, enabled: Boolean, onPress: () -> Unit, onRelease: () -> Unit) {
    val press by rememberUpdatedState(onPress)
    val release by rememberUpdatedState(onRelease)
    val view = LocalView.current
    val talking = talk is TalkState.Talking
    // Konuşmaya başlanabileceğini titreşimle bildir
    LaunchedEffect(talking) { if (talking) view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS) }

    val colors = MaterialTheme.colorScheme
    val (background, foreground) = when {
        !enabled -> colors.surfaceContainer to colors.onSurfaceVariant
        talking -> TalkingRed to Color.White
        talk is TalkState.Hearing -> colors.secondaryContainer to colors.onSecondaryContainer
        talk is TalkState.Requesting -> colors.primaryContainer to colors.onPrimaryContainer
        else -> colors.primary to colors.onPrimary
    }
    Box(
        Modifier
            .size(size)
            .clip(CircleShape)
            .background(background)
            .semantics { role = Role.Button }
            .pointerInput(Unit) {
                awaitEachGesture {
                    awaitFirstDown().consume()
                    press()
                    try {
                        // Parmak düğmeden kaysa da basılı olduğu sürece konuşma sürer
                        do {
                            val event = awaitPointerEvent()
                            event.changes.forEach { it.consume() }
                        } while (event.changes.any { it.pressed })
                    } finally {
                        release()
                    }
                }
            },
        contentAlignment = Alignment.Center
    ) {
        Text(
            when {
                talking -> "KONUŞ"
                talk is TalkState.Hearing -> "DİNLE"
                else -> "BAS KONUŞ"
            },
            style = MaterialTheme.typography.headlineSmall,
            color = foreground
        )
    }
}
