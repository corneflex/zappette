package fr.zappette.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.BitmapFactory
import android.graphics.drawable.Icon
import android.media.MediaMetadata
import android.media.VolumeProvider
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import fr.zappette.core.AppController
import fr.zappette.core.TvKey
import kotlin.concurrent.thread

/**
 * Commandes de la TV sur l'écran verrouillé, sous la forme du lecteur que le téléphone sait déjà afficher.
 * Les boutons de volume du téléphone règlent alors la TV. Le service ne vit que tant que la TV est allumée.
 */
class RemoteService : Service() {
    private lateinit var session: MediaSession
    private var volume: VolumeProvider? = null
    private var shown: AppController.OnAir? = null
    private var paused = false
    private val main = Handler(Looper.getMainLooper())
    private val nextShow = Runnable { refresh() }
    /** Ce que joue Zappette sur la TV : les touches lui parlent alors directement, au lieu de changer de chaîne. */
    private val track get() = shown?.track
    private var seenAt = 0L
    /** Le téléphone se rallume : l'écran verrouillé doit être juste tout de suite. */
    private val awake = object : BroadcastReceiver() { override fun onReceive(context: Context, intent: Intent) = refresh() }
    private val controller get() = (application as ZappetteApp).controller

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        session = MediaSession(this, "Zappette")
        session.setCallback(object : MediaSession.Callback() {
            override fun onPlay() = playPause(false)
            override fun onPause() = playPause(true)
            override fun onSkipToNext() = if (track != null) zap("next") else send("step", "1")
            override fun onSkipToPrevious() = if (track != null) zap("previous") else send("step", "-1")
            override fun onSeekTo(at: Long) { if (track != null) zap("seek:$at") }
            override fun onCustomAction(action: String, extras: Bundle?) = send("key", action)
        }, main)
        session.setSessionActivity(open())
        session.isActive = true
        running = this
        registerReceiver(awake, IntentFilter(Intent.ACTION_SCREEN_ON))
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        showState()
        try {
            startForeground(ID, notification())
        } catch (_: IllegalStateException) {
            stopSelf() // Android refuse parfois un démarrage en arrière-plan : on réessaiera à l'ouverture de l'appli
            return START_NOT_STICKY
        }
        refresh()
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        if (running === this) running = null
        main.removeCallbacks(nextShow)
        unregisterReceiver(awake)
        session.release()
        super.onDestroy()
    }

    private fun send(action: String, value: String) = Shortcuts.run(this, action, value)

    /** Demande à Zappette, puis relit ce qu'elle joue : le titre suivant met un instant à arriver. */
    private fun zap(key: String) {
        Shortcuts.run(this, "zap", key) { main.postDelayed({ if (running === this) refresh() }, 900) }
        main.removeCallbacks(nextShow); main.postDelayed(nextShow, 3_000)
    }

    /** Une chaîne ne dit pas si elle est en pause : on retient ce qui a été demandé ici. Zappette, elle, le dit. */
    private fun playPause(pause: Boolean) {
        paused = pause
        if (track != null) { zap(if (pause) "pause" else "play"); showState(); post(); return }
        send("key", TvKey.PLAY_PAUSE.name)
        showState()
        post()
    }

    /** Relit l'émission et le volume. Le guide et la photo peuvent demander le réseau. */
    fun refresh() {
        thread {
            val air = try { controller.onAir() } catch (e: Exception) { CrashReport.save(this, e); return@thread }
            main.post { if (running === this) show(air) }
        }
    }

    private fun show(air: AppController.OnAir) {
        if (shown?.let { it.title != air.title || it.start != air.start } != false) paused = false
        shown = air; seenAt = SystemClock.elapsedRealtime()
        val track = air.track
        track?.let { paused = !it.playing }
        val picture = (air.photo ?: air.logo)?.let { BitmapFactory.decodeByteArray(it, 0, it.size) }
        val metadata = MediaMetadata.Builder()
            .putString(MediaMetadata.METADATA_KEY_TITLE, air.title)
            .putString(MediaMetadata.METADATA_KEY_ARTIST, air.detail)
        if (track != null) { if (track.length > 0) metadata.putLong(MediaMetadata.METADATA_KEY_DURATION, track.length) }
        else if (air.end > air.start) metadata.putLong(MediaMetadata.METADATA_KEY_DURATION, air.end - air.start)
        if (picture != null) metadata.putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, picture)
        session.setMetadata(metadata.build())
        showVolume()
        showState()
        post()
        main.removeCallbacks(nextShow)
        // Écran éteint, personne ne regarde : la batterie passe d'abord, et [awake] rattrape le retard.
        if (controller.zappetteShown) main.postDelayed(nextShow, if ((getSystemService(Context.POWER_SERVICE) as PowerManager).isInteractive) 5_000 else 60_000)
        else if (air.end > System.currentTimeMillis()) main.postDelayed(nextShow, air.end - System.currentTimeMillis() + 5_000)
    }

    fun showVolume() {
        val (level, max) = controller.volume
        volume?.let { if (max > 0 && it.maxVolume == max || max <= 0 && it.volumeControl == VolumeProvider.VOLUME_CONTROL_RELATIVE) { it.currentVolume = level; return } }
        val absolute = max > 0
        val provider = object : VolumeProvider(if (absolute) VOLUME_CONTROL_ABSOLUTE else VOLUME_CONTROL_RELATIVE, if (absolute) max else 100, level) {
            override fun onAdjustVolume(direction: Int) {
                if (direction != 0) send("key", (if (direction > 0) TvKey.VOLUME_UP else TvKey.VOLUME_DOWN).name)
            }

            override fun onSetVolumeTo(wanted: Int) = send("volume", (wanted * 100 / maxVolume).toString())
        }
        volume = provider
        session.setPlaybackToRemote(provider)
    }

    private fun showState() {
        val air = shown
        val known = air != null && air.end > air.start
        val t = air?.track
        var actions = PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE
        if (t == null || t.skips) actions = actions or PlaybackState.ACTION_SKIP_TO_NEXT or PlaybackState.ACTION_SKIP_TO_PREVIOUS
        if (t != null && t.length > 0) actions = actions or PlaybackState.ACTION_SEEK_TO
        val state = PlaybackState.Builder()
            .setActions(actions)
            .setState(
                if (paused) PlaybackState.STATE_PAUSED else PlaybackState.STATE_PLAYING,
                if (t != null) t.at + (if (t.playing) SystemClock.elapsedRealtime() - seenAt else 0) else if (known) System.currentTimeMillis() - air!!.start else PlaybackState.PLAYBACK_POSITION_UNKNOWN, if (paused) 0f else 1f, SystemClock.elapsedRealtime(),
            )
            .addCustomAction(TvKey.VOLUME_DOWN.name, "Volume moins", R.drawable.ic_minus)
            .addCustomAction(TvKey.VOLUME_UP.name, "Volume plus", R.drawable.ic_plus)
        session.setPlaybackState(state.build())
    }

    private fun post() = (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).notify(ID, notification())

    private fun open() = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)

    private fun notification(): Notification {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "Commandes de la TV", NotificationManager.IMPORTANCE_LOW).apply { setShowBadge(false) })
        // Android 13 tire ses boutons de la session ; les versions d'avant, de cette liste.
        fun action(icon: Int, label: String, kind: String, value: String) =
            Notification.Action.Builder(Icon.createWithResource(this, icon), label, Shortcuts.button(this, kind, value)).build()
        val t = track
        val before = if (t == null) action(R.drawable.ic_previous, "Chaîne d'avant", "step", "-1") else action(R.drawable.ic_previous, "Titre précédent", "zap", "previous")
        val after = if (t == null) action(R.drawable.ic_next, "Chaîne d'après", "step", "1") else action(R.drawable.ic_next, "Titre suivant", "zap", "next")
        val toggle = if (t == null) action(R.drawable.ic_play, "Lecture ou pause", "key", TvKey.PLAY_PAUSE.name) else if (paused) action(R.drawable.ic_play, "Lecture", "zap", "play") else action(R.drawable.ic_pause, "Pause", "zap", "pause")
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(shown?.title ?: "Zappette")
            .setContentText(shown?.detail ?: "TV allumée")
            .setContentIntent(open())
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setCategory(Notification.CATEGORY_TRANSPORT)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setOngoing(true)
            .addAction(before)
            .addAction(action(R.drawable.ic_minus, "Volume moins", "key", TvKey.VOLUME_DOWN.name))
            .addAction(toggle)
            .addAction(action(R.drawable.ic_plus, "Volume plus", "key", TvKey.VOLUME_UP.name))
            .addAction(after)
            .setStyle(Notification.MediaStyle().setMediaSession(session.sessionToken).setShowActionsInCompactView(*(if (t == null) intArrayOf(1, 2, 3) else intArrayOf(0, 2, 4))))
            .build()
    }

    companion object {
        private const val CHANNEL = "commandes"
        private const val ID = 2
        @Volatile var running: RemoteService? = null
            private set
    }
}
