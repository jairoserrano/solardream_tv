package dev.jairoserrano.solardream.model

import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.min

data class TimelineBucket(
    val index: Int, val solarW: Int, val houseW: Int, val gridImportW: Int, val hasData: Boolean,
    val gridExportW: Int = 0, val hasHouse: Boolean = hasData, val hasGrid: Boolean = hasData,
)

data class TimelineSeries(
    val buckets: List<TimelineBucket>, val currentBucketIndex: Int, val currentMinuteOfDay: Int,
    val maxPowerW: Int, val todaySolarKwh: Float, val todayHouseKwh: Float, val todayImportKwh: Float,
    val hasAnyData: Boolean, val exportKwh: Float = 0f, val peakW: Int = 0,
    val solarMs: Long = 0, val houseMs: Long = 0, val gridMs: Long = 0,
    val solarCounter: Boolean = false, val selfUse: Float? = null, val autonomy: Float? = null,
    val past: List<DayTotal> = emptyList(), val usedKwh: Float? = null,
)

data class DayTotal(val date: String, val solar: Float, val measured: Boolean, val duration: Long, val usedKwh: Float? = null)

/** Los promedios dibujan la curva. Solo el tiempo observado aporta energía. */
class DailyTimelineTracker(private val storageFile: File? = null) {
    private class Day(val date: String) {
        // muestras, suma solar, muestras casa, suma casa, muestras red, importación, exportación
        val buckets = Array(96) { LongArray(7) }
        // Índices definidos abajo; energía en W·ms, duración en ms.
        val totals = LongArray(13).apply { this[COUNTER] = -1 }
        fun summary() = DayTotal(date, if (totals[COUNTER] >= 0) totals[COUNTER] / 1000f
            else totals[SOLAR] / KWH, totals[COUNTER] >= 0, totals[SOLAR_MS],
            if (totals[PAIRED_MS] > 0 || totals[PAIRED_SOLAR] > 0) totals[USED] / KWH else null)
    }

    private var day = Day("")
    private val history = mutableListOf<DayTotal>()
    private var previous: Pair<Long, EnergySnapshot>? = null
    private var dirty = false
    private var savedAt = 0L

    init {
        if (storageFile?.isFile == true) runCatching {
            val lines = requireNotNull(storageFile).readLines()
            val restored = Day(LocalDate.parse(lines.first()).toString())
            val totals = lines[1].split(',').map { it.toLong() }
            require(totals.size in 12..restored.totals.size)
            totals.toLongArray().copyInto(restored.totals)
            val past = mutableListOf<DayTotal>()
            for (row in lines.drop(2)) {
                val cols = row.split(',')
                if (cols[0] == "D") {
                    past.add(DayTotal(cols[1], cols[2].toFloat(), cols[3].toBoolean(), cols[4].toLong(), cols.getOrNull(5)?.toFloatOrNull()))
                } else {
                    require(cols.size == 8)
                    cols.drop(1).map { it.toLong() }.toLongArray().copyInto(restored.buckets[cols[0].toInt()])
                }
            }
            history.addAll(past.takeLast(31))
            day = restored
        }
    }

    private fun selectDate(now: Long) {
        val date = formatDate(now)
        if (date == day.date) return
        if (day.date.isNotEmpty() && day.buckets.any { it[0] > 0 }) history.add(day.summary())
        val oldest = LocalDate.parse(date).minusDays(31).toString()
        history.removeAll { it.date < oldest || it.date >= date }
        day = Day(date)
        previous = null
        dirty = true
    }

    @Synchronized fun breakInterval() { previous = null }

    @Synchronized fun record(snapshot: EnergySnapshot, nowMillis: Long) {
        selectDate(nowMillis)
        val b = day.buckets[getMinuteOfDay(nowMillis) / 15]
        val t = day.totals
        val solar = snapshot.productionW.coerceAtLeast(0)
        b[0]++
        b[1] += solar.toLong()
        snapshot.houseW?.let { b[2]++; b[3] += it.toLong() }
        if (snapshot.hasMeter) {
            b[4]++
            b[5] += (-snapshot.gridW).coerceAtLeast(0).toLong()
            b[6] += snapshot.gridW.coerceAtLeast(0).toLong()
        }
        t[PEAK] = maxOf(t[PEAK], solar.toLong())
        if (snapshot.dailyAvailable) t[COUNTER] = snapshot.producedTodayWh else t[COUNTER] = -1
        previous?.let { (whenMs, last) ->
            val dt = nowMillis - whenMs
            if (dt in 1..MAX_INTERVAL_MS) {
                // Integración trapezoidal. No interpolar durante desconexiones ni cambios de día.
                fun add(index: Int, a: Int, z: Int) { t[index] += (a.toLong() + z) * dt / 2 }
                add(SOLAR, last.productionW, solar)
                t[SOLAR_MS] += dt
                val h = snapshot.houseW
                val oldH = last.houseW
                if (oldH != null && h != null) {
                    add(HOUSE, oldH, h)
                    t[HOUSE_MS] += dt
                    if (!snapshot.batteryConfigured && !last.batteryConfigured && snapshot.hasMeter && last.hasMeter) {
                        t[PAIRED_MS] += dt
                        add(USED, min(last.productionW, oldH), min(solar, h))
                        add(PAIRED_SOLAR, last.productionW, solar)
                        add(PAIRED_HOUSE, oldH, h)
                    }
                }
                if (last.hasMeter && snapshot.hasMeter) {
                    add(IMPORT, (-last.gridW).coerceAtLeast(0), (-snapshot.gridW).coerceAtLeast(0))
                    add(EXPORT, last.gridW.coerceAtLeast(0), snapshot.gridW.coerceAtLeast(0))
                    t[GRID_MS] += dt
                }
            }
        }
        previous = nowMillis to snapshot
        dirty = true
        if (savedAt == 0L || nowMillis - savedAt >= 60_000) {
            persist()
            savedAt = nowMillis
        }
    }

    @Synchronized fun getTimelineSeries(nowMillis: Long = System.currentTimeMillis()): TimelineSeries {
        selectDate(nowMillis)
        val minute = getMinuteOfDay(nowMillis)
        val t = day.totals
        val buckets = day.buckets.mapIndexed { i, b ->
            fun avg(sum: Int, count: Int) = (b[sum] / b[count].coerceAtLeast(1)).toInt()
            TimelineBucket(i, avg(1,0), avg(3,2), avg(5,4), b[0] > 0, avg(6,4), b[2] > 0, b[4] > 0)
        }
        val peak = buckets.maxOf { maxOf(it.solarW, it.houseW, it.gridImportW, it.gridExportW) }
        fun percent(index: Int) = t[index].takeIf { it > 0 }?.let { 100f * t[USED] / it }
        val info = day.summary()
        val selfUse = percent(PAIRED_SOLAR)?.coerceIn(0f, 100f)
            ?: if (t[SOLAR] > 0L && t[GRID_MS] > 0L) {
                (t[SOLAR] - t[EXPORT]).coerceIn(0L, t[SOLAR]) * 100f / t[SOLAR]
            } else null
        return TimelineSeries(buckets, minute / 15, minute, maxOf(MIN_MAX_POWER_W, (peak + 499) / 500 * 500),
            info.solar, t[HOUSE] / KWH, t[IMPORT] / KWH, buckets.any { it.hasData }, t[EXPORT] / KWH,
            t[PEAK].toInt(), t[SOLAR_MS], t[HOUSE_MS], t[GRID_MS], info.measured,
            selfUse, percent(PAIRED_HOUSE), history.toList(), info.usedKwh)
    }

    // Solo cubetas cerradas y vacías. Nunca reemplazar una medición local.
    @Synchronized fun recover(samples: List<Pair<Long, EnergySnapshot>>, now: Long): Int {
        if (day.date > formatDate(now)) return 0
        selectDate(now)
        val current = getMinuteOfDay(now) / 15
        val missing = day.buckets.map { it[0] == 0L }
        val before = previous
        val oldSaved = savedAt
        savedAt = now
        previous = null
        var count = 0
        try {
            for ((time, sample) in samples) {
                val i = getMinuteOfDay(time) / 15
                if (time >= now || formatDate(time) != day.date || i >= current || !missing[i]) continue
                record(sample, time)
                count++
            }
        } finally {
            previous = before
            savedAt = oldSaved
            persist()
        }
        return count
    }

    data class HourlyPoint(
        val hour: Int,
        val pvKwh: Double?,
        val consumptionKwh: Double?,
        val importKwh: Double?,
        val exportKwh: Double?,
    )

    // Rellena solo cubetas cerradas y vacías de hoy usando datos horarios remotos (p. ej. SUE).
    @Synchronized fun recoverHourly(hours: List<HourlyPoint>, dateIso: String, nowMillis: Long): Int {
        if (day.date > formatDate(nowMillis)) return 0
        selectDate(nowMillis)
        if (dateIso != day.date) return 0
        val currentBucket = getMinuteOfDay(nowMillis) / 15
        val t = day.totals
        var filled = 0
        for (h in hours) {
            if (h.hour !in 0..23) continue
            val pvKwh = h.pvKwh ?: continue
            val pvW = (pvKwh * 1000.0).coerceAtLeast(0.0).toLong()
            val houseW = h.consumptionKwh?.let { (it * 1000.0).coerceAtLeast(0.0).toLong() }
            val importW = h.importKwh?.let { (it * 1000.0).coerceAtLeast(0.0).toLong() }
            val exportW = h.exportKwh?.let { (it * 1000.0).coerceAtLeast(0.0).toLong() }
            val hasGrid = importW != null || exportW != null
            for (q in 0..3) {
                val i = h.hour * 4 + q
                if (i >= currentBucket || day.buckets[i][0] > 0L) continue
                val b = day.buckets[i]
                b[0] = 1L
                b[1] = pvW
                if (houseW != null) { b[2] = 1L; b[3] = houseW }
                if (hasGrid) { b[4] = 1L; b[5] = importW ?: 0L; b[6] = exportW ?: 0L }
                t[PEAK] = maxOf(t[PEAK], pvW)
                t[SOLAR] += pvW * QUARTER_MS
                t[SOLAR_MS] += QUARTER_MS
                if (houseW != null) { t[HOUSE] += houseW * QUARTER_MS; t[HOUSE_MS] += QUARTER_MS }
                if (hasGrid) {
                    t[IMPORT] += (importW ?: 0L) * QUARTER_MS
                    t[EXPORT] += (exportW ?: 0L) * QUARTER_MS
                    t[GRID_MS] += QUARTER_MS
                }
                if (pvW > 0L && (houseW != null || hasGrid)) {
                    val usedW = if (hasGrid) (pvW - (exportW ?: 0L)).coerceIn(0L, pvW) else minOf(pvW, houseW!!)
                    t[USED] += usedW * QUARTER_MS
                    t[PAIRED_SOLAR] += pvW * QUARTER_MS
                    if (houseW != null) t[PAIRED_HOUSE] += houseW * QUARTER_MS
                    t[PAIRED_MS] += QUARTER_MS
                }
                filled++
            }
        }
        if (filled > 0) {
            dirty = true
            persist()
        }
        return filled
    }

    // Fusiona históricos diarios remotos (últimos 31 días), priorizando mediciones reales.
    @Synchronized fun mergeRemoteHistory(pastDays: List<DayTotal>, nowMillis: Long): Int {
        selectDate(nowMillis)
        val oldest = LocalDate.parse(day.date).minusDays(31).toString()
        val byDate = history.associateBy { it.date }.toMutableMap()
        var merged = 0
        for (entry in pastDays) {
            if (entry.date < oldest || entry.date >= day.date) continue
            val existing = byDate[entry.date]
            if (existing == null || (!existing.measured && entry.measured)) {
                byDate[entry.date] = entry
                merged++
            }
        }
        if (merged > 0) {
            history.clear()
            history.addAll(byDate.values.sortedBy { it.date }.takeLast(31))
            dirty = true
            persist()
        }
        return merged
    }

    @Synchronized fun persist() {
        val file = storageFile ?: return
        if (!dirty || day.date.isEmpty()) return
        try {
            val tmp = File(file.parentFile, file.name + ".tmp")
            tmp.bufferedWriter().use { out ->
                out.appendLine(day.date)
                out.appendLine(day.totals.joinToString(","))
                day.buckets.forEachIndexed { i, b -> if (b[0] > 0) out.appendLine("$i," + b.joinToString(",")) }
                history.forEach { out.appendLine("D,${it.date},${it.solar},${it.measured},${it.duration},${it.usedKwh ?: ""}") }
            }
            Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            dirty = false
        } catch (_: java.io.IOException) { /* Reintentar en el siguiente guardado. */ }
    }

    companion object {
        const val MIN_MAX_POWER_W = 2000
        const val MAX_INTERVAL_MS = 30_000L
        private const val QUARTER_MS = 15L * 60L * 1000L
        private const val KWH = 3_600_000_000f
        private const val SOLAR = 0
        private const val HOUSE = 1
        private const val IMPORT = 2
        private const val EXPORT = 3
        private const val SOLAR_MS = 4
        private const val HOUSE_MS = 5
        private const val GRID_MS = 6
        private const val PEAK = 7
        private const val COUNTER = 8
        private const val USED = 9
        private const val PAIRED_SOLAR = 10
        private const val PAIRED_HOUSE = 11
        private const val PAIRED_MS = 12

        private fun local(ms: Long) = Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault())
        fun formatDate(ms: Long) = local(ms).toLocalDate().toString()
        fun getMinuteOfDay(ms: Long) = local(ms).toLocalTime().toSecondOfDay() / 60
    }
}
