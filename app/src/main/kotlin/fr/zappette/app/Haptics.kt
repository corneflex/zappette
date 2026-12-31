package fr.zappette.app

import android.content.Context
import android.media.AudioAttributes
import android.os.Build
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator

/**
 * Key vibration. Android's touch feedback goes silent when the person turned it off for the keyboard, or when the brand reduced it:
 * a remote you do not look at needs its own, set in the app.
 */
object Haptics {
    /** [force] goes from 1 (light) to 3 (strong). [kind]: "tick" for a repeat, "long" for a long press, "ok" to confirm, "tab" for a tab, otherwise a key. */
    fun effect(kind: String, force: Int): VibrationEffect {
        val level = (force + (if (kind == "tick") -1 else if (kind == "long" || kind == "ok") 1 else 0)).coerceIn(1, 3)
        // A tab is recognised by its two beats, like the bubble that dives then rises.
        if (kind == "tab") return VibrationEffect.createWaveform(longArrayOf(0, 8L + 4 * level, 60, 14L + 6 * level), intArrayOf(0, 50 + 45 * level, 0, 75 + 60 * level), -1)
        if (Build.VERSION.SDK_INT >= 29) {
            return VibrationEffect.createPredefined(when (level) { 1 -> VibrationEffect.EFFECT_TICK; 2 -> VibrationEffect.EFFECT_CLICK; else -> VibrationEffect.EFFECT_HEAVY_CLICK })
        }
        return VibrationEffect.createOneShot(when (level) { 1 -> 12L; 2 -> 22L; else -> 40L }, VibrationEffect.DEFAULT_AMPLITUDE)
    }

    /** [outside]: the key is on the home or lock screen, without the app open. Android only lets a few usages vibrate there, and the alarm one is the only one the keyboard settings do not turn off. */
    @Suppress("DEPRECATION")
    fun play(context: Context, kind: String, force: Int, outside: Boolean = false) {
        val vibrator = context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator ?: return
        if (force <= 0 || !vibrator.hasVibrator()) return
        // Without a stated usage, Android would file this vibration with the system's, which may have been turned off.
        if (Build.VERSION.SDK_INT >= 33) {
            vibrator.vibrate(effect(kind, force), VibrationAttributes.createForUsage(if (outside) VibrationAttributes.USAGE_ALARM else VibrationAttributes.USAGE_MEDIA))
        } else {
            vibrator.vibrate(effect(kind, force), AudioAttributes.Builder().setUsage(if (outside) AudioAttributes.USAGE_ALARM else AudioAttributes.USAGE_GAME).build())
        }
    }
}
