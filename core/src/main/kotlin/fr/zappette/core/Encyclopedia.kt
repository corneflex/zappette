package fr.zappette.core

import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.net.URLEncoder

/** Images et descriptions de Wikipédia en français : personnes absentes de TMDB, lieux, animaux, œuvres… Sans compte. */
class Encyclopedia(private val base: String = "https://fr.wikipedia.org", private val fetch: (String) -> String = Lookup::page) {
    /** Dans l'ordre demandé : image principale, début de l'article. « photo » est vide quand l'article ou son image manque. */
    fun pictures(subjects: List<String>): List<JSONObject> {
        val wanted = subjects.map { it.replace('|', ' ').trim().take(120) }.filter { it.isNotEmpty() }.distinct().take(20)
        if (wanted.isEmpty()) return emptyList()
        val query = query("prop=pageimages%7Cextracts&piprop=thumbnail%7Coriginal&pithumbsize=500&pilimit=50&exintro=1&explaintext=1&exlimit=20", wanted.joinToString("|"))
        val moved = listOf("normalized", "redirects").map { key -> query.optJSONArray(key)?.map { it.optString("from") to it.optString("to") }.orEmpty().toMap() }
        val pages = query.optJSONArray("pages")?.map { it.optString("title") to it }.orEmpty().toMap()
        return wanted.map { name ->
            val title = moved.fold(name) { at, step -> step[at] ?: at }
            val page = pages[title]
            val small = image(page?.optJSONObject("thumbnail")?.optString("source"))
            val original = page?.optJSONObject("original")
            val full = if (original == null) small else if (original.optInt("width") > LARGE) small.replace("/500px-", "/${LARGE}px-") else image(original.optString("source")).ifEmpty { small }
            JSONObject().put("name", name).put("photo", small).put("full", full).put("text", shorten(page?.optString("extract").orEmpty()))
                .put("page", if (page == null || page.optBoolean("missing")) "" else link(title))
        }
    }

    /** Photos d'un article, avec leur légende et leur auteur. Logos, cartes et petites vignettes sont écartés. */
    fun gallery(subject: String): List<JSONObject> {
        val name = subject.replace('|', ' ').trim().take(120)
        if (name.isEmpty()) return emptyList()
        val files = query("generator=images&gimlimit=50&prop=imageinfo&iiprop=url%7Csize%7Cmime%7Cextmetadata&iiurlwidth=$LARGE&iiextmetadatalanguage=fr&iiextmetadatafilter=ImageDescription%7CArtist%7CLicenseShortName", name)
        return files.optJSONArray("pages")?.map { page ->
            val info = page.optJSONArray("imageinfo")?.optJSONObject(0)
            val full = image(info?.optString("thumburl"))
            if (info == null || full.isEmpty() || info.optString("mime") != "image/jpeg" || info.optInt("width") < 500 || info.optInt("height") < 300) null
            else {
                fun about(key: String) = plainText(info.optJSONObject("extmetadata")?.optJSONObject(key)?.optString("value").orEmpty())
                JSONObject().put("name", name).put("photo", full.replace("/${LARGE}px-", "/500px-")).put("full", full).put("text", shorten(about("ImageDescription")))
                    .put("credit", listOf(about("Artist").take(80), about("LicenseShortName").take(40)).filter { it.isNotEmpty() }.joinToString(", ")).put("page", link(name))
            }
        }.orEmpty().filterNotNull().take(20)
    }

    private fun query(what: String, titles: String): JSONObject = try {
        JSONObject(fetch("$base/w/api.php?action=query&format=json&formatversion=2&redirects=1&$what&titles=" + URLEncoder.encode(titles, "UTF-8"))).optJSONObject("query") ?: JSONObject()
    } catch (e: IOException) {
        throw TvException("Wikipédia est inaccessible. Vérifie la connexion Internet du téléphone.", e)
    } catch (e: JSONException) {
        throw TvException("La réponse de Wikipédia est illisible.", e)
    }

    private fun link(title: String) = "https://fr.wikipedia.org/wiki/" + URLEncoder.encode(title.replace(' ', '_'), "UTF-8")
    private fun image(address: String?) = address.orEmpty().takeIf { it.startsWith("https://upload.wikimedia.org/") }.orEmpty()

    private companion object {
        /** Une des largeurs que Wikimedia prépare d'avance. */
        const val LARGE = 1280

        fun plainText(html: String) = html.replace(Regex("<(style|script)[^>]*>.*?</\\1>", RegexOption.DOT_MATCHES_ALL), "").replace(Regex("<[^>]*>"), " ")
            .replace("&nbsp;", " ").replace("&#160;", " ").replace("&quot;", "\"").replace("&#039;", "'").replace("&lt;", "<").replace("&gt;", ">").replace("&amp;", "&").replace(Regex("\\s+"), " ").trim()

        /** Coupe après une phrase entière. */
        fun shorten(text: String): String {
            val clean = text.replace(Regex("[ \\t]+"), " ").trim()
            if (clean.length <= 700) return clean
            val cut = clean.take(700)
            val end = cut.lastIndexOf(". ")
            return if (end > 200) cut.take(end + 1) else cut.substringBeforeLast(' ') + "…"
        }
    }
}
