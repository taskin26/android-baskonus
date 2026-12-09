package io.github.taskin26.baskonus.ui

import android.os.Build
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.taskin26.baskonus.BringToFront
import io.github.taskin26.baskonus.BuildConfig
import io.github.taskin26.baskonus.LockScreen
import io.github.taskin26.baskonus.RadioMode
import io.github.taskin26.baskonus.Relation
import io.github.taskin26.baskonus.Repository
import io.github.taskin26.baskonus.VendorGuide

@Composable
fun SettingsScreen(repository: Repository, onBack: () -> Unit) {
    val context = LocalContext.current
    val settings = repository.settings
    var bringToFront by remember { mutableStateOf(settings.bringToFront) }
    val radioMode by repository.radioMode.collectAsStateWithLifecycle()
    var resumes by remember { mutableIntStateOf(0) }
    LifecycleResumeEffect(Unit) { // Android ayarlarından dönünce izinleri yeniden oku
        resumes++
        onPauseOrDispose { }
    }
    val battery = remember(resumes) { LockScreen.isBatteryUnrestricted(context) }
    val overlay = remember(resumes) { LockScreen.canDrawOverlays(context) }
    val xiaomi = remember(resumes) { LockScreen.hasXiaomiPermissions(context) }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        TextButton(onClick = onBack, modifier = Modifier.padding(start = 8.dp, top = 8.dp)) { Text("‹ Geri") }
        Text(
            "Ayarlar",
            style = MaterialTheme.typography.headlineMedium,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
        )

        Section("Gerekli izinler")
        PermissionRow(
            "Arka planda çalışma", "Pil kısıtlamasını kaldır ki ekran kapalıyken de duyasın.", battery
        ) { LockScreen.requestBattery(context) }
        PermissionRow(
            "Diğer uygulamaların üzerinde göster", "Konuşma ekranının kendiliğinden açılması için.", overlay
        ) { LockScreen.requestOverlay(context) }
        if (LockScreen.isXiaomi) {
            PermissionRow(
                "Xiaomi: kilit ekranı",
                "\"Kilit ekranında göster\" ve \"Arka planda çalışırken yeni pencere aç\" izinlerini ver.",
                xiaomi
            ) { LockScreen.requestXiaomiPermissions(context) }
        }
        VendorGuide.forManufacturer(Build.MANUFACTURER)?.let { guide ->
            PermissionRow(guide.title, guide.description, granted = null) { guide.open(context) }
        }

        Section("Konuşma gelince")
        ChoiceRow("Konuşma ekranını öne getir", bringToFront, BringToFront.entries, { it.label }) {
            bringToFront = it
            settings.bringToFront = it
        }
        if (bringToFront != BringToFront.NEVER) {
            SwitchRow("Ekran kapalıysa aç", null, settings.turnScreenOn) { settings.turnScreenOn = it }
            SwitchRow(
                "Emoji ve dürtme de ekranı açsın", null, settings.pokesOpenScreen
            ) { settings.pokesOpenScreen = it }
        }

        ChoiceRow("Konuşmaları nasıl duyayım?", radioMode, RadioMode.entries, { it.label }, repository::setRadioMode)

        Section("Konuşma ve durum")
        SwitchRow(
            "Ses tuşlarıyla konuş", "Kapalıyken ses tuşları sesi ayarlar.", settings.volumeKeysTalk
        ) { settings.volumeKeysTalk = it }
        SwitchRow(
            "Kulaklık düğmesiyle konuş",
            "Kulaklığın düğmesine bir kez bas: son konuştuğun kişiye konuşmaya başlarsın, tekrar bas: biter. " +
                "Açıkken bu düğme müziği durdurmaz.",
            settings.headsetTalk,
            repository::setHeadsetTalk
        )
        SwitchRow("Telefon sessizdeyken Meşgul ol", null, settings.busyWhenSilent) {
            settings.busyWhenSilent = it
            repository.applySilentMode()
        }
        SwitchRow("Konuşunca Müsait ol", null, settings.availableWhenTalking) { settings.availableWhenTalking = it }

        Section("Gece sessiz saatleri")
        var quiet by remember { mutableStateOf(settings.quietEnabled) }
        var quietStart by remember { mutableIntStateOf(settings.quietStart) }
        var quietEnd by remember { mutableIntStateOf(settings.quietEnd) }
        SwitchRow(
            "Sessiz saatler", "Bu saatlerde gelen sesler ve emojiler çalmaz, Kaçırılanlar'a düşer. SOS ve görüntülü arama yine çalar.",
            quiet
        ) {
            quiet = it
            settings.quietEnabled = it
            repository.updateQuiet()
        }
        if (quiet) {
            val times = (0 until 48).map { it * 30 }
            ChoiceRow("Başlangıç", quietStart, times, ::clock) {
                quietStart = it
                settings.quietStart = it
                repository.updateQuiet()
            }
            ChoiceRow("Bitiş", quietEnd, times, ::clock) {
                quietEnd = it
                settings.quietEnd = it
                repository.updateQuiet()
            }
        }

        Section("Acil durum (SOS)")
        val snapshot by repository.snapshot.collectAsStateWithLifecycle()
        val contacts = snapshot?.contacts.orEmpty().filter { it.relation == Relation.ACCEPTED }
        var sosIds by remember { mutableStateOf(settings.sosIds) }
        val chosen = contacts.filter { it.person.id in sosIds }
        val recipients = if (chosen.isEmpty()) "Bütün kişilerin (${contacts.size})" else chosen.joinToString { it.person.name }
        var pickingSos by remember { mutableStateOf(false) }
        var sending by remember { mutableStateOf(false) }
        ListItem(
            headlineContent = { Text("SOS kimlere gitsin?") },
            supportingContent = { Text(recipients) },
            trailingContent = { Text("▾") },
            modifier = Modifier.clickable { pickingSos = true }
        )
        HorizontalDivider()
        ListItem(
            headlineContent = { Text("🆘 SOS gönder", color = MaterialTheme.colorScheme.error) },
            supportingContent = {
                Text("Seçtiğin kişilerde, telefon sessizde olsa bile alarm çalar ve konumun gider.")
            },
            modifier = Modifier.clickable { sending = true }
        )
        HorizontalDivider()
        if (pickingSos) {
            PickPeopleDialog(
                title = "SOS kimlere gitsin?",
                confirm = "Kaydet",
                people = contacts,
                header = { Text("Kimseyi seçmezsen bütün kişilerine gider.", style = MaterialTheme.typography.bodySmall) },
                initial = sosIds.toSet(),
                allowEmpty = true,
                onClose = { pickingSos = false }
            ) { ids ->
                sosIds = ids
                settings.sosIds = ids
                null
            }
        }
        if (sending) SosDialog(repository, recipients) { sending = false }

        Section("Başlangıç")
        SwitchRow("Telefon açılınca otomatik çalış", null, settings.startOnBoot) { settings.startOnBoot = it }

        Text(
            "Bas Konuş ${BuildConfig.VERSION_NAME}",
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.padding(16.dp)
        )
    }
}

private fun clock(minutes: Int) = String.format(java.util.Locale.ROOT, "%02d:%02d", minutes / 60, minutes % 60)

@Composable
private fun Section(title: String) = Text(
    title,
    style = MaterialTheme.typography.titleSmall,
    color = MaterialTheme.colorScheme.primary,
    modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 20.dp, bottom = 4.dp)
)

/** [granted] null ise Android izin durumunu bildirmiyordur. */
@Composable
private fun PermissionRow(title: String, description: String, granted: Boolean?, onOpen: () -> Unit) {
    ListItem(
        headlineContent = { Text(title) },
        supportingContent = { Text(description) },
        trailingContent = {
            if (granted == true) {
                Text("✓ Tamam", color = MaterialTheme.colorScheme.primary)
            } else {
                TextButton(onClick = onOpen) { Text(if (granted == null) "Aç" else "İzin ver") }
            }
        }
    )
    HorizontalDivider()
}

@Composable
private fun SwitchRow(title: String, description: String?, initial: Boolean, onChange: (Boolean) -> Unit) {
    var checked by remember { mutableStateOf(initial) }
    ListItem(
        headlineContent = { Text(title) },
        supportingContent = description?.let { { Text(it) } },
        trailingContent = { Switch(checked = checked, onCheckedChange = null) },
        modifier = Modifier.toggleable(checked, role = Role.Switch) {
            checked = it
            onChange(it)
        }
    )
    HorizontalDivider()
}

@Composable
private fun <T> ChoiceRow(
    title: String,
    selected: T,
    options: List<T>,
    label: (T) -> String,
    onSelect: (T) -> Unit
) {
    var open by remember { mutableStateOf(false) }
    Box {
        ListItem(
            headlineContent = { Text(title) },
            supportingContent = { Text(label(selected)) },
            trailingContent = { Text("▾") },
            modifier = Modifier.clickable { open = true }
        )
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            options.forEach {
                DropdownMenuItem(text = { Text(label(it)) }, onClick = { open = false; onSelect(it) })
            }
        }
    }
    HorizontalDivider()
}

/** İzinler veya kurtarma e-postası eksikse ana ekranda gösterilen, kapatılabilen öneri. */
@Composable
fun SetupTip(repository: Repository, hasEmail: Boolean, onSettings: () -> Unit, onProfile: () -> Unit) {
    val context = LocalContext.current
    var ready by remember { mutableStateOf(true) }
    var battery by remember { mutableStateOf(true) }
    var dismissed by remember { mutableStateOf(repository.settings.setupTipDismissed) }
    LifecycleResumeEffect(Unit) {
        ready = LockScreen.isReady(context)
        battery = LockScreen.isBatteryUnrestricted(context)
        onPauseOrDispose { }
    }
    // Pil kısıtı varken telefon uygulamayı kapatır ve kişi çevrimdışı görünür; bu uyarı kapatılamaz
    if (!battery) {
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)
        ) {
            Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp)) {
                Text("Telefonun Bas Konuş'u kapatıyor", style = MaterialTheme.typography.titleMedium)
                Text(
                    "Bu yüzden başkalarına çevrimdışı görünüyorsun. İzin Ver'e bas ve çıkan pencerede onayla.",
                    style = MaterialTheme.typography.bodySmall
                )
                TextButton(onClick = { LockScreen.requestBattery(context) }) { Text("İzin ver") }
            }
        }
        return
    }
    if (dismissed || ready && hasEmail) return
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)
    ) {
        Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp)) {
            Text(
                if (!ready) "Ekran kapalıyken de duy ve cevap ver" else "Şifreni unutursan diye e-posta ekle",
                style = MaterialTheme.typography.titleMedium
            )
            Text(
                if (!ready) "Bunun için birkaç izin gerekiyor." else "Yenileme bağlantısı bu adrese gelir.",
                style = MaterialTheme.typography.bodySmall
            )
            Row {
                TextButton(onClick = if (!ready) onSettings else onProfile) { Text("Ayarla") }
                TextButton(onClick = {
                    repository.settings.setupTipDismissed = true
                    dismissed = true
                }) { Text("Gerek yok") }
            }
        }
    }
}
