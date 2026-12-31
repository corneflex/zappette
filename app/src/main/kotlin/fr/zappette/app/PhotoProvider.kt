package fr.zappette.app

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import java.io.File
import java.io.FileNotFoundException

/** Prête un fichier à la fois : la photo de la TV à l'appareil photo, ou une image de galerie à l'appli choisie pour la partager. */
class PhotoProvider : ContentProvider() {
    override fun onCreate() = true

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (shared(uri)) return ParcelFileDescriptor.open(image(context!!), ParcelFileDescriptor.MODE_READ_ONLY)
        if (uri != URI) throw FileNotFoundException()
        return ParcelFileDescriptor.open(file(context!!), ParcelFileDescriptor.parseMode(mode))
    }

    override fun getType(uri: Uri) = if (shared(uri) && isPng(image(context!!))) "image/png" else "image/jpeg"
    override fun query(uri: Uri, projection: Array<String>?, selection: String?, args: Array<String>?, order: String?): Cursor? {
        if (!shared(uri)) return null
        // Beaucoup d'applis refusent une image dont elles ne connaissent ni le nom ni le poids.
        val columns = projection ?: arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
        return MatrixCursor(columns).apply {
            addRow(columns.map { when (it) { OpenableColumns.DISPLAY_NAME -> "image." + getType(uri).substringAfter('/').replace("jpeg", "jpg"); OpenableColumns.SIZE -> image(context!!).length(); else -> null } }.toTypedArray())
        }
    }
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<String>?) = 0
    override fun delete(uri: Uri, selection: String?, args: Array<String>?) = 0

    companion object {
        val URI: Uri = Uri.parse("content://fr.zappette.app.photo/tv.jpg")
        /** Une adresse par partage : certaines applis gardent la précédente en mémoire. */
        fun share(at: Long): Uri = Uri.parse("content://fr.zappette.app.photo/image/$at")
        private fun shared(uri: Uri) = uri.pathSegments.firstOrNull() == "image"
        fun image(context: Context) = File(context.cacheDir, "image")
        private fun isPng(file: File) = file.length() > 4 && file.inputStream().use { it.read() } == 0x89
        fun file(context: Context) = File(context.cacheDir, "tv.jpg")
    }
}
