package dev.jairoserrano.solardream.driver

import dev.jairoserrano.solardream.model.EnergySnapshot
import kotlin.math.max
import kotlin.math.pow

/**
 * Driver universal para inversores que cumplen el estándar industrial SunSpec Modbus TCP (puerto 502).
 * Compatible con Fronius, SolarEdge, SMA, Schneider, ABB, Sungrow, etc.
 */
class SunSpecModbusDriver(private val client: ModbusTcpClient = ModbusTcpClient()) : InverterDriver {
    override val id: String = "SUNSPEC"
    override val displayName: String = "SunSpec (Fronius/SMA/SolarEdge)"
    override val defaultPort: Int = 502

    private var baseAddress: Int = 40000

    override fun probe(host: String): Boolean {
        if (!client.ping(host, defaultPort)) return false

        // Las direcciones base estandar para buscar "SunS" son 40000, 40001 o 0
        for (candidate in listOf(40000, 40001, 0)) {
            try {
                val regs = client.readRegisters(host, port = defaultPort, unitId = 1, functionCode = 0x03, startAddress = candidate, quantity = 2)
                if (regs.size >= 2 && regs[0] == 0x5375 && regs[1] == 0x6E53) { // "SunS"
                    baseAddress = candidate
                    return true
                }
            } catch (_: Exception) {
                // Siguiente candidato
            }
        }
        return false
    }

    override fun readSnapshot(host: String): EnergySnapshot {
        // 1. Leer encabezado y longitud del modelo común (Modelo 1)
        // Regs: [0, 1] = "SunS", [2] = ModelID (1), [3] = ModelLength L
        val head = client.readRegisters(host, port = defaultPort, unitId = 1, functionCode = 0x03, startAddress = baseAddress, quantity = 4)
        require(head[0] == 0x5375 && head[1] == 0x6E53 && head[2] == 1)
        val commonLen = head[3]

        // 2. El modelo de inversor (Model 101/102/103) comienza inmediatamente despues del Modelo 1:
        // offset = baseAddress + 4 + commonLen
        val inverterStart = baseAddress + 4 + commonLen
        val invData = client.readRegisters(host, port = defaultPort, unitId = 1, functionCode = 0x03, startAddress = inverterStart, quantity = 30)

        val productionW = watts(invData).coerceAtLeast(0)
        val meterStart = inverterStart + 2 + invData[1]
        val meter = runCatching {
            val data = client.readRegisters(host, port = defaultPort, unitId = 1, functionCode = 3,
                startAddress = meterStart, quantity = 23)
            require(data[0] in 201..203)
            watts(data)
        }.getOrNull()
        return EnergySnapshot(productionW, meter ?: 0, meter?.let { max(0, productionW - it) },
            0, System.currentTimeMillis() / 1000, meter != null,
            dailyAvailable = false, houseEstimated = meter != null)
    }

    companion object {
        // SunSpec SMDX: desplazamientos del bloque + dos registros de cabecera (ID y longitud).
        internal fun watts(data: IntArray): Int {
            val (power, factor) = when (data[0]) {
                in 101..103 -> 14 to 15
                in 201..203 -> 18 to 22
                else -> error("Unsupported SunSpec model")
            }
            require(data[1] >= factor - 1 && data.size > factor)
            val raw = data[power].toShort().toInt()
            val scale = data[factor].toShort().toInt()
            require(raw != -32768 && scale in -6..6)
            val w = raw * 10.0.pow(scale.toDouble())
            require(w in -10_000_000.0..10_000_000.0)
            return kotlin.math.round(w).toInt()
        }
    }
}
