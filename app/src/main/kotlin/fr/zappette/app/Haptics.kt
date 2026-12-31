package fr.zappette.app

import android.content.Context
import android.media.AudioAttributes
import android.os.Build
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator

/**
 * Vibration des touches. Le retour tactile d'Android se tait quand la personne l'a coupé pour son clavier, ou quand la marque l'a réduit :
 * une télécommande que l'on ne regarde pas a besoin du sien, réglé dans l'appli.
 */
object Haptics {
    /** [force] va de 1 (légère) à 3 (forte). [kind] : « tick » pour une répétition, « long » pour un appui long, « ok » pour valider, « tab » pour un onglet, sinon une touche. */
    fun effect(kind: String, force: Int): VibrationEffect {
        val level = (force + (if (kind == "tick") -1 else if (kind == "long" || kind == "ok") 1 else 0)).coerceIn(1, 3)
        // Un onglet se reconnaît à ses deux temps, comme la bulle qui plonge puis ressort.
        if (kind == "tab") return VibrationEffect.createWaveform(longArrayOf(0, 8L + 4 * level, 60, 14L + 6 * level), intArrayOf(0, 50 + 45 * level, 0, 75 + 60 * level), -1)
        if (Build.VERSION.SDK_INT >= 29) {
            return VibrationEffect.createPredefined(when (level) { 1 -> VibrationEffect.EFFECT_TICK; 2 -> VibrationEffect.EFFECT_CLICK; else -> VibrationEffect.EFFECT_HEAVY_CLICK })
        }
        return VibrationEffect.createOneShot(when (level) { 1 -> 12L; 2 -> 22L; else -> 40L }, VibrationEffect.DEFAULT_AMPLITUDE)
    }

    /** [outside] : la touche est sur l'écran d'accueil ou l'écran verrouillé, sans l'appli ouverte. Android n'y laisse vibrer que quelques usages, et celui des alarmes est le seul que les réglages du clavier ne coupent pas. */
    @Suppress("DEPRECATION")
    fun play(context: Context, kind: String, force: Int, outside: Boolean = false) {
        val vibrator = context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator ?: return
        if (force <= 0 || !vibrator.hasVibrator()) return
        // Sans usage précisé, Android rangerait cette vibration avec celles du système, que l'on peut avoir coupées.
        if (Build.VERSION.SDK_INT >= 33) {
            vibrator.vibrate(effect(kind, force), VibrationAttributes.createForUsage(if (outside) VibrationAttributes.USAGE_ALARM else VibrationAttributes.USAGE_MEDIA))
        } else {
            vibrator.vibrate(effect(kind, force), AudioAttributes.Builder().setUsage(if (outside) AudioAttributes.USAGE_ALARM else AudioAttributes.USAGE_GAME).build())
        }
    }
}
