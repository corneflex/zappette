package fr.zappette.tv

import fr.zappette.core.House
import fr.zappette.core.TvException

/**
 * "Soirée film": the lights dim at the start, come back up during a pause and return to how they were at the end.
 * No Android code here: [PlaybackListener] says what other apps are playing, [Player] what Zappette is playing.
 */
class Evening(private val lights: Lights, private val now: () -> Long) {
    interface Lights { val ready: Boolean; val on: Boolean; fun cinema(on: Boolean, room: String); fun pause(paused: Boolean) }

    constructor(house: House, now: () -> Long) : this(object : Lights {
        override val ready get() = house.ready
        // The mood may outlive a restart of the app: the home is what remembers it.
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

    /** [paused]: true when paused, false when playing, null if nothing is playing. Returns true as long as the evening continues. */
    @Synchronized
    fun see(paused: Boolean?): Boolean {
        if (!on) return false
        if (paused != null) {
            goneAt = 0
            if (!paused) played = true
            // Before the first picture, an app often calls itself "paused": the room must not light up again.
            if (played) lights.pause(paused)
            return true
        }
        if (goneAt == 0L) goneAt = now()
        // Between two episodes playback disappears for a moment. Before starting, we leave time to choose.
        if (now() - goneAt >= if (played) GONE else CHOICE) { stop(); return false }
        return true
    }

    /** Zappette is back on screen: the film is over, or abandoned. A mere round trip just after the start does not count. */
    @Synchronized
    fun back() { if (on && played && now() - startedAt > GONE) stop() }

    private companion object {
        const val GONE = 60_000L
        const val CHOICE = 20 * 60_000L
    }
}
