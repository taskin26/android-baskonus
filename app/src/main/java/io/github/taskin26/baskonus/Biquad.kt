package io.github.taskin26.baskonus

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin

/** 16 kHz ses için ikinci dereceden filtre (RBJ Audio EQ Cookbook formülleri). */
class Biquad private constructor(b0: Double, b1: Double, b2: Double, a0: Double, a1: Double, a2: Double) {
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
        private fun angle(hz: Double) = 2 * PI * hz / Dsp.SAMPLE_RATE

        fun highPass(hz: Double): Biquad {
            val c = cos(angle(hz))
            val alpha = sin(angle(hz)) / (2 * 0.707)
            return Biquad((1 + c) / 2, -(1 + c), (1 + c) / 2, 1 + alpha, -2 * c, 1 - alpha)
        }

        fun lowPass(hz: Double): Biquad {
            val c = cos(angle(hz))
            val alpha = sin(angle(hz)) / (2 * 0.707)
            return Biquad((1 - c) / 2, 1 - c, (1 - c) / 2, 1 + alpha, -2 * c, 1 - alpha)
        }

        fun bandPass(hz: Double, q: Double): Biquad {
            val c = cos(angle(hz))
            val alpha = sin(angle(hz)) / (2 * q)
            return Biquad(alpha, 0.0, -alpha, 1 + alpha, -2 * c, 1 - alpha)
        }

        fun peak(hz: Double, gainDb: Double): Biquad {
            val c = cos(angle(hz))
            val alpha = sin(angle(hz)) / (2 * 0.8)
            val a = 10.0.pow(gainDb / 40)
            return Biquad(1 + alpha * a, -2 * c, 1 - alpha * a, 1 + alpha / a, -2 * c, 1 - alpha / a)
        }
    }
}

object Dsp {
    const val SAMPLE_RATE = 16000

    /** -1..1 aralığındaki örneği 16 bite çevirir, taşanı kırpar. */
    fun toPcm(x: Float): Short = (x.coerceIn(-1f, 1f) * 32767f).toInt().toShort()

    /** [seconds] uzunluğunda ses üretir; [sample] saniye cinsinden zamanı alır, -1..1 döner. */
    fun render(seconds: Double, sample: (Double) -> Double): ShortArray =
        ShortArray((seconds * SAMPLE_RATE).toInt()) { toPcm(sample(it.toDouble() / SAMPLE_RATE).toFloat()) }
}
