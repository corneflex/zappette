package fr.zappette.tv

import android.content.Context
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import java.io.IOException

/** YouTube demande aux applis de se nommer par une adresse https à leur nom : la page vient des fichiers de l'appli, sous cette adresse. */
open class LocalPages(private val context: Context) : WebViewClient() {
    override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
        if (request.url.host != context.packageName) return null
        val name = request.url.path.orEmpty().trimStart('/')
        val type = TYPES[name.substringAfterLast('.')]
        if (type == null || !Regex("(fonts/)?[\\w-]+(\\.[\\w-]+)*").matches(name)) return absent()
        return try { WebResourceResponse(type, "utf-8", context.assets.open(name)) } catch (_: IOException) { absent() }
    }

    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = request.isForMainFrame

    private fun absent() = WebResourceResponse("text/plain", "utf-8", 404, "Absent", emptyMap(), "".byteInputStream())

    private companion object { val TYPES = mapOf("html" to "text/html", "js" to "text/javascript", "css" to "text/css", "woff2" to "font/woff2") }
}
