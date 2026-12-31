package fr.zappette.core

import com.sun.net.httpserver.HttpServer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import java.net.InetSocketAddress
import java.net.URLDecoder
import java.util.Collections

/** Faux TMDB, avec la forme des vraies réponses. */
class FakeTmdb(port: Int = 0) {
    val asked: MutableList<String> = Collections.synchronizedList(ArrayList())
    private fun movie(id: Int, title: String, vote: Double = 7.5, year: String = "2021") = JSONObject().put("id", id).put("title", title).put("original_title", title)
        .put("release_date", "$year-05-02").put("overview", "Résumé de $title. Une histoire qui tient en deux ou trois phrases, pour savoir si l'on a envie de la regarder ce soir.").put("vote_average", vote).put("vote_count", 900).put("poster_path", "/p$id.jpg").put("backdrop_path", "/b$id.jpg")
    private fun show(id: Int, name: String) = movie(id, name).apply { remove("title"); remove("original_title"); remove("release_date") }.put("name", name).put("original_name", name).put("first_air_date", "2020-01-01")
    private fun page(vararg items: JSONObject) = JSONObject().put("page", 1).put("results", JSONArray(items.toList()))
    private fun provider(id: Int, name: String) = JSONObject().put("provider_id", id).put("provider_name", name).put("logo_path", "/l$id.jpg")
    private val names = listOf("Le Phare", "Marée basse", "Les Voisins du quatrième", "Nuit blanche à Lisbonne", "Le Dernier Refuge", "Une saison de pluie", "Contre-jour", "La Traversée")

    val server: HttpServer = HttpServer.create(InetSocketAddress("127.0.0.1", port), 0).apply {
        createContext("/") { x ->
            val path = x.requestURI.path.removePrefix("/3")
            val q = x.requestURI.rawQuery.orEmpty().split('&').filter { '=' in it }.associate { it.substringBefore('=') to URLDecoder.decode(it.substringAfter('='), "UTF-8") }
            asked += "$path " + q.filterKeys { it != "api_key" }.map { "${it.key}=${it.value}" }.joinToString(" ")
            val body: JSONObject? = when {
                q["api_key"] != KEY -> null
                path == "/configuration" -> JSONObject()
                path.startsWith("/watch/providers/") -> JSONObject().put("results", JSONArray(listOf(provider(8, "Netflix"), provider(1796, "Netflix Standard with Ads"), provider(119, "Amazon Prime Video"), provider(10, "Amazon Video"), provider(337, "Disney Plus"), provider(1825, "Max Amazon Channel"))))
                path == "/discover/movie" -> page(*names.mapIndexed { i, n -> movie(100 + i + 10 * (q["with_watch_providers"]?.length ?: 0) + 1000 * q.getValue("page").toInt(), n, 8.4 - i * .3) }.toTypedArray())
                path == "/discover/tv" -> page(*names.reversed().mapIndexed { i, n -> show(500 + i + 10 * (q["with_watch_providers"]?.length ?: 0), "$n, la série") }.toTypedArray())
                path == "/movie/1/recommendations" -> page(movie(2, "Sur Netflix"), movie(3, "Seulement en salle"), movie(4, "Déjà vu"))
                path.endsWith("/watch/providers") -> JSONObject().put("results", JSONObject().put("FR", if (path.startsWith("/movie/3/")) JSONObject().put("rent", JSONArray(listOf(provider(10, "Amazon Video")))) else JSONObject().put("flatrate", JSONArray(listOf(provider(8, "Netflix"))))))
                path == "/person/90" -> JSONObject().put("name", "Une Cinéaste").put("combined_credits", JSONObject().put("cast", JSONArray(listOf(movie(11, "Elle-même partout").put("media_type", "movie").put("character", "Self"), movie(12, "Petit rôle").put("media_type", "movie").put("character", "Léa"))))
                    .put("crew", JSONArray(listOf(movie(13, "Son film").put("media_type", "movie").put("job", "Director"), show(14, "Sa série").put("media_type", "tv").put("job", "Director"), movie(15, "Produit seulement").put("media_type", "movie").put("job", "Producer")))))
                path.startsWith("/tv/") && !path.endsWith("/watch/providers") -> show(path.substringAfterLast('/').toInt(), "Le Phare, la série").put("status", "Returning Series").put("last_episode_to_air", JSONObject().put("air_date", "2026-12-24").put("season_number", 2).put("episode_number", 3).put("name", "Brume")).put("next_episode_to_air", JSONObject().put("air_date", "2026-12-31").put("season_number", 2).put("episode_number", 4))
                    .put("watch/providers", JSONObject().put("results", JSONObject().put("FR", JSONObject().put("flatrate", JSONArray(listOf(provider(8, "Netflix")))))))
                    .put("credits", JSONObject().put("cast", JSONArray())).put("videos", page()).put("recommendations", page())
                path == "/search/multi" && normalize(q.getValue("query")) in setOf("unecineaste", "miyazaki") -> page(JSONObject().put("id", 90).put("media_type", "person").put("name", if ("iyazaki" in q.getValue("query")) "Hayao Miyazaki" else "Une Cinéaste"), movie(16, "Une cinéaste au travail").put("media_type", "movie"))
                path == "/search/multi" -> page(movie(found(q) + 7, q.getValue("query"), 6.0, "1984"), movie(found(q) + 8, q.getValue("query"), 8.0, "2021"), JSONObject().put("id", 9).put("media_type", "person").put("name", q["query"]), movie(found(q) + 9, q["query"] + " 2")).also { p -> p.getJSONArray("results").let { r -> for (i in 0 until r.length()) if (!r.getJSONObject(i).has("media_type")) r.getJSONObject(i).put("media_type", "movie") } }
                path.endsWith("/images") && path.startsWith("/person/") -> JSONObject().put("profiles", JSONArray((1..3).map { JSONObject().put("file_path", "/v$it.jpg") }))
                path.endsWith("/images") -> JSONObject().put("backdrops", JSONArray(listOf(JSONObject().put("file_path", "/en.jpg").put("iso_639_1", "en"), JSONObject().put("file_path", "/scene1.jpg").put("iso_639_1", JSONObject.NULL), JSONObject().put("file_path", "/scene2.jpg").put("iso_639_1", JSONObject.NULL)) + (3..8).map { JSONObject().put("file_path", "/scene$it.jpg").put("iso_639_1", JSONObject.NULL) }))
                    .put("posters", JSONArray(listOf(JSONObject().put("file_path", "/pen.jpg").put("iso_639_1", "en"), JSONObject().put("file_path", "/pfr.jpg").put("iso_639_1", "fr"))))
                path == "/search/person" -> page(JSONObject().put("id", 80).put("name", q["query"] + " Junior").put("profile_path", "/x.jpg"), JSONObject().put("id", 81).put("name", q["query"]).put("profile_path", if ("Inconnu" in q.getValue("query")) JSONObject.NULL else "/a1.jpg"))
                path.startsWith("/person/") -> JSONObject().put("name", "Acteur 1").put("birthday", "1995-12-27").put("deathday", JSONObject.NULL).put("place_of_birth", "Paris, France").put("biography", "Une vie de cinéma.").put("profile_path", "/a1.jpg")
                    .put("combined_credits", JSONObject().put("cast", JSONArray(listOf(movie(1, "Le Phare").put("media_type", "movie").put("character", "Paul"), show(5, "Plateau du soir").put("media_type", "tv").put("character", "Self - Guest"), movie(2, "Marée basse").put("media_type", "movie").put("character", "Max").put("vote_count", 5000)))))
                path.startsWith("/movie/") -> movie(path.substringAfterLast('/').toInt(), "Le Phare").put("runtime", 108).put("genres", JSONArray(listOf(JSONObject().put("name", "Drame"), JSONObject().put("name", "Mystère"))))
                    .put("credits", JSONObject().put("cast", JSONArray((1..6).map { JSONObject().put("id", 70 + it).put("name", "Acteur $it").put("character", "Rôle $it").put("profile_path", if (it == 3) JSONObject.NULL else "/a$it.jpg") })).put("crew", JSONArray(listOf(JSONObject().put("job", "Director").put("name", "Une Cinéaste")))))
                    .put("videos", page(JSONObject().put("site", "YouTube").put("type", "Trailer").put("iso_639_1", "en").put("key", "EnglishTr11"), JSONObject().put("site", "YouTube").put("type", "Trailer").put("iso_639_1", "fr").put("key", "FrancaisT11").put("official", true)))
                    .put("recommendations", page(movie(2, "Marée basse"), movie(3, "Contre-jour")))
                    .put("watch/providers", JSONObject().put("results", JSONObject().put("FR", JSONObject().put("flatrate", JSONArray(listOf(provider(1825, "Max Amazon Channel"), provider(8, "Netflix"), provider(1796, "Netflix Standard with Ads")))).put("rent", JSONArray(listOf(provider(10, "Amazon Video")))).put("buy", JSONArray(listOf(provider(10, "Amazon Video"), provider(3, "Google Play Movies")))))))
                else -> JSONObject().put("results", JSONArray())
            }
            val bytes = (body ?: JSONObject().put("status_code", 7)).toString().toByteArray()
            x.sendResponseHeaders(if (body == null) 401 else 200, bytes.size.toLong())
            x.responseBody.use { it.write(bytes) }
        }
        executor = java.util.concurrent.Executors.newCachedThreadPool { r -> Thread(r).apply { isDaemon = true } }
        start()
    }
    /** Un numéro stable par titre cherché. */
    private fun found(q: Map<String, String>) = normalize(q.getValue("query")).let { if (it == "dune") 0 else (it.hashCode() and 0xffff) * 10 }
    val url get() = "http://127.0.0.1:${server.address.port}/3"

    companion object {
        const val KEY = "0123456789abcdef0123456789abcdef"
        @JvmStatic fun main(args: Array<String>) { FakeTmdb(args[0].toInt()) }
    }
}

class CinemaTest {
    @Test fun looksForTitlesAndPeople() {
        ready()
        fun look(q: String) = cinema.look(q).map { r -> r.getString("title") + ":" + r.getJSONArray("items").map { it.getString("title") }.joinToString(",") }
        assertEquals(listOf("Une Cinéaste:Son film"), look("un film de Une Cinéaste"))
        assertEquals(listOf("Une Cinéaste:Sa série"), look("montre-moi une série de Une Cinéaste ?"))
        assertEquals(listOf("Avec Une Cinéaste:Petit rôle"), look("avec Une Cinéaste"))
        assertEquals(listOf("Hayao Miyazaki:Son film"), look("Un film de Miyazaki"))
        // Le nom seul donne la personne, puis les titres qui lui ressemblent.
        assertEquals(listOf("Une Cinéaste:Son film,Sa série", "Films et séries:Une cinéaste au travail"), look("Une Cinéaste"))
        // Un titre reste un titre, même s'il commence comme une phrase.
        assertTrue(tmdb.asked.none { "query=battre mon coeur" in it }); look("De battre mon coeur s'est arrêté"); assertTrue(tmdb.asked.any { "query=De battre mon coeur s'est arrêté" in it })
        look("Le film d'Almodovar"); assertTrue(tmdb.asked.any { "query=Almodovar" in it })
        fails { cinema.look(" ") }
    }

    @Test fun tellsEpisodes() {
        ready(); cinema.services = listOf(Cinema.Service.NETFLIX)
        val e = cinema.episodes(500)
        assertEquals(3, e.getJSONObject("last").getInt("number")); assertEquals("2026-12-31", e.getJSONObject("next").getString("date")); assertEquals("Netflix", e.getString("service")); assertFalse(e.getBoolean("ended"))
    }

    private val tmdb = FakeTmdb()
    private val store = FileStore(null)
    private val cinema = Cinema(store, tmdb.url)
    private fun fails(block: () -> Unit) = try { block(); fail("aurait dû échouer"); "" } catch (e: TvException) { e.message!! }
    private fun mark(id: Int, title: String, what: String, on: Boolean = true) = cinema.mark(JSONObject().put("kind", "movie").put("id", id).put("title", title).put("what", what).put("on", on))
    private fun ready() = cinema.saveKey(FakeTmdb.KEY)
    private fun rows(home: JSONObject) = home.getJSONArray("rows").map { it.getString("key") to it.getJSONArray("items").map { i -> i } }.toMap()

    @After fun stop() = tmdb.server.stop(0)

    @Test fun onlyAWorkingKeyIsKept() {
        assertTrue(fails { cinema.home("") }.contains("clé TMDB"))
        fails { cinema.saveKey("bonjour") }
        assertTrue(fails { cinema.saveKey("f".repeat(32)) }.contains("refuse"))
        assertFalse(cinema.hasKey)
        ready()
        assertTrue(cinema.hasKey)
        cinema.saveKey("")
        assertFalse(cinema.hasKey)
    }

    @Test fun anotherScreenTakesOverKeyServicesAndTastes() {
        assertNull(cinema.share())
        ready(); cinema.services = listOf(Cinema.Service.CANAL)
        mark(1, "Le Phare", "like"); mark(2, "Marée basse", "keep")
        val other = Cinema(FileStore(null), tmdb.url)
        other.mark(JSONObject().put("kind", "tv").put("id", 2).put("title", "Ici seulement").put("what", "keep").put("on", true))
        other.mark(JSONObject().put("kind", "movie").put("id", 1).put("title", "Le Phare").put("what", "no").put("on", true))
        other.adopt(JSONObject(cinema.share().toString()))
        assertTrue(other.hasKey)
        assertEquals(listOf(Cinema.Service.CANAL), other.services)
        assertTrue(other.kept("Marée basse") != null && other.kept("Ici seulement") != null)
        assertTrue(other.context().contains("A aimé : « Le Phare »") && !other.context().contains("N'aime pas"))
    }

    @Test fun anUnreachableServiceNeverShowsTheKey() {
        ready()
        tmdb.server.stop(0)
        val e = try { cinema.search("x"); null } catch (e: TvException) { e }!!
        assertFalse(FakeTmdb.KEY in e.message!!)
        assertNull(e.cause)
    }

    @Test fun rowsFollowTheSubscriptions() {
        ready()
        cinema.services = listOf(Cinema.Service.NETFLIX)
        val rows = rows(cinema.home(""))
        assertEquals(setOf("you", "NETFLIX", "best", "rent"), rows.keys)
        assertEquals(listOf("movie", "tv"), rows.getValue("NETFLIX").take(2).map { it.getString("kind") })
        assertEquals("Netflix", rows.getValue("NETFLIX")[0].getString("service"))
        // Les deux formules de Netflix, mais ni la boutique d'Amazon ni les options payantes.
        assertTrue(tmdb.asked.any { "with_watch_providers=8|1796" in it && "watch_region=FR" in it })
        assertTrue(tmdb.asked.any { "/discover/movie" in it && "with_watch_monetization_types=rent" in it && "with_watch_providers" !in it })
        assertFalse(tmdb.asked.any { "1825" in it })
    }

    @Test fun ideasComeFromLikedTitlesOnMyServices() {
        ready()
        mark(1, "Un film aimé", "like")
        mark(4, "Déjà vu", "seen")
        val ideas = rows(cinema.home("movie")).getValue("you")
        assertEquals("Sur Netflix", ideas[0].getString("title"))
        assertEquals("Un film aimé", ideas[0].getString("because"))
        assertEquals("Netflix", ideas[0].getString("service"))
        assertFalse(ideas.any { it.getString("title") in setOf("Seulement en salle", "Déjà vu") })
        assertTrue(cinema.context().contains("A aimé : « Un film aimé »"))
        assertTrue(cinema.context().contains("Déjà vu : « Déjà vu »"))
    }

    @Test fun aDislikedTitleDisappearsFromEveryRow() {
        ready()
        val first = rows(cinema.home("movie")).getValue("NETFLIX")[0]
        mark(first.getInt("id"), first.getString("title"), "no")
        assertFalse(rows(cinema.home("movie")).values.any { row -> row.any { it.getInt("id") == first.getInt("id") } })
        mark(first.getInt("id"), first.getString("title"), "no", on = false)
        assertTrue(rows(cinema.home("movie")).values.any { row -> row.any { it.getInt("id") == first.getInt("id") } })
    }

    @Test fun filmSheet() {
        ready()
        mark(7, "Le Phare", "keep")
        val film = cinema.film("movie", 7)
        assertEquals("1 h 48", film.getString("length"))
        assertEquals("Une Cinéaste", film.getString("by"))
        assertEquals("FrancaisT11", film.getString("trailer"))
        assertEquals("", film.getJSONArray("cast").getJSONObject(2).getString("photo"))
        assertTrue(film.getBoolean("kept"))
        assertEquals(listOf("Netflix in true", "Max Amazon Channel in false", "Amazon Video rent false", "Google Play Movies buy false"),
            film.getJSONArray("offers").map { "${it.getString("name")} ${it.getString("how")} ${it.getBoolean("mine")}" })
    }

    @Test fun quotedTitlesMustMatchExactly() {
        ready()
        assertEquals(listOf(8), cinema.find(listOf("Dune (2021)")).map { it.getInt("id") })
        assertEquals(listOf(7), cinema.find(listOf("Dune")).map { it.getInt("id") })
        assertEquals(0, cinema.find(listOf("Dune (1950)")).length())
        assertEquals(1, cinema.find(listOf("The Killer (2023)\nKiller (2021)")).length()) // une seule carte par titre cité
        assertEquals(1, cinema.find(listOf("Le Phare (2021)", "le phare (2021)", "Le Phare (2021)")).length())
    }

    @Test fun genresAndPages() {
        ready()
        assertEquals(16, cinema.list("NETFLIX", "", "sf", false, 2).length())
        assertTrue(tmdb.asked.any { "/discover/movie" in it && "with_genres=878" in it && "page=2" in it })
        assertTrue(tmdb.asked.any { "/discover/tv" in it && "with_genres=10765" in it })
        fails { cinema.list("", "movie", "inconnu", false, 1) }
        fails { cinema.film("../x", 1) }
    }

    @Test fun castAndPeopleComeWithTheirPhotos() {
        ready()
        val cast = cinema.cast("« Dune (2021) »")!!
        assertEquals("https://image.tmdb.org/t/p/w185/a1.jpg", cast.getJSONArray("people").getJSONObject(0).getString("photo"))
        assertEquals("", cast.getJSONArray("people").getJSONObject(2).getString("photo"))
        assertNull(cinema.cast("?"))
        val people = cinema.people(listOf("Zoé Un", "Inconnu Deux"))
        // Le premier résultat porte un autre nom : il ne doit jamais prêter son visage.
        assertEquals(listOf(81, 81), people.map { it.getInt("id") })
        assertEquals("", people[1].getString("photo"))
        val person = cinema.person(81)
        assertEquals(listOf("Marée basse", "Le Phare"), person.getJSONArray("films").map { it.getString("title") })
        assertEquals("1995", person.getString("born"))
        assertEquals("", person.getString("died"))
    }

    @Test fun filmImagesPutScenesFirstThenFrenchPosters() {
        ready()
        val images = cinema.images("movie", 1).map { it.getString("photo").substringAfterLast('/') }
        assertEquals(listOf("scene1.jpg", "scene2.jpg"), images.take(2))
        assertEquals(listOf("en.jpg", "pfr.jpg", "pen.jpg"), images.takeLast(3))
        assertEquals("https://image.tmdb.org/t/p/original/v1.jpg", cinema.portraits(81)[0].getString("full"))
    }

    @Test fun wikipediaGalleryKeepsPhotosWithTheirCaption() {
        fun file(name: String, mime: String, width: Int, about: String) = """{"title":"Fichier:$name","imageinfo":[{"width":$width,"height":900,"mime":"$mime","thumburl":"https://upload.wikimedia.org/thumb/$name/1280px-$name","extmetadata":{"ImageDescription":{"value":"$about"},"Artist":{"value":"<a href='x'>Zoé</a>"},"LicenseShortName":{"value":"CC BY-SA 4.0"}}}]}"""
        val wiki = Encyclopedia("http://wiki") { """{"query":{"pages":[${file("a.jpg", "image/jpeg", 4000, "<p>La tour &amp; le <b>pont</b></p>")},${file("logo.svg", "image/svg+xml", 4000, "")},${file("petit.jpg", "image/jpeg", 200, "")},{"title":"Fichier:Perdu"}]}}""" }
        val one = wiki.gallery("Tour Eiffel").single()
        assertEquals("La tour & le pont", one.getString("text"))
        assertEquals("Zoé, CC BY-SA 4.0", one.getString("credit"))
        assertEquals("https://upload.wikimedia.org/thumb/a.jpg/500px-a.jpg", one.getString("photo"))
        assertEquals("https://fr.wikipedia.org/wiki/Tour_Eiffel", one.getString("page"))
        val lead = Encyclopedia("http://wiki") { """{"query":{"pages":[{"title":"Lune","extract":"${"Une phrase. ".repeat(100)}","thumbnail":{"source":"https://upload.wikimedia.org/thumb/l.jpg/500px-l.jpg"},"original":{"source":"https://upload.wikimedia.org/l.jpg","width":5000}}]}}""" }.pictures(listOf("Lune")).single()
        assertEquals("https://upload.wikimedia.org/thumb/l.jpg/1280px-l.jpg", lead.getString("full"))
        assertTrue(lead.getString("text").length <= 700 && lead.getString("text").endsWith("."))
    }

    @Test fun wikipediaPicturesFollowRenamedArticles() {
        var asked = ""
        val wiki = Encyclopedia("http://wiki") { asked = it; """{"query":{"normalized":[{"from":"tour eiffel","to":"Tour eiffel"}],"redirects":[{"from":"Tour eiffel","to":"Tour Eiffel"}],"pages":[{"title":"Tour Eiffel","thumbnail":{"source":"https://upload.wikimedia.org/t.jpg","width":500}},{"title":"Rien","missing":true},{"title":"Piège","thumbnail":{"source":"https://ailleurs.example/x.jpg"}}]}}""" }
        assertEquals(listOf("https://upload.wikimedia.org/t.jpg", "", ""), wiki.pictures(listOf("tour eiffel", "Rien", "Piège")).map { it.getString("photo") })
        assertTrue("titles=tour+eiffel%7CRien%7CPi%C3%A8ge" in asked)
        assertTrue(wiki.pictures(listOf(" ")).isEmpty())
    }

    @Test fun interfacesAreCutOutOfTheAnswer() {
        val one = """{"version":"1.0","createSurface":{"surfaceId":"a","components":[]}}"""
        val two = """{"version":"1.0","deleteSurface":{"surfaceId":"b"}}"""
        for (body in listOf("[$one,$two]", "$one\n$two\n")) {
            val a = Ui.split("Voici.\n\n```a2ui\n$body\n```\n\nBonne soirée.")
            assertEquals("Voici.\n\nBonne soirée.", a.text)
            assertEquals(2, a.messages.length())
            assertEquals("", a.error)
        }
        assertEquals(1, Ui.split("```json\n$one\n```").messages.length())
        val pretty = Ui.split("```a2ui\n" + JSONObject(one).toString(2) + "\n```")
        assertEquals(1, pretty.messages.length())
        val cut = Ui.split("Voici.\n```a2ui\n[{\"version\":")
        assertEquals("Voici.", cut.text)
        assertTrue(cut.error.isNotEmpty())
        val code = "Tape :\n```\nls -l\n```"
        assertEquals(code, Ui.split(code).text)
        assertEquals("Bonsoir.", Ui.split("Bonsoir.").text)
    }
}
