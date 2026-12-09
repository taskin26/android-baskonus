package io.github.taskin26.baskonus.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.location.Geocoder
import android.location.Location
import android.text.format.DateUtils
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.net.toUri
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.taskin26.baskonus.Locator
import io.github.taskin26.baskonus.Relation
import io.github.taskin26.baskonus.Repository
import io.github.taskin26.baskonus.Snapshot
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

private val SosRed = Color(0xFFC62828)
private const val HOLD_MS = 3000
private const val COUNTDOWN_S = 5

/**
 * SOS gönderme ekranı. Yanlışlıkla gitmesin diye: 3 saniye basılı tutulur, sonra 5 saniyelik
 * geri sayımda iptal edilebilir, gittikten sonra da "Yanlışlıkla bastım" ile herkese iptal gider.
 */
@Composable
fun SosDialog(repository: Repository, recipients: String, onClose: () -> Unit) {
    val context = LocalContext.current
    val mySos by repository.mySos.collectAsStateWithLifecycle()
    var countdown by remember { mutableStateOf<Int?>(null) }
    var location by remember { mutableStateOf<Location?>(null) }
    var place by remember { mutableStateOf<String?>(null) }
    var locationAllowed by remember { mutableStateOf(Locator.isAllowed(context)) }
    val askLocation = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        locationAllowed = Locator.isAllowed(context)
    }
    LaunchedEffect(Unit) {
        repository.expireMySos()
        if (!locationAllowed) {
            askLocation.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
        }
    }
    // Konum ekran açılınca aranmaya başlar; SOS gittikten sonra bulunursa ayrıca gönderilir
    LaunchedEffect(locationAllowed) {
        if (locationAllowed) Locator.current(context, timeoutMs = 60_000)?.let {
            location = it
            repository.updateSosLocation(it)
            place = describeLocation(context, it)
        }
    }
    LaunchedEffect(countdown) {
        val left = countdown ?: return@LaunchedEffect
        if (left == 0) {
            countdown = null
            repository.sendSos(location)
        } else {
            delay(1000)
            countdown = left - 1
        }
    }

    Dialog(
        onDismissRequest = {},
        properties = DialogProperties(usePlatformDefaultWidth = false, dismissOnBackPress = false, dismissOnClickOutside = false)
    ) {
        Column(
            Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)
                .verticalScroll(rememberScrollState()).padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically)
        ) {
            val sent = mySos
            val left = countdown
            when {
                sent != null -> {
                    Text("🆘 SOS gönderildi", style = MaterialTheme.typography.headlineMedium, color = SosRed)
                    Text(
                        sent.count?.let { "$it kişinin telefonunda alarm çalıyor." } ?: "Gönderiliyor...",
                        textAlign = TextAlign.Center
                    )
                    Text(
                        if (sent.seenBy.isEmpty()) "Henüz gören olmadı." else "Gördü: ${sent.seenBy.joinToString()}",
                        style = MaterialTheme.typography.titleMedium,
                        textAlign = TextAlign.Center
                    )
                    Text(
                        if (location != null) "📍 Konumun gönderildi." else "📍 Konum aranıyor...",
                        style = MaterialTheme.typography.bodySmall
                    )
                    Call112Button(place)
                    Spacer(Modifier.height(8.dp))
                    Button(
                        onClick = { repository.cancelSos(); onClose() },
                        colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.secondary),
                        modifier = Modifier.fillMaxWidth().height(56.dp)
                    ) { Text("Yanlışlıkla bastım, iptal et") }
                    OutlinedButton(onClick = onClose, modifier = Modifier.fillMaxWidth()) {
                        Text("Kapat (alarm devam eder)")
                    }
                }
                left != null -> {
                    Text("SOS gönderiliyor", style = MaterialTheme.typography.headlineMedium)
                    Text("$left", fontSize = 96.sp, fontWeight = FontWeight.Bold, color = SosRed)
                    Button(
                        onClick = { countdown = null },
                        modifier = Modifier.fillMaxWidth().height(96.dp)
                    ) { Text("İPTAL", fontSize = 32.sp, fontWeight = FontWeight.Bold) }
                }
                else -> {
                    Text("Acil durum (SOS)", style = MaterialTheme.typography.headlineMedium)
                    Text(
                        "Kırmızı düğmeye 3 saniye basılı tut. Sonra 5 saniye içinde iptal edebilirsin.\nGidecek: $recipients",
                        textAlign = TextAlign.Center
                    )
                    HoldButton { countdown = COUNTDOWN_S }
                    if (!locationAllowed) {
                        Text(
                            "Konum izni yok; SOS konumsuz gider.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                    Call112Button(place)
                    OutlinedButton(onClick = onClose, modifier = Modifier.fillMaxWidth()) { Text("Vazgeç") }
                }
            }
        }
    }
}

/** 112'yi arar; konum bulunduysa görevliye söylemek için ekranda yazar. */
@Composable
private fun Call112Button(place: String?) {
    val context = LocalContext.current
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        OutlinedButton(onClick = { dial112(context) }, modifier = Modifier.fillMaxWidth().height(56.dp)) {
            Text("📞 112 Acil'i ara", fontSize = 20.sp, color = SosRed)
        }
        if (place != null) {
            Text(
                "Görevliye söyle: $place",
                style = MaterialTheme.typography.bodySmall,
                textAlign = TextAlign.Center
            )
        }
    }
}

/** 3 saniye basılı tutulunca bir kez [onHeld] çağırır; erken bırakılırsa hiçbir şey olmaz. */
@Composable
private fun HoldButton(onHeld: () -> Unit) {
    var pressed by remember { mutableStateOf(false) }
    var progress by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(pressed) {
        if (!pressed) {
            progress = 0f
            return@LaunchedEffect
        }
        val start = System.currentTimeMillis()
        while (true) {
            progress = ((System.currentTimeMillis() - start) / HOLD_MS.toFloat()).coerceAtMost(1f)
            if (progress >= 1f) {
                pressed = false
                onHeld()
                return@LaunchedEffect
            }
            delay(30)
        }
    }
    Box(contentAlignment = Alignment.Center, modifier = Modifier.size(220.dp)) {
        CircularProgressIndicator(
            progress = { progress },
            strokeWidth = 10.dp,
            color = SosRed,
            modifier = Modifier.fillMaxSize()
        )
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(180.dp)
                .background(if (pressed) SosRed.copy(alpha = 0.8f) else SosRed, CircleShape)
                .pointerInput(Unit) {
                    awaitEachGesture {
                        awaitFirstDown()
                        pressed = true
                        waitForUpOrCancellation()
                        pressed = false
                    }
                }
        ) {
            Text(
                if (pressed) "Bırakma..." else "SOS\nbasılı tut",
                color = Color.White,
                fontSize = 26.sp,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center
            )
        }
    }
}

/** Gelen SOS: kim, ne zaman, nerede; ara, haritada aç, gördüm. */
@Composable
fun SosAlertUi(repository: Repository) {
    val alerts by repository.sosAlerts.collectAsStateWithLifecycle()
    val alert = alerts.lastOrNull() ?: return
    val context = LocalContext.current
    var now by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(30_000)
            now++
        }
    }
    AppTheme {
        Column(
            Modifier.fillMaxSize().background(SosRed).padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically)
        ) {
            Text("🆘", fontSize = 72.sp)
            Text(
                "${alert.from}\nacil durum bildirdi!",
                color = Color.White,
                fontSize = 30.sp,
                lineHeight = 38.sp,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center
            )
            Text(
                remember(alert.at, now) {
                    val ago = System.currentTimeMillis() - alert.at
                    if (ago < 60_000) "Az önce"
                    else DateUtils.getRelativeTimeSpanString(alert.at, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS).toString()
                },
                color = Color.White
            )
            val white = ButtonDefaults.buttonColors(containerColor = Color.White, contentColor = SosRed)
            Button(
                onClick = { runCatching { context.startActivity(Intent(Intent.ACTION_DIAL, "tel:${alert.phone}".toUri())) } },
                colors = white,
                modifier = Modifier.fillMaxWidth().height(64.dp)
            ) { Text("📞 Ara", fontSize = 22.sp) }
            Button(
                onClick = { dial112(context) },
                colors = white,
                modifier = Modifier.fillMaxWidth().height(56.dp)
            ) { Text("🚑 112 Acil'i ara", fontSize = 18.sp) }
            if (alert.lat != null && alert.lon != null) {
                Button(
                    onClick = {
                        runCatching {
                            context.startActivity(Intent(Intent.ACTION_VIEW, Locator.mapUrl(alert.lat, alert.lon).toUri()))
                        }
                    },
                    colors = white,
                    modifier = Modifier.fillMaxWidth().height(64.dp)
                ) { Text("📍 Haritada gör" + (alert.accuracy?.let { " (±$it m)" } ?: ""), fontSize = 20.sp) }
            } else {
                Text("Konum henüz gelmedi.", color = Color.White)
            }
            Spacer(Modifier.height(8.dp))
            OutlinedButton(
                onClick = { repository.acknowledgeSos(alert.fromId) },
                modifier = Modifier.fillMaxWidth().height(56.dp)
            ) { Text("Gördüm, alarmı sustur", color = Color.White, fontSize = 18.sp) }
        }
    }
}

/** SOS'un gideceği kişiler, ekranda gösterilecek biçimde. */
fun sosRecipients(repository: Repository, data: Snapshot): String {
    val contacts = data.contacts.filter { it.relation == Relation.ACCEPTED }
    val chosen = contacts.filter { it.person.id in repository.settings.sosIds }
    return if (chosen.isEmpty()) "Bütün kişilerin (${contacts.size})" else chosen.joinToString { it.person.name }
}

/** 112'yi tuşlanmış olarak açar; Android uygulamaların acil numarayı kendisinin aramasına izin vermez. */
fun dial112(context: Context) {
    runCatching { context.startActivity(Intent(Intent.ACTION_DIAL, "tel:112".toUri())) }
}

/** "Atatürk Cd. No:5, Kadıköy" gibi; adres bulunamazsa koordinat. */
suspend fun describeLocation(context: Context, location: Location): String {
    val coordinates = String.format(Locale.ROOT, "%.5f, %.5f", location.latitude, location.longitude)
    val address = withContext(Dispatchers.IO) {
        runCatching {
            if (!Geocoder.isPresent()) return@runCatching null
            @Suppress("DEPRECATION")
            Geocoder(context, Locale.forLanguageTag("tr")).getFromLocation(location.latitude, location.longitude, 1)
                ?.firstOrNull()?.getAddressLine(0)
        }.getOrNull()
    }
    return address?.let { "$it\n($coordinates)" } ?: coordinates
}
