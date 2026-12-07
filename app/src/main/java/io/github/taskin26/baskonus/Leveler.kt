package io.github.taskin26.baskonus

import kotlin.math.abs
import kotlin.math.sqrt
import kotlin.math.tanh

/**
 * Kısık gelen konuşmayı dolgun bir düzeye yükseltir. Her konuşma için yenisi kullanılır.
 * Konuşma düzeyi hızlı yükselir, yavaş düşer; böylece duraklamalarda arka plan gürültüsü şişmez.
 */
class Leveler {
    private companion object {
        const val TARGET_RMS = 8000f
        const val MAX_GAIN = 20f
        const val GATE_RMS = 60f // Bunun altı sessizlik sayılır
        const val DECAY = 0.996f // 20 ms'lik çerçeve başına; ~3,5 saniyede yarıya iner
        const val KNEE = 0.7f
    }

    private var level = 0f
    private var gain = 1f

    /** [boost] 1 ise normal, büyüdükçe daha yüksek. Diziyi yerinde değiştirir. */
    fun process(pcm: ShortArray, boost: Float) {
        var sum = 0.0
        for (s in pcm) sum += s.toDouble() * s
        val rms = sqrt(sum / pcm.size).toFloat()
        if (rms > GATE_RMS) level = maxOf(rms, level * DECAY)

        val next = if (level > 0f) (TARGET_RMS / level).coerceIn(1f, MAX_GAIN) * boost else boost
        // Ses aniden yükselirse patlamasın diye azaltma hemen, artış çerçeve boyunca uygulanır
        val from = minOf(gain, next)
        for (i in pcm.indices) {
            val g = from + (next - from) * i / pcm.size
            pcm[i] = (limit(pcm[i] / 32768f * g) * 32767f).toInt().toShort()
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
