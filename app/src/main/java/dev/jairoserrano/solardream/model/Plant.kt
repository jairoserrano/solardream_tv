package dev.jairoserrano.solardream.model

import java.security.MessageDigest

/** El primer equipo contiene el medidor compartido de la instalación. */
object Plant {
    fun id(key: String) = MessageDigest.getInstance("SHA-256").digest(key.toByteArray())
        .take(16).joinToString("") { "%02x".format(it) }

    fun combine(parts: List<EnergySnapshot>): EnergySnapshot {
        val primary = parts.first()
        if (parts.size == 1) return primary
        val solar = parts.sumOf { it.productionW }
        val batteries = parts.filter { it.batteryConfigured }
        val combined = primary.copy(
            productionW = solar, dailyAvailable = parts.all { it.dailyAvailable },
            producedTodayWh = parts.sumOf { it.producedTodayWh },
            houseW = if (primary.hasMeter) (solar - primary.gridW).coerceAtLeast(0) else null,
            houseEstimated = primary.hasMeter,
        )
        if (batteries.isEmpty()) return combined
        return battery(combined, batteries.singleOrNull()?.batteryPercent,
            if (batteries.all { it.batteryW != null }) batteries.sumOf { it.batteryW!! } else null)
    }

    fun battery(input: EnergySnapshot, percent: Int?, watts: Int?): EnergySnapshot {
        val load = when {
            !input.houseEstimated -> input.houseW
            input.hasMeter && watts != null -> (input.productionW + watts - input.gridW).coerceAtLeast(0)
            else -> null
        }
        return input.copy(batteryPercent = percent, batteryW = watts, batteryConfigured = true, houseW = load)
    }

    fun hosts(input: String): List<String> {
        val list = input.split(',').map { it.trim() }
        require(list.size in 1..4 && list.distinct().size == list.size)
        for (host in list) {
            val parts = host.split('.')
            require(parts.size == 4 && parts.all { it.toIntOrNull() in 0..255 && it.toInt().toString() == it })
            val a = parts[0].toInt()
            val b = parts[1].toInt()
            require(a == 10 || a == 172 && b in 16..31 || a == 192 && b == 168)
        }
        return list
    }
}
