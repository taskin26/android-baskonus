package io.github.taskin26.baskonus.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.taskin26.baskonus.Me
import io.github.taskin26.baskonus.PttService
import io.github.taskin26.baskonus.Repository
import kotlinx.coroutines.launch

@Composable
fun Field(
    label: String,
    value: String,
    onChange: (String) -> Unit,
    type: KeyboardType = KeyboardType.Text
) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        label = { Text(label) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = type),
        visualTransformation = if (type == KeyboardType.Password) PasswordVisualTransformation()
        else androidx.compose.ui.text.input.VisualTransformation.None,
        modifier = Modifier.fillMaxWidth()
    )
}

@Composable
fun LoginScreen(repository: Repository) {
    var registering by rememberSaveable { mutableStateOf(true) }
    var phone by rememberSaveable { mutableStateOf("") }
    var name by rememberSaveable { mutableStateOf("") }
    var email by rememberSaveable { mutableStateOf("") }
    var forgot by remember { mutableStateOf(false) }
    var typedInvite by rememberSaveable { mutableStateOf("") }
    val pendingInvite by repository.pendingInvite.collectAsStateWithLifecycle()
    var password by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically)
    ) {
        Text("Bas Konuş", style = MaterialTheme.typography.headlineLarge, color = MaterialTheme.colorScheme.primary)
        Text(
            if (registering) "Telefon numaranla hesap oluştur" else "Numaran ve şifrenle giriş yap",
            style = MaterialTheme.typography.bodyLarge
        )
        Field("Telefon numaran", phone, { phone = it }, KeyboardType.Phone)
        if (registering) Field("Adın", name, { name = it })
        Field(
            if (registering) "Şifre (en az 8 karakter)" else "Şifre",
            password, { password = it }, KeyboardType.Password
        )
        if (registering) Field("E-posta (şifreni unutursan)", email, { email = it }, KeyboardType.Email)
        if (registering) {
            if (pendingInvite != null) {
                Text("✓ Davetin alındı, kod yazman gerekmez", color = MaterialTheme.colorScheme.primary)
            } else {
                Field("Davet kodu", typedInvite, { typedInvite = it })
            }
        }
        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        Button(
            enabled = !busy,
            modifier = Modifier.fillMaxWidth().height(52.dp),
            onClick = {
                busy = true
                error = null
                scope.launch {
                    error = if (registering) {
                        repository.signIn(
                            "register", "phone" to phone, "name" to name, "password" to password,
                            "email" to email,
                            "invite" to (pendingInvite ?: typedInvite)
                        )
                    } else {
                        repository.signIn("login", "phone" to phone, "password" to password)
                    }
                    // Davet geçersizse elle yazılabilsin
                    if (error?.startsWith("Davet kodu") == true) repository.rejectPendingInvite()
                    busy = false
                }
            }
        ) {
            Text(if (busy) "Bağlanıyor..." else if (registering) "Kayıt ol" else "Giriş yap")
        }
        if (busy) {
            Text(
                "İlk bağlantı bir dakika kadar sürebilir.",
                style = MaterialTheme.typography.bodySmall,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth()
            )
        }
        TextButton(
            enabled = !busy,
            onClick = { registering = !registering; error = null },
            modifier = Modifier.align(Alignment.CenterHorizontally)
        ) {
            Text(if (registering) "Hesabım var" else "Yeni hesap oluştur")
        }
        if (!registering) {
            TextButton(
                enabled = !busy,
                onClick = { forgot = true },
                modifier = Modifier.align(Alignment.CenterHorizontally)
            ) { Text("Şifremi unuttum") }
        }
    }
    if (forgot) ForgotPasswordDialog(repository, phone) { forgot = false }
}

@Composable
private fun ForgotPasswordDialog(repository: Repository, initialPhone: String, onClose: () -> Unit) {
    var phone by rememberSaveable { mutableStateOf(initialPhone) }
    var error by remember { mutableStateOf<String?>(null) }
    var sent by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(if (sent) "İsteğin iletildi" else "Şifremi unuttum") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (sent) {
                    Text(
                        "Yenileme bağlantısı birkaç dakika içinde kurtarma e-postana gelir, Spam klasörüne de bak. " +
                            "E-posta eklemediysen uygulama yöneticisi sana SMS veya WhatsApp'tan gönderecek."
                    )
                } else {
                    Text("Kayıtlı telefon numaranı yaz.")
                    Field("Telefon numaran", phone, { phone = it }, KeyboardType.Phone)
                    error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = !busy && (sent || phone.isNotBlank()),
                onClick = {
                    if (sent) return@TextButton onClose()
                    busy = true
                    scope.launch {
                        error = repository.forgotPassword(phone)
                        sent = error == null
                        busy = false
                    }
                }
            ) { Text(if (sent) "Tamam" else if (busy) "Gönderiliyor..." else "Bağlantı iste") }
        },
        dismissButton = { if (!sent) TextButton(onClick = onClose) { Text("Vazgeç") } }
    )
}

@Composable
fun ResetPasswordScreen(repository: Repository, code: String) {
    var password by remember { mutableStateOf("") }
    var again by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically)
    ) {
        Text("Yeni şifre belirle", style = MaterialTheme.typography.headlineMedium)
        Field("Yeni şifre (en az 8 karakter)", password, { password = it }, KeyboardType.Password)
        Field("Yeni şifre tekrar", again, { again = it }, KeyboardType.Password)
        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        Button(
            enabled = !busy,
            modifier = Modifier.fillMaxWidth().height(52.dp),
            onClick = {
                if (password != again) {
                    error = "Şifreler aynı değil"
                } else {
                    busy = true
                    scope.launch {
                        error = repository.signIn("reset_password", "code" to code, "password" to password)
                        busy = false
                    }
                }
            }
        ) { Text(if (busy) "Kaydediliyor..." else "Kaydet ve giriş yap") }
        TextButton(
            onClick = { repository.setPendingReset(null) },
            modifier = Modifier.align(Alignment.CenterHorizontally)
        ) { Text("Vazgeç") }
    }
}

@Composable
fun LoadingScreen() {
    Column(
        Modifier.fillMaxSize().padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically)
    ) {
        CircularProgressIndicator()
        Text("Bağlanıyor... Bu bir dakika kadar sürebilir.", textAlign = TextAlign.Center)
    }
}

@Composable
fun ProfileScreen(repository: Repository, me: Me, onBack: () -> Unit) {
    var name by rememberSaveable { mutableStateOf(me.name) }
    var email by rememberSaveable { mutableStateOf(me.email.orEmpty()) }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var deleting by remember { mutableStateOf(false) }

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        TextButton(onClick = onBack) { Text("‹ Geri") }
        Text("Profilim", style = MaterialTheme.typography.headlineMedium)
        Text(me.phone, style = MaterialTheme.typography.titleMedium)
        Field("Adın veya lakabın", name, { name = it })
        Button(
            enabled = name.trim() != me.name,
            onClick = { repository.action("update_profile", "name" to name) }
        ) { Text("Adı kaydet") }
        CodeEmojiPicker(me.emoji) { repository.action("update_profile", "emoji" to it) }
        Field("Kurtarma e-postası", email, { email = it }, KeyboardType.Email)
        Text("Şifreni unutursan yenileme bağlantısı bu adrese gelir.", style = MaterialTheme.typography.bodySmall)
        Button(
            enabled = email.trim() != me.email.orEmpty(),
            onClick = {
                scope.launch {
                    repository.show(
                        repository.perform("set_email", "email" to email)
                            ?: if (email.isBlank()) "E-posta kaldırıldı" else "E-posta kaydedildi"
                    )
                }
            }
        ) { Text("E-postayı kaydet") }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Meşgulüm", style = MaterialTheme.typography.titleMedium)
                Text(
                    "Açıkken sesler çalmaz, Kaçırılanlar'a kaydedilir.",
                    style = MaterialTheme.typography.bodySmall
                )
            }
            Switch(
                checked = me.busy,
                onCheckedChange = repository::setBusy
            )
        }
        Spacer(Modifier.height(8.dp))
        OutlinedButton(onClick = { PttService.stop(context) }, modifier = Modifier.fillMaxWidth()) {
            Text("Uygulamayı kapat")
        }
        OutlinedButton(onClick = repository::logout, modifier = Modifier.fillMaxWidth()) { Text("Çıkış yap") }
        TextButton(onClick = { deleting = true }, modifier = Modifier.fillMaxWidth()) {
            Text("Hesabımı sil", color = MaterialTheme.colorScheme.error)
        }
    }
    if (deleting) DeleteAccountDialog(repository) { deleting = false }
}

@Composable
private fun DeleteAccountDialog(repository: Repository, onClose: () -> Unit) {
    var password by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Hesap silinsin mi?") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Kişilerin, grupların ve bıraktığın sesler kalıcı olarak silinir. Geri alınamaz.")
                Field("Şifren", password, { password = it }, KeyboardType.Password)
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            TextButton(onClick = { scope.launch { error = repository.deleteAccount(password) } }) {
                Text("Kalıcı olarak sil", color = MaterialTheme.colorScheme.error)
            }
        },
        dismissButton = { TextButton(onClick = onClose) { Text("Vazgeç") } }
    )
}
