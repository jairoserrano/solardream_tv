package dev.jairoserrano.solardream

import android.content.Context
import dev.jairoserrano.solardream.model.Site
import android.provider.Settings

/**
 * Gestiona la dirección IP y el tipo de inversor/pasarela solar.
 *
 * Prioridad de resolución:
 * 1. Preferencias locales de la aplicación (configurables desde la UI en la TV).
 * 2. Ajuste global del sistema (solardream_dtu_host vía ADB).
 * 3. Dirección predeterminada (192.168.88.16).
 */
object DtuSettings {
    const val DEFAULT_HOST = "192.168.88.16"
    const val TYPE_AUTO = "AUTO"
    private const val KEY = "solardream_dtu_host"
    private const val PREFS_NAME = "solardream_settings"
    private const val PREF_HOST_KEY = "dtu_host"
    private const val PREF_TYPE_KEY = "inverter_type"

    fun host(context: Context): String {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.getString(PREF_HOST_KEY, null)?.takeIf { it.isNotBlank() }?.let { return it }

        return runCatching {
            Settings.Global.getString(context.contentResolver, KEY)
        }.getOrNull()?.takeIf { it.isNotBlank() } ?: DEFAULT_HOST
    }

    fun setHost(context: Context, host: String) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().putString(PREF_HOST_KEY, host.trim()).apply()
    }

    fun inverterType(context: Context): String {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getString(PREF_TYPE_KEY, TYPE_AUTO) ?: TYPE_AUTO
    }

    fun setInverterType(context: Context, type: String) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().putString(PREF_TYPE_KEY, type.trim().uppercase()).apply()
    }

    private fun prefs(c: Context) = c.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    fun mode(c: Context) = prefs(c).getInt("mode", 0).coerceIn(0, 3)
    fun mode(c: Context, value: Int) = prefs(c).edit().putInt("mode", value).apply()
    fun theme(c: Context) = prefs(c).getInt("theme", 0).coerceIn(0, 2)
    fun theme(c: Context, value: Int) = prefs(c).edit().putInt("theme", value).apply()
    fun city(c: Context): City? {
        val p = prefs(c)
        val name = p.getString("city", null) ?: return null
        return City(name, p.getFloat("lat", 0f).toDouble(), p.getFloat("lon", 0f).toDouble())
    }
    fun city(c: Context, city: City?) {
        prefs(c).edit().putString("city", city?.name).putFloat("lat", city?.lat?.toFloat() ?: 0f)
            .putFloat("lon", city?.lon?.toFloat() ?: 0f).apply()
    }
    fun effects(c: Context) = prefs(c).getBoolean("weather_effects", true)
    fun effects(c: Context, value: Boolean) = prefs(c).edit().putBoolean("weather_effects", value).apply()

    fun site(c: Context): Site = with(prefs(c)) {
        fun number(k: String, fallback: Double) = getString(k, null)?.toDoubleOrNull() ?: fallback
        Site(number("kwp",0.0), number("capacity",0.0), number("tariff",0.0),
            getString("currency",null) ?: "COP", number("pvScale",1.0), number("gridScale",1.0),
            getString("serials",null).orEmpty().split(',').mapNotNull { it.toLongOrNull() },
            getInt("rotation",0), getBoolean("dim",true), getInt("batterySign",1))
    }
    fun site(c: Context, site: Site) = with(site) {
        prefs(c).edit().putString("kwp", kwp.toString()).putString("capacity",capacity.toString())
            .putString("tariff",tariff.toString()).putString("currency",currency)
            .putString("pvScale",pvScale.toString()).putString("gridScale",gridScale.toString())
            .putString("serials",serials.joinToString(",")).putInt("rotation",rotation)
            .putBoolean("dim",dim).putInt("batterySign",batterySign).apply()
    }
    fun plantName(c: Context): String = prefs(c).getString("plant_name", null)?.trim().orEmpty()
    fun plantName(c: Context, value: String) = prefs(c).edit().putString("plant_name", value.trim().take(60)).apply()
    fun welcomeName(c: Context): String = prefs(c).getString("welcome_name", null)?.trim().orEmpty()
    fun welcomeName(c: Context, value: String) = prefs(c).edit().putString("welcome_name", value.trim().take(40)).apply()
    fun resolvedPlantName(c: Context): String =
        SueLink.session(c)?.plantName?.trim()?.takeIf { it.isNotEmpty() } ?: plantName(c)
}
