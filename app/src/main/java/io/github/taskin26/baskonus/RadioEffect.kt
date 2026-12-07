package io.github.taskin26.baskonus

import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.tanh
import kotlin.random.Random

enum class RadioMode(val label: String) {
    OFF("Kapalı"),
    BEEPS("Yalnızca bip"),
    POLICE("Polis telsizi")
}

/** Gelen konuşmayı telsizden geliyormuş gibi duyurur. Her konuşma için yenisi kullanılır. */
class RadioEffect(private val mode: RadioMode) {
    private val random = Random(System.nanoTime())
    private val filters = listOf(
        Biquad.highPass(450.0), Biquad.highPass(450.0), Biquad.lowPass(2900.0), Biquad.lowPass(2900.0)
    )

    /** Konuşma başlarken: "kşşt". */
    fun opening(): ShortArray = when (mode) {
        RadioMode.OFF -> ShortArray(0)
        RadioMode.BEEPS -> beep(1300.0, 0.08)
        RadioMode.POLICE -> squelch(0.16)
    }

    /** Konuşma bitince: "bip, kşşt". */
    fun closing(): ShortArray = when (mode) {
        RadioMode.OFF -> ShortArray(0)
        RadioMode.BEEPS -> beep(1000.0, 0.1)
        RadioMode.POLICE -> beep(1050.0, 0.1) + squelch(0.2)
    }

    /** Diziyi yerinde değiştirir. */
    fun process(pcm: ShortArray) {
        if (mode != RadioMode.POLICE) return
        for (i in pcm.indices) {
            val band = filters.fold(pcm[i] / 32768f) { x, filter -> filter.next(x) }
            val hiss = (random.nextFloat() - 0.5f) * 0.025f
            pcm[i] = Dsp.toPcm(tanh(band * 2.6f) * 0.85f + hiss)
        }
    }

    private fun beep(hz: Double, seconds: Double) = Dsp.render(seconds) { t ->
        val edge = min(1.0, min(t, seconds - t) / 0.006) // Uçlarda çıtlama olmasın
        0.35 * edge * sin(2 * PI * hz * t)
    }

    private fun squelch(seconds: Double): ShortArray {
        val band = Biquad.bandPass(1800.0, 0.7)
        return Dsp.render(seconds) { t ->
            val noise = band.next(random.nextFloat() * 2 - 1).toDouble()
            0.9 * noise * min(1.0, t / 0.004) * exp(-t * 5) * min(1.0, (seconds - t) / 0.02)
        }
    }
}
