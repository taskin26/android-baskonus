package io.github.taskin26.baskonus.ui

import android.text.format.DateUtils
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.taskin26.baskonus.CallActivity
import io.github.taskin26.baskonus.CallState
import io.github.taskin26.baskonus.ConversationKey
import io.github.taskin26.baskonus.Kind
import io.github.taskin26.baskonus.Person
import io.github.taskin26.baskonus.Presence
import io.github.taskin26.baskonus.Repository

private val LightColors = lightColorScheme(
    primary = Color(0xFF0B5D4E),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFC5E8DF),
    onPrimaryContainer = Color(0xFF00201A),
    secondaryContainer = Color(0xFFD5E6E0),
    onSecondaryContainer = Color(0xFF10201C),
    background = Color(0xFFF6FAF8),
    surface = Color(0xFFF6FAF8),
    surfaceContainer = Color(0xFFE8F0ED),
    error = Color(0xFFB3261E)
)
private val DarkColors = darkColorScheme(
    primary = Color(0xFF7FD6C2),
    onPrimary = Color(0xFF00382E),
    primaryContainer = Color(0xFF0B5D4E),
    onPrimaryContainer = Color(0xFFC5E8DF),
    secondaryContainer = Color(0xFF2B3F39),
    onSecondaryContainer = Color(0xFFD5E6E0),
    background = Color(0xFF0F1513),
    surface = Color(0xFF0F1513),
    surfaceContainer = Color(0xFF1B2421)
)
val TalkingRed = Color(0xFFC62828)

@Composable
internal fun AppTheme(content: @Composable () -> Unit) {
    // Çok büyük yazı ayarında ekran taşmasın; yine de telefonun ayarı kadar büyür, yalnızca %130'da durur
    val density = LocalDensity.current
    CompositionLocalProvider(
        LocalDensity provides Density(density.density, density.fontScale.coerceAtMost(MAX_FONT_SCALE))
    ) {
        MaterialTheme(colorScheme = if (isSystemInDarkTheme()) DarkColors else LightColors, content = content)
    }
}

private const val MAX_FONT_SCALE = 1.3f

/** Kilit ekranının üstünde gösterilen konuşma ekranı. */
@Composable
fun LockedTalkUi(repository: Repository, key: ConversationKey, onClose: () -> Unit) {
    val snapshot by repository.snapshot.collectAsStateWithLifecycle()
    AppTheme {
        Scaffold { padding ->
            Box(Modifier.fillMaxSize().padding(padding)) {
                snapshot?.let {
                    TalkScreen(repository, it, key, repository::startTalking, locked = true, onBack = onClose)
                }
                EmojiOverlay(repository, locked = true)
            }
        }
    }
}

@Composable
fun AppUi(
    repository: Repository,
    onConversationChanged: (ConversationKey?) -> Unit,
    onTalk: (ConversationKey) -> Unit
) {
    val token by repository.token.collectAsStateWithLifecycle()
    val snapshot by repository.snapshot.collectAsStateWithLifecycle()
    val pendingInvite by repository.pendingInvite.collectAsStateWithLifecycle()
    val pendingReset by repository.pendingReset.collectAsStateWithLifecycle()
    val notice by repository.notice.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }

    // "home", "profile", "settings", "USER:12" veya "GROUP:3"
    var screen by rememberSaveable { mutableStateOf("home") }
    var tab by rememberSaveable { mutableStateOf(0) }
    val conversation = screen.substringAfter(':', "").toIntOrNull()
        ?.let { ConversationKey(Kind.valueOf(screen.substringBefore(':')), it) }

    val openRequest by repository.openRequest.collectAsStateWithLifecycle()
    LaunchedEffect(openRequest) {
        openRequest?.let {
            screen = "${it.kind}:${it.id}"
            repository.requestOpen(null)
        }
    }
    LaunchedEffect(token) { if (token == null) screen = "home" }
    LaunchedEffect(notice) {
        notice?.let {
            snackbar.showSnackbar(it)
            repository.noticeShown()
        }
    }
    DisposableEffect(conversation) {
        onConversationChanged(conversation)
        onDispose { onConversationChanged(null) }
    }
    BackHandler(enabled = screen != "home") { screen = "home" }

    AppTheme {
        // Bir web sayfası kullanıcıdan habersiz kişi ekletemesin diye onay istenir
        pendingInvite?.takeIf { token != null }?.let { code ->
            AlertDialog(
                onDismissRequest = { repository.setPendingInvite(null) },
                title = { Text("Davet kabul edilsin mi?") },
                text = { Text("Daveti gönderen kişi listene eklenir ve seninle konuşabilir.") },
                confirmButton = {
                    TextButton(onClick = {
                        repository.setPendingInvite(null)
                        repository.action("use_invite", "code" to code)
                    }) { Text("Kabul et") }
                },
                dismissButton = {
                    TextButton(onClick = { repository.setPendingInvite(null) }) { Text("Vazgeç") }
                }
            )
        }
        Scaffold(snackbarHost = { SnackbarHost(snackbar) }) { padding ->
            Box(
                Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .consumeWindowInsets(padding)
                    .imePadding()
            ) {
                Column(Modifier.fillMaxSize()) {
                    ReturnToCall(repository)
                    Box(Modifier.weight(1f)) {
                        val data = snapshot
                        when {
                            token == null && pendingReset != null -> ResetPasswordScreen(repository, pendingReset!!)
                            token == null -> LoginScreen(repository)
                            data == null -> LoadingScreen()
                            screen == "settings" -> SettingsScreen(repository) { screen = "home" }
                            screen == "profile" -> ProfileScreen(repository, data.me) { screen = "home" }
                            conversation != null ->
                                TalkScreen(repository, data, conversation, onTalk) { screen = "home" }
                            else -> HomeScreen(
                                repository = repository,
                                data = data,
                                tab = tab,
                                onTab = { tab = it },
                                onOpen = { screen = "${it.kind}:${it.id}" },
                                onProfile = { screen = "profile" },
                                onSettings = { screen = "settings" }
                            )
                        }
                    }
                }
                EmojiOverlay(repository)
            }
        }
    }
}

/** Görüntülü görüşme sürerken uygulamada gezinen kişi geri dönebilsin. */
@Composable
private fun ReturnToCall(repository: Repository) {
    val call by repository.call.state.collectAsStateWithLifecycle()
    if (call == CallState.Idle) return
    val context = LocalContext.current
    Button(
        onClick = { context.startActivity(CallActivity.intent(context)) },
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)
    ) { Text("📹 Görüşmeye dön") }
}

@Composable
fun PresenceDot(presence: Presence, modifier: Modifier = Modifier.size(12.dp)) {
    val color = when (presence) {
        Presence.ONLINE -> Color(0xFF2E9E5B)
        Presence.BUSY -> Color(0xFFE08A00)
        Presence.OFFLINE -> Color(0xFF9AA5A1)
    }
    Box(modifier.background(color, CircleShape))
}

/** "Çevrimdışı · 3 saat önce"; yöneticiye telefonun durumu da yazılır. */
fun presenceText(person: Person): String {
    val base = presenceText(person.presence)
    val seen = person.lastSeen?.takeIf { person.presence == Presence.OFFLINE }?.let {
        DateUtils.getRelativeTimeSpanString(
            it.coerceAtMost(System.currentTimeMillis()), System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS
        )
    }
    return listOfNotNull(base, seen, person.device).joinToString(" · ")
}

fun presenceText(presence: Presence) = when (presence) {
    Presence.ONLINE -> "Çevrimiçi"
    Presence.BUSY -> "Meşgul"
    Presence.OFFLINE -> "Çevrimdışı"
}

@Composable
fun Centered(text: String) {
    Box(Modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
        Text(text, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
    }
}
