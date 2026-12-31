package fr.zappette.core

/**
 * Ce que l'on sait d'OQEE (Free TV) : ses liens directs vers les chaînes, et comment lire celle qui est à l'écran.
 * Les identifiants viennent de https://api.oqee.net/api/v6/service_plan, relevé le 28/12/2026. Aucun n'est le numéro de la chaîne.
 */
object Oqee {
    val PACKAGES = setOf("net.oqee.androidtv.store", "net.oqee.androidtv")

    /** [link] sert dans les liens (channel_id), [service] dans le flux Freebox (streams.rash), que certaines chaînes n'ont pas. */
    private data class Ids(val link: Int, val service: Int? = null)

    /** Identifiant dans les liens d'une chaîne connue par son nom. */
    fun id(name: String): Int? = CHANNELS[normalize(name)]?.link

    fun link(channel: Channel): String? =
        (if (channel.link > 0) channel.link else id(channel.name))?.let { "https://oq.ee/channel/$it/play" }

    /**
     * Premier plan de la TV, puis journal d'OQEE des 12 dernières secondes : le lecteur y écrit toutes les 10 s le flux qu'il lit.
     * Mesuré à 0,3 s. Aucune touche n'est envoyée.
     */
    const val LOOK = "dumpsys window | grep -m1 mCurrentFocus; logcat -d -v time " +
        "-T \"\$(date -d @\$((\$(date +%s)-12)) '+%m-%d %H:%M:%S.000')\" FbxRtspDataSource:D '*:S'"

    /** Chaîne lue dans la sortie de [LOOK], ou null si le lecteur n'est pas au premier plan ou ne le dit pas. */
    fun onScreen(output: String, channels: List<Channel>): Channel? {
        val focus = output.lineSequence().firstOrNull { "mCurrentFocus" in it }.orEmpty()
        // Dans son menu, OQEE garde un aperçu de la dernière chaîne : ce n'est pas elle que l'on regarde.
        if ("net.oqee." !in focus || "PlayerActivity" !in focus) return null
        val service = SERVICE.findAll(output).lastOrNull()?.groupValues?.get(1)?.toIntOrNull() ?: return null
        return channels.firstOrNull { (if (it.link > 0) it.service else CHANNELS[normalize(it.name)]?.service) == service }
    }

    private val SERVICE = Regex("fbxtv_pub/stream\\?\\S*?\\bservice=(\\d+)")

    // Par nom et non par numéro : la personne peut renuméroter ses chaînes.
    private val CHANNELS = mapOf(
        "TF1" to Ids(536, 1389), "France 2" to Ids(270, 1390), "France 3" to Ids(271, 1391), "France 4" to Ids(412, 1402),
        "France 5" to Ids(272, 1393), "M6" to Ids(537, 1394), "Arte" to Ids(273, 1395), "LCP" to Ids(294, 1401),
        "W9" to Ids(409, 1397), "TMC" to Ids(517, 1398), "TFX" to Ids(410, 1399), "Gulli" to Ids(557, 1406),
        "BFM TV" to Ids(429, 1403), "CNews" to Ids(559, 1404), "LCI" to Ids(107, 1414), "franceinfo" to Ids(124, 1415),
        "CStar" to Ids(558, 1405), "T18" to Ids(1304, 1763), "NOVO19" to Ids(1333, 1805), "TF1 Séries Films" to Ids(843, 1408),
        "L'Équipe" to Ids(844, 1409), "6ter" to Ids(845, 1410), "RMC Story" to Ids(846, 1411),
        "RMC Découverte" to Ids(847, 1412), "RMC Life" to Ids(848, 1413), "TV5 Monde" to Ids(275),
        "Paris Première" to Ids(282, 1416), "RTL9" to Ids(279, 1417), "RMC Sport 1" to Ids(1487), "Free Ciné" to Ids(1126),
        "HBO Max" to Ids(1277), "Eurosport 1" to Ids(150), "beIN Sports 1" to Ids(817, 1418),
        "beIN Sports 2" to Ids(821, 1419), "beIN Sports 3" to Ids(822, 1420), "Ligue 1+" to Ids(1327, 1786),
        "Canal+" to Ids(403, 1392), "Canal+ Sport 360" to Ids(1101, 1563), "Canal+ Foot" to Ids(1100, 1564),
        "Canal+ Sport" to Ids(614), "Canal+ Box Office" to Ids(1164),
    ).mapKeys { normalize(it.key) }
}
