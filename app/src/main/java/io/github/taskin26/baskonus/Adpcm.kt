package io.github.taskin26.baskonus

/**
 * IMA ADPCM: 16 bit sesi 4'te 1'ine indirir (saatte ~115 MB yerine ~30 MB).
 * Her çerçeve kendi başlığını taşır, bu yüzden kayıp bir çerçeve sonrakileri bozmaz.
 * Çerçeve: tahmin (int16 LE), indeks (1 bayt), boş (1 bayt), 320 örnek x 4 bit.
 */
object Adpcm {
    const val SAMPLES = 320 // 20 ms @ 16 kHz
    const val FRAME_BYTES = 4 + SAMPLES / 2

    private val INDEX_STEP = intArrayOf(-1, -1, -1, -1, 2, 4, 6, 8)
    private val STEPS = intArrayOf(
        7, 8, 9, 10, 11, 12, 13, 14, 16, 17, 19, 21, 23, 25, 28, 31, 34, 37, 41, 45, 50, 55, 60, 66,
        73, 80, 88, 97, 107, 118, 130, 143, 157, 173, 190, 209, 230, 253, 279, 307, 337, 371, 408,
        449, 494, 544, 598, 658, 724, 796, 876, 963, 1060, 1166, 1282, 1411, 1552, 1707, 1878, 2066,
        2272, 2499, 2749, 3024, 3327, 3660, 4026, 4428, 4871, 5358, 5894, 6484, 7132, 7845, 8630,
        9493, 10442, 11487, 12635, 13899, 15289, 16818, 18500, 20350, 22385, 24623, 27086, 29794, 32767
    )

    private class State(var predicted: Int = 0, var index: Int = 0) {
        fun apply(code: Int): Int {
            val step = STEPS[index]
            var diff = step shr 3
            if (code and 4 != 0) diff += step
            if (code and 2 != 0) diff += step shr 1
            if (code and 1 != 0) diff += step shr 2
            predicted = (if (code and 8 != 0) predicted - diff else predicted + diff)
                .coerceIn(-32768, 32767)
            index = (index + INDEX_STEP[code and 7]).coerceIn(0, STEPS.lastIndex)
            return predicted
        }
    }

    class Encoder {
        private val state = State()

        fun encode(pcm: ShortArray): ByteArray {
            val out = ByteArray(FRAME_BYTES)
            out[0] = state.predicted.toByte()
            out[1] = (state.predicted shr 8).toByte()
            out[2] = state.index.toByte()
            for (i in 0 until SAMPLES) {
                var diff = pcm[i] - state.predicted
                var code = 0
                if (diff < 0) {
                    code = 8
                    diff = -diff
                }
                var step = STEPS[state.index]
                for (bit in intArrayOf(4, 2, 1)) {
                    if (diff >= step) {
                        code = code or bit
                        diff -= step
                    }
                    step = step shr 1
                }
                state.apply(code)
                val at = 4 + i / 2
                out[at] = (out[at].toInt() or (if (i % 2 == 0) code else code shl 4)).toByte()
            }
            return out
        }
    }

    /** [offset] konumundaki çerçeveyi çözer. */
    fun decode(data: ByteArray, offset: Int = 0): ShortArray {
        val state = State(
            predicted = (data[offset].toInt() and 0xff) or (data[offset + 1].toInt() shl 8),
            index = data[offset + 2].toInt().coerceIn(0, STEPS.lastIndex)
        )
        return ShortArray(SAMPLES) { i ->
            val byte = data[offset + 4 + i / 2].toInt()
            state.apply((if (i % 2 == 0) byte else byte shr 4) and 0xf).toShort()
        }
    }
}
