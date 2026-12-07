package app.unchain.engine.ffmpeg

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.pow
import kotlin.math.sign

/** The BlurHash encoder (algorithm by Wolt, MIT), used for NIP-92/94 previews. */
object Blurhash {
    private const val ALPHABET = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz#\$%*+,-.:;=?@[]^_{|}~"

    /** [pixels] are ARGB, row by row. */
    fun encode(pixels: IntArray, width: Int, height: Int, componentsX: Int = 4, componentsY: Int = 3): String {
        require(componentsX in 1..9 && componentsY in 1..9 && pixels.size >= width * height && width > 0 && height > 0)
        val factors = Array(componentsX * componentsY) { DoubleArray(3) }
        for (j in 0 until componentsY) {
            for (i in 0 until componentsX) {
                val normalisation = if (i == 0 && j == 0) 1.0 else 2.0
                val factor = factors[j * componentsX + i]
                for (y in 0 until height) {
                    val rowBasis = cos(PI * j * y / height)
                    for (x in 0 until width) {
                        val basis = cos(PI * i * x / width) * rowBasis
                        val pixel = pixels[y * width + x]
                        factor[0] += basis * toLinear((pixel shr 16) and 0xff)
                        factor[1] += basis * toLinear((pixel shr 8) and 0xff)
                        factor[2] += basis * toLinear(pixel and 0xff)
                    }
                }
                val scale = normalisation / (width * height)
                for (c in 0..2) factor[c] *= scale
            }
        }
        val dc = factors[0]
        val ac = factors.drop(1)
        val result = StringBuilder()
        result.base83((componentsX - 1) + (componentsY - 1) * 9, 1)
        val maximum = if (ac.isNotEmpty()) {
            val actual = ac.maxOf { f -> maxOf(abs(f[0]), abs(f[1]), abs(f[2])) }
            val quantised = floor(actual * 166 - 0.5).toInt().coerceIn(0, 82)
            result.base83(quantised, 1)
            (quantised + 1) / 166.0
        } else {
            result.base83(0, 1)
            1.0
        }
        result.base83((toSrgb(dc[0]) shl 16) + (toSrgb(dc[1]) shl 8) + toSrgb(dc[2]), 4)
        for (factor in ac) {
            fun quantise(value: Double) = floor(signedRoot(value / maximum) * 9 + 9.5).toInt().coerceIn(0, 18)
            result.base83(quantise(factor[0]) * 19 * 19 + quantise(factor[1]) * 19 + quantise(factor[2]), 2)
        }
        return result.toString()
    }

    private fun signedRoot(value: Double) = sign(value) * abs(value).pow(0.5)

    private fun toLinear(value: Int): Double {
        val v = value / 255.0
        return if (v <= 0.04045) v / 12.92 else ((v + 0.055) / 1.055).pow(2.4)
    }

    private fun toSrgb(value: Double): Int {
        val v = value.coerceIn(0.0, 1.0)
        return if (v <= 0.0031308) (v * 12.92 * 255 + 0.5).toInt() else ((1.055 * v.pow(1 / 2.4) - 0.055) * 255 + 0.5).toInt()
    }

    private fun StringBuilder.base83(value: Int, length: Int) {
        var divisor = 1
        repeat(length - 1) { divisor *= 83 }
        repeat(length) {
            append(ALPHABET[(value / divisor) % 83])
            divisor /= 83
        }
    }
}
