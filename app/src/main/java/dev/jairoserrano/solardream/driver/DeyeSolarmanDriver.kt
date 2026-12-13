package dev.jairoserrano.solardream.driver

import dev.jairoserrano.solardream.model.EnergySnapshot
import kotlin.math.max

/**
 * Driver para inversores Deye, SunSynk y Sol-Ark mediante protocolo Solarman V5 (puerto 8899)
 * o Modbus TCP directo (puerto 502).
 */
class DeyeSolarmanDriver(
    private val solarmanClient: SolarmanV5Client = SolarmanV5Client(),
    private val modbusClient: ModbusTcpClient = ModbusTcpClient(),
    private val serial: Long = 0,
    private val hybrid: Boolean = false,
) : InverterDriver {
    override val id: String = if (hybrid) "DEYE_HYBRID" else "DEYE"
    override val displayName: String = "Deye / SunSynk"
    override val defaultPort: Int = 8899

    // Un bloque Modbus legible no identifica al fabricante. Selección explícita.
    override fun probe(host: String) = false

    override fun readSnapshot(host: String): EnergySnapshot {
        val logger = serial != 0L || solarmanClient.ping(host, 8899)
        fun block(start: Int, count: Int) = if (logger)
            solarmanClient.readHoldingRegisters(host, loggerSerial = serial, startAddress = start, quantity = count)
        else modbusClient.readRegisters(host, startAddress = start, quantity = count)
        return if (hybrid) decodeHybrid(block(169, 22))
        else decode(block(60, 52), runCatching { block(175, 16) }.getOrNull())
    }

    // Deye/Sunsynk single phase, dos MPPT. No usar con el mapa trifásico.
    internal fun decodeHybrid(regs: IntArray): EnergySnapshot {
        require(regs.size == 22)
        fun signed(address: Int) = regs[address - 169].takeUnless { it == 0x8000 }?.toShort()?.toInt()
        val pv = regs[17] + regs[18]
        require(regs[17] in 0..32767 && regs[18] in 0..32767)
        val grid = signed(169)?.let { -it }
        val load = signed(178)?.takeIf { it >= 0 }
        val base = EnergySnapshot(pv, grid ?: 0, load, 0, System.currentTimeMillis()/1000,
            grid != null, dailyAvailable = false, houseEstimated = load == null && grid != null)
        return dev.jairoserrano.solardream.model.Plant.battery(base, regs[15].takeIf { it in 0..100 }, signed(190))
    }

    internal fun decode(block1: IntArray, block2: IntArray?): EnergySnapshot {
        require(block1.size >= 50)
        val pv = (block1[48] + block1[49]).takeIf { it > 0 } ?: block1[5]
        val grid = block2?.getOrNull(14)?.takeUnless { it == 0x8000 }?.toShort()?.toInt()
        val load = block2?.getOrNull(3)?.takeIf { it in 1..65534 }
        return EnergySnapshot(pv, grid ?: 0, load ?: grid?.let { max(0, pv - it) },
            block1[0].toLong() * 100, System.currentTimeMillis() / 1000, grid != null,
            houseEstimated = load == null && grid != null)
    }
}
