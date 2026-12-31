package fr.zappette.core

/** Un élément affiché par la TV, tel que l'accessibilité d'Android le décrit. */
class Node(
    val parent: Node?, val text: String, val description: String, val id: String, val flags: Set<String>,
    val left: Int, val top: Int, val right: Int, val bottom: Int,
) {
    val children = ArrayList<Node>()
    val x get() = (left + right) / 2
    val y get() = (top + bottom) / 2
    val visible get() = right > left && bottom > top
    val focused get() = "focused" in flags
    val label get() = text.ifEmpty { description }

    fun all(): List<Node> = listOf(this) + children.flatMap { it.all() }

    /** Un bouton porte souvent son nom sur un enfant. */
    val name: String get() = all().firstOrNull { it.label.isNotEmpty() }?.label.orEmpty()

    /** Ce qui réagit vraiment quand on touche cet élément. */
    val button: Node get() = generateSequence(this) { it.parent }.firstOrNull { "clickable" in it.flags && "disabled" !in it.flags && it.visible } ?: this
}

/** Une lecture de l'écran : la fenêtre au premier plan et ses éléments. */
class Screen(val window: String, val nodes: List<Node>) {
    val labels: List<Node> = nodes.filter { it.label.isNotEmpty() && it.visible }
    val focus: Node? = nodes.lastOrNull { it.focused && it.visible }
    val focusName: String get() = focus?.name.orEmpty()

    /** Pour comparer deux lectures : tout ce qui compte, sélection comprise. */
    val content: String by lazy { window + labels.joinToString("\n", "\n") { it.label + it.flags.filter { f -> f == "checked" || f == "selected" } } }

    fun has(label: String) = labels.any { it.matches(label) }
    fun find(label: String) = nodes.firstOrNull { it.visible && it.id.isNotEmpty() && (it.id == label || it.id.endsWith(":id/$label")) } ?: labels.firstOrNull { it.matches(label) }
    fun matching(label: String) = labels.filter { it.matches(label) }

    fun describe(node: Node): String {
        val button = node.button
        val flags = node.flags + button.flags
        val marks = listOfNotNull(
            "surligné".takeIf { focus != null && (button === focus || node === focus) },
            "sélectionné".takeIf { "selected" in flags },
            if ("checkable" in flags) (if ("checked" in flags) "coché" else "décoché") else null,
            "inactif".takeIf { "disabled" in flags },
        )
        return node.label + if (marks.isEmpty()) "" else marks.joinToString(", ", " [", "]")
    }

    companion object {
        private val MARKS = Regex(" \\[(?:surligné|sélectionné|coché|décoché|inactif)(?:, \\w+)*]$")
        fun plain(text: String) = text.replace(MARKS, "").replace(Regex("[\\s\\u00A0\\u202F]+"), " ").trim()
        private fun Node.matches(label: String) = same(text, label) || same(description, label)
        fun same(a: String, b: String): Boolean {
            val x = plain(a)
            val y = plain(b)
            if (x.isEmpty() || y.isEmpty()) return false
            val wanted = normalize(y)
            return x.equals(y, ignoreCase = true) || wanted.isNotEmpty() && normalize(x) == wanted
        }

        fun parse(output: String): Screen {
            val window = Regex("([\\w.]+/[\\w.$]+)\\}").find(output.lineSequence().firstOrNull { "mCurrentFocus" in it }.orEmpty())?.groupValues?.get(1).orEmpty()
            val nodes = ArrayList<Node>()
            var parent: Node? = null
            for (tag in TAG.findAll(output)) {
                if (tag.value == "</node>") { parent = parent?.parent; continue }
                val a = ATTRIBUTE.findAll(tag.value).associate { it.groupValues[1] to it.groupValues[2] }
                val box = BOUNDS.matchEntire(a["bounds"].orEmpty())?.groupValues?.drop(1)?.map { it.toIntOrNull() ?: 0 } ?: listOf(0, 0, 0, 0)
                val flags = HashSet<String>()
                for (f in listOf("focused", "selected", "checked", "checkable", "clickable")) if (a[f] == "true") flags += f
                if (a["enabled"] == "false") flags += "disabled"
                val secret = a["password"] == "true"
                val node = Node(parent, if (secret) "" else clean(a["text"]), if (secret) "" else clean(a["content-desc"]), a["resource-id"].orEmpty(), flags, box[0], box[1], box[2], box[3])
                parent?.children?.add(node)
                nodes += node
                if (!tag.value.endsWith("/>")) parent = node
            }
            return Screen(window, nodes)
        }

        private val TAG = Regex("<node\\b[^>]*>|</node>")
        private val ATTRIBUTE = Regex("([\\w-]+)=\"([^\"]*)\"")
        private val BOUNDS = Regex("\\[(-?\\d+),(-?\\d+)]\\[(-?\\d+),(-?\\d+)]")

        // Deux fois : OQEE donne des textes déjà échappés.
        private fun clean(text: String?) = unescape(unescape(text.orEmpty())).replace(Regex("<br ?/?>"), " ").trim()

        private fun unescape(text: String) = Regex("&(#x?[0-9A-Fa-f]+|amp|lt|gt|quot|apos|nbsp);").replace(text) { m ->
            when (val name = m.groupValues[1]) {
                "amp" -> "&"; "lt" -> "<"; "gt" -> ">"; "quot" -> "\""; "apos" -> "'"; "nbsp" -> " "
                else -> (if (name.startsWith("#x")) name.drop(2).toIntOrNull(16) else name.drop(1).toIntOrNull())
                    ?.takeIf(Character::isValidCodePoint)?.let { String(Character.toChars(it)) } ?: ""
            }
        }
    }
}

/** Les yeux et les mains : lire l'écran, appuyer, vérifier. Une action au résultat inconnu n'est jamais répétée. */
class Hands(private val shell: (String) -> String, val sleep: (Long) -> Unit) {
    fun look(): Screen {
        repeat(3) { attempt ->
            val screen = Screen.parse(shell(READ))
            // Pendant une animation, la TV ne rend parfois rien : relire ne coûte rien, contrairement à agir deux fois.
            if (screen.nodes.isNotEmpty() || attempt == 2 || "PlayerActivity" in screen.window) return screen
            sleep(400)
        }
        error("jamais atteint")
    }

    fun window(): String = Screen.parse(shell("dumpsys window | grep -m1 mCurrentFocus")).window

    fun press(vararg keys: TvKey) = send(keys.map { it.code })
    fun press(key: TvKey, times: Int) = send(List(times) { key.code })
    private fun send(codes: List<Int>) = codes.chunked(40).forEach { shell("input keyevent ${it.joinToString(" ")}") }

    fun tap(node: Node) = node.button.let { shell("input tap ${it.x} ${it.y}") }

    /** Attend que l'écran convienne. Rend la dernière lecture, convenable ou non. */
    fun await(tries: Int, pause: Long, wanted: (Screen) -> Boolean): Screen {
        var screen = look()
        repeat(tries - 1) {
            if (wanted(screen)) return screen
            sleep(pause)
            screen = look()
        }
        return screen
    }

    /** Active un élément au toucher. Certaines applis ne font d'abord que le surligner : OK termine alors le geste. */
    fun activate(before: Screen, node: Node): Screen {
        tap(node)
        sleep(1200)
        val after = look()
        if (after.content != before.content || before.focusName == after.focusName || !Screen.same(after.focusName, node.button.name)) return after
        press(TvKey.OK)
        sleep(1200)
        return look()
    }

    /** Amène la sélection sur un élément avec les flèches, en vérifiant chaque pas. */
    fun focus(label: String, occurrence: Int = 1): Screen {
        var screen = look()
        val seen = HashSet<String>()
        repeat(MOVES) {
            val target = screen.matching(label).getOrNull(occurrence - 1)?.button ?: throw TvException("« $label » n'est pas à l'écran.")
            val from = screen.focus ?: throw TvException("Aucun élément n'est surligné : les flèches ne mèneraient nulle part.")
            if (from === target || target in from.all() || from in target.all()) return screen
            val sameRow = target.top < from.bottom && target.bottom > from.top
            val sameColumn = target.left < from.right && target.right > from.left
            val vertical = if (target.y > from.y) TvKey.DOWN else TvKey.UP
            val horizontal = if (target.x > from.x) TvKey.RIGHT else TvKey.LEFT
            val keys = if (sameRow) listOf(horizontal, vertical) else if (sameColumn) listOf(vertical, horizontal) else listOf(vertical, horizontal)
            val place = "${from.name}@${from.x},${from.y}"
            val key = keys.firstOrNull { seen.add("$place $it") } ?: throw TvException("Les flèches ne mènent pas à « $label ». Sélection actuelle : « ${from.name} ».")
            press(key)
            sleep(350)
            screen = look()
        }
        throw TvException("« $label » est trop loin pour les flèches. Sélection actuelle : « ${screen.focusName} ».")
    }

    /** Son de cette appli sur la TV : true s'il est en cours, false s'il est en pause, null si la TV n'en dit rien. */
    fun sounding(pkg: String): Boolean? {
        val out = shell("cmd package list packages -U $pkg; dumpsys audio | grep '^ *AudioPlaybackConfiguration '")
        val uid = Regex("package:${Regex.escape(pkg)} uid:(\\d+)").find(out)?.groupValues?.get(1) ?: return null
        val states = out.lineSequence().filter { "usage=USAGE_MEDIA " in it || "usage=USAGE_MEDIA" == it.substringAfterLast(' ') }
            .mapNotNull { Regex("u/pid:(\\d+)/\\d+.*?state:(\\w+)").find(it)?.destructured }.filter { (u, _) -> u == uid }.map { (_, s) -> s }.toList()
        return if ("started" in states) true else if (states.isNotEmpty() && states.all { it == "paused" }) false else null
    }

    companion object {
        private const val MOVES = 12
        private const val FILE = "/data/local/tmp/zappette.xml"

        /** Une seule appli à la fois peut lire l'écran : si l'aide du projet AndroidTv tient la place, elle la rend et revient à la demande. */
        const val READ = "dumpsys window | grep -m1 mCurrentFocus; rm -f $FILE; uiautomator dump $FILE >/dev/null 2>&1; " +
            "[ -s $FILE ] || { pkill -f 'Fast[D]ump' && sleep 1 && uiautomator dump $FILE >/dev/null 2>&1; }; cat $FILE 2>/dev/null; rm -f $FILE"
    }
}
