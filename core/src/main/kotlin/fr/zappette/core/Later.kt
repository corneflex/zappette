package fr.zappette.core

import org.json.JSONArray
import org.json.JSONObject

/** « Garde ça pour après » : une liste personnelle, commune à toutes les applis. Un titre n'y devient jamais un lien deviné. */
class Later(private val store: Store, private val now: () -> Long = System::currentTimeMillis) {
    class Item(val id: Int, val title: String, val app: String, val link: String, val at: Long)

    @Synchronized
    fun items(): List<Item> {
        val saved = store.get(KEY) ?: return emptyList()
        val list = JSONArray(saved)
        return (0 until list.length()).map { list.getJSONObject(it) }.map { Item(it.getInt("id"), it.getString("title"), it.optString("app"), it.optString("link"), it.optLong("at")) }
    }

    private fun save(items: List<Item>) =
        store.put(KEY, if (items.isEmpty()) null else items.toJson { put("id", it.id).put("title", it.title).put("app", it.app).put("link", it.link).put("at", it.at) }.toString())

    @Synchronized
    fun add(title: String, app: String, link: String): String {
        val clean = title.filter { !it.isISOControl() }.trim()
        if (clean.isEmpty() || clean.length > 300) Tools.bad("title")
        if (link.isNotEmpty() && !Regex("(?:https://|spotify:)[^\\s\"'\\\\<>`]{3,500}").matches(link)) Tools.bad("url")
        val items = items()
        val same = items.firstOrNull { link.isNotEmpty() && it.link == link || normalize(it.title) == normalize(clean) && it.app == app && (link.isEmpty() || it.link.isEmpty()) }
        val item = Item(same?.id ?: ((items.maxOfOrNull { it.id } ?: 0) + 1), clean, app, link.ifEmpty { same?.link.orEmpty() }, same?.at ?: now())
        save((listOf(item) + items.filter { it.id != item.id }).take(200))
        return if (same != null) "« $clean » était déjà gardé." else "« $clean » est gardé pour plus tard."
    }

    /** Un seul élément, par son numéro ou des mots de son titre. */
    fun one(query: String): Item {
        val items = items()
        val found = items.filter { it.id.toString() == query }.ifEmpty { items.filter { normalize(it.title) == normalize(query) } }.ifEmpty { items.filter { normalize(query) in normalize(it.title) } }
        return found.singleOrNull() ?: throw TvException(
            if (found.isEmpty()) "Rien de gardé ne correspond à « $query »." else "Plusieurs titres correspondent : ${found.joinToString { "${it.id}. ${it.title}" }}. Précise lequel.",
        )
    }

    @Synchronized
    fun remove(item: Item) = save(items().filter { it.id != item.id })

    private companion object { const val KEY = "later" }
}
