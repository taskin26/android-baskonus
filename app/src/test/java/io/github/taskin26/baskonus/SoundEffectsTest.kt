package io.github.taskin26.baskonus

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.math.sqrt

class SoundEffectsTest {
    private fun rms(pcm: ShortArray) = sqrt(pcm.sumOf { it.toDouble() * it } / pcm.size)

    private fun tone(hz: Double) = Dsp.render(1.0) { 0.4 * sin(2 * PI * hz * it) }

    /** Sıfır geçişlerinden frekans. */
    private fun frequency(pcm: ShortArray): Double {
        val part = pcm.copyOfRange(4000, pcm.size)
        val crossings = (1 until part.size).count { part[it - 1] < 0 && part[it] >= 0 }
        return crossings * 16000.0 / part.size
    }

    private fun change(voice: Voice, pcm: ShortArray): ShortArray {
        val changer = VoiceChanger(voice)
        return pcm.toList().chunked(Adpcm.SAMPLES).flatMap { chunk ->
            chunk.toShortArray().also(changer::process).toList()
        }.toShortArray()
    }

    @Test
    fun sesPerdesiDegisir() {
        assertEquals(660.0, frequency(change(Voice.CHIPMUNK, tone(400.0))), 60.0)
        assertEquals(272.0, frequency(change(Voice.GIANT, tone(400.0))), 40.0)
    }

    @Test
    fun butunSeslerDuyulurVeTasmaz() {
        for (voice in Voice.entries) assertTrue("$voice", rms(change(voice, tone(300.0))) in 2500.0..16000.0)
        for (sound in Sound.entries) {
            val pcm = sound.render()
            assertTrue("$sound süre", pcm.size in 16000 / 4..16000 * 3)
            assertTrue("$sound düzey ${rms(pcm)}", rms(pcm) in 900.0..22000.0)
            assertTrue("$sound taşma", pcm.count { abs(it.toInt()) >= 32700 } < pcm.size / 50)
        }
    }

    @Test
    fun telsizEfektiKonusmayiKorur() {
        for (mode in listOf(RadioMode.SIMPLE, RadioMode.POLICE)) {
            val pcm = tone(1000.0)
            RadioEffect(mode).process(pcm)
            assertEquals("$mode", 1000.0, frequency(pcm), 100.0)
            assertTrue("$mode", rms(pcm) > 6000)
            for (edge in listOf(RadioEffect(mode).opening(), RadioEffect(mode).closing())) {
                assertTrue("$mode", rms(edge) > 1000)
                assertTrue("$mode çok uzun", edge.size < 16000 / 2)
            }
        }
        val untouched = tone(1000.0)
        RadioEffect(RadioMode.OFF).process(untouched)
        assertTrue(untouched.contentEquals(tone(1000.0)))
        assertEquals(0, RadioEffect(RadioMode.OFF).closing().size)
    }
}
