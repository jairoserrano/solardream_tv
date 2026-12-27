package dev.jairoserrano.solardream.ui

import android.graphics.Canvas
import android.graphics.Paint
import dev.jairoserrano.solardream.Weather
import dev.jairoserrano.solardream.model.Site
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

internal class OutlookRenderer(private val es: Boolean) {
    private val ink = Paint(Paint.ANTI_ALIAS_FLAG)
    private val text = 0xFFEAF6FF.toInt()
    private val sub = 0xFFB5CFE1.toInt()
    private val sun = 0xFFFFCC75.toInt()
    private val mint = 0xFF60DEB3.toInt()
    private val sky = 0xFF83D3FF.toInt()
    private val clock = DateTimeFormatter.ofPattern("HH:mm")
    private fun t(a: String,b: String) = if (es) a else b
    private fun Canvas.words(value: String, x: Float, y: Float, size: Float = 21f, color: Int = text, width: Float = 650f) {
        ink.color = color
        ink.textSize = size
        val w = ink.measureText(value)
        if (w > width) ink.textSize *= width / w
        drawText(value,x,y,ink)
    }
    private fun Canvas.panel(x: Float,y: Float,r: Float,b: Float) {
        ink.color = 0xC20B1D2D.toInt()
        drawRoundRect(x,y,r,b,24f,24f,ink)
    }

    fun draw(canvas: Canvas, state: FlowState, weather: Weather?, site: Site) = with(canvas) {
        val now = if (state.demo && weather != null) DemoScenes.cloudyTime.toInstant() else Instant.now()
        val local = now.atZone(ZoneId.systemDefault()).toLocalDate()
        val zone = runCatching { ZoneId.of(weather?.zone ?: "UTC") }.getOrDefault(ZoneId.systemDefault())
        fun hour(sec: Long?) = sec?.let { clock.format(Instant.ofEpochSecond(it).atZone(zone)) } ?: "—"
        val series = state.timeline
        val savings = series?.let { site.savings(it,local) }
        fun money(amount: Double?) = amount?.let { "≈ %,.2f %s".format(it,site.currency) } ?: "—"
        fun kwh(n: Float?) = n?.let { "%.2f kWh".format(it) } ?: "—"
        val yesterday = series?.past?.find { it.date == local.minusDays(1).toString() }
        val today = series?.takeIf { it.solarCounter || it.solarMs > 0 }?.todaySolarKwh
        val runtime = if (state.dimmed || state.partial) null else site.hours(state.sample)
        val metrics = listOf(
            t("AHORRO HOY","SAVED TODAY") to money(savings?.first),
            t("AHORRO DEL MES","MONTH TO DATE") to money(savings?.second),
            t("SOLAR AYER  /  HOY","SOLAR YESTERDAY  /  TODAY") to (kwh(yesterday?.solar)+"  /  "+kwh(today)),
            t("AUTONOMÍA A ESTA DESCARGA","AT CURRENT DISCHARGE") to (runtime?.let { "≈ %.1f h".format(it) } ?: "—")
        )
        metrics.forEachIndexed { i,(title,value) ->
            val x = 82f+363*i
            panel(x,181f,x+347,304f)
            words(title,x+21,221f,17f,sub,302f)
            words(value,x+21,270f,29f,if (i < 2) mint else text,302f)
        }
        panel(82f,322f,1518f,603f)
        if (weather == null) {
            words(t("Sin previsión disponible","Forecast unavailable"),120f,420f,31f)
            words(t("Elige la ciudad en Clima y configura los kWp en Instalación.",
                "Choose a city under Weather and set kWp under Site."),120f,475f,23f,sub,1220f)
        } else {
            val hours = weather.next(now.epochSecond)
            val best = weather.best(now.epochSecond)
            val forecast = hours.take(6)
            words(t("PRÓXIMAS HORAS","COMING HOURS")+"   ·   "+weather.city.take(24),112f,361f,19f,sky,465f)
            words(t("Sensación ","Feels like ")+(weather.feels ?: "—")+"°   ·   "+t("Humedad ","Humidity ")+
                (weather.humidity ?: "—")+"%   ·   "+t("Viento ","Wind ")+(weather.wind ?: "—")+" km/h",595f,361f,18f,sub,546f)
            words("↑ "+hour(weather.sunrise)+"     ↓ "+hour(weather.sunset),1240f,361f,19f,sun)
            forecast.forEachIndexed { i,h ->
                val x = 112f+i*232
                words(hour(h.start)+"    "+h.temp+"°C",x,410f,23f)
                ink.color = 0xFF233D50.toInt()
                drawRoundRect(x,429f,x+184,440f,6f,6f,ink)
                ink.color = sun
                drawRoundRect(x,429f,x+184*(h.radiation/1000f).coerceIn(0f,1f),440f,6f,6f,ink)
                words("${h.radiation} W/m²   ·   "+(h.rain?.let { "$it%" } ?: "—"),x,474f,18f,sub)
                words(h.estimate(site.kwp)?.let { "≈ %.2f kWh".format(it) } ?: "—",x,511f,22f,sun)
            }
            val next = best?.let { hour(it.start)+" – "+hour(it.start+3600) } ?: "—"
            words(t("Mejor hora solar en 24 h: ","Best solar hour in 24 h: ")+next,112f,571f,22f,mint)
            words(t("Radiación · prob. de lluvia · generación estimada","Irradiance · rain chance · estimated generation"),835f,571f,19f,sub)
        }
        panel(82f,621f,794f,856f)
        panel(811f,621f,1518f,856f)
        val coverage = series?.solarMs?.div(60000) ?: 0
        words(t("FUENTES   /   ","SOURCES   /   ")+coverage+t(" min registrados hoy"," min recorded today"),112f,663f,19f,sky)
        state.sources.forEachIndexed { i,source ->
            words(source.name,112f,705f+39*i)
            val v = source.watts?.let { "%.2f kW".format(it/1000f) } ?:
                if (source.stale) t("Dato antiguo","Stale") else t("Sin conexión","Offline")
            words(v,534f,705f+39*i,21f,if (source.watts == null) sun else mint)
        }
        val message = when {
            state.partial -> t("Suma parcial excluida del historial.","Partial total excluded from history.")
            state.dimmed -> t("Comprueba la conexión de las fuentes.","Check source connections.")
            state.gridMode == GridMode.EXPORT -> t("Hay excedente para adelantar consumos.","Surplus available for flexible loads.")
            site.kwp == 0.0 -> t("Configura kWp para estimar la generación.","Set kWp to estimate generation.")
            state.gridMode == GridMode.IMPORT && weather?.best(now.epochSecond) != null -> t("Reserva consumos flexibles para la mejor hora solar.","Shift flexible loads to the best solar hour.")
            else -> t("Consulta la previsión antes de programar cargas.","Check the forecast before scheduling loads.")
        }
        words(
            t("EN TU INSTALACIÓN","AT YOUR SITE") + (state.plantName.takeIf { it.isNotBlank() }?.let { "   ·   $it" } ?: ""),
            842f,
            663f,
            19f,
            sky,
            640f,
        )
        words(message,842f,709f,23f)
        words(t("Ahorro: autoconsumo directo observado, sin batería.","Savings: observed direct use, without storage."),842f,751f,19f,sub)
        words(t("Acumulados parciales. Previsión orientativa.","Partial totals. Forecast is indicative."),842f,788f,19f,sub)
        val sync = when {
            state.recovery.isEmpty() -> if (site.tariff == 0.0) t("Configura tu tarifa en Instalación.","Set your tariff under Site.") else ""
            state.recovery == "sync" -> t("Recuperando historial…","Recovering history…")
            state.recovery == "sue_revoked" -> t("SUE desvinculado · vuelve a enlazar","SUE unlinked · pair again")
            state.recovery == "sue_paused" -> t("SUE · Planta no disponible","SUE · Plant unavailable")
            state.recovery.startsWith("sue:") -> "SUE · "+state.recovery.removePrefix("sue:")+t(" días sincronizados"," days synced")
            state.recovery == "error" -> t("Historial remoto no disponible","Remote history unavailable")
            else -> "Recorder · "+state.recovery+t(" muestras recuperadas"," samples recovered")
        }
        words(sync,842f,825f,18f,mint)
    }
}
