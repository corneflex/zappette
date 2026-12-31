package fr.zappette.tv

import android.media.audiofx.Visualizer
import kotlin.math.hypot
import kotlin.math.log10
import kotlin.math.pow

/**
 * Le son que la TV est en train de jouer, réduit à 32 bandes et 64 points d'onde pour les animations.
 * Il vient du mélange de sortie de la TV, pas de son micro. Rien n'est gardé, rien n'est envoyé.
 */
class Sound {
    private var ear: Visualizer? = null
    private var wave = ByteArray(0)
    private var fft = ByteArray(0)
    private val edges = IntArray(BANDS + 1)

    /** Vrai si la TV laisse écouter sa sortie. Demande l'accord « enregistrer du son » d'Android. */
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
            val step = v.samplingRate / 1000.0 / v.captureSize // hertz par case
            for (i in 0..BANDS) edges[i] = (LOW * (HIGH / LOW).pow(i / BANDS.toDouble()) / step).toInt().coerceIn(1, v.captureSize / 2 - 1)
            v.enabled = true
            ear = v
            true
        } catch (_: RuntimeException) { v?.release(); false }
    }

    @Synchronized
    fun off() { ear?.let { try { it.enabled = false } catch (_: IllegalStateException) {}; it.release() }; ear = null }

    /** 32 bandes puis 64 points d'onde, un caractère de 1 à 255 par valeur. Vide si rien n'est entendu. */
    @Synchronized
    fun read(): String {
        val v = ear ?: return ""
        try { if (v.getFft(fft) != Visualizer.SUCCESS || v.getWaveForm(wave) != Visualizer.SUCCESS) return "" } catch (_: IllegalStateException) { return "" }
        val out = CharArray(BANDS + POINTS)
        for (i in 0 until BANDS) {
            var top = 0.0
            for (k in edges[i]..maxOf(edges[i], edges[i + 1] - 1)) top = maxOf(top, hypot(fft[2 * k].toDouble(), fft[2 * k + 1].toDouble()))
            // Les aigus portent moins d'énergie : sans ce coup de pouce, la droite de l'écran resterait vide.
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
