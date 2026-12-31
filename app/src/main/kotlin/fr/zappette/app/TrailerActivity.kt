package fr.zappette.app

import android.annotation.SuppressLint
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.view.WindowManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient

/** Plays a trailer with YouTube's official player. This remote page does not have the interface's native bridge. */
class TrailerActivity : Activity() {
    private var web: WebView? = null

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val video = intent.getStringExtra(VIDEO).orEmpty()
        if (!Regex("[\\w-]{11}").matches(video)) return finish()
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val view = WebView(this)
        web = view
        view.setBackgroundColor(0xFF000000.toInt())
        view.settings.javaScriptEnabled = true
        view.settings.domStorageEnabled = true
        view.settings.mediaPlaybackRequiresUserGesture = false
        view.systemUiVisibility = View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
        view.setWebChromeClient(WebChromeClient())
        view.setWebViewClient(object : WebViewClient() {
            /** "Watch on YouTube" and other links open in the YouTube app, never here. */
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                if (!request.isForMainFrame || request.url.host == "www.youtube.com" && request.url.path.orEmpty().startsWith("/embed/")) return false
                if (request.hasGesture() && request.url.scheme == "https") try { startActivity(Intent(Intent.ACTION_VIEW, request.url)); finish() } catch (_: ActivityNotFoundException) {}
                return true
            }

            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean { finish(); return true }
        })
        // YouTube asks apps to identify themselves this way, otherwise the player refuses the video (error 153).
        view.loadUrl("https://www.youtube.com/embed/$video?autoplay=1&playsinline=1&rel=0&hl=fr", mapOf("Referer" to "https://$packageName"))
        setContentView(view)
    }

    override fun onPause() { web?.onPause(); super.onPause() }
    override fun onResume() { super.onResume(); web?.onResume() }
    override fun onDestroy() { web?.destroy(); web = null; super.onDestroy() }

    companion object { const val VIDEO = "video" }
}
