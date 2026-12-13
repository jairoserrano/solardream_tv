package dev.jairoserrano.solardream.driver

import dev.jairoserrano.solardream.dtu.DtuClient
import dev.jairoserrano.solardream.model.EnergyModel
import dev.jairoserrano.solardream.model.EnergySnapshot
import dev.jairoserrano.solardream.model.MeterConvention


/**
 * Driver para DTU Hoymiles (DTU-Pro, DTU-WLite) mediante protocolo local TCP (puerto 10081).
 */
class HoymilesDriver : InverterDriver {
    override val id: String = "HOYMILES"
    override val displayName: String = "Hoymiles DTU"
    override val defaultPort: Int = 10081

    private val model = EnergyModel(MeterConvention.CALIBRATED)

    private var first: Pair<String, EnergySnapshot>? = null

    override fun probe(host: String): Boolean {
        return try {
            val sample = read(host)
            if (sample.timestampSec <= 0) return false
            first = host to sample
            true
        } catch (_: Exception) {
            false
        }
    }

    override fun readSnapshot(host: String): EnergySnapshot {
        val cached = first
        first = null
        return cached?.takeIf { it.first == host }?.second ?: read(host)
    }

    private fun read(host: String): EnergySnapshot {
        val client = DtuClient(host, defaultPort)
        val raw = client.readRealData()
        return model.toSnapshot(raw)
    }
}
