package io.github.taskin26.baskonus

import kotlin.math.PI
import kotlin.math.floor
import kotlin.math.sin

enum class Voice(val label: String) {
    NORMAL("🎙️ Normal"),
    ROBOT("🤖 Robot"),
    CHIPMUNK("🐿️ Sincap"),
    GIANT("🗿 Dev"),
    ALIEN("👽 Uzaylı")
}

/** Konuşanın sesini gönderilmeden önce değiştirir. Her konuşma için yenisi kullanılır. */
class VoiceChanger(private val voice: Voice) {
    private val shifter = when (voice) {
        Voice.CHIPMUNK -> PitchShifter(1.65f)
        Voice.GIANT -> PitchShifter(0.68f)
        Voice.ALIEN -> PitchShifter(1.25f)
        else -> null
    }
    private val echo = FloatArray(Dsp.SAMPLE_RATE / 110) // Robotun metalik tınısı
    private var position = 0L

    /** Diziyi yerinde değiştirir. */
    fun process(pcm: ShortArray) {
        if (voice == Voice.NORMAL) return
        for (i in pcm.indices) {
            val x = pcm[i] / 32768f
            val t = position.toDouble() / Dsp.SAMPLE_RATE
            val y = when (voice) {
                Voice.ROBOT -> {
                    val slot = (position % echo.size).toInt()
                    val metallic = x * wave(55.0, t) * 1.3f + echo[slot] * 0.6f
                    echo[slot] = metallic
                    metallic
                }
                Voice.ALIEN -> shifter!!.next(x) * (0.45f + 0.75f * wave(140 + 25 * sin(2 * PI * 4 * t), t))
                else -> shifter!!.next(x) * 1.1f
            }
            pcm[i] = Dsp.toPcm(y)
            position++
        }
    }

    private fun wave(hz: Double, t: Double) = sin(2 * PI * hz * t).toFloat()

    /** İki okuma ucu arasında yumuşak geçişle ses perdesini değiştirir, süreyi değiştirmez. */
    private class PitchShifter(private val ratio: Float) {
        private companion object {
            const val SIZE = 2048
            const val WINDOW = 720f // 45 ms
        }

        private val buffer = FloatArray(SIZE)
        private var write = 0
        private var phase = 0f

        fun next(x: Float): Float {
            buffer[write] = x
            phase += (1 - ratio) / WINDOW
            phase -= floor(phase)
            val half = (phase + 0.5f) % 1f
            val out = read(phase * WINDOW) * weight(phase) + read(half * WINDOW) * weight(half)
            write = (write + 1) % SIZE
            return out
        }

        private fun weight(p: Float): Float = sin(PI * p).toFloat().let { it * it }

        private fun read(delay: Float): Float {
            val at = write - delay + SIZE
            val base = floor(at).toInt()
            val part = at - base
            return buffer[base % SIZE] * (1 - part) + buffer[(base + 1) % SIZE] * part
        }
    }
}
