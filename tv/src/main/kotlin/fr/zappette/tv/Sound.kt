package fr.zappette.tv

import android.media.audiofx.Visualizer
import kotlin.math.hypot
import kotlin.math.log10
import kotlin.math.pow

/**
 * The sound the TV is playing, reduced to 32 bands and 64 wave points for the animations.
 * It comes from the TV's output mix, not from its microphone. Nothing is kept, nothing is sent.
 */
class Sound {
    private var ear: Visualizer? = null
    private var wave = ByteArray(0)
    private var fft = ByteArray(0)
    private val edges = IntArray(BANDS + 1)

    /** True if the TV lets its output be listened to. Requires Android's "record audio" consent. */
    @Synchronized
    fun on(): Boolean {
        if (ear != null) return true
        var v: Visualizer? = null
        return try {
            v = Visualizer(0)
            v.enabled = false
            val sizes = Visualizer.getCaptureSizeRange()
            v.captureSize = 1024.coerceIn(sizes[0], sizes[1])
            v.scalingMode = Visualizer.SCALING_MODE_NORMALIZED
            wave = ByteArray(v.captureSize); fft = ByteArray(v.captureSize)
            val step = v.samplingRate / 1000.0 / v.captureSize // hertz per cell
            for (i in 0..BANDS) edges[i] = (LOW * (HIGH / LOW).pow(i / BANDS.toDouble()) / step).toInt().coerceIn(1, v.captureSize / 2 - 1)
            v.enabled = true
            ear = v
            true
        } catch (_: RuntimeException) { v?.release(); false }
    }

    @Synchronized
    fun off() { ear?.let { try { it.enabled = false } catch (_: IllegalStateException) {}; it.release() }; ear = null }

    /** 32 bands then 64 wave points, one character from 1 to 255 per value. Empty if nothing is heard. */
    @Synchronized
    fun read(): String {
        val v = ear ?: return ""
        try { if (v.getFft(fft) != Visualizer.SUCCESS || v.getWaveForm(wave) != Visualizer.SUCCESS) return "" } catch (_: IllegalStateException) { return "" }
        val out = CharArray(BANDS + POINTS)
        for (i in 0 until BANDS) {
            var top = 0.0
            for (k in edges[i]..maxOf(edges[i], edges[i + 1] - 1)) top = maxOf(top, hypot(fft[2 * k].toDouble(), fft[2 * k + 1].toDouble()))
            // Treble carries less energy: without this boost, the right of the screen would stay empty.
            val level = log10(1 + top * (1 + 2.6 * i / BANDS)) / FULL
            out[i] = (1 + level.coerceIn(0.0, 1.0) * 254).toInt().toChar()
        }
        for (i in 0 until POINTS) out[BANDS + i] = (wave[i * wave.size / POINTS / 2].toInt() and 255).coerceAtLeast(1).toChar()
        return String(out)
    }

    private companion object {
        const val BANDS = 32
        const val POINTS = 64
        const val LOW = 40.0
        const val HIGH = 14_000.0
        const val FULL = 2.25
    }
}
