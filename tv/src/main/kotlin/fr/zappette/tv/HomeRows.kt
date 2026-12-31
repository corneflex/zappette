package fr.zappette.tv

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.database.sqlite.SQLiteException
import android.media.tv.TvContract
import android.net.Uri
import fr.zappette.core.Guide
import org.json.JSONObject

/**
 * Rows on the Android TV home screen: "Ce soir" and "À reprendre". The home screen decides what it shows;
 * Google TV sometimes asks for the row to be authorised, and may ignore it.
 */
object HomeRows {
    private const val STORE = "accueil"

    /** Call off the main thread. Rewrites nothing if the content has not changed. True if the TV accepted. */
    @Synchronized
    fun publish(context: Context, resume: List<JSONObject>, tonight: List<JSONObject>): Boolean = try {
        val memory = context.getSharedPreferences(STORE, Context.MODE_PRIVATE)
        val channel = channel(context, memory.getLong("channel", 0)).also { memory.edit().putLong("channel", it).apply() }
        val shows = tonight.filter { it.optString("title").isNotEmpty() }.map(::show)
        val videos = resume.filter { it.optInt("at") > 10 }.map(::video)
        val print = (shows + videos).joinToString("|") { it.toString() }.hashCode().toString() + ":$channel"
        if (memory.getString("print", "") != print) {
            val r = context.contentResolver
            r.delete(TvContract.buildPreviewProgramsUriForChannel(channel), null, null)
            shows.forEachIndexed { i, v -> r.insert(TvContract.PreviewPrograms.CONTENT_URI, v.apply { put(TvContract.PreviewPrograms.COLUMN_CHANNEL_ID, channel); put(TvContract.PreviewPrograms.COLUMN_WEIGHT, 100 - i) }) }
            // A provider only sees its own rows: nothing is removed from other apps.
            r.delete(TvContract.WatchNextPrograms.CONTENT_URI, null, null)
            videos.forEach { r.insert(TvContract.WatchNextPrograms.CONTENT_URI, it) }
            memory.edit().putString("print", print).apply()
        }
        true
    } catch (_: SecurityException) { false } catch (_: IllegalArgumentException) { false } catch (_: IllegalStateException) { false } catch (_: SQLiteException) { false }

    /** Asks the home screen to show the row. Some TVs display a question. */
    fun ask(context: Context): Intent? = context.getSharedPreferences(STORE, Context.MODE_PRIVATE).getLong("channel", 0).takeIf { it > 0 }
        ?.let { Intent(TvContract.ACTION_REQUEST_CHANNEL_BROWSABLE).putExtra(TvContract.EXTRA_CHANNEL_ID, it) }

    private fun channel(context: Context, known: Long): Long {
        val r = context.contentResolver
        if (known > 0) r.query(TvContract.buildChannelUri(known), arrayOf("_id"), null, null, null)?.use { if (it.moveToFirst()) return known }
        val uri = r.insert(TvContract.Channels.CONTENT_URI, ContentValues().apply {
            put(TvContract.Channels.COLUMN_TYPE, TvContract.Channels.TYPE_PREVIEW)
            put(TvContract.Channels.COLUMN_DISPLAY_NAME, "Ce soir à la télé")
            put(TvContract.Channels.COLUMN_APP_LINK_INTENT_URI, link(context, "soir"))
        }) ?: throw IllegalStateException("Accueil absent")
        val id = ContentUris.parseId(uri)
        context.resources.openRawResource(R.drawable.banner).use { image -> r.openOutputStream(TvContract.buildChannelLogoUri(id))?.use { image.copyTo(it) } }
        TvContract.requestChannelBrowsable(context, id)
        return id
    }

    private fun link(context: Context, page: String) = Intent(Intent.ACTION_VIEW, Uri.parse("zappette://tv/$page")).setPackage(context.packageName).toUri(Intent.URI_INTENT_SCHEME)
    private lateinit var app: Context
    fun attach(context: Context) { app = context.applicationContext }

    private fun show(s: JSONObject) = ContentValues().apply {
        put(TvContract.PreviewPrograms.COLUMN_TYPE, TvContract.PreviewPrograms.TYPE_CLIP)
        put(TvContract.PreviewPrograms.COLUMN_TITLE, s.getString("title"))
        put(TvContract.PreviewPrograms.COLUMN_SHORT_DESCRIPTION, Guide.hour(s.optLong("start")) + " sur " + s.optString("channel"))
        put(TvContract.PreviewPrograms.COLUMN_POSTER_ART_URI, s.optString("cover").ifEmpty { s.optString("image") })
        put(TvContract.PreviewPrograms.COLUMN_POSTER_ART_ASPECT_RATIO, TvContract.PreviewPrograms.ASPECT_RATIO_16_9)
        put(TvContract.PreviewPrograms.COLUMN_INTENT_URI, link(app, "soir"))
        put(TvContract.PreviewPrograms.COLUMN_START_TIME_UTC_MILLIS, s.optLong("start"))
        put(TvContract.PreviewPrograms.COLUMN_END_TIME_UTC_MILLIS, s.optLong("end"))
    }

    private fun video(v: JSONObject) = ContentValues().apply {
        put(TvContract.WatchNextPrograms.COLUMN_TYPE, TvContract.WatchNextPrograms.TYPE_CLIP)
        put(TvContract.WatchNextPrograms.COLUMN_WATCH_NEXT_TYPE, TvContract.WatchNextPrograms.WATCH_NEXT_TYPE_CONTINUE)
        put(TvContract.WatchNextPrograms.COLUMN_TITLE, v.getString("title"))
        put(TvContract.WatchNextPrograms.COLUMN_SHORT_DESCRIPTION, v.optString("channel"))
        put(TvContract.WatchNextPrograms.COLUMN_POSTER_ART_URI, v.optString("image"))
        put(TvContract.WatchNextPrograms.COLUMN_POSTER_ART_ASPECT_RATIO, TvContract.WatchNextPrograms.ASPECT_RATIO_16_9)
        put(TvContract.WatchNextPrograms.COLUMN_LAST_PLAYBACK_POSITION_MILLIS, v.optInt("at") * 1000)
        if (v.optDouble("duration", 0.0) > 0) put(TvContract.WatchNextPrograms.COLUMN_DURATION_MILLIS, (v.optDouble("duration") * 1000).toInt())
        put(TvContract.WatchNextPrograms.COLUMN_LAST_ENGAGEMENT_TIME_UTC_MILLIS, v.optLong("when", 1))
        put(TvContract.WatchNextPrograms.COLUMN_INTERNAL_PROVIDER_ID, v.getString("id"))
        put(TvContract.WatchNextPrograms.COLUMN_INTENT_URI, link(app, "video/" + v.getString("id")))
    }
}
