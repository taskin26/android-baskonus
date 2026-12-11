package io.github.taskin26.baskonus

import android.content.ActivityNotFoundException
import android.content.Context
import android.media.AudioManager
import android.os.Build
import android.os.SystemClock
import android.util.Log
import androidx.core.content.edit
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.math.pow
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import org.json.JSONObject

sealed interface TalkState {
    data object Idle : TalkState
    data class Requesting(val key: ConversationKey, val sound: Sound? = null) : TalkState
    data class Talking(val key: ConversationKey, val live: Int, val missed: Int, val sound: Sound? = null) : TalkState
    data class Hearing(val key: ConversationKey, val speaker: String, val title: String) : TalkState
}

/** Ekranda uçuşan emoji; aynı emoji art arda gelince de yeniden görünsün diye [id] taşır. */
data class EmojiEvent(val id: Long, val from: String, val emoji: String)

/** Bir yakının gönderdiği acil durum alarmı. */
data class SosAlert(
    val fromId: Int,
    val from: String,
    val phone: String,
    val at: Long,
    val lat: Double?,
    val lon: Double?,
    val accuracy: Int?
)

/** Benim gönderdiğim SOS: kaç kişiye gitti, kimler gördü. */
data class MySos(val count: Int? = null, val seenBy: List<String> = emptyList(), val at: Long = System.currentTimeMillis())

/** Karşı taraftan gelen dürtme veya emoji. */
data class Poke(val key: ConversationKey, val from: String, val emoji: String?)

/** Uygulamanın tek durum kaynağı. Tüm işlevler ana iş parçacığından çağrılır. */
class Repository(context: Context) {
    companion object {
        const val MAX_BOOST_STEP = 5
        const val BOOST_STEP_PERCENT = 40
        const val MAX_VOLUME_PERCENT = 100 + MAX_BOOST_STEP * BOOST_STEP_PERCENT
        const val UPDATE_CHECK_MS = 60 * 1000L
    }

    private val prefs = context.getSharedPreferences("session", Context.MODE_PRIVATE)
    private val audioManager = context.getSystemService(AudioManager::class.java)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val client = OkHttpClient.Builder().pingInterval(15, TimeUnit.SECONDS).build()
    // Uyuyan ücretsiz sunucunun açılması ~1 dakika sürebilir
    private val api = Api(
        client.newBuilder().readTimeout(90, TimeUnit.SECONDS).build(), BuildConfig.SERVER_URL
    )
    private val socket = PttSocket(
        scope = scope,
        client = client.newBuilder().readTimeout(90, TimeUnit.SECONDS).build(),
        url = BuildConfig.SERVER_URL.replaceFirst("http", "ws") + "/ws",
        onEvent = ::onEvent,
        onLost = ::onConnectionLost,
        onAudio = ::onAudioReceived,
        // Çevrimdışı kalanların nedeni yöneticinin listesinde görünsün
        device = {
            JSONObject()
                .put("version", BuildConfig.VERSION_NAME)
                .put("brand", Build.MANUFACTURER)
                .put("battery", LockScreen.isBatteryUnrestricted(context))
        },
        quiet = { quietNow().also { sentQuiet = it } }
    )
    private val audio = AudioEngine(scope, ::onAudioCaptured)

    private val _token = MutableStateFlow(prefs.getString("token", null))
    val token = _token.asStateFlow()
    private val _snapshot = MutableStateFlow<Snapshot?>(null)
    /** Kişi adları rehberdeki ya da benim verdiğim adla değiştirilmiş hâli. */
    val snapshot = _snapshot.asStateFlow()
    private var serverSnapshot: Snapshot? = null
    private var phoneBook: Map<String, String> = emptyMap()
    private val appContext = context.applicationContext
    private val _connected = MutableStateFlow(false)
    val connected = _connected.asStateFlow()
    private val _talk = MutableStateFlow<TalkState>(TalkState.Idle)
    val talk = _talk.asStateFlow()
    private val _playingId = MutableStateFlow<Int?>(null)
    val playingId = _playingId.asStateFlow()
    /** Ekranda kısa süre gösterilecek uyarı. */
    private val _notice = MutableStateFlow<String?>(null)
    val notice = _notice.asStateFlow()

    /** Güncelleme varsa yeni sürümün adı. */
    private val _newVersion = MutableStateFlow<String?>(null)
    val newVersion = _newVersion.asStateFlow()
    private var updateCheckedAt = 0L
    private val updater = Updater(context, client)

    /** Güncelleme iniyorsa yüzdesi. */
    private val _updateProgress = MutableStateFlow<Int?>(null)
    val updateProgress = _updateProgress.asStateFlow()

    /** Bağlantıdan veya panodan gelen, henüz kullanılmamış davet kodu. */
    private val _pendingInvite = MutableStateFlow<String?>(null)
    val pendingInvite = _pendingInvite.asStateFlow()

    /** Şifre yenileme bağlantısından gelen kod. */
    private val _pendingReset = MutableStateFlow<String?>(null)
    val pendingReset = _pendingReset.asStateFlow()

    val settings = AppSettings(context)

    /** Uygulamanın ana ekranı şu an görünüyor mu? */
    var mainVisible = false

    // Ses iş parçacıkları okur
    @Volatile private var talking = false
    @Volatile private var hearing = false
    /** Sunucudan beklenen talk_start cevabı sayısı; eski cevaplar yenisiyle karışmasın. */
    private var pendingStarts = 0

    private var refreshJob: Job? = null
    private var refreshAgain = false
    private var clipJob: Job? = null

    /** Profil resimleri. */
    val photos = Photos(context.applicationContext, scope) { id ->
        try {
            api.call("photo", token.value, "id" to id).getString("photo")
        } catch (e: ApiException) {
            if (e.code == 404) null else throw e
        }
    }

    /** Görüntülü arama. */
    val call = VideoCall(
        context.applicationContext, scope, { type, params -> socket.send(type, *params) }, ::show, ::nameOf
    )

    private fun onAudioReceived(frame: ByteArray) {
        if (hearing) audio.enqueue(frame)
    }

    private fun onAudioCaptured(frame: ByteArray) {
        if (talking) socket.sendAudio(frame)
    }

    // --- Uyandırma ---

    /** Google bildirim jetonunu sunucuya bir kez bildirir; jeton değişince yeniden. */
    fun sendPushToken(pushToken: String? = null) {
        if (!Push.enabled || token.value == null) return
        scope.launch {
            val value = pushToken ?: runCatching {
                kotlinx.coroutines.suspendCancellableCoroutine { cont ->
                    com.google.firebase.messaging.FirebaseMessaging.getInstance().token
                        .addOnSuccessListener { cont.resumeWith(Result.success(it)) }
                        .addOnFailureListener { cont.resumeWith(Result.failure(it)) }
                }
            }.onFailure { Log.w("Repository", "Bildirim jetonu alınamadı", it) }.getOrNull() ?: return@launch
            val sent = "${token.value?.hashCode()}:$value"
            if (settings.pushTokenSent == sent) return@launch
            try {
                api.call("set_push_token", token.value, "token" to value)
                settings.pushTokenSent = sent
            } catch (e: IOException) {
                Log.w("Repository", "Bildirim jetonu gönderilemedi", e)
            }
        }
    }

    /** Sunucu bizi çevrimdışı sanıyor: bağlantı ölmüş olabilir, yenisini aç. */
    fun reconnectNow() = socket.reconnectNow()

    // --- Konum ---

    /** Servis, konum gelince bildirim göstermek için dinler: gönderen, enlem, boylam. */
    var onLocation: ((from: String, lat: Double, lon: Double) -> Unit)? = null

    /** O anki konumu kişiye ya da gruba gönderir. */
    fun sendLocation(key: ConversationKey) {
        if (!connected.value) return show("Henüz bağlı değil")
        show("📍 Konum bulunuyor...")
        scope.launch {
            val location = Locator.current(appContext)
                ?: return@launch show("Konum bulunamadı. Telefonun konum ayarı açık mı?")
            socket.send(
                "location", "kind" to key.kind.wire, "id" to key.id,
                "lat" to location.latitude, "lon" to location.longitude, "acc" to location.accuracy.toDouble()
            )
        }
    }

    // --- Geçmiş ---

    /** Son 24 saatte konuşulanlar; alınamazsa null. */
    suspend fun history(key: ConversationKey): List<VoiceMessage>? = try {
        parseHistory(api.call("history", token.value, "kind" to key.kind.wire, "id" to key.id), key)
            .map { it.copy(senderName = if (it.senderId == snapshot.value?.me?.id) "Sen" else nameOf(it.senderId, it.senderName)) }
    } catch (e: IOException) {
        show(e.message ?: "Geçmiş alınamadı")
        null
    }

    // --- Kulaklık düğmesi ---

    private val _headsetTalk = MutableStateFlow(settings.headsetTalk)
    /** Servis açıkken kulaklık düğmesini dinler. */
    val headsetTalk = _headsetTalk.asStateFlow()
    private var headsetPressAt = 0L
    private var headsetStarted = false

    fun setHeadsetTalk(on: Boolean) {
        settings.headsetTalk = on
        _headsetTalk.value = on
    }

    /** Kısa basış aç/kapa; basılı tutup bırakınca da kapanır. Son konuşulan kişiye ya da gruba gider. */
    fun onHeadsetButton(down: Boolean) {
        val state = talk.value
        if (down) {
            headsetStarted = false
            if (state is TalkState.Requesting || state is TalkState.Talking) return stopTalking()
            if (state is TalkState.Hearing) return
            val key = settings.lastTalk ?: return show("Önce uygulamadan biriyle bir kez konuş")
            headsetPressAt = SystemClock.elapsedRealtime()
            headsetStarted = true
            startTalking(key)
        } else if (headsetStarted && SystemClock.elapsedRealtime() - headsetPressAt > 700) {
            headsetStarted = false
            stopTalking()
        }
    }

    // --- Gece sessiz saatleri ---

    private var sentQuiet: Boolean? = null

    /** Ayarlardaki sessiz saatlerin içinde miyiz? */
    fun quietNow(): Boolean {
        if (!settings.quietEnabled) return false
        val now = java.util.Calendar.getInstance().let { it.get(java.util.Calendar.HOUR_OF_DAY) * 60 + it.get(java.util.Calendar.MINUTE) }
        val (start, end) = settings.quietStart to settings.quietEnd
        return if (start <= end) now in start until end else now >= start || now < end
    }

    /** Sessiz saat başladıysa ya da bittiyse sunucuya bildirir; servis dakikada bir çağırır. */
    fun updateQuiet() {
        val quiet = quietNow()
        if (!connected.value || quiet == sentQuiet) return
        socket.send("quiet", "on" to quiet)
        sentQuiet = quiet
    }

    // --- Acil durum ---

    private val _sosAlerts = MutableStateFlow<List<SosAlert>>(emptyList())
    /** Gelen ve henüz "Gördüm" denmemiş SOS'lar. */
    val sosAlerts = _sosAlerts.asStateFlow()
    private val _mySos = MutableStateFlow<MySos?>(null)
    val mySos = _mySos.asStateFlow()
    /** Servis, SOS gelince ekranı açmak için dinler. */
    var onSos: ((SosAlert) -> Unit)? = null

    fun sendSos(location: android.location.Location?) {
        if (!connected.value) return show("Bağlantı yok, SOS gönderilemedi. Gerekirse 112'yi ara")
        val ids = org.json.JSONArray(settings.sosIds)
        val params = mutableListOf<Pair<String, Any>>("ids" to ids)
        location?.let { params += listOf("lat" to it.latitude, "lon" to it.longitude, "acc" to it.accuracy.toDouble()) }
        socket.send("sos", *params.toTypedArray())
        _mySos.value = MySos()
    }

    fun updateSosLocation(location: android.location.Location) {
        if (_mySos.value == null) return
        socket.send("sos_location", "lat" to location.latitude, "lon" to location.longitude, "acc" to location.accuracy.toDouble())
    }

    fun cancelSos() {
        socket.send("sos_cancel")
        _mySos.value = null
    }

    /** Sunucu SOS'u 30 dakika tutar; daha eskiyse ekranda yeni SOS gönderilebilsin. */
    fun expireMySos() {
        if (_mySos.value?.let { System.currentTimeMillis() - it.at > 30 * 60_000 } == true) _mySos.value = null
    }

    /** "Gördüm": alarm susar, gönderen gördüğümü bilir. */
    fun acknowledgeSos(fromId: Int) {
        if (connected.value) socket.send("sos_seen", "fromId" to fromId)
        _sosAlerts.value = _sosAlerts.value.filter { it.fromId != fromId }
    }

    private fun onSosEvent(type: String, event: JSONObject) {
        val fromId = event.optInt("fromId") // sos_sent'te yoktur
        fun JSONObject.location(old: SosAlert?) = if (has("lat")) Triple(getDouble("lat"), getDouble("lon"), optInt("acc").takeIf { has("acc") && !isNull("acc") })
        else Triple(old?.lat, old?.lon, old?.accuracy)
        when (type) {
            "sos" -> {
                val (lat, lon, acc) = event.location(null)
                val alert = SosAlert(
                    fromId, nameOf(fromId, event.getString("from")), event.getString("phone"),
                    event.getLong("at"), lat, lon, acc
                )
                _sosAlerts.value = _sosAlerts.value.filter { it.fromId != fromId } + alert
                onSos?.invoke(alert)
            }
            "sos_location" -> _sosAlerts.value = _sosAlerts.value.map {
                if (it.fromId != fromId) it
                else event.location(it).let { (lat, lon, acc) -> it.copy(lat = lat, lon = lon, accuracy = acc) }
            }
            "sos_cancel" -> {
                if (_sosAlerts.value.any { it.fromId == fromId }) {
                    show("${nameOf(fromId, event.getString("from"))}: yanlış alarm, SOS iptal edildi")
                }
                _sosAlerts.value = _sosAlerts.value.filter { it.fromId != fromId }
            }
            "sos_sent" -> _mySos.value = (_mySos.value ?: MySos()).copy(count = event.getInt("count"))
            "sos_seen" -> _mySos.value = _mySos.value?.let {
                it.copy(seenBy = it.seenBy + nameOf(fromId, event.getString("from")))
            }
        }
    }

    // --- Adlar ---

    private fun setSnapshot(fresh: Snapshot?) {
        serverSnapshot = fresh
        _snapshot.value = fresh?.withLocalNames(phoneBook)
    }

    /** Rehberi yeniden okur; rehbere yeni kayıt eklendiyse adlar güncellenir. */
    fun reloadPhoneBook() {
        scope.launch {
            val book = withContext(Dispatchers.IO) { PhoneBook.load(appContext) }
            if (book == phoneBook) return@launch
            phoneBook = book
            setSnapshot(serverSnapshot)
        }
    }

    /** Olaylarla gelen ada, kişi listemdeki adı tercih eder. */
    fun nameOf(userId: Int, fallback: String) =
        snapshot.value?.contacts?.find { it.person.id == userId }?.person?.name ?: fallback

    // --- Bağlantı ---

    fun goOnline() {
        val current = token.value ?: return
        audio.startPlayback()
        reloadPhoneBook()
        sendPushToken()
        socket.connect(current)
        checkForUpdate()
    }

    fun installUpdate() {
        if (updateProgress.value != null) return
        _updateProgress.value = 0
        scope.launch {
            try {
                val file = updater.download { _updateProgress.value = it }
                if (mainVisible) updater.install(file) else show("Güncelleme indi, Güncelle'ye yeniden bas")
            } catch (_: IOException) {
                show("Güncelleme indirilemedi, tekrar dene")
            } catch (_: ActivityNotFoundException) {
                show("Kurulum penceresi açılamadı")
            } finally {
                _updateProgress.value = null
            }
        }
    }

    private fun checkForUpdate() {
        val now = SystemClock.elapsedRealtime()
        if (updateCheckedAt != 0L && now - updateCheckedAt < UPDATE_CHECK_MS) return
        updateCheckedAt = now
        scope.launch {
            try {
                _newVersion.value = api.newerVersion()
            } catch (_: IOException) {
                updateCheckedAt = 0 // Uygulama yeniden açılınca tekrar denenir
            }
        }
    }

    fun goOffline() {
        socket.disconnect()
        onConnectionLost()
        audio.stopPlayback()
    }

    fun networkChanged() = socket.reconnectNow()

    private fun onConnectionLost() {
        call.onServerLost()
        _connected.value = false
        pendingStarts = 0
        hearing = false
        endCapture()
        _talk.value = TalkState.Idle
    }

    private fun onEvent(event: JSONObject) {
        val type = event.optString("type")
        if (type.startsWith("call_")) return call.onEvent(type, event)
        if (type.startsWith("sos")) return onSosEvent(type, event)
        if (type == "location") {
            val from = nameOf(event.optInt("fromId"), event.getString("from"))
            show("📍 $from konumunu gönderdi")
            return onLocation?.invoke(from, event.getDouble("lat"), event.getDouble("lon")) ?: Unit
        }
        when (type) {
            "ready" -> {
                _connected.value = true
                updateQuiet()
                refresh()
            }
            "refresh" -> refresh()
            "auth_failed" -> clearSession("Oturum kapandı, tekrar giriş yap")
            "talk_granted" -> onGranted(event.getInt("live"), event.getInt("missed"))
            "talk_denied" -> {
                pendingStarts--
                if (pendingStarts == 0 && talk.value is TalkState.Requesting) _talk.value = TalkState.Idle
                show(event.getString("reason"))
            }
            "emoji", "nudge" -> {
                val from = nameOf(event.optInt("fromId"), event.getString("from"))
                val poke = Poke(event.conversation(), from, event.optString("emoji").ifEmpty { null })
                if (poke.emoji != null) showEmoji(poke.from, poke.emoji) else showEmoji("${poke.from} seni dürttü!", "👉")
                onPoke?.invoke(poke)
            }
            "notice" -> show(event.getString("text"))
            "talk_ended" -> {
                show(event.getString("reason"))
                if (talking) {
                    endCapture()
                    _talk.value = TalkState.Idle
                }
            }
            "hear_start" -> {
                stopClip()
                audio.clearIncoming()
                hearing = true
                val key = event.conversation()
                val speaker = nameOf(event.optInt("fromId", if (key.kind == Kind.USER) key.id else 0), event.getString("from"))
                _talk.value = TalkState.Hearing(
                    key = key,
                    speaker = speaker,
                    title = if (key.kind == Kind.USER) speaker else event.getString("name")
                )
            }
            "hear_end" -> {
                hearing = false
                audio.endOfTalk()
                if (talk.value is TalkState.Hearing) _talk.value = TalkState.Idle
            }
        }
    }

    private fun JSONObject.conversation() =
        ConversationKey(if (getString("kind") == "group") Kind.GROUP else Kind.USER, getInt("id"))

    // --- Eğlence ---

    /** Servis, uygulama ekranda değilken bildirim göstermek için dinler. */
    var onPoke: ((Poke) -> Unit)? = null

    private val _emojiEvent = MutableStateFlow<EmojiEvent?>(null)
    val emojiEvent = _emojiEvent.asStateFlow()
    private val _voice = MutableStateFlow(Voice.NORMAL)
    val voice = _voice.asStateFlow()

    /** Bildirimden açılması istenen sohbet. */
    private val _openRequest = MutableStateFlow<ConversationKey?>(null)
    val openRequest = _openRequest.asStateFlow()

    fun requestOpen(key: ConversationKey?) {
        _openRequest.value = key
    }

    fun setVoice(value: Voice) {
        _voice.value = value
        audio.voice = value
    }

    private val _radioMode = MutableStateFlow(settings.radioMode)
    val radioMode = _radioMode.asStateFlow()

    fun setRadioMode(mode: RadioMode) {
        settings.radioMode = mode
        _radioMode.value = mode
        audio.radioMode = mode
        scope.launch { audio.playLocal(RadioEffect(mode).run { opening() + closing() }) } // Örnek duyulsun
    }

    private var shownEmoji = 0L

    /** Emoji bir kez oynar; ekran kapalıyken geldiyse ekran açılınca. */
    fun claimEmoji(event: EmojiEvent): Boolean {
        val fresh = System.nanoTime() - event.id < TimeUnit.MINUTES.toNanos(1)
        if (!fresh || shownEmoji == event.id) return false
        shownEmoji = event.id
        return true
    }

    fun playCallTone() {
        if (talk.value is TalkState.Idle) scope.launch { audio.playLocal(callTone()) }
    }

    private fun showEmoji(from: String, emoji: String) {
        _emojiEvent.value = EmojiEvent(System.nanoTime(), from, emoji)
    }

    fun sendEmoji(key: ConversationKey, emoji: String) {
        if (!connected.value) return show("Henüz bağlı değil")
        socket.send("emoji", "kind" to key.kind.wire, "id" to key.id, "emoji" to emoji)
        showEmoji("Sen", emoji)
    }

    fun nudge(key: ConversationKey) {
        if (!connected.value) return show("Henüz bağlı değil")
        socket.send("nudge", "id" to key.id)
    }

    /** Sesi, mikrofon yerine konuşma gibi gönderir; gönderen de duyar. */
    private fun sendSound(sound: Sound) {
        soundJob = launchSafely {
            val pcm = withContext(Dispatchers.Default) { sound.render() }
            scope.launch(currentCoroutineContext()) { audio.playLocal(pcm) }
            val encoder = Adpcm.Encoder()
            val started = SystemClock.elapsedRealtime()
            for (offset in 0..pcm.size - Adpcm.SAMPLES step Adpcm.SAMPLES) {
                onAudioCaptured(encoder.encode(pcm.copyOfRange(offset, offset + Adpcm.SAMPLES)))
                val due = started + (offset / Adpcm.SAMPLES + 1) * 20L
                delay(due - SystemClock.elapsedRealtime())
            }
            soundJob = null // stopTalking kendini iptal etmesin, yerel ses sonuna kadar çalsın
            stopTalking()
        }
    }

    private var soundJob: Job? = null

    // --- Konuşma ---

    /** [sound] verilirse mikrofon yerine o ses gönderilir. */
    fun startTalking(key: ConversationKey, sound: Sound? = null) {
        if (!connected.value) return show("Henüz bağlı değil")
        if (talk.value !is TalkState.Idle) return
        if (call.state.value != CallState.Idle) return show("Görüntülü görüşmedesin")
        stopClip()
        if (settings.availableWhenTalking && snapshot.value?.me?.busy == true) setBusy(false)
        _talk.value = TalkState.Requesting(key, sound)
        settings.lastTalk = key
        pendingStarts++
        socket.send("talk_start", "kind" to key.kind.wire, "id" to key.id)
    }

    fun stopTalking() {
        val state = talk.value
        if (state !is TalkState.Requesting && state !is TalkState.Talking) return
        // Cevap henüz gelmemiş olsa bile bırak; yoksa mikrofon açık kalabilir
        endCapture()
        _talk.value = TalkState.Idle
        socket.send("talk_stop")
        if (state is TalkState.Talking && state.sound == null) {
            scope.launch { audio.playLocal(RadioEffect(settings.radioMode).closing()) }
        }
    }

    private fun onGranted(live: Int, missed: Int) {
        pendingStarts--
        val state = talk.value
        // Parmak çoktan kalktıysa mikrofonu açma (talk_stop zaten gönderildi)
        if (pendingStarts > 0 || state !is TalkState.Requesting) return
        audio.clearIncoming()
        talking = true
        if (state.sound != null || audio.startCapture()) {
            _talk.value = TalkState.Talking(state.key, live, missed, state.sound)
            state.sound?.let(::sendSound)
        } else {
            stopTalking()
            show("Mikrofon açılamadı")
        }
    }

    private fun endCapture() {
        talking = false
        soundJob?.cancel()
        soundJob = null
        audio.stopCapture()
    }

    // --- Durum ---

    /** Kullanıcının seçimi; sessiz modun açtığı Meşgul durumunun yerine geçer. */
    fun setBusy(busy: Boolean) {
        settings.busyBySilentMode = false
        action("update_profile", "status" to if (busy) "busy" else "available")
    }

    private var silentApplied: Boolean? = null

    /** Telefon sessize alınınca Meşgul yapar, sessizden çıkınca geri alır. */
    fun applySilentMode() {
        val me = snapshot.value?.me ?: return
        val silent = settings.busyWhenSilent && audioManager.ringerMode == AudioManager.RINGER_MODE_SILENT
        // Yalnızca değişince uygula ki kullanıcı sessizdeyken elle Müsait olabilsin
        if (silent == silentApplied) return
        silentApplied = silent
        if (silent && !me.busy) {
            settings.busyBySilentMode = true
            action("update_profile", "status" to "busy")
        } else if (!silent && settings.busyBySilentMode) {
            setBusy(false)
        }
    }

    // --- Ses düzeyi: önce telefonun medya sesi, o bitince ek güçlendirme ---

    private var boostStep = prefs.getInt("boost", 0).coerceIn(0, MAX_BOOST_STEP)
    private val _volumePercent = MutableStateFlow(0)
    /** 0-100 telefonun sesi, 100-300 ek güçlendirme. */
    val volumePercent = _volumePercent.asStateFlow()

    init {
        audio.boost = boostFactor()
        audio.radioMode = settings.radioMode
        refreshVolume()
    }

    private fun boostFactor() = 2f.pow(boostStep / 2f) // Adım başına 3 dB

    fun refreshVolume() {
        val max = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        val base = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC) * 100 / max
        _volumePercent.value = if (base == 100) 100 + boostStep * BOOST_STEP_PERCENT else base
    }

    fun changeVolume(up: Boolean) {
        val stream = AudioManager.STREAM_MUSIC
        val max = audioManager.getStreamMaxVolume(stream)
        val current = audioManager.getStreamVolume(stream)
        if (current == max && (if (up) boostStep < MAX_BOOST_STEP else boostStep > 0)) {
            boostStep += if (up) 1 else -1
            prefs.edit { putInt("boost", boostStep) }
            audio.boost = boostFactor()
        } else {
            // Bazı telefonlarda 150 kademe var; her basış ~%10 değiştirsin
            val step = (max / 10).coerceAtLeast(1)
            val target = (if (up) current + step else current - step).coerceIn(0, max)
            audioManager.setStreamVolume(stream, target, 0)
            // Kulaklıkta Android yüksek ses onayı isteyebilir; penceresi görünsün
            if (up && current < max && audioManager.getStreamVolume(stream) == current) {
                audioManager.setStreamVolume(stream, target, AudioManager.FLAG_SHOW_UI)
            }
        }
        refreshVolume()
    }

    // --- Kaçırılan sesler ---

    fun toggleMessage(message: VoiceMessage) {
        val wasPlaying = playingId.value == message.id
        stopClip()
        if (wasPlaying || talk.value !is TalkState.Idle) return
        _playingId.value = message.id
        clipJob = launchSafely {
            try {
                val data = api.callRaw("message_audio", token.value, "id" to message.id)
                audio.playClip(data)
                if (!message.heard) api.call("message_heard", token.value, "id" to message.id)
                refresh()
            } finally {
                if (playingId.value == message.id) _playingId.value = null
            }
        }
    }

    private fun stopClip() {
        clipJob?.cancel()
        clipJob = null
        _playingId.value = null
    }

    fun deleteMessage(id: Int) {
        if (playingId.value == id) stopClip()
        action("delete_message", "id" to id)
    }

    // --- Hesap ve kişiler ---

    /** Başarılıysa null, değilse hata metni döner. */
    suspend fun signIn(method: String, vararg params: Pair<String, Any?>): String? = try {
        val newToken = api.call(method, null, *params).getString("token")
        prefs.edit { putString("token", newToken) }
        _pendingInvite.value = null
        _pendingReset.value = null
        _token.value = newToken
        null
    } catch (e: IOException) {
        e.userMessage()
    }

    /** Başarılıysa null, değilse hata metni döner. */
    suspend fun perform(method: String, vararg params: Pair<String, Any?>): String? = try {
        api.call(method, token.value, *params)
        refresh()
        null
    } catch (e: IOException) {
        if (e is ApiException && e.code == 401) clearSession(e.message)
        e.userMessage()
    }

    fun setPendingInvite(code: String?) {
        _pendingInvite.value = code
    }

    /** Sunucunun reddettiği kod; panoda durduğu için yeniden alınmasın. */
    private var rejectedInvite: String? = null

    fun rejectPendingInvite() {
        rejectedInvite = pendingInvite.value ?: rejectedInvite
        _pendingInvite.value = null
    }

    fun offerClipboardInvite(code: String) {
        if (code != rejectedInvite) _pendingInvite.value = code
    }

    fun setPendingReset(code: String?) {
        if (code != null && token.value != null) return show("Zaten giriş yapmışsın")
        _pendingReset.value = code
    }

    /** Başarılıysa null, değilse hata metni döner. */
    suspend fun forgotPassword(phone: String): String? = try {
        api.call("forgot_password", null, "phone" to phone)
        null
    } catch (e: IOException) {
        e.userMessage()
    }

    fun createReset(id: Int, onReady: (code: String, phone: String) -> Unit) {
        launchSafely {
            val reset = api.call("create_reset", token.value, "id" to id)
            onReady(reset.getString("code"), reset.getString("phone"))
        }
    }

    /** Davet kodunu alıp [onReady] ile paylaşıma verir. */
    fun createInvite(phone: String?, onReady: (code: String, phone: String?) -> Unit) {
        launchSafely {
            val invite = api.call("create_invite", token.value, "phone" to phone)
            onReady(invite.getString("code"), if (invite.isNull("phone")) null else invite.getString("phone"))
        }
    }

    fun action(method: String, vararg params: Pair<String, Any?>) {
        scope.launch { perform(method, *params)?.let(::show) }
    }

    suspend fun deleteAccount(password: String): String? {
        val error = try {
            api.call("delete_account", token.value, "password" to password)
            null
        } catch (e: IOException) {
            e.userMessage()
        }
        if (error == null) clearSession("Hesabın silindi")
        return error
    }

    fun logout() {
        val old = token.value
        clearSession(null)
        scope.launch { runCatching { api.call("logout", old) } }
    }

    private fun clearSession(message: String?) {
        if (token.value == null) return
        prefs.edit { remove("token") }
        stopClip()
        call.hangUp()
        goOffline()
        refreshJob?.cancel()
        _token.value = null
        setSnapshot(null)
        message?.let(::show)
    }

    private fun refresh() {
        if (refreshJob?.isActive == true) {
            refreshAgain = true
            return
        }
        refreshJob = launchSafely {
            do {
                refreshAgain = false
                val current = token.value ?: return@launchSafely
                try {
                    val fresh = parseSnapshot(api.call("state", current))
                    if (token.value == current) setSnapshot(fresh)
                } catch (e: IOException) {
                    if (e is ApiException && e.code == 401) throw e
                    if (!connected.value) return@launchSafely // Bağlanınca zaten yenilenir
                    refreshAgain = true
                    delay(3000)
                }
                delay(300) // Peş peşe gelen değişiklikleri birleştir
            } while (refreshAgain)
        }
    }

    private fun launchSafely(block: suspend () -> Unit) = scope.launch {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: ApiException) {
            if (e.code == 401) clearSession(e.message) else show(e.userMessage())
        } catch (e: IOException) {
            show(e.userMessage())
        }
    }

    fun show(message: String) {
        _notice.value = message
    }

    fun noticeShown() {
        _notice.value = null
    }

    private fun IOException.userMessage() =
        if (this is ApiException) message.orEmpty() else "İnternet bağlantını kontrol et"
}
