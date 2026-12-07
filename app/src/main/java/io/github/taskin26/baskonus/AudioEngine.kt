package io.github.taskin26.baskonus

import android.annotation.SuppressLint
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.AudioEffect
import android.media.audiofx.AutomaticGainControl
import android.media.audiofx.NoiseSuppressor
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * AudioRecord/AudioTrack nesnelerini yalnızca onları kullanan coroutine serbest bırakır;
 * böylece okuma/yazma sürerken release() çağrılmaz.
 */
class AudioEngine(
    private val scope: CoroutineScope,
    private val onFrameCaptured: (ByteArray) -> Unit
) {
    private companion object {
        const val TAG = "AudioEngine"
        const val SAMPLE_RATE = 16000
        const val ENCODING = AudioFormat.ENCODING_PCM_16BIT
        const val PCM_FRAME_BYTES = Adpcm.SAMPLES * 2
        val END_OF_TALK = ByteArray(0)
        const val IDLE_TIMEOUT_MS = 300L
        const val BUFFER_FRAMES = 10 // 200 ms, ağ dalgalanmasını gizler
    }

    /** Dinlenen sese uygulanan ek güçlendirme (1 = yok). */
    @Volatile
    var boost = 1f

    /** Gelen konuşmaya uygulanan telsiz efekti. */
    @Volatile
    var radioMode = RadioMode.OFF

    /** Konuşurken kullanılan ses. */
    @Volatile
    var voice = Voice.NORMAL

    private var recordJob: Job? = null
    private var playbackJob: Job? = null
    private val incoming = LinkedBlockingQueue<ByteArray>(150) // ~3 sn

    fun startPlayback() {
        if (playbackJob?.isActive == true) return
        incoming.clear()
        playbackJob = scope.launch(Dispatchers.IO) {
            var track: AudioTrack? = null
            var leveler = Leveler()
            var radio = RadioEffect(radioMode)
            try {
                while (isActive) {
                    val frame = incoming.poll(IDLE_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                    if (frame == null || frame === END_OF_TALK) {
                        if (frame != null) track?.writeAll(radio.closing())
                        // Konuşma bitti: tamponda kalan çalınır. Sonraki konuşmada tampon yeniden dolar.
                        track?.drainAndRelease()
                        track = null
                        leveler = Leveler()
                        continue
                    }
                    val current = track ?: createTrack().also {
                        track = it
                        radio = RadioEffect(radioMode)
                        it.play()
                        it.writeAll(radio.opening())
                    }
                    val pcm = Adpcm.decode(frame)
                    leveler.process(pcm, boost)
                    radio.process(pcm)
                    if (current.write(pcm, 0, pcm.size) < 0) {
                        current.release()
                        track = null
                    }
                }
            } catch (e: RuntimeException) {
                Log.e(TAG, "Oynatma durdu", e)
            } finally {
                track?.release()
            }
        }
    }

    fun stopPlayback() {
        playbackJob?.cancel()
        playbackJob = null
    }

    fun enqueue(frame: ByteArray) {
        if (frame.size != Adpcm.FRAME_BYTES) return
        while (!incoming.offer(frame)) incoming.poll() // Gecikme birikmesin: en eskiyi at
    }

    /** Konuşma bitti: kapanış sesi hemen çalınır. */
    fun endOfTalk() {
        incoming.offer(END_OF_TALK)
    }

    private fun AudioTrack.writeAll(pcm: ShortArray) {
        if (pcm.isNotEmpty()) write(pcm, 0, pcm.size)
    }

    fun clearIncoming() = incoming.clear()

    /** Kayıtlı sesi sonuna kadar çalar; coroutine iptal edilirse susar. */
    suspend fun playClip(data: ByteArray) = withContext(Dispatchers.IO) {
        val track = createTrack()
        val leveler = Leveler()
        val radio = RadioEffect(radioMode)
        try {
            track.play()
            if (data.isNotEmpty()) track.writeAll(radio.opening())
            for (offset in 0..data.size - Adpcm.FRAME_BYTES step Adpcm.FRAME_BYTES) {
                if (!isActive) break
                val pcm = Adpcm.decode(data, offset)
                leveler.process(pcm, boost)
                radio.process(pcm)
                if (track.write(pcm, 0, pcm.size) < 0) break
            }
            if (isActive) track.writeAll(radio.closing())
            track.stop()
            delay(bufferMs(track))
        } finally {
            track.release()
        }
    }

    /** Kısa bir sesi yalnızca bu telefonda çalar. */
    suspend fun playLocal(pcm: ShortArray) = withContext(Dispatchers.IO) {
        if (pcm.isEmpty()) return@withContext
        val track = createTrack()
        try {
            track.play()
            for (offset in pcm.indices step Adpcm.SAMPLES) {
                if (!isActive) break
                track.write(pcm, offset, minOf(Adpcm.SAMPLES, pcm.size - offset))
            }
            track.stop()
            delay(bufferMs(track))
        } finally {
            track.release()
        }
    }

    private fun bufferMs(track: AudioTrack) = track.bufferSizeInFrames * 1000L / SAMPLE_RATE + 50

    private suspend fun AudioTrack.drainAndRelease() {
        try {
            stop()
            // Yeni konuşma başladıysa beklemeyi kısa kes
            var left = bufferMs(this)
            while (left > 0 && incoming.isEmpty()) {
                delay(20)
                left -= 20
            }
        } finally {
            release()
        }
    }

    private fun createTrack(): AudioTrack {
        val minBuf = AudioTrack.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_OUT_MONO, ENCODING)
        return AudioTrack.Builder()
            .setAudioAttributes(
                // USAGE_VOICE_COMMUNICATION sesi ahizeye verir; telsiz hoparlörden duyulmalı
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setSampleRate(SAMPLE_RATE)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .setEncoding(ENCODING)
                    .build()
            )
            .setBufferSizeInBytes(maxOf(minBuf, PCM_FRAME_BYTES * BUFFER_FRAMES))
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
    }

    /** Mikrofon açılamazsa false döner. */
    @SuppressLint("MissingPermission")
    fun startCapture(): Boolean {
        stopCapture()
        val minBuf = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, ENCODING)
        var opened: AudioRecord? = null
        val recorder = try {
            opened = AudioRecord.Builder()
                .setAudioSource(MediaRecorder.AudioSource.VOICE_COMMUNICATION)
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setSampleRate(SAMPLE_RATE)
                        .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                        .setEncoding(ENCODING)
                        .build()
                )
                .setBufferSizeInBytes(maxOf(minBuf * 2, PCM_FRAME_BYTES * 4))
                .build()
            opened.startRecording()
            check(opened.recordingState == AudioRecord.RECORDSTATE_RECORDING) { "Mikrofon meşgul" }
            opened
        } catch (e: RuntimeException) {
            Log.e(TAG, "Mikrofon açılamadı", e)
            opened?.release()
            return false
        }

        val job = scope.launch(Dispatchers.IO) {
            val effects = createEffects(recorder.audioSessionId)
            try {
                val encoder = Adpcm.Encoder()
                val changer = VoiceChanger(voice)
                val pcm = ShortArray(Adpcm.SAMPLES)
                var offset = 0
                while (isActive) {
                    val read = recorder.read(pcm, offset, pcm.size - offset)
                    if (read < 0) {
                        Log.e(TAG, "Mikrofon okuma hatası: $read")
                        break
                    }
                    offset += read
                    if (offset == pcm.size) {
                        changer.process(pcm)
                        if (isActive) onFrameCaptured(encoder.encode(pcm))
                        offset = 0
                    }
                }
            } finally {
                effects.forEach { it.release() }
            }
        }
        // Coroutine hiç başlamadan iptal edilse bile mikrofon mutlaka kapanır
        job.invokeOnCompletion { recorder.release() }
        recordJob = job
        return true
    }

    fun stopCapture() {
        recordJob?.cancel()
        recordJob = null
    }

    private fun createEffects(sessionId: Int): List<AudioEffect> = listOfNotNull(
        if (NoiseSuppressor.isAvailable()) NoiseSuppressor.create(sessionId) else null,
        if (AutomaticGainControl.isAvailable()) AutomaticGainControl.create(sessionId) else null
    ).onEach { effect -> runCatching { effect.setEnabled(true) } }
}
