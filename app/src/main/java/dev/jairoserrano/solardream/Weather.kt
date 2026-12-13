package dev.jairoserrano.solardream

import org.json.JSONObject
import java.net.URI
import java.net.URLEncoder
import java.util.Locale
import javax.net.ssl.HttpsURLConnection

internal fun fetchJson(url: String, token: String? = null) = JSONObject(fetchText(url, token))

internal fun fetchText(url: String, token: String?): String {
    val conn = URI(url).toURL().openConnection() as HttpsURLConnection
    try {
        conn.instanceFollowRedirects = false
        conn.connectTimeout = 4000
        conn.readTimeout = 5000
        conn.useCaches = false
        if (token != null) conn.setRequestProperty("Authorization", "Bearer $token")
        check(conn.responseCode == 200) { "HTTP ${conn.responseCode}" }
        return conn.inputStream.bufferedReader().use {
            val body = StringBuilder()
            val buf = CharArray(8192)
            while (true) {
                val count = it.read(buf)
                if (count < 0) break
                require(body.length + count <= 6_000_000)
                body.append(buf, 0, count)
            }
            body.toString() }
    } finally { conn.disconnect() }
}

data class City(val name: String, val lat: Double, val lon: Double)
data class SolarHour(val start: Long, val radiation: Int, val temp: Int, val rain: Int?) {
    fun estimate(kwp: Double): Double? = if (kwp <= 0) null else kwp * radiation / 1000 * 0.8
}
data class Weather(val city: String, val temp: Int, val code: Int, val cloud: Int, val day: Boolean,
    val feels: Int? = null, val humidity: Int? = null, val wind: Int? = null,
    val sunrise: Long? = null, val sunset: Long? = null, val hours: List<SolarHour> = emptyList(),
    val zone: String = java.time.ZoneId.systemDefault().id,
) {
    fun next(now: Long) = hours.filter { it.start >= now && it.start < now + 86400 }
    fun best(now: Long) = next(now).maxByOrNull { it.radiation }?.takeIf { it.radiation > 0 }
    fun sun(now: Long): Float? {
        val a = sunrise ?: return null
        val b = sunset ?: return null
        if (b <= a || now !in a..b) return null
        return (now - a).toFloat() / (b - a)
    }
    val wet get() = code in 51..67 || code in 80..82 || code >= 95
    fun condition(es: Boolean): String = when (code) {
        0, 1 -> if (es) "Despejado" else "Clear"
        2 -> if (es) "Parcialmente nublado" else "Partly cloudy"
        3 -> if (es) "Nublado" else "Overcast"
        45, 48 -> if (es) "Niebla" else "Fog"
        in 51..57 -> if (es) "Llovizna" else "Drizzle"
        in 61..67, in 80..82 -> if (es) "Lluvia" else "Rain"
        in 71..77, 85, 86 -> if (es) "Nieve" else "Snow"
        in 95..99 -> if (es) "Tormenta" else "Thunderstorm"
        else -> "—"
    }
}

object WeatherSource {
    fun search(query: String): List<City> {
        val name = URLEncoder.encode(query.trim(), "UTF-8")
        val lang = if (Locale.getDefault().language == "es") "es" else "en"
        val rows = fetchJson("https://geocoding-api.open-meteo.com/v1/search?name=$name&count=6&language=$lang")
            .optJSONArray("results") ?: return emptyList()
        return (0 until rows.length()).map {
            val r = rows.getJSONObject(it)
            City(listOf(r.getString("name"), r.optString("admin1"), r.optString("country_code"))
                .filter { v -> v.isNotBlank() }.distinct().joinToString(", "), r.getDouble("latitude"), r.getDouble("longitude"))
        }
    }

    fun current(city: City): Weather {
        val response = fetchJson("https://api.open-meteo.com/v1/forecast?latitude=${city.lat}&longitude=${city.lon}" +
            "&current=temperature_2m,weather_code,cloud_cover,is_day,relative_humidity_2m,apparent_temperature,wind_speed_10m" +
            "&hourly=shortwave_radiation,temperature_2m,precipitation_probability" +
            "&daily=sunrise,sunset&timezone=auto&timeformat=unixtime&forecast_days=3")
        val r = response.getJSONObject("current")
        val h = response.getJSONObject("hourly")
        val daily = response.getJSONObject("daily")
        fun solar(k: String) = daily.optJSONArray(k)?.optLong(0)?.takeIf { it > 0 }
        val times = h.getJSONArray("time")
        val hours = (0 until times.length()).mapNotNull { i ->
            val radiation = h.getJSONArray("shortwave_radiation").optInt(i,-1)
            if (radiation < 0 || h.getJSONArray("temperature_2m").isNull(i)) null
            else SolarHour(times.getLong(i) - 3600, radiation, h.getJSONArray("temperature_2m").getInt(i),
                h.getJSONArray("precipitation_probability").optInt(i,-1).takeIf { it in 0..100 })
        }
        fun metric(key: String) = r.optDouble(key).takeIf { it.isFinite() }?.let { Math.round(it).toInt() }
        return Weather(city.name.substringBefore(','), requireNotNull(metric("temperature_2m")),
            r.getInt("weather_code"), r.getInt("cloud_cover"), r.getInt("is_day") == 1,
            metric("apparent_temperature"), metric("relative_humidity_2m"), metric("wind_speed_10m"),
            solar("sunrise"), solar("sunset"), hours, response.getString("timezone"))
    }
}
