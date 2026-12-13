package dev.jairoserrano.solardream.driver

import android.util.Log

/**
 * Autodetector inteligente que descubre el tipo de inversor en la IP dada.
 */
class InverterAutodetector(
    val drivers: List<InverterDriver> = listOf(
        HoymilesDriver(),
        SunSpecModbusDriver(),
        DeyeSolarmanDriver(),
        DeyeSolarmanDriver(hybrid = true),
        SolaxModbusDriver(),
    ),
) {

    /**
     * Prueba los drivers en secuencia hasta encontrar el que responda afirmativamente.
     */
    fun detect(host: String): InverterDriver = identify(host) ?: drivers.first()

    fun identify(host: String): InverterDriver? {
        Log.i(TAG, "Iniciando autodetección de inversor en $host...")
        for (candidate in drivers) {
            // Una sonda conserva la página DTU o la base SunSpec de una única dirección.
            val driver = when (candidate) {
                is HoymilesDriver -> HoymilesDriver()
                is SunSpecModbusDriver -> SunSpecModbusDriver()
                else -> candidate
            }
            try {
                Log.d(TAG, "Probando driver ${driver.displayName} (puerto ${driver.defaultPort})...")
                if (driver.probe(host)) {
                    Log.i(TAG, "¡Inversor detectado con éxito!: ${driver.displayName} en $host")
                    return driver
                }
            } catch (e: Exception) {
                Log.d(TAG, "Fallo en sondeo de ${driver.displayName}: ${e.message}")
            }
        }
        Log.w(TAG, "No se detectó un protocolo específico.")
        return null
    }

    fun getDriverById(id: String): InverterDriver {
        return drivers.firstOrNull { it.id.equals(id, ignoreCase = true) } ?: drivers.first()
    }

    private companion object {
        const val TAG = "InverterAutodetector"
    }
}
