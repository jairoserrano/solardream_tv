package dev.jairoserrano.solardream

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import dev.jairoserrano.solardream.model.EnergySnapshot
import dev.jairoserrano.solardream.model.Plant
import java.net.URI
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlin.math.roundToInt

class StaleReading : Exception()

data class HaConfig(val url: String, val solar: String, val grid: String, val soc: String, val battery: String) {
    fun validate() {
        val uri = URI(url)
        require(uri.scheme == "https" && uri.host != null && uri.rawUserInfo == null &&
            uri.rawQuery == null && uri.rawFragment == null && uri.path.isNullOrEmpty())
        require(solar.isNotEmpty() || soc.isNotEmpty() || battery.isNotEmpty())
        require(grid.isEmpty() || solar.isNotEmpty())
        val entities = listOf(solar,grid,soc,battery).filter { it.isNotBlank() }
        require(entities.distinct().size == entities.size)
        entities.forEach {
            require(it.matches(Regex("sensor[.][a-z0-9_]+")))
        }
    }

    fun sensor(id: String, token: String, percent: Boolean = false): Int {
        val row = fetchJson("$url/api/states/$id", token)
        val stamp = row.optString("last_reported").ifBlank { row.getString("last_updated") }
        val age = System.currentTimeMillis() / 1000 - java.time.Instant.parse(stamp).epochSecond
        if (age !in -120L..(if (percent) 3600L else 300L)) throw StaleReading()
        val value = row.getString("state").toDouble()
        val unit = row.getJSONObject("attributes").getString("unit_of_measurement")
        if (percent) {
            require(unit == "%" && value in 0.0..100.0)
            return value.roundToInt()
        }
        return watts(value, unit)
    }

    fun diagnose(token: String, es: Boolean): List<Pair<String, Boolean>> =
        listOf(solar, grid, soc, battery).filter { it.isNotEmpty() }.map { id ->
            runCatching { sensor(id, token, id == soc) }.fold(
                { "$id   ·   $it " + (if (id == soc) "%" else "W") to true },
                { e ->
                    val reason = when {
                        e is StaleReading -> if (es) "dato antiguo" else "stale"
                        e.message?.startsWith("HTTP ") == true -> e.message
                        e is java.io.IOException -> if (es) "red o certificado" else "network or certificate"
                        else -> if (es) "estado o unidad inválida" else "invalid state or unit"
                    }
                    "$id   ·   $reason" to false
                })
        }

    fun read(token: String, direct: () -> EnergySnapshot): EnergySnapshot {
        val input = if (solar.isEmpty()) direct() else {
            val pv = sensor(solar,token).coerceAtLeast(0)
            val net = if (grid.isNotBlank()) runCatching { sensor(grid,token) }.getOrNull() else null
            EnergySnapshot(pv, net ?: 0, net?.let { (pv - it).coerceAtLeast(0) }, 0,
                System.currentTimeMillis() / 1000, net != null, dailyAvailable = false, houseEstimated = net != null)
        }
        if (battery.isEmpty() && soc.isEmpty()) return input
        val level = soc.takeIf { it.isNotEmpty() }?.let { runCatching { sensor(it, token, true) }.getOrNull() }
        val power = battery.takeIf { it.isNotEmpty() }?.let { runCatching { sensor(it, token) }.getOrNull() }
        return Plant.battery(input, if (soc.isEmpty()) input.batteryPercent else level,
            if (battery.isEmpty()) input.batteryW else power)
    }

    companion object {
        fun watts(value: Double, unit: String): Int {
            val w = when (unit) { "W" -> value; "kW" -> value * 1000; else -> error("W / kW") }
            require(w in -10_000_000.0..10_000_000.0)
            return w.roundToInt()
        }
    }
}

/** El token se cifra con una clave no exportable y se vincula al servidor elegido. */
object HomeAssistant {
    private const val ALIAS = "SolarDreamHA"
    private fun prefs(c: Context) = c.getSharedPreferences("home_assistant", Context.MODE_PRIVATE)
    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        return store.getKey(ALIAS, null) as? SecretKey ?: KeyGenerator.getInstance("AES", "AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes("GCM").setEncryptionPaddings("NoPadding").build())
            generateKey()
        }
    }
    fun save(c: Context, config: HaConfig, token: String) {
        config.validate()
        require(token.isNotBlank() && token.none { it.isWhitespace() })
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        cipher.updateAAD(config.url.toByteArray())
        val data = cipher.iv + cipher.doFinal(token.toByteArray())
        prefs(c).edit().putString("secret", Base64.encodeToString(data, Base64.NO_WRAP))
            .putString("url", config.url).putString("solar", config.solar).putString("grid", config.grid)
            .putString("soc", config.soc).putString("battery", config.battery).apply()
    }
    fun history(c: Context) = prefs(c).getBoolean("history",false)
    fun history(c: Context, enabled: Boolean) = prefs(c).edit().putBoolean("history",enabled).apply()
    fun clear(c: Context) = prefs(c).edit().clear().apply()
    fun config(c: Context): HaConfig? {
        val p = prefs(c)
        fun field(name: String) = p.getString(name, "").orEmpty()
        return if (!p.contains("url")) null else HaConfig(field("url"), field("solar"), field("grid"), field("soc"), field("battery"))
    }
    fun token(c: Context, config: HaConfig): String {
        val data = Base64.decode(prefs(c).getString("secret", ""), Base64.NO_WRAP)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, data, 0, 12))
        cipher.updateAAD(config.url.toByteArray())
        return String(cipher.doFinal(data, 12, data.size - 12), Charsets.UTF_8)
    }
}
