package fr.zappette.tv

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import org.json.JSONObject
import java.io.IOException

/** Une radio à la fois, jouée par la TV elle-même. À utiliser depuis le fil principal. */
class RadioPlayer(private val context: Context, private val tell: (JSONObject) -> Unit) {
    private val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val sound = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build()
    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN).setAudioAttributes(sound)
        .setOnAudioFocusChangeListener { change ->
            when (change) {
                AudioManager.AUDIOFOCUS_LOSS, AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> if (player != null) { stop(); tell(JSONObject().put("playing", false)) }
                AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> player?.setVolume(.2f, .2f)
                AudioManager.AUDIOFOCUS_GAIN -> player?.setVolume(1f, 1f)
            }
        }.build()
    private var player: MediaPlayer? = null

    fun play(url: String) {
        stop()
        val p = MediaPlayer()
        player = p
        p.setAudioAttributes(sound)
        p.setOnPreparedListener {
            if (player === p) {
                audio.requestAudioFocus(focus)
                p.start()
                tell(JSONObject().put("playing", true).put("title", ""))
            }
        }
        p.setOnErrorListener { _, _, _ -> if (player === p) fail(); true }
        p.setOnCompletionListener { if (player === p) fail() }
        try { p.setDataSource(url); p.prepareAsync() } catch (_: IOException) { fail() } catch (_: RuntimeException) { fail() }
    }

    private fun fail() { stop(); tell(JSONObject().put("error", "Cette radio ne répond pas.")) }

    fun stop() {
        player?.release()
        player = null
        audio.abandonAudioFocusRequest(focus)
    }
}
