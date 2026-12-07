package io.github.taskin26.baskonus

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tanh

/**
 * Konuşmayı küçük telefon hoparlöründe yüksek ve anlaşılır duyulacak hâle getirir.
 * Önce hoparlörün zaten çalamadığı kalın sesleri atıp konuşma bölgesini öne çıkarır, sonra düzeyi eşitler.
 * Her konuşma için yenisi kullanılır.
 */
class Leveler {
    private companion object {
        const val SAMPLE_RATE = 16000.0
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

    /** İkinci dereceden filtre (RBJ Audio EQ Cookbook formülleri). */
    private class Biquad(b0: Double, b1: Double, b2: Double, a0: Double, a1: Double, a2: Double) {
        private val b0 = (b0 / a0).toFloat()
        private val b1 = (b1 / a0).toFloat()
        private val b2 = (b2 / a0).toFloat()
        private val a1 = (a1 / a0).toFloat()
        private val a2 = (a2 / a0).toFloat()
        private var z1 = 0f
        private var z2 = 0f

        fun next(x: Float): Float {
            val y = b0 * x + z1
            z1 = b1 * x - a1 * y + z2
            z2 = b2 * x - a2 * y
            return y
        }

        companion object {
            fun highPass(hz: Double): Biquad {
                val w = 2 * PI * hz / SAMPLE_RATE
                val alpha = sin(w) / (2 * 0.707)
                val c = cos(w)
                return Biquad((1 + c) / 2, -(1 + c), (1 + c) / 2, 1 + alpha, -2 * c, 1 - alpha)
            }

            fun peak(hz: Double, gainDb: Double): Biquad {
                val w = 2 * PI * hz / SAMPLE_RATE
                val alpha = sin(w) / (2 * 0.8)
                val a = 10.0.pow(gainDb / 40)
                val c = cos(w)
                return Biquad(1 + alpha * a, -2 * c, 1 - alpha * a, 1 + alpha / a, -2 * c, 1 - alpha / a)
            }
        }
    }
}
