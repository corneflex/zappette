package fr.zappette.tv

import fr.zappette.core.House
import fr.zappette.core.TvException

/**
 * « Soirée film » : les lumières baissent au lancement, remontent pendant une pause et reviennent comme avant à la fin.
 * Aucun code Android ici : [PlaybackListener] dit ce que jouent les autres applis, [Player] ce que joue Zappette.
 */
class Evening(private val lights: Lights, private val now: () -> Long) {
    interface Lights { val ready: Boolean; val on: Boolean; fun cinema(on: Boolean, room: String); fun pause(paused: Boolean) }

    constructor(house: House, now: () -> Long) : this(object : Lights {
        override val ready get() = house.ready
        // L'ambiance peut survivre à un redémarrage de l'appli : c'est la maison qui la retient.
        override val on get() = house.filmOn && house.filmByTv
        override fun cinema(on: Boolean, room: String) { if (on && house.filmOn) house.cinema(false); house.cinema(on, room, byTv = true) }
        override fun pause(paused: Boolean) = house.pause(paused)
    }, now)

    private var startedAt = 0L
    private var played = false
    private var goneAt = 0L

    val on: Boolean get() = lights.ready && lights.on

    @Synchronized
    fun start(room: String) {
        if (!lights.ready) throw TvException("Relie d'abord tes lumières depuis Zappette sur ton téléphone.")
        startedAt = now(); played = false; goneAt = 0
        lights.cinema(true, room)
    }

    @Synchronized
    fun stop() { if (on) lights.cinema(false, ""); played = false; goneAt = 0 }

    /** [paused] : vrai en pause, faux en lecture, nul si rien ne se lit. Renvoie vrai tant que la soirée continue. */
    @Synchronized
    fun see(paused: Boolean?): Boolean {
        if (!on) return false
        if (paused != null) {
            goneAt = 0
            if (!paused) played = true
            // Avant la première image, une appli se dit souvent « en pause » : la pièce ne doit pas se rallumer.
            if (played) lights.pause(paused)
            return true
        }
        if (goneAt == 0L) goneAt = now()
        // Entre deux épisodes la lecture disparaît un instant. Avant de commencer, on laisse le temps de choisir.
        if (now() - goneAt >= if (played) GONE else CHOICE) { stop(); return false }
        return true
    }

    /** Zappette revient à l'écran : le film est fini, ou abandonné. Un simple aller-retour juste après le lancement ne compte pas. */
    @Synchronized
    fun back() { if (on && played && now() - startedAt > GONE) stop() }

    private companion object {
        const val GONE = 60_000L
        const val CHOICE = 20 * 60_000L
    }
}
