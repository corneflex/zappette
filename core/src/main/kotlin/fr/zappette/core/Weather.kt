package fr.zappette.core

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.net.URLEncoder

/** Weather from Open-Meteo: free for personal use, without an account or key. */
class Weather(private val api: String, private val search: String) {
    class City(val name: String, val region: String, val latitude: Double, val longitude: Double)

    fun find(name: String): City? {
        val root = get("$search?name=${URLEncoder.encode(name.trim(), "UTF-8")}&count=1&language=fr&format=json")
        val o = root.optJSONArray("results")?.optJSONObject(0) ?: return null
        return City(o.getString("name"), o.optString("admin1"), o.getDouble("latitude"), o.getDouble("longitude"))
    }

    /** Times given in the place's time zone, in the form "2026-12-30T09:00". */
    fun at(latitude: Double, longitude: Double): JSONObject = parse(
        get(
            "$api?latitude=$latitude&longitude=$longitude&timezone=auto&forecast_days=8" +
                "&current=temperature_2m,apparent_temperature,relative_humidity_2m,weather_code,is_day,wind_speed_10m" +
                "&hourly=temperature_2m,weather_code,precipitation_probability,is_day" +
                "&daily=weather_code,temperature_2m_max,temperature_2m_min,precipitation_probability_max,sunrise,sunset",
        ),
    )

    private fun get(address: String): JSONObject = try {
        val r = http(address)
        if (r.status != 200) throw IOException("HTTP ${r.status}")
        JSONObject(r.text)
    } catch (e: IOException) {
        throw TvException("La météo est inaccessible pour le moment.", e)
    } catch (e: JSONException) {
        throw TvException("La réponse de la météo est illisible.", e)
    }

    companion object {
        fun parse(root: JSONObject): JSONObject {
            val now = root.getJSONObject("current")
            val time = now.getString("time")
            val h = root.getJSONObject("hourly")
            val hours = h.getJSONArray("time")
            val first = (0 until hours.length()).firstOrNull { hours.getString(it).take(13) >= time.take(13) } ?: 0
            val list = JSONArray()
            // From now to the end of the week: choosing a day shows its own hours.
            for (i in first until minOf(first + 7 * 24, hours.length())) list.put(
                JSONObject().put("time", hours.getString(i)).put("temp", number(h, "temperature_2m", i)).put("code", number(h, "weather_code", i))
                    .put("rain", number(h, "precipitation_probability", i)).put("day", number(h, "is_day", i) == 1),
            )
            val d = root.getJSONObject("daily")
            val dates = d.getJSONArray("time")
            val days = JSONArray()
            for (i in 0 until minOf(7, dates.length())) days.put(
                JSONObject().put("date", dates.getString(i)).put("code", number(d, "weather_code", i)).put("max", number(d, "temperature_2m_max", i))
                    .put("min", number(d, "temperature_2m_min", i)).put("rain", number(d, "precipitation_probability_max", i))
                    .put("sunrise", d.getJSONArray("sunrise").optString(i).substringAfter('T')).put("sunset", d.getJSONArray("sunset").optString(i).substringAfter('T')),
            )
            return JSONObject().put("time", time).put("temp", Math.round(now.getDouble("temperature_2m")).toInt()).put("feels", Math.round(now.optDouble("apparent_temperature", now.getDouble("temperature_2m"))).toInt())
                .put("humidity", now.optInt("relative_humidity_2m")).put("wind", Math.round(now.optDouble("wind_speed_10m", 0.0)).toInt())
                .put("code", now.optInt("weather_code")).put("day", now.optInt("is_day", 1) == 1).put("hours", list).put("days", days)
        }

        /** A missing value, common at the end of forecasts, is 0. */
        private fun number(o: JSONObject, key: String, i: Int): Int = o.optJSONArray(key)?.optDouble(i, 0.0)?.let { Math.round(it).toInt() } ?: 0
    }
}
