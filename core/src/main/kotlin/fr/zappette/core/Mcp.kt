package fr.zappette.core

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/**
 * Serveur MCP sans état. Parle la révision 2026-07-28 (métadonnées dans chaque requête) et les révisions
 * précédentes (poignée de main `initialize`), que beaucoup de clients utilisent encore.
 */
class Mcp(private val tools: Tools, private val version: String) {
    class Reply(val status: Int, val body: JSONObject?)

    /** [header] lit un en-tête HTTP sans tenir compte de la casse. Il est absent en stdio, où rien n'est à recouper. */
    fun handle(body: String, header: ((String) -> String?)? = null): Reply {
        val request = try {
            JSONObject(body)
        } catch (_: JSONException) {
            return Reply(400, error(null, -32700, "JSON invalide"))
        }
        val method = request.optString("method")
        if (method.isEmpty()) return Reply(400, error(request.opt("id"), -32600, "Requête JSON-RPC invalide"))
        val id = request.opt("id") ?: return Reply(202, null)
        val params = request.optJSONObject("params") ?: JSONObject()

        val metaVersion = params.optJSONObject("_meta")?.optString("$META/protocolVersion")?.ifEmpty { null }
        val headerVersion = if (header != null) header("MCP-Protocol-Version") else metaVersion
        val modern = metaVersion != null || headerVersion == MODERN || method == "server/discover"
        return if (modern) modern(id, method, params, metaVersion, headerVersion, header) else legacy(id, method, params)
    }

    private fun modern(id: Any, method: String, params: JSONObject, meta: String?, headerVersion: String?, header: ((String) -> String?)?): Reply {
        fun mismatch(name: String) = Reply(400, error(id, -32020, "En-tête $name absent ou différent du corps de la requête"))
        if (headerVersion == null || headerVersion != meta) return mismatch("MCP-Protocol-Version")
        if (headerVersion != MODERN) {
            val data = JSONObject().put("supported", JSONArray(listOf(MODERN) + LEGACY)).put("requested", headerVersion)
            return Reply(400, error(id, -32022, "Unsupported protocol version", data))
        }
        if (header != null) {
            if (header("Mcp-Method") != method) return mismatch("Mcp-Method")
            if (method == "tools/call" && decodeHeader(header("Mcp-Name")) != params.optString("name")) return mismatch("Mcp-Name")
        }

        return when (method) {
            "server/discover" -> ok(id, cacheable().put("supportedVersions", JSONArray(listOf(MODERN) + LEGACY)).put("capabilities", capabilities())
                .put("instructions", INSTRUCTIONS).put("_meta", JSONObject().put("$META/serverInfo", serverInfo())))
            "tools/list" -> ok(id, cacheable().put("tools", toolList()))
            "tools/call" -> call(id, params)
            else -> Reply(404, error(id, -32601, "Méthode inconnue : $method"))
        }
    }

    private fun legacy(id: Any, method: String, params: JSONObject): Reply = when (method) {
        "initialize" -> {
            val asked = params.optString("protocolVersion")
            ok(id, JSONObject().put("protocolVersion", if (asked in LEGACY) asked else LEGACY.first()).put("capabilities", capabilities())
                .put("serverInfo", serverInfo()).put("instructions", INSTRUCTIONS))
        }
        "ping" -> ok(id, JSONObject())
        "tools/list" -> ok(id, JSONObject().put("tools", toolList()))
        "tools/call" -> call(id, params)
        else -> Reply(200, error(id, -32601, "Méthode inconnue : $method"))
    }

    private fun call(id: Any, params: JSONObject): Reply {
        val name = params.optString("name")
        if (tools.all.none { it.name == name }) return Reply(200, error(id, -32602, "Outil inconnu : $name"))
        var failed = false
        val text = try {
            tools.call(name, params.optJSONObject("arguments") ?: JSONObject())
        } catch (e: Exception) {
            failed = true
            (e as? TvException)?.message ?: "Erreur : ${e.message}"
        }
        val content = JSONArray().put(
            if (text.startsWith(Tools.IMAGE)) JSONObject().put("type", "image").put("mimeType", "image/jpeg").put("data", text.removePrefix(Tools.IMAGE))
            else JSONObject().put("type", "text").put("text", text),
        )
        return ok(id, JSONObject().put("resultType", "complete").put("content", content).put("isError", failed))
    }

    private fun toolList() = tools.all.toJson {
        put("name", it.name).put("title", it.title).put("description", it.description).put("inputSchema", it.schema)
            .put("annotations", JSONObject().put("readOnlyHint", it.readOnly).put("destructiveHint", false).put("openWorldHint", false))
    }

    private fun cacheable() = JSONObject().put("resultType", "complete").put("ttlMs", 300_000).put("cacheScope", "private")
    private fun capabilities() = JSONObject().put("tools", JSONObject())
    private fun serverInfo() = JSONObject().put("name", "zappette").put("title", "Zappette").put("version", version)
    private fun ok(id: Any, result: JSONObject) = Reply(200, JSONObject().put("jsonrpc", "2.0").put("id", id).put("result", result))

    private fun error(id: Any?, code: Int, message: String, data: JSONObject? = null): JSONObject {
        val error = JSONObject().put("code", code).put("message", message)
        if (data != null) error.put("data", data)
        return JSONObject().put("jsonrpc", "2.0").put("id", id ?: JSONObject.NULL).put("error", error)
    }

    private fun decodeHeader(value: String?): String? {
        if (value == null || !value.startsWith("=?base64?") || !value.endsWith("?=")) return value
        return try { String(decode64(value.removePrefix("=?base64?").removeSuffix("?=")), Charsets.UTF_8) } catch (_: Exception) { null }
    }

    private companion object {
        const val META = "io.modelcontextprotocol"
        const val MODERN = "2026-07-28"
        val LEGACY = listOf("2025-11-25", "2025-06-18", "2025-03-26")
        const val INSTRUCTIONS =
            "Commande la TV du salon. Appelle tv_status pour connaître les chaînes, applis et radios disponibles avant d'en choisir une dont tu n'es pas sûr."
    }
}
