package io.github.taskin26.baskonus

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.tanh
import kotlin.random.Random

/** Tek dokunuşla gönderilen sesler. Hepsi hesapla üretilir, ses dosyası içermez. */
enum class Sound(val label: String) {
    APPLAUSE("👏 Alkış"),
    HORN("📯 Korna"),
    DRUM("🥁 Ba dum tss"),
    LAUGH("😂 Kahkaha"),
    ROOSTER("🐓 Horoz"),
    SIREN("🚨 Siren"),
    SAD("🎺 Hüsran"),
    KISS("😘 Öpücük");

    fun render(): ShortArray = when (this) {
        APPLAUSE -> applause()
        HORN -> Dsp.render(1.1) { t ->
            val gate = if (t < 0.25 || t > 0.4) 1.0 else 0.0
            0.6 * gate * edges(t, 1.1) * tanh(1.5 * (saw(415.0, t) + saw(523.0, t)))
        }
        DRUM -> drum()
        LAUGH -> laugh()
        ROOSTER -> rooster()
        SIREN -> sweep(2.4, { t -> 900 + 420 * sin(2 * PI * 0.9 * t - PI / 2) }) { phase, t ->
            0.55 * edges(t, 2.4) * tanh(2 * sin(phase))
        }
        SAD -> sad()
        KISS -> sweep(0.35, { t -> 700 + 5200 * t }) { phase, t ->
            0.8 * sin(phase) * min(1.0, t / 0.2) * (if (t < 0.28) 1.0 else exp(-(t - 0.28) * 120))
        }
    }
}

/** Dürtülünce çalan telsiz çağrısı: iki kez üç yükselen ton. */
fun callTone(): ShortArray = Dsp.render(1.5) { t ->
    val x = t % 0.75
    val note = (x / 0.15).toInt()
    if (note > 2) 0.0
    else 0.75 * edges(x - note * 0.15, 0.15) * tanh(1.8 * sin(2 * PI * doubleArrayOf(880.0, 1175.0, 1568.0)[note] * t))
}

private fun edges(t: Double, length: Double) = max(0.0, min(1.0, min(t, length - t) / 0.02))

private fun saw(hz: Double, t: Double) = 2 * ((hz * t) % 1.0) - 1

/** Frekansı zamanla değişen ses; [shape] biriken fazı ve zamanı alır. */
private fun sweep(seconds: Double, hz: (Double) -> Double, shape: (Double, Double) -> Double): ShortArray {
    var phase = 0.0
    return Dsp.render(seconds) { t ->
        phase += 2 * PI * hz(t) / Dsp.SAMPLE_RATE
        shape(phase, t)
    }
}

private fun applause(): ShortArray {
    val random = Random(7)
    val claps = DoubleArray(130) { random.nextDouble() * 2.2 }
    val band = Biquad.bandPass(1500.0, 0.8)
    return Dsp.render(2.4) { t ->
        val energy = claps.sumOf { start -> if (t >= start && t < start + 0.06) exp(-(t - start) * 110) else 0.0 }
        band.next(((random.nextDouble() * 2 - 1) * energy).toFloat()) * 1.1 * edges(t, 2.4)
    }
}

private fun drum(): ShortArray {
    val random = Random(3)
    val cymbal = Biquad.highPass(4500.0)
    fun tom(t: Double, start: Double, hz: Double): Double {
        val x = t - start
        return if (x < 0) 0.0 else sin(2 * PI * (hz * x + 12 * (1 - exp(-x * 25)) / 2)) * exp(-x * 14)
    }
    return Dsp.render(1.6) { t ->
        val x = t - 0.62
        val hiss = cymbal.next((random.nextDouble() * 2 - 1).toFloat()) * if (x < 0) 0.0 else exp(-x * 5)
        0.8 * tom(t, 0.0, 240.0) + 0.8 * tom(t, 0.2, 170.0) + 1.1 * hiss
    }
}

/** Sesli harf benzeri tını: dişli dalga, "a" harfinin iki rezonansından geçer. */
private fun vowel(seconds: Double, hz: (Double) -> Double, level: (Double) -> Double): ShortArray {
    val random = Random(5)
    val first = Biquad.bandPass(850.0, 4.0)
    val second = Biquad.bandPass(1350.0, 5.0)
    var phase = 0.0
    return Dsp.render(seconds) { t ->
        phase = (phase + hz(t) / Dsp.SAMPLE_RATE) % 1.0
        val source = ((2 * phase - 1) + 0.25 * (random.nextDouble() * 2 - 1)).toFloat()
        tanh(3.0 * (first.next(source) + 0.7 * second.next(source))) * level(t)
    }
}

private fun laugh(): ShortArray {
    val step = 0.19
    return vowel(step * 8, { t -> 330 - 14 * (t / step).toInt() + 60 * (1 - (t % step) / step) }) { t ->
        val x = (t % step) / step
        if (x < 0.65) 0.85 * sin(PI * x / 0.65) * (1 - t / 2.4) else 0.0
    }
}

private fun rooster(): ShortArray {
    // Ü-ü-rü-üüü: kısa, kısa, kısa, uzun
    val notes = listOf(
        Triple(0.0, 0.16, 620.0), Triple(0.2, 0.34, 760.0), Triple(0.38, 0.6, 900.0), Triple(0.64, 1.6, 820.0)
    )
    fun note(t: Double) = notes.find { t >= it.first && t < it.second }
    return vowel(1.65, { t ->
        val n = note(t)
        if (n == null) 600.0 else n.third * (1 - 0.3 * ((t - n.first) / (n.second - n.first)).let { it * it })
    }) { t ->
        val n = note(t)
        if (n == null) 0.0 else 0.85 * edges(t - n.first, n.second - n.first)
    }
}

private fun sad(): ShortArray {
    val notes = doubleArrayOf(311.0, 294.0, 277.0, 262.0)
    val length = 0.34
    val total = length * 3 + 1.0
    return sweep(total, { t ->
        val n = min(3, (t / length).toInt())
        val x = t - n * length
        notes[n] * (1 + (if (n == 3) 0.03 * sin(2 * PI * 6 * x) - 0.06 * x else 0.0))
    }) { phase, t ->
        val n = min(3, (t / length).toInt())
        val x = t - n * length
        val brass = sin(phase) + 0.6 * sin(2 * phase) + 0.4 * sin(3 * phase) + 0.2 * sin(4 * phase)
        val wah = 0.6 + 0.4 * abs(sin(PI * x / length))
        0.5 * brass * wah * edges(x, if (n == 3) 1.0 else length)
    }
}
