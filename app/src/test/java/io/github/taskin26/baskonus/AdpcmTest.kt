package io.github.taskin26.baskonus

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

class AdpcmTest {
    @Test
    fun sesGidipGelinceBozulmaz() {
        val encoder = Adpcm.Encoder()
        var signal = 0.0
        var noise = 0.0
        for (frame in 0 until 50) {
            val pcm = ShortArray(Adpcm.SAMPLES) {
                (9000 * sin(2 * PI * 440 * (frame * Adpcm.SAMPLES + it) / 16000)).toInt().toShort()
            }
            val encoded = encoder.encode(pcm)
            assertEquals(Adpcm.FRAME_BYTES, encoded.size)
            val decoded = Adpcm.decode(encoded)
            if (frame > 0) for (i in pcm.indices) {
                signal += pcm[i].toDouble() * pcm[i]
                noise += (pcm[i] - decoded[i]).toDouble().let { it * it }
            }
        }
        assertTrue("Gürültü çok yüksek: ${signal / noise}", signal / noise > 300) // > ~25 dB
    }

    @Test
    fun bozukVeriCokertmez() {
        Adpcm.decode(ByteArray(Adpcm.FRAME_BYTES) { -1 })
    }
}
