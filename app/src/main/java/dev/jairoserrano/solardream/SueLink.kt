package dev.jairoserrano.solardream

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import dev.jairoserrano.solardream.model.DailyTimelineTracker
import dev.jairoserrano.solardream.model.DayTotal
import dev.jairoserrano.solardream.model.EnergySnapshot
import org.json.JSONObject
import java.net.URI
import java.time.Instant
import java.time.YearMonth
import java.time.ZoneId
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.net.ssl.HttpsURLConnection
import kotlin.math.roundToInt
import kotlin.math.roundToLong

class SueAuthRevokedException(message: String = "SUE session revoked") : Exception(message)

class SuePlantUnavailableException(message: String = "Plant unavailable") : Exception(message)

data class SueSession(
    val baseUrl: String,
    val plantId: Int,
    val plantName: String,
    val sessionId: Int,
    val deviceName: String,
)

data class SueTokens(
    val accessToken: String,
    val refreshToken: String,
    val expiresAtSec: Long,
)

data class SuePairStart(
    val deviceCode: String,
    val userCode: String,
    val qrPayload: String,
    val expiresIn: Int,
    val interval: Int,
)

data class SuePairPoll(
    val status: String,
    val tokens: SueTokens? = null,
    val sessionId: Int? = null,
    val plantId: Int? = null,
    val plantName: String? = null,
)

data class SueSummary(
    val plantId: Int,
    val date: String,
    val generationKwh: Double,
    val consumptionKwh: Double,
    val gridImportKwh: Double,
    val gridExportKwh: Double,
    val currentPowerPvKw: Double?,
    val currentPowerLoadKw: Double?,
    val batterySocPct: Double?,
    val batteryPowerKw: Double?,
    val lastUpdateIso: String?,
)

data class SueHour(
    val hour: Int,
    val pvKwh: Double?,
    val consumptionKwh: Double?,
    val importKwh: Double?,
    val exportKwh: Double?,
)

data class SueDay(
    val date: String,
    val lastHourWithData: Int?,
    val hours: List<SueHour>,
)

data class SueDayTotal(
    val date: String,
    val pvKwh: Double,
    val consumptionKwh: Double,
    val importKwh: Double,
    val exportKwh: Double,
)

/**
 * Almacena la sesión de solo lectura de SolarDream TV cifrada con Android Keystore (AES-256-GCM),
 * vinculando criptográficamente (AAD) los tokens al origen HTTPS y a la planta aprobada.
 */
object SueLink {
    const val DEFAULT_BASE_URL = "https://sue.exia.com.co"
    private const val ALIAS = "SolarDreamSUE"
    private const val PREFS = "sue_link"

    private fun prefs(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        return store.getKey(ALIAS, null) as? SecretKey
            ?: KeyGenerator.getInstance("AES", "AndroidKeyStore").run {
                init(
                    KeyGenParameterSpec.Builder(
                        ALIAS,
                        KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
                    ).setBlockModes("GCM").setEncryptionPaddings("NoPadding").build()
                )
                generateKey()
            }
    }

    private fun aad(session: SueSession) = "${session.baseUrl}|${session.plantId}".toByteArray(Charsets.UTF_8)

    private fun encrypt(session: SueSession, tokens: SueTokens): String {
        val payload = JSONObject()
            .put("access_token", tokens.accessToken)
            .put("refresh_token", tokens.refreshToken)
            .put("expires_at", tokens.expiresAtSec)
            .toString()
            .toByteArray(Charsets.UTF_8)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        cipher.updateAAD(aad(session))
        val sealed = cipher.iv + cipher.doFinal(payload)
        return Base64.encodeToString(sealed, Base64.NO_WRAP)
    }

    private fun decrypt(session: SueSession, raw: String): SueTokens {
        val data = Base64.decode(raw, Base64.NO_WRAP)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, data, 0, 12))
        cipher.updateAAD(aad(session))
        val json = JSONObject(String(cipher.doFinal(data, 12, data.size - 12), Charsets.UTF_8))
        return SueTokens(
            accessToken = json.getString("access_token"),
            refreshToken = json.getString("refresh_token"),
            expiresAtSec = json.getLong("expires_at"),
        )
    }

    @Synchronized fun save(c: Context, session: SueSession, tokens: SueTokens) {
        SueApi.validateBaseUrl(session.baseUrl)
        val sealed = encrypt(session, tokens)
        prefs(c).edit()
            .putString("base_url", session.baseUrl)
            .putInt("plant_id", session.plantId)
            .putString("plant_name", session.plantName)
            .putInt("session_id", session.sessionId)
            .putString("device_name", session.deviceName)
            .putString("tokens", sealed)
            .apply()
    }

    @Synchronized fun updateTokens(c: Context, session: SueSession, tokens: SueTokens) {
        val sealed = encrypt(session, tokens)
        prefs(c).edit().putString("tokens", sealed).apply()
    }

    @Synchronized fun session(c: Context): SueSession? {
        val p = prefs(c)
        if (!p.contains("base_url") || !p.contains("plant_id") || !p.contains("tokens")) return null
        return SueSession(
            baseUrl = p.getString("base_url", DEFAULT_BASE_URL) ?: DEFAULT_BASE_URL,
            plantId = p.getInt("plant_id", 0),
            plantName = p.getString("plant_name", "SUE") ?: "SUE",
            sessionId = p.getInt("session_id", 0),
            deviceName = p.getString("device_name", "SolarDream TV") ?: "SolarDream TV",
        ).takeIf { it.plantId > 0 }
    }

    @Synchronized fun tokens(c: Context, session: SueSession): SueTokens? {
        val raw = prefs(c).getString("tokens", null) ?: return null
        return runCatching { decrypt(session, raw) }.getOrNull()
    }

    @Synchronized fun clear(c: Context) {
        prefs(c).edit().clear().apply()
    }
}

/**
 * Cliente HTTPS mínimo y de solo lectura para SolarDream TV → SUE backend.
 * Rechaza HTTP, redirecciones, caché y respuestas desmedidas.
 */
object SueApi {
    const val TV_REFRESH_PATH = "/api/auth/mobile/tv/refresh"
    private const val MAX_BYTES = 2_000_000
    private val REFRESH_LOCK = Any()

    fun validateBaseUrl(baseUrl: String) {
        val uri = URI(baseUrl)
        require(
            uri.scheme == "https" &&
                !uri.host.isNullOrBlank() &&
                uri.rawUserInfo == null &&
                uri.rawQuery == null &&
                uri.rawFragment == null &&
                (uri.path.isNullOrEmpty() || uri.path == "/")
        ) { "SUE requires a strict HTTPS origin" }
    }

    private fun request(
        method: String,
        url: String,
        body: JSONObject? = null,
        bearer: String? = null,
    ): Pair<Int, String> {
        val conn = URI(url).toURL().openConnection() as HttpsURLConnection
        try {
            conn.requestMethod = method
            conn.instanceFollowRedirects = false
            conn.connectTimeout = 5000
            conn.readTimeout = 10000
            conn.useCaches = false
            if (bearer != null) conn.setRequestProperty("Authorization", "Bearer $bearer")
            if (body != null) {
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader()?.use { reader ->
                val sb = StringBuilder()
                val buf = CharArray(8192)
                while (true) {
                    val count = reader.read(buf)
                    if (count < 0) break
                    require(sb.length + count <= MAX_BYTES)
                    sb.append(buf, 0, count)
                }
                sb.toString()
            }.orEmpty()
            return code to text
        } finally {
            conn.disconnect()
        }
    }

    fun parsePairStart(json: JSONObject): SuePairStart = SuePairStart(
        deviceCode = json.getString("device_code"),
        userCode = json.getString("user_code"),
        qrPayload = json.getString("qr_payload"),
        expiresIn = json.optInt("expires_in", 300),
        interval = json.optInt("interval", 5).coerceAtLeast(3),
    )

    fun parsePairPoll(json: JSONObject, nowEpochSec: Long = Instant.now().epochSecond): SuePairPoll {
        val status = json.getString("status")
        if (status != "approved") return SuePairPoll(status = status)
        val expiresIn = json.optLong("expires_in", 1800L)
        return SuePairPoll(
            status = status,
            tokens = SueTokens(
                accessToken = json.getString("access_token"),
                refreshToken = json.getString("refresh_token"),
                expiresAtSec = nowEpochSec + expiresIn,
            ),
            sessionId = json.getInt("session_id"),
            plantId = json.getInt("plant_id"),
            plantName = json.optString("plant_name", "SUE"),
        )
    }

    fun parseSummary(json: JSONObject): SueSummary = SueSummary(
        plantId = json.getInt("plant_id"),
        date = json.getString("date"),
        generationKwh = json.optDouble("generation_kwh", 0.0),
        consumptionKwh = json.optDouble("consumption_kwh", 0.0),
        gridImportKwh = json.optDouble("grid_import_kwh", 0.0),
        gridExportKwh = json.optDouble("grid_export_kwh", 0.0),
        currentPowerPvKw = if (json.isNull("current_power_pv_kw")) null else json.optDouble("current_power_pv_kw"),
        currentPowerLoadKw = if (json.isNull("current_power_load_kw")) null else json.optDouble("current_power_load_kw"),
        batterySocPct = if (json.isNull("battery_soc_pct")) null else json.optDouble("battery_soc_pct"),
        batteryPowerKw = if (json.isNull("battery_power_kw")) null else json.optDouble("battery_power_kw"),
        lastUpdateIso = if (json.isNull("last_update")) null else json.optString("last_update"),
    )

    fun parseDay(json: JSONObject): SueDay {
        val arr = json.getJSONArray("hours")
        val hours = (0 until arr.length()).map { i ->
            val h = arr.getJSONObject(i)
            fun optD(k: String) = if (h.isNull(k)) null else h.optDouble(k)
            SueHour(
                hour = h.getInt("hour"),
                pvKwh = optD("pv_generation_kwh"),
                consumptionKwh = optD("consumption_kwh"),
                importKwh = optD("grid_import_kwh"),
                exportKwh = optD("grid_export_kwh"),
            )
        }
        return SueDay(
            date = json.getString("date"),
            lastHourWithData = if (json.isNull("last_hour_with_data")) null else json.optInt("last_hour_with_data"),
            hours = hours,
        )
    }

    fun parseDays(json: JSONObject): List<SueDayTotal> {
        val arr = json.getJSONArray("days")
        return (0 until arr.length()).map { i ->
            val d = arr.getJSONObject(i)
            SueDayTotal(
                date = d.getString("date"),
                pvKwh = d.optDouble("pv_generation_kwh", 0.0),
                consumptionKwh = d.optDouble("consumption_kwh", 0.0),
                importKwh = d.optDouble("grid_import_kwh", 0.0),
                exportKwh = d.optDouble("grid_export_kwh", 0.0),
            )
        }
    }

    fun toDayTotals(days: List<SueDayTotal>): List<DayTotal> = days.map {
        DayTotal(
            date = it.date,
            solar = it.pvKwh.toFloat(),
            measured = true,
            duration = 24L * 3_600_000L,
            usedKwh = (it.pvKwh - it.exportKwh).coerceAtLeast(0.0).toFloat(),
        )
    }

    fun selfConsumptionPct(generationKwh: Double, gridExportKwh: Double): Float? {
        if (generationKwh <= 0.001) return null
        val used = (generationKwh - gridExportKwh).coerceIn(0.0, generationKwh)
        return (used / generationKwh * 100.0).toFloat()
    }

    fun toEnergySnapshot(summary: SueSummary, nowSec: Long = Instant.now().epochSecond): EnergySnapshot {
        val pvW = ((summary.currentPowerPvKw ?: 0.0) * 1000.0).roundToInt().coerceAtLeast(0)
        val loadW = summary.currentPowerLoadKw?.let { (it * 1000.0).roundToInt().coerceAtLeast(0) }
        val batteryW = summary.batteryPowerKw?.let { (it * 1000.0).roundToInt() } ?: 0
        // En SUE: battery_power_kw positivo = carga. En SolarDream: positivo = descarga.
        val solarDreamBattW = -batteryW
        val gridW = loadW?.let { pvW - it + solarDreamBattW } ?: 0
        val stamp = summary.lastUpdateIso?.let {
            runCatching { Instant.parse(it).epochSecond }.getOrNull()
        } ?: nowSec
        return EnergySnapshot(
            productionW = pvW,
            gridW = gridW,
            houseW = loadW,
            producedTodayWh = (summary.generationKwh * 1000.0).roundToLong().coerceAtLeast(0L),
            timestampSec = stamp,
            hasMeter = loadW != null,
            dailyAvailable = true,
            batteryPercent = summary.batterySocPct?.roundToInt(),
            batteryW = solarDreamBattW,
            batteryConfigured = summary.batterySocPct != null || summary.batteryPowerKw != null,
            houseEstimated = false,
        )
    }

    fun startPairing(baseUrl: String, deviceName: String): SuePairStart {
        validateBaseUrl(baseUrl)
        val (code, text) = request(
            "POST",
            "$baseUrl/api/auth/mobile/tv/pair/start",
            body = JSONObject().put("device_name", deviceName.take(120)),
        )
        check(code == 200) { "HTTP $code" }
        return parsePairStart(JSONObject(text))
    }

    fun pollPairing(baseUrl: String, deviceCode: String): SuePairPoll {
        validateBaseUrl(baseUrl)
        val (code, text) = request(
            "POST",
            "$baseUrl/api/auth/mobile/tv/pair/poll",
            body = JSONObject().put("device_code", deviceCode),
        )
        if (code == 429) return SuePairPoll(status = "pending")
        check(code == 200) { "HTTP $code" }
        return parsePairPoll(JSONObject(text))
    }

    fun parseRefresh(json: JSONObject, nowEpochSec: Long = Instant.now().epochSecond): SueTokens = SueTokens(
        accessToken = json.getString("access_token"),
        refreshToken = json.getString("refresh_token"),
        expiresAtSec = nowEpochSec + json.optLong("expires_in", 1800L),
    )

    fun refresh(baseUrl: String, refreshToken: String): SueTokens {
        validateBaseUrl(baseUrl)
        val (code, text) = request(
            "POST",
            "$baseUrl$TV_REFRESH_PATH",
            body = JSONObject().put("refresh_token", refreshToken),
        )
        if (code == 401 || code == 403) throw SueAuthRevokedException()
        check(code == 200) { "HTTP $code" }
        return parseRefresh(JSONObject(text))
    }

    fun revokeSelf(baseUrl: String, accessToken: String) {
        validateBaseUrl(baseUrl)
        runCatching { request("DELETE", "$baseUrl/api/auth/mobile/tv/self", bearer = accessToken) }
    }

    fun fetchSummary(baseUrl: String, accessToken: String, plantId: Int): Pair<Int, SueSummary?> {
        validateBaseUrl(baseUrl)
        val (code, text) = request("GET", "$baseUrl/api/portal/plants/$plantId/summary", bearer = accessToken)
        return code to if (code == 200) parseSummary(JSONObject(text)) else null
    }

    fun fetchDay(baseUrl: String, accessToken: String, plantId: Int, dateIso: String): Pair<Int, SueDay?> {
        validateBaseUrl(baseUrl)
        val (code, text) = request(
            "GET",
            "$baseUrl/api/portal/plants/$plantId/day?date=$dateIso",
            bearer = accessToken,
        )
        return code to if (code == 200) parseDay(JSONObject(text)) else null
    }

    fun fetchDays(baseUrl: String, accessToken: String, plantId: Int, yearMonth: YearMonth): Pair<Int, List<SueDayTotal>?> {
        validateBaseUrl(baseUrl)
        val (code, text) = request(
            "GET",
            "$baseUrl/api/portal/plants/$plantId/days?month=$yearMonth",
            bearer = accessToken,
        )
        return code to if (code == 200) parseDays(JSONObject(text)) else null
    }

    /**
     * Ejecuta una lectura autenticada con rotación de refresh token serializada:
     * renueva 60 s antes de vencer o tras recibir 401.
     */
    fun <T> withAuth(
        context: Context,
        session: SueSession,
        call: (accessToken: String) -> Pair<Int, T?>,
    ): T {
        var current = synchronized(REFRESH_LOCK) {
            val saved = SueLink.tokens(context, session) ?: throw SueAuthRevokedException()
            val nowSec = Instant.now().epochSecond
            if (nowSec >= saved.expiresAtSec - 60) {
                val renewed = refresh(session.baseUrl, saved.refreshToken)
                SueLink.updateTokens(context, session, renewed)
                renewed
            } else saved
        }
        var (code, result) = call(current.accessToken)
        if (code == 401) {
            current = synchronized(REFRESH_LOCK) {
                val latest = SueLink.tokens(context, session) ?: throw SueAuthRevokedException()
                if (latest.accessToken != current.accessToken) latest
                else {
                    val renewed = refresh(session.baseUrl, latest.refreshToken)
                    SueLink.updateTokens(context, session, renewed)
                    renewed
                }
            }
            val retry = call(current.accessToken)
            code = retry.first
            result = retry.second
        }
        if (code == 404) throw SuePlantUnavailableException("HTTP 404")
        if (code == 401) throw SueAuthRevokedException("HTTP 401")
        check(code == 200 && result != null) { "HTTP $code" }
        return result
    }

    /** Sincroniza el día actual y opcionalmente los últimos 31 días desde SUE hacia el tracker local. */
    fun syncHistory(
        context: Context,
        session: SueSession,
        tracker: DailyTimelineTracker,
        includeMonthly: Boolean = true,
    ): Int {
        val nowMs = System.currentTimeMillis()
        val today = Instant.ofEpochMilli(nowMs).atZone(ZoneId.systemDefault()).toLocalDate()
        val thisMonth = YearMonth.from(today)
        val prevMonth = thisMonth.minusMonths(1)

        val day = withAuth(context, session) { fetchDay(session.baseUrl, it, session.plantId, today.toString()) }
        tracker.recoverHourly(
            day.hours.map {
                DailyTimelineTracker.HourlyPoint(
                    hour = it.hour,
                    pvKwh = it.pvKwh,
                    consumptionKwh = it.consumptionKwh,
                    importKwh = it.importKwh,
                    exportKwh = it.exportKwh,
                )
            },
            day.date,
            nowMs,
        )

        if (!includeMonthly) {
            return tracker.getTimelineSeries(nowMs).past.size
        }

        val prevDays = withAuth(context, session) { fetchDays(session.baseUrl, it, session.plantId, prevMonth) }
        val currDays = withAuth(context, session) { fetchDays(session.baseUrl, it, session.plantId, thisMonth) }
        return tracker.mergeRemoteHistory(toDayTotals(prevDays + currDays), nowMs)
    }
}
