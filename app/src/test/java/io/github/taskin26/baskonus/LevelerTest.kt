package io.github.taskin26.baskonus

import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.math.sqrt

class LevelerTest {
    private fun tone(amplitude: Int) =
        ShortArray(Adpcm.SAMPLES) { (amplitude * sin(2 * PI * 400 * it / 16000)).toInt().toShort() }

    private fun rms(pcm: ShortArray) = sqrt(pcm.sumOf { it.toDouble() * it } / pcm.size)

    private fun run(leveler: Leveler, amplitude: Int, boost: Float = 1f, frames: Int = 10): ShortArray {
        var last = ShortArray(0)
        repeat(frames) { last = tone(amplitude).also { leveler.process(it, boost) } }
        return last
    }

    @Test
    fun kisikSesYukselir() {
        assertTrue(rms(run(Leveler(), 700)) > 7000) // Girdi ~500 RMS
    }

    @Test
    fun guclendirmeDahaDaYukseltir() {
        assertTrue(rms(run(Leveler(), 700, 2.8f)) > 1.8 * rms(run(Leveler(), 700)))
    }

    @Test
    fun yuksekSesTasmaz() {
        val out = run(Leveler(), 32000, 2.8f)
        for (i in 1 until out.size) assertTrue("Taşma: $i", abs(out[i] - out[i - 1]) < 30000)
    }

    @Test
    fun duraklamadaGurultuSismez() {
        val leveler = Leveler()
        run(leveler, 3000)
        val pause = run(leveler, 100, frames = 50) // 1 saniyelik hafif gürültü
        assertTrue("Gürültü: ${rms(pause)}", rms(pause) < 500)
    }
}
