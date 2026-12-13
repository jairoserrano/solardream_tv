package dev.jairoserrano.solardream.model

import java.time.LocalDate
import kotlin.math.roundToInt

data class SourceStatus(val name: String, val watts: Int?, val stale: Boolean = false)

class Freshness {
    private var last = 0L
    private var since = 0L
    fun valid(stamp: Long, elapsed: Long): Boolean {
        if (stamp <= 0) return false
        if (last != stamp) { last = stamp; since = elapsed }
        return elapsed - since < 180_000
    }
}

data class Site(
    val kwp: Double = 0.0, val capacity: Double = 0.0, val tariff: Double = 0.0,
    val currency: String = "COP", val pvScale: Double = 1.0, val gridScale: Double = 1.0,
    val serials: List<Long> = emptyList(), val rotation: Int = 0, val dim: Boolean = true,
    val batterySign: Int = 1,
) {
    init {
        require(kwp in 0.0..10000.0 && capacity in 0.0..100000.0 && tariff in 0.0..10000000.0)
        require(currency.matches(Regex("[A-Z]{3}")) && pvScale in 0.001..1000.0 &&
            kotlin.math.abs(gridScale) in 0.001..1000.0 && batterySign in listOf(-1,1))
        require(serials.size <= 4 && serials.all { it in 0..4294967295L })
        require(rotation == 0 || rotation in 15..3600)
    }
    fun calibrate(raw: EnergySnapshot): EnergySnapshot {
        fun scaled(w: Int, k: Double): Int {
            val v = w * k
            require(v in -100000000.0..100000000.0)
            return v.roundToInt()
        }
        val pv = scaled(raw.productionW, pvScale).coerceAtLeast(0)
        val grid = scaled(raw.gridW, gridScale)
        val battery = raw.batteryW?.times(batterySign)
        val home = when {
            !raw.houseEstimated -> raw.houseW
            !raw.hasMeter || raw.batteryConfigured && battery == null -> null
            else -> (pv - grid + (battery ?: 0)).coerceAtLeast(0)
        }
        return raw.copy(productionW = pv, gridW = grid, batteryW = battery, houseW = home)
    }
    fun hours(s: EnergySnapshot?): Double? {
        val soc = s?.batteryPercent ?: return null
        val discharge = s.batteryW ?: return null
        if (discharge < 5 || capacity <= 0) return null
        return capacity * 10 * soc / discharge
    }
    fun savings(series: TimelineSeries, date: LocalDate): Pair<Double?, Double?> {
        if (tariff <= 0) return null to null
        val month = date.toString().take(7)
        val past = series.past.filter { it.date.startsWith(month) }.mapNotNull { it.usedKwh }
        val observed = past + listOfNotNull(series.usedKwh)
        return series.usedKwh?.times(tariff) to observed.takeIf { it.isNotEmpty() }?.sum()?.times(tariff)
    }
}
