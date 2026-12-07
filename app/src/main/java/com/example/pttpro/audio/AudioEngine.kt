package com.example.pttpro.audio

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
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * AudioRecord/AudioTrack nesnelerini yalnızca onları kullanan iş parçacığı serbest bırakır;
 * böylece okuma/yazma sürerken release() çağrılmaz.
 */
class AudioEngine(
    private val onPcmFrameCaptured: (ByteArray) -> Unit
) {
    companion object {
        private const val TAG = "AudioEngine"
        const val SAMPLE_RATE = 16000
        const val CHANNEL_IN = AudioFormat.CHANNEL_IN_MONO
        const val CHANNEL_OUT = AudioFormat.CHANNEL_OUT_MONO
        const val ENCODING = AudioFormat.ENCODING_PCM_16BIT
        const val FRAME_BYTES = 640 // 20 ms @ 16kHz, 16-bit mono (320 örnek * 2 bayt)
        private const val PLAYBACK_BUFFER_BYTES = FRAME_BYTES * 10 // 200 ms
        private const val IDLE_TIMEOUT_MS = 300L
    }

    private var recordJob: Job? = null
    private var playbackJob: Job? = null
    private val jitterQueue = LinkedBlockingQueue<ByteArray>(150) // ~3 sn tampon

    fun startPlayback(scope: CoroutineScope) {
        if (playbackJob?.isActive == true) return
        playbackJob = scope.launch(Dispatchers.IO) {
            val track = try {
                createTrack()
            } catch (e: RuntimeException) {
                Log.e(TAG, "AudioTrack açılamadı", e)
                return@launch
            }
            try {
                var playing = false
                while (isActive) {
                    val frame = jitterQueue.poll(IDLE_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                    if (frame == null) {
                        // Konuşma bitti: kalanı çal ve dur. Bir sonraki konuşmada AudioTrack
                        // tamponu yeniden dolana kadar bekler, bu da ağ dalgalanmasını gizler.
                        if (playing) {
                            track.stop()
                            playing = false
                        }
                        continue
                    }
                    if (!playing) {
                        track.play()
                        playing = true
                    }
                    if (track.write(frame, 0, frame.size, AudioTrack.WRITE_BLOCKING) < 0) {
                        Log.w(TAG, "AudioTrack yazma hatası")
                    }
                }
            } catch (e: IllegalStateException) {
                Log.e(TAG, "Oynatma durdu", e)
            } finally {
                track.release()
            }
        }
    }

    private fun createTrack(): AudioTrack {
        val minBuf = AudioTrack.getMinBufferSize(SAMPLE_RATE, CHANNEL_OUT, ENCODING)
        return AudioTrack.Builder()
            .setAudioAttributes(
                // USAGE_VOICE_COMMUNICATION sesi ahizeye verir; telsiz hoparlörden duyulmalı.
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setSampleRate(SAMPLE_RATE)
                    .setChannelMask(CHANNEL_OUT)
                    .setEncoding(ENCODING)
                    .build()
            )
            .setBufferSizeInBytes(maxOf(minBuf, PLAYBACK_BUFFER_BYTES))
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
    }

    fun enqueueIncomingAudio(pcmData: ByteArray) {
        if (!jitterQueue.offer(pcmData)) {
            jitterQueue.poll() // Gecikme birikmesini önlemek için en eski çerçeveyi at
            jitterQueue.offer(pcmData)
        }
    }

    fun clearIncomingAudio() = jitterQueue.clear()

    /** Mikrofon açılamazsa false döner. */
    @SuppressLint("MissingPermission")
    fun startCapture(scope: CoroutineScope): Boolean {
        if (recordJob?.isActive == true) return true

        val minBuf = AudioRecord.getMinBufferSize(SAMPLE_RATE, CHANNEL_IN, ENCODING)
        var opened: AudioRecord? = null
        val recorder = try {
            opened = AudioRecord.Builder()
                .setAudioSource(MediaRecorder.AudioSource.VOICE_COMMUNICATION)
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setSampleRate(SAMPLE_RATE)
                        .setChannelMask(CHANNEL_IN)
                        .setEncoding(ENCODING)
                        .build()
                )
                .setBufferSizeInBytes(maxOf(minBuf * 2, FRAME_BYTES * 4))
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
                val buffer = ByteArray(FRAME_BYTES)
                var offset = 0
                while (isActive) {
                    val read = recorder.read(buffer, offset, FRAME_BYTES - offset)
                    if (read < 0) {
                        Log.e(TAG, "Mikrofon okuma hatası: $read")
                        break
                    }
                    offset += read
                    if (offset == FRAME_BYTES) {
                        if (isActive) onPcmFrameCaptured(buffer.copyOf())
                        offset = 0
                    }
                }
            } finally {
                effects.forEach { it.release() }
            }
        }
        // Coroutine hiç başlamadan iptal edilse bile mikrofon mutlaka kapanır.
        job.invokeOnCompletion { recorder.release() }
        recordJob = job
        return true
    }

    fun stopCapture() {
        recordJob?.cancel()
        recordJob = null
    }

    fun releaseAll() {
        stopCapture()
        playbackJob?.cancel()
        playbackJob = null
        jitterQueue.clear()
    }

    private fun createEffects(sessionId: Int): List<AudioEffect> = listOfNotNull(
        if (NoiseSuppressor.isAvailable()) NoiseSuppressor.create(sessionId) else null,
        if (AutomaticGainControl.isAvailable()) AutomaticGainControl.create(sessionId) else null
    ).onEach { effect -> runCatching { effect.enabled = true } }
}
