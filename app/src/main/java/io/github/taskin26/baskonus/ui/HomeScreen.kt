package io.github.taskin26.baskonus.ui

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.provider.ContactsContract
import android.text.format.DateUtils
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.taskin26.baskonus.Contact
import io.github.taskin26.baskonus.ConversationKey
import io.github.taskin26.baskonus.Invite
import io.github.taskin26.baskonus.Kind
import io.github.taskin26.baskonus.Locator
import io.github.taskin26.baskonus.PhoneBook
import io.github.taskin26.baskonus.Presence
import io.github.taskin26.baskonus.Relation
import io.github.taskin26.baskonus.Repository
import io.github.taskin26.baskonus.ResetRequest
import io.github.taskin26.baskonus.Snapshot
import io.github.taskin26.baskonus.TalkState
import io.github.taskin26.baskonus.birthdaysToday
import kotlinx.coroutines.launch

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun HomeScreen(
    repository: Repository,
    data: Snapshot,
    tab: Int,
    onTab: (Int) -> Unit,
    onOpen: (ConversationKey) -> Unit,
    onProfile: () -> Unit,
    onSettings: () -> Unit
) {
    var sos by remember { mutableStateOf(false) }
    val connected by repository.connected.collectAsStateWithLifecycle()
    val talk by repository.talk.collectAsStateWithLifecycle()
    val newVersion by repository.newVersion.collectAsStateWithLifecycle()
    val unheard = data.messages.count { !it.heard }

    Column(Modifier.fillMaxSize()) {
        // Büyük yazıda düğmeler başlığı sıkıştırmasın, sığmazsa alt satıra geçsin
        FlowRow(
            Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            itemVerticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.padding(end = 8.dp)) {
                Text("Bas Konuş", style = MaterialTheme.typography.headlineSmall, maxLines = 1, softWrap = false)
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    val presence = when {
                        !connected -> Presence.OFFLINE
                        data.me.busy -> Presence.BUSY
                        else -> Presence.ONLINE
                    }
                    PresenceDot(presence)
                    Text(
                        if (connected) presenceText(presence) else "Bağlanıyor...",
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
            }
            Row {
                // Acil durumda Ayarlar'da aranmasın; göndermek için yine basılı tutmak ve geri sayım gerekir
                TextButton(onClick = { sos = true }) {
                    Text("🆘 SOS", color = MaterialTheme.colorScheme.error, fontWeight = FontWeight.Bold, maxLines = 1)
                }
                TextButton(onClick = onProfile) { Text("Profilim", maxLines = 1) }
                TextButton(onClick = onSettings) { Text("Ayarlar", maxLines = 1) }
            }
        }
        if (sos) SosDialog(repository, sosRecipients(repository, data)) { sos = false }
        newVersion?.let { UpdateBanner(repository, it) }
        SetupTip(repository, data.me.email != null, onSettings, onProfile)
        BirthdayBanner(repository, data)
        data.resetRequests.firstOrNull()?.let { ResetRequestCard(repository, it) }
        (talk as? TalkState.Hearing)?.let { hearing ->
            Button(
                onClick = { onOpen(hearing.key) },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)
            ) { Text("${hearing.speaker} konuşuyor • Aç") }
        }
        TabRow(selectedTabIndex = tab) {
            val titles = listOf("Kişiler", "Gruplar", if (unheard > 0) "Kaçırılan ($unheard)" else "Kaçırılan")
            titles.forEachIndexed { index, title ->
                Tab(selected = tab == index, onClick = { onTab(index) }, text = { Text(title, maxLines = 1) })
            }
        }
        when (tab) {
            0 -> ContactsTab(repository, data, onOpen)
            1 -> GroupsTab(repository, data, onOpen)
            else -> MessagesTab(repository, data)
        }
    }
}

@Composable
private fun UpdateBanner(repository: Repository, version: String) {
    val progress by repository.updateProgress.collectAsStateWithLifecycle()
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)
    ) {
        Row(
            Modifier.padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f)) {
                Text("Yeni sürüm var: $version", style = MaterialTheme.typography.titleMedium)
                Text("Hesabın ve kişilerin kalır.", style = MaterialTheme.typography.bodySmall)
            }
            Button(onClick = repository::installUpdate, enabled = progress == null) {
                Text(progress?.let { "%$it" } ?: "Güncelle")
            }
        }
    }
}

/** Yöneticiye: şifresini unutan kişiye bağlantıyı gönder. */
@Composable
private fun ResetRequestCard(repository: Repository, request: ResetRequest) {
    val context = LocalContext.current
    val send = { sms: Boolean ->
        repository.createReset(request.id) { code, phone -> Invite.sendReset(context, code, phone, sms) }
    }
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)
    ) {
        Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 4.dp)) {
            Text("${request.name} şifresini unuttu", style = MaterialTheme.typography.titleMedium)
            Text("${request.phone} • Yenileme bağlantısını gönder", style = MaterialTheme.typography.bodySmall)
            Row {
                TextButton(onClick = { send(true) }) { Text("SMS") }
                TextButton(onClick = { send(false) }) { Text("WhatsApp") }
                TextButton(onClick = { repository.action("dismiss_reset", "id" to request.id) }) { Text("Yok say") }
            }
        }
    }
}

@Composable
private fun ContactsTab(repository: Repository, data: Snapshot, onOpen: (ConversationKey) -> Unit) {
    val context = LocalContext.current
    var adding by remember { mutableStateOf(false) }
    val sorted = data.contacts.sortedBy {
        when (it.relation) {
            Relation.INCOMING -> 0
            Relation.ACCEPTED -> 1 + it.person.presence.ordinal
            Relation.OUTGOING -> 9
        }
    }
    Column(Modifier.fillMaxSize()) {
        PhoneBookTip(repository)
        Row(
            Modifier.fillMaxWidth().padding(16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Button(
                onClick = { repository.createInvite(null) { code, _ -> Invite.share(context, code, null) } },
                modifier = Modifier.weight(1f)
            ) { Text("Davet et") }
            OutlinedButton(onClick = { adding = true }, modifier = Modifier.weight(1f)) { Text("Kişi ekle") }
        }
        if (sorted.isEmpty()) {
            Centered("Henüz kimse yok. Davet et'e bas, WhatsApp'tan gönder; arkadaşın kayıt olunca burada görünür.")
        } else {
            LazyColumn {
                items(sorted, key = { it.person.id }) { ContactRow(repository, it, onOpen) }
            }
        }
    }
    if (adding) AddContactDialog(repository) { adding = false }
}

/** Bugün doğum günü olanlar; "Kutla" birebir pasta emojisi gönderir. */
@Composable
private fun BirthdayBanner(repository: Repository, data: Snapshot) {
    val today = remember { java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.ROOT).format(java.util.Date()) }
    var celebrated by remember {
        mutableStateOf(
            repository.settings.birthdayCelebrated?.takeIf { it.startsWith("$today:") }
                ?.substringAfter(':')?.split(',')?.mapNotNull { it.toIntOrNull() }?.toSet().orEmpty()
        )
    }
    val mine = data.me.birthday == today.substring(5)
    val people = data.birthdaysToday().filter { it.id !in celebrated }
    if (!mine && people.isEmpty()) return
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (mine) Text("🎉 Doğum günün kutlu olsun!", style = MaterialTheme.typography.titleMedium)
            people.forEach { person ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("🎂 Bugün doğum günü: ${person.name}", Modifier.weight(1f))
                    val isContact = data.contacts.any { it.person.id == person.id && it.relation == Relation.ACCEPTED }
                    if (isContact) TextButton(onClick = {
                        repository.sendEmoji(ConversationKey(Kind.USER, person.id), "🎂")
                        celebrated = celebrated + person.id
                        repository.settings.birthdayCelebrated = "$today:" + celebrated.joinToString(",")
                    }) { Text("Kutla 🎉") }
                }
            }
        }
    }
}

/** Rehber izni yoksa, kişileri rehberdeki adlarıyla göstermeyi önerir. */
@Composable
private fun PhoneBookTip(repository: Repository) {
    val context = LocalContext.current
    var allowed by remember { mutableStateOf(PhoneBook.isAllowed(context)) }
    var dismissed by remember { mutableStateOf(repository.settings.phoneBookTipDismissed) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        allowed = granted
        if (granted) repository.reloadPhoneBook()
    }
    if (allowed || dismissed) return
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
        modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 12.dp)
    ) {
        Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp)) {
            Text("Kişiler rehberindeki adlarıyla görünsün", style = MaterialTheme.typography.titleMedium)
            Text(
                "Örneğin \"Emriye\" yerine \"Annem\". Rehberin telefonundan dışarı gönderilmez.",
                style = MaterialTheme.typography.bodySmall
            )
            Row {
                TextButton(onClick = { ask.launch(Manifest.permission.READ_CONTACTS) }) { Text("İzin ver") }
                TextButton(onClick = {
                    repository.settings.phoneBookTipDismissed = true
                    dismissed = true
                }) { Text("Gerek yok") }
            }
        }
    }
}

/** Kişiye yalnızca benim göreceğim bir ad verir. */
@Composable
fun RenameDialog(repository: Repository, contact: Contact, onClose: () -> Unit) {
    val scope = rememberCoroutineScope()
    var name by remember { mutableStateOf(contact.nickname ?: contact.person.name.removePrefix(contact.emoji?.let { "$it " } ?: "")) }
    var error by remember { mutableStateOf<String?>(null) }
    val save = { value: String ->
        scope.launch {
            error = repository.perform("set_nickname", "id" to contact.person.id, "nickname" to value)
            if (error == null) onClose()
        }
    }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Adını değiştir") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Bu ad yalnızca sana görünür. Kendi adı: ${contact.realName}", style = MaterialTheme.typography.bodySmall)
                Field("Ad", name, { name = it; error = null })
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = { TextButton(enabled = name.isNotBlank(), onClick = { save(name) }) { Text("Kaydet") } },
        dismissButton = {
            if (contact.nickname != null) TextButton(onClick = { save("") }) { Text("Rehberdeki ada dön") }
            else TextButton(onClick = onClose) { Text("Vazgeç") }
        }
    )
}

@Composable
private fun ContactRow(repository: Repository, contact: Contact, onOpen: (ConversationKey) -> Unit) {
    val id = contact.person.id
    when (contact.relation) {
        Relation.ACCEPTED -> ListItem(
            leadingContent = {
                Avatar(repository, id, contact.person.photo, contact.person.name, presence = contact.person.presence)
            },
            headlineContent = { Text(contact.person.name) },
            supportingContent = {
                // Rehberdeki adla görünüyorsa kişinin kendi adı da yazılsın
                Text(listOfNotNull(contact.realName.takeIf { contact.renamed }, presenceText(contact.person)).joinToString(" · "))
            },
            modifier = Modifier.clickable { onOpen(ConversationKey(Kind.USER, id)) }
        )
        Relation.OUTGOING -> ListItem(
            headlineContent = { Text(if (contact.renamed) contact.person.name else contact.phone) },
            supportingContent = { Text("Kabul etmesi bekleniyor") },
            trailingContent = {
                TextButton(onClick = { repository.action("remove_contact", "id" to id) }) { Text("İptal") }
            }
        )
        Relation.INCOMING -> Column(Modifier.padding(16.dp)) {
            Text("${contact.person.name} seni eklemek istiyor", style = MaterialTheme.typography.titleMedium)
            Text(contact.phone, style = MaterialTheme.typography.bodyMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { repository.action("accept_contact", "id" to id) }) { Text("Kabul et") }
                OutlinedButton(onClick = { repository.action("remove_contact", "id" to id) }) { Text("Reddet") }
                TextButton(onClick = { repository.action("remove_contact", "id" to id, "block" to true) }) {
                    Text("Engelle")
                }
            }
        }
    }
    HorizontalDivider()
}

@Composable
private fun AddContactDialog(repository: Repository, onClose: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var phone by remember { mutableStateOf("") }
    var pickedName by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var notFound by remember { mutableStateOf(false) }

    // Seçici yalnızca dokunulan numarayı verir; rehberin tamamına erişim izni gerekmez
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val uri = result.data?.data
        if (result.resultCode == Activity.RESULT_OK && uri != null) {
            context.contentResolver.query(
                uri,
                arrayOf(ContactsContract.CommonDataKinds.Phone.NUMBER, ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME),
                null, null, null
            )?.use {
                if (it.moveToFirst()) {
                    phone = it.getString(0).orEmpty()
                    pickedName = it.getString(1) // Kişi rehberdeki adıyla görünsün
                }
            }
            error = null
            notFound = false
        }
    }

    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Kişi ekle") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedButton(
                    modifier = Modifier.fillMaxWidth(),
                    onClick = {
                        val intent = Intent(Intent.ACTION_PICK)
                            .setType(ContactsContract.CommonDataKinds.Phone.CONTENT_TYPE)
                        runCatching { picker.launch(intent) }.onFailure { error = "Rehber açılamadı, numarayı yaz" }
                    }
                ) { Text("Rehberden seç") }
                Field("Telefon numarası", phone, { phone = it; pickedName = null; error = null; notFound = false }, KeyboardType.Phone)
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                if (notFound) {
                    Button(
                        modifier = Modifier.fillMaxWidth(),
                        onClick = {
                            repository.createInvite(phone) { code, number -> Invite.share(context, code, number) }
                            onClose()
                        }
                    ) { Text("WhatsApp'tan davet et") }
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = phone.isNotBlank(),
                onClick = {
                    scope.launch {
                        error = repository.perform("add_contact", "phone" to phone, "nickname" to pickedName)
                        notFound = error?.contains("henüz") == true
                        if (error == null) onClose()
                    }
                }
            ) { Text("Ekle") }
        },
        dismissButton = { TextButton(onClick = onClose) { Text("Vazgeç") } }
    )
}

@Composable
private fun GroupsTab(repository: Repository, data: Snapshot, onOpen: (ConversationKey) -> Unit) {
    var creating by remember { mutableStateOf(false) }
    val friends = data.contacts.filter { it.relation == Relation.ACCEPTED }
    Column(Modifier.fillMaxSize()) {
        Button(
            enabled = friends.isNotEmpty(),
            onClick = { creating = true },
            modifier = Modifier.fillMaxWidth().padding(16.dp)
        ) { Text("Grup kur") }
        if (data.groups.isEmpty()) {
            Centered(if (friends.isEmpty()) "Grup kurmak için önce kişi ekle." else "Henüz grubun yok.")
        } else {
            LazyColumn {
                items(data.groups, key = { it.id }) { group ->
                    val online = group.members.count { it.presence != Presence.OFFLINE }
                    ListItem(
                        headlineContent = { Text(group.name) },
                        supportingContent = { Text("${group.members.size} kişi, $online çevrimiçi") },
                        modifier = Modifier.clickable { onOpen(ConversationKey(Kind.GROUP, group.id)) }
                    )
                    HorizontalDivider()
                }
            }
        }
    }
    if (creating) {
        var name by remember { mutableStateOf("") }
        PickPeopleDialog(
            title = "Grup kur",
            confirm = "Kur",
            people = friends,
            header = { Field("Grup adı", name, { name = it }) },
            onClose = { creating = false }
        ) { ids -> repository.perform("create_group", "name" to name, "members" to ids) }
    }
}

@Composable
fun PickPeopleDialog(
    title: String,
    confirm: String,
    people: List<Contact>,
    header: @Composable () -> Unit = {},
    initial: Set<Int> = emptySet(),
    allowEmpty: Boolean = false,
    onClose: () -> Unit,
    onConfirm: suspend (List<Int>) -> String?
) {
    var selected by remember { mutableStateOf(initial) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                header()
                LazyColumn(Modifier.heightIn(max = 280.dp)) {
                    items(people, key = { it.person.id }) { contact ->
                        val id = contact.person.id
                        val toggle = { selected = if (id in selected) selected - id else selected + id }
                        Row(
                            Modifier.fillMaxWidth().clickable { toggle() },
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Checkbox(checked = id in selected, onCheckedChange = { toggle() })
                            Text(contact.person.name)
                        }
                    }
                }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            TextButton(
                enabled = allowEmpty || selected.isNotEmpty(),
                onClick = {
                    scope.launch {
                        error = onConfirm(selected.toList())
                        if (error == null) onClose()
                    }
                }
            ) { Text(confirm) }
        },
        dismissButton = { TextButton(onClick = onClose) { Text("Vazgeç") } }
    )
}

@Composable
private fun MessagesTab(repository: Repository, data: Snapshot) {
    val context = LocalContext.current
    val playingId by repository.playingId.collectAsStateWithLifecycle()
    LaunchedEffect(data.messages) { // Emoji görülünce okunmuş sayılır
        data.messages.filter { it.emoji != null && it.lat == null && !it.heard }
            .forEach { repository.action("message_heard", "id" to it.id) }
    }
    if (data.messages.isEmpty()) {
        Centered("Kaçırdığın ses yok. Çevrimdışı veya meşgulken gelen sesler 7 gün burada kalır.")
        return
    }
    LazyColumn {
        items(data.messages, key = { it.id }) { message ->
            ListItem(
                headlineContent = {
                    Text(message.title, fontWeight = if (message.heard) FontWeight.Normal else FontWeight.Bold)
                },
                supportingContent = {
                    val time = DateUtils.getRelativeTimeSpanString(message.createdAt)
                    Text(if (message.emoji != null) "$time" else "${(message.durationMs + 999) / 1000} sn • $time")
                },
                trailingContent = {
                    Row {
                        if (message.lat != null && message.lon != null) {
                            TextButton(onClick = {
                                repository.action("message_heard", "id" to message.id)
                                runCatching {
                                    context.startActivity(Intent(Intent.ACTION_VIEW, Locator.mapUrl(message.lat, message.lon).toUri()))
                                }
                            }) { Text("📍 Harita") }
                        } else if (message.emoji != null) {
                            Text(message.emoji, style = MaterialTheme.typography.headlineMedium)
                        } else {
                            TextButton(onClick = { repository.toggleMessage(message) }) {
                                Text(if (playingId == message.id) "Durdur" else "Dinle")
                            }
                        }
                        TextButton(onClick = { repository.deleteMessage(message.id) }) { Text("Sil") }
                    }
                }
            )
            HorizontalDivider()
        }
    }
}
