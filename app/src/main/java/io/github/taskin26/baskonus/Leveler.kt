package io.github.taskin26.baskonus

import kotlin.math.abs
import kotlin.math.sqrt
import kotlin.math.tanh

/**
 * Konuşmayı küçük telefon hoparlöründe yüksek ve anlaşılır duyulacak hâle getirir.
 * Önce hoparlörün zaten çalamadığı kalın sesleri atıp konuşma bölgesini öne çıkarır, sonra düzeyi eşitler.
 * Her konuşma için yenisi kullanılır.
 */
class Leveler {
    private companion object {
        const val TARGET_RMS = 9500f
        const val MAX_GAIN = 30f
        const val GATE_RMS = 60f // Bunun altı sessizlik sayılır
        const val SPEECH_RATIO = 0.1f // Konuşma düzeyinin 20 dB altı duraklama sayılır
        const val SPEECH_DECAY = 0.98f // 20 ms'lik çerçeve başına; kısık heceler de yükselsin
        const val PAUSE_DECAY = 0.996f // Duraklamada arka plan gürültüsü şişmesin
        const val KNEE = 0.7f
    }

    private val highPass = Biquad.highPass(220.0)
    private val presence = Biquad.peak(2500.0, gainDb = 5.0)
    private var level = 0f
    private var gain = 1f

    /** [boost] 1 ise normal, büyüdükçe daha yüksek. Diziyi yerinde değiştirir. */
    fun process(pcm: ShortArray, boost: Float) {
        val samples = FloatArray(pcm.size) { presence.next(highPass.next(pcm[it].toFloat())) }
        var sum = 0.0
        for (s in samples) sum += s.toDouble() * s
        val rms = sqrt(sum / samples.size).toFloat()
        if (rms > GATE_RMS) {
            level = maxOf(rms, level * if (rms > level * SPEECH_RATIO) SPEECH_DECAY else PAUSE_DECAY)
        }

        val next = if (level > 0f) (TARGET_RMS / level).coerceIn(1f, MAX_GAIN) * boost else boost
        // Ses aniden yükselirse patlamasın diye azaltma hemen, artış çerçeve boyunca uygulanır
        val from = minOf(gain, next)
        for (i in pcm.indices) {
            val g = from + (next - from) * i / pcm.size
            pcm[i] = (limit(samples[i] / 32768f * g) * 32767f).toInt().toShort()
        }
        gain = next
    }

    /** Sınırı aşan tepeleri sert kesmek yerine yumuşatır. */
    private fun limit(x: Float): Float {
        val size = abs(x)
        if (size <= KNEE) return x
        val soft = KNEE + (1 - KNEE) * tanh((size - KNEE) / (1 - KNEE))
        return if (x < 0) -soft else soft
    }
}
