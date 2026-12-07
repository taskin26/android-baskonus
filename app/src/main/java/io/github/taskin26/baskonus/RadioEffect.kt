package io.github.taskin26.baskonus

import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.tanh
import kotlin.random.Random

enum class RadioMode(val label: String) {
    OFF("Normal ses"),
    SIMPLE("📻 Sade telsiz"),
    POLICE("🚓 Polis telsizi")
}

/**
 * Gelen konuşmayı telsizden geliyormuş gibi duyurur. Her konuşma için yenisi kullanılır.
 * Polis telsizi, analog ekip telsizlerinin belirgin seslerini taklit eder: mandal çıtı, kimlik verisinin
 * "brrıt" sesi (1200 baud, 1200/1800 Hz), dar ve sert ses, parazit ve mandal bırakılınca uzun "kşşşt".
 */
class RadioEffect(private val mode: RadioMode) {
    private val random = Random(System.nanoTime())
    private val filters = when (mode) {
        RadioMode.OFF -> emptyList()
        RadioMode.SIMPLE -> listOf(
            Biquad.highPass(450.0), Biquad.highPass(450.0), Biquad.lowPass(2900.0), Biquad.lowPass(2900.0)
        )
        RadioMode.POLICE -> listOf(
            Biquad.highPass(550.0), Biquad.highPass(550.0), Biquad.peak(1700.0, gainDb = 7.0),
            Biquad.lowPass(2500.0), Biquad.lowPass(2500.0)
        )
    }
    private val noiseFilter = Biquad.bandPass(1900.0, 0.6)
    private var position = 0L
    private var crackle = 0f

    /** Konuşma başlarken. */
    fun opening(): ShortArray = when (mode) {
        RadioMode.OFF -> ShortArray(0)
        RadioMode.SIMPLE -> squelch(0.16, decay = 5.0)
        RadioMode.POLICE -> squelch(0.05, decay = 20.0) + dataBurst(0.17)
    }

    /** Konuşma bitince. */
    fun closing(): ShortArray = when (mode) {
        RadioMode.OFF -> ShortArray(0)
        RadioMode.SIMPLE -> beep(1050.0, 0.1) + squelch(0.2, decay = 5.0)
        RadioMode.POLICE -> dataBurst(0.12) + squelch(0.32, decay = 1.5) + squelch(0.03, decay = 60.0)
    }

    /** Diziyi yerinde değiştirir. */
    fun process(pcm: ShortArray) {
        if (mode == RadioMode.OFF) return
        for (i in pcm.indices) {
            val band = filters.fold(pcm[i] / 32768f) { x, filter -> filter.next(x) }
            val out = if (mode == RadioMode.SIMPLE) tanh(band * 2.6f) * 0.85f + noise() * 0.0125f else police(band)
            pcm[i] = Dsp.toPcm(out)
        }
    }

    private fun police(band: Float): Float {
        // Zayıf çekim: ses hafifçe dalgalanır, arada kısa çıtırtılar olur
        val t = position++.toDouble() / Dsp.SAMPLE_RATE
        val signal = 0.92f + 0.08f * sin(2 * PI * 7 * t).toFloat()
        if (random.nextInt(Dsp.SAMPLE_RATE) < 5) crackle = 0.5f
        crackle *= 0.985f
        val hiss = noiseFilter.next(noise()) * (0.07f + crackle)
        return tanh(band * 4.5f) * 0.75f * signal + hiss
    }

    private fun noise() = random.nextFloat() * 2 - 1

    private fun beep(hz: Double, seconds: Double) = Dsp.render(seconds) { t ->
        0.35 * edges(t, seconds) * sin(2 * PI * hz * t)
    }

    /** Uçlarda çıtlama olmasın. */
    private fun edges(t: Double, seconds: Double) = min(1.0, min(t, seconds - t) / 0.006)

    private fun squelch(seconds: Double, decay: Double): ShortArray {
        val band = Biquad.bandPass(1800.0, 0.7)
        return Dsp.render(seconds) { t ->
            0.9 * band.next(noise()) * min(1.0, t / 0.004) * exp(-t * decay) * min(1.0, (seconds - t) / 0.01)
        }
    }

    /** Ekip telsizlerinin mandala basınca gönderdiği kısa veri sesi; rastgele bitler, gerçek kimlik taşımaz. */
    private fun dataBurst(seconds: Double): ShortArray {
        val bits = BooleanArray((seconds * 1200).toInt() + 2) { random.nextBoolean() }
        var phase = 0.0
        return Dsp.render(seconds) { t ->
            phase += 2 * PI * (if (bits[(t * 1200).toInt()]) 1200.0 else 1800.0) / Dsp.SAMPLE_RATE
            0.38 * edges(t, seconds) * sin(phase)
        }
    }
}
