package fr.zappette.core

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/**
 * Interfaces composées par l'IA, à la norme A2UI 1.0 de Google (https://a2ui.org). L'IA les écrit dans un bloc à la fin
 * de sa réponse, le téléphone les dessine avec ses propres composants : aucun code de l'IA n'est exécuté.
 */
object Ui {
    const val VERSION = "1.0"
    const val BASIC = "https://a2ui.org/specification/v1_0/catalogs/basic/catalog.json"
    /** Composants de Zappette, en plus de ceux de Google. Décrits dans a2ui/catalog.json. */
    const val CATALOG = "urn:zappette:a2ui:v1"
    private const val MAX_BLOCK = 60_000
    private const val MAX_MESSAGES = 40

    /** Ajouté à une question quand le téléphone sait dessiner une interface : un Mac plus ancien ignore cette note. */
    const val READY = "\n\n[Galeries possibles] [Interface A2UI $VERSION possible]"

    class Answer(val text: String, val messages: JSONArray, val error: String)

    private val FENCE = Regex("```[ \\t]*(a2ui|jsonl?)?[^\\n`]*\\n(.*?)(?:```|\\z)", RegexOption.DOT_MATCHES_ALL)

    /** Sépare le texte à lire des messages A2UI : un tableau JSON, ou un message par ligne. */
    fun split(answer: String): Answer {
        val messages = JSONArray()
        var error = ""
        val text = FENCE.replace(answer) { m ->
            val body = m.groupValues[2].trim()
            if (m.groupValues[1] != "a2ui" && !("\"version\"" in body && ("\"createSurface\"" in body || "\"update" in body))) return@replace m.value
            try {
                if (body.length > MAX_BLOCK) throw JSONException("Interface trop longue.")
                val found = parse(body)
                if (found.length() + messages.length() > MAX_MESSAGES) throw JSONException("Trop de messages.")
                for (i in 0 until found.length()) messages.put(found.getJSONObject(i))
            } catch (e: JSONException) {
                error = "JSON illisible : " + e.message.orEmpty().take(160)
            }
            ""
        }.replace(Regex("\\n{3,}"), "\n\n").trim()
        return Answer(text, messages, error)
    }

    private fun parse(body: String): JSONArray = when {
        body.startsWith("[") -> JSONArray(body)
        else -> try {
            // Un message par ligne, ou un seul message sur plusieurs lignes.
            JSONArray().also { all -> body.lines().filter { it.isNotBlank() }.forEach { all.put(JSONObject(it)) } }
        } catch (e: JSONException) {
            JSONArray().put(JSONObject(body))
        }
    }

    /** Ce que l'IA doit savoir pour composer. Commun au Mac et à la clé API. */
    const val RULES =
        "INTERFACES. Quand le message de la personne finit par « [Interface A2UI 1.0 possible] », tu peux ajouter à ta réponse une interface que son téléphone dessine. " +
            "Fais-le quand elle aide vraiment : images, personnes, choix, comparaison, réglages, étapes, formulaire, ou si on te le demande. Pas pour une réponse simple ni un ordre exécuté. Sans cette note, n'en écris jamais. " +
            "Écris d'abord une ou deux phrases, puis un seul bloc qui commence par ```a2ui et finit par ``` : un tableau JSON de messages A2UI 1.0. N'en parle pas et ne répète pas son contenu dans le texte. " +
            "Exemple, « des images des acteurs de Dune » :\n" +
            "```a2ui\n[{\"version\":\"1.0\",\"createSurface\":{\"surfaceId\":\"dune-acteurs\",\"catalogId\":\"$CATALOG\",\"components\":[" +
            "{\"id\":\"root\",\"component\":\"People\",\"film\":\"Dune (2021)\"}]}}]\n```\n" +
            "Exemple, un choix avec réglage :\n" +
            "```a2ui\n[{\"version\":\"1.0\",\"createSurface\":{\"surfaceId\":\"soiree\",\"catalogId\":\"$CATALOG\",\"dataModel\":{\"envie\":[\"rire\"],\"duree\":100},\"components\":[" +
            "{\"id\":\"root\",\"component\":\"Card\",\"child\":\"col\"},{\"id\":\"col\",\"component\":\"Column\",\"children\":[\"titre\",\"envie\",\"duree\",\"ok\"]}," +
            "{\"id\":\"titre\",\"component\":\"Text\",\"text\":\"## Ta soirée\"}," +
            "{\"id\":\"envie\",\"component\":\"ChoicePicker\",\"label\":\"Envie de\",\"variant\":\"mutuallyExclusive\",\"displayStyle\":\"chips\",\"options\":[{\"label\":\"Rire\",\"value\":\"rire\"},{\"label\":\"Frissonner\",\"value\":\"peur\"}],\"value\":{\"@path\":\"/envie\"}}," +
            "{\"id\":\"duree\",\"component\":\"Slider\",\"label\":\"Durée maximale (min)\",\"min\":60,\"max\":180,\"value\":{\"@path\":\"/duree\"}}," +
            "{\"id\":\"ok\",\"component\":\"Button\",\"variant\":\"primary\",\"child\":\"okt\",\"action\":{\"event\":{\"name\":\"chercher\",\"userMessage\":\"Trouve-moi un film\",\"context\":{\"envie\":{\"@path\":\"/envie\"},\"duree\":{\"@path\":\"/duree\"}}}}}," +
            "{\"id\":\"okt\",\"component\":\"Text\",\"text\":\"Trouver un film\"}]}}]\n```\n" +
            "Règles : liste plate de composants reliés par leurs id, un composant d'id root, surfaceId nouveau à chaque interface ; pour changer une interface déjà affichée, updateComponents ou updateDataModel avec son surfaceId. " +
            "Composants de base : Text (text, un peu de Markdown, variant caption), Image (url, description, variant avatar, smallFeature, mediumFeature, largeFeature ou header), Icon (name), Video, AudioPlayer, Row et Column (children, justify, align), List (direction), Card (child), Tabs (tabs : title, child), Modal (trigger, content), Divider, Button (child, variant, action), TextField, CheckBox, ChoicePicker, Slider, DateTimeInput. " +
            "children est une liste d'id, ou {\"componentId\":…,\"path\":…} pour répéter un modèle sur une liste de données. Une valeur liée s'écrit {\"@path\":\"/…\"}. Du texte avec des données : {\"@call\":\"formatString\",\"args\":{\"value\":\"Durée : \${/duree} min\"}}. " +
            "Composants de Zappette, à préférer car le téléphone trouve lui-même les images : " +
            "People (film : « Titre (année) » pour toute la distribution, ou names : liste de noms) pour les acteurs et toute personne ; " +
            "Pictures (subjects : titres d'articles de Wikipédia en français) pour un lieu, un animal, un monument, une œuvre ; " +
            "Gallery, seulement si le message contient « [Galeries possibles] », pour plusieurs images d'un même sujet : film (« Titre (année) » : ses scènes et affiches), person (un nom) ou subject (un article de Wikipédia) ; " +
            "ou images : liste de {url, title, description} ; layout : carousel, grid ou slideshow (défile seul) ; actions : liste de {label, action} pour ajouter tes boutons à chaque image, dont l'image arrive dans context.image. " +
            "Toute image s'ouvre en plein écran avec descriptif, diaporama, fiche et envoi sur la TV : n'ajoute pas de boutons pour cela. " +
            "Films (titles : liste de « Titre (année) ») ; Videos (videos : liste de {title, url YouTube}) ; Channels (channels : noms ou numéros de ses chaînes) ; Lights (names : lampes ou pièces, vide pour toutes), déjà réglables. " +
            "Une adresse d'Image n'est affichée que depuis upload.wikimedia.org, image.tmdb.org ou i.ytimg.com, et seulement si tu l'as vraiment lue sur le web : n'en invente jamais. " +
            "Un bouton porte soit un event, qui te revient avec son context et ses données, soit un functionCall fait aussitôt par le téléphone : " +
            "tune {channel}, playVideo {url}, openFilm {title}, openApp {name}, pressKey {key : PLAY_PAUSE, REWIND, FORWARD, STOP, MUTE, VOLUME_UP, VOLUME_DOWN, CHANNEL_UP, CHANNEL_DOWN, HOME, BACK}, " +
            "setLights {target : lampe ou pièce, on, bright 1-100, warmth 0-100, hue 0-359, saturation 0-100, mood : normal, dim, read, night, disco, cycle, sunset ou ocean}, openUrl {url}. " +
            "Un functionCall s'écrit {\"functionCall\":{\"@call\":\"tune\",\"args\":{\"channel\":\"Arte\"}}}. Jamais de bouton pour acheter, louer ou s'abonner, jamais de champ pour un mot de passe ou un code. " +
            "« [Action A2UI : …] » dans un message veut dire que la personne a touché un bouton de ton interface : réponds à cette action. « [Erreur A2UI : …] » signale que ta dernière interface ne s'est pas affichée : corrige-la si elle sert encore. "
}
