package fr.zappette.tv

import android.annotation.SuppressLint
import android.app.Activity
import android.graphics.Color
import android.view.View
import android.view.ViewGroup
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.widget.FrameLayout
import org.json.JSONException
import org.json.JSONObject
import org.json.JSONTokener

/**
 * Le clip muet du morceau en cours, dans une fenêtre à part, derrière l'interface qui devient transparente.
 * Sa page contient du code de YouTube : elle n'a aucun pont natif, on la commande et on l'interroge d'ici.
 * Le menu, le titre et les paroles passent devant, à la demande de la personne pour sa propre TV. Les règles de YouTube l'interdisent aux applis publiées.
 */
class Clip(private val activity: Activity, private val room: ViewGroup, private val open: (Boolean) -> Unit, private val tell: (JSONObject) -> Unit) {
    private var web: WebView? = null
    private var ready = false
    private var wanted: String? = null
    private val pulse = object : Runnable { override fun run() { read(); room.postDelayed(this, 1000) } }

    /** [o] : id, at, playing, seek, et la place « x, y, w, h » dans un écran de 960 par 540. Sans place, le clip se cache et s'arrête. */
    fun order(o: JSONObject) {
        if (o.optBoolean("off")) return close()
        val view = web ?: if (o.has("id")) create() else return // YouTube n'est joint qu'une fois un clip trouvé
        o.optJSONArray("place")?.let { place(view, it.getInt(0), it.getInt(1), it.getInt(2), it.getInt(3)) }
        if (o.has("place") && o.isNull("place")) { view.visibility = View.INVISIBLE; run("__do({\"playing\":false})") }
        o.remove("place")
        if (o.has("id") && !ID.matches(o.getString("id"))) return
        if (o.length() > 1) if (ready) run("__do($o)") else if (o.has("id")) wanted = o.toString()
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun create(): WebView {
        val view = WebView(activity)
        web = view; ready = false
        view.setBackgroundColor(Color.BLACK)
        view.isFocusable = false; view.isVerticalScrollBarEnabled = false; view.isHorizontalScrollBarEnabled = false
        view.visibility = View.INVISIBLE
        view.settings.apply { javaScriptEnabled = true; domStorageEnabled = true; mediaPlaybackRequiresUserGesture = false; textZoom = 100 }
        view.setWebChromeClient(WebChromeClient())
        view.setWebViewClient(object : LocalPages(activity) {
            override fun onPageFinished(view: WebView, url: String) {
                if (ready || web !== view) return
                ready = true
                wanted?.let { run("__do($it)") }; wanted = null
                room.post(pulse)
            }
            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean { close(); tell(JSONObject().put("lost", true)); return true }
        })
        room.addView(view, 0, FrameLayout.LayoutParams(1, 1))
        open(true)
        view.loadUrl("https://${activity.packageName}/clip.html")
        return view
    }

    private fun place(view: WebView, x: Int, y: Int, w: Int, h: Int) {
        val k = room.width / 960f
        view.layoutParams = FrameLayout.LayoutParams((w * k).toInt(), (h * k).toInt()).apply { leftMargin = (x * k).toInt(); topMargin = (y * k).toInt() }
        view.visibility = View.VISIBLE
    }

    private fun run(code: String) { web?.evaluateJavascript("window.__do && $code", null) }
    private fun read() {
        web?.evaluateJavascript("window.__state && __state()") { text ->
            try { (JSONTokener(text ?: "null").nextValue() as? String)?.let(::JSONObject) } catch (_: JSONException) { null }?.let(tell)
        }
    }

    fun close() {
        room.removeCallbacks(pulse)
        web?.let { open(false); room.removeView(it); it.destroy() }
        web = null; ready = false; wanted = null
    }

    private companion object { val ID = Regex("[\\w-]{11}") }
}
