package fr.zappette.tv

import android.content.ComponentName
import android.content.Context
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.service.notification.NotificationListenerService

/**
 * During a "Soirée film", says whether other apps are playing or paused. Android only grants this information to a service
 * of this type; it reads no notification, and Android only keeps it open for the length of the evening.
 */
class PlaybackListenerService : NotificationListenerService() {
    override fun onListenerConnected() { if (!(application as TvApp).hub.evening.on) requestUnbind() else watch(applicationContext as TvApp) { requestUnbind() } }

    companion object {
        private fun name(context: Context) = ComponentName(context, PlaybackListenerService::class.java)

        fun allowed(context: Context): Boolean = android.provider.Settings.Secure.getString(context.contentResolver, "enabled_notification_listeners").orEmpty().split(':').any { ComponentName.unflattenFromString(it) == name(context) }

        /** Call at the start of the evening. Without the authorisation, the lights stay dimmed until the return to Zappette. */
        fun begin(context: Context) {
            if (!allowed(context)) return
            try { requestRebind(name(context)) } catch (_: RuntimeException) {}
            watch(context.applicationContext as TvApp) {}
        }

        @Volatile private var watcher: Thread? = null

        @Synchronized
        private fun watch(app: TvApp, done: () -> Unit) {
            if (watcher?.isAlive == true) return
            watcher = Thread({
                try {
                    while (app.hub.evening.on) {
                        // Zappette's player speaks for itself: here, it would count as another app.
                        val seen = if (Player.open) true else try { app.hub.evening.see(state(app)) } catch (_: fr.zappette.core.TvException) { true }
                        if (!seen) break
                        Thread.sleep(3000)
                    }
                } catch (_: SecurityException) {} catch (e: RuntimeException) { fr.zappette.app.CrashReport.save(app, e) }
                done()
            }, "soiree").apply { isDaemon = true; start() }
        }

        /** True when paused, false when playing, null if nothing is open. */
        internal fun state(context: Context): Boolean? {
            val states = (context.getSystemService(Context.MEDIA_SESSION_SERVICE) as MediaSessionManager).getActiveSessions(name(context)).filter { it.packageName != context.packageName }.mapNotNull { it.playbackState?.state }
            return when {
                states.any { it in MOVING } -> false
                PlaybackState.STATE_PAUSED in states -> true
                else -> null
            }
        }

        private val MOVING = setOf(PlaybackState.STATE_PLAYING, PlaybackState.STATE_BUFFERING, PlaybackState.STATE_FAST_FORWARDING, PlaybackState.STATE_REWINDING, PlaybackState.STATE_SKIPPING_TO_NEXT)
    }
}
