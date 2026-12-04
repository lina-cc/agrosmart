package com.agrosmart.iot

data class TelemetryData(
    val tempC: Int,
    val humedad: Int,
    val nivelLuz: Int,
    val timestamp: Long = System.currentTimeMillis()
) {
    // Reglas ciberfísicas según Informe AgroSmart (Sección 6.2)
    val isServoOpen: Boolean
        get() = tempC > 28 || humedad > 75

    val isLedOn: Boolean
        get() = nivelLuz < 300

    val isBuzzerAlert: Boolean
        get() = tempC < 10 || tempC > 38

    val tempStatus: String
        get() = when {
            tempC < 10 -> "Alerta: Helada (<10°C)"
            tempC in 10..17 -> "Fresco"
            tempC in 18..28 -> "Óptimo (18-28°C)"
            tempC in 29..38 -> "Alza Térmica (>28°C)"
            else -> "Golpe Severo (>38°C)"
        }

    val humStatus: String
        get() = when {
            humedad < 40 -> "Suelo Seco (<40%)"
            humedad in 40..75 -> "Óptimo (40-75%)"
            else -> "Exceso Humedad (>75%)"
        }

    val lightStatus: String
        get() = if (nivelLuz < 300) "Penumbra (<300)" else "Radiación OK (>=300)"

    companion object {
        /**
         * Parsea una trama serial.
         * Soporta:
         * 1. Protocolo Formal Delimitado: <T:24,H:68,L:720>
         * 2. Formato Monitor Serie Debug: "Temp: 24 °C | Humedad: 68 % | Luz (LDR): 720"
         */
        fun parse(rawLine: String): TelemetryData? {
            val line = rawLine.trim()

            // 1. Caso Formato Formal: <T:24,H:68,L:720>
            if (line.contains("<") && line.contains(">")) {
                val start = line.indexOf('<')
                val end = line.indexOf('>', start)
                if (end > start) {
                    val content = line.substring(start + 1, end)
                    // Ej: T:24,H:68,L:720
                    var temp: Int? = null
                    var hum: Int? = null
                    var light: Int? = null

                    val parts = content.split(",")
                    for (part in parts) {
                        val clean = part.trim()
                        if (clean.startsWith("T:")) temp = clean.substring(2).trim().toIntOrNull()
                        else if (clean.startsWith("H:")) hum = clean.substring(2).trim().toIntOrNull()
                        else if (clean.startsWith("L:")) light = clean.substring(2).trim().toIntOrNull()
                    }

                    if (temp != null && hum != null && light != null) {
                        return TelemetryData(temp, hum, light)
                    }
                }
            }

            // 2. Caso Formato Monitor Serie Debug:
            // "Temp: 24 °C | Humedad: 68 % | Luz (LDR): 720"
            try {
                val tempRegex = Regex("""Temp:\s*(-?\d+)""")
                val humRegex = Regex("""Humedad:\s*(\d+)""")
                val luzRegex = Regex("""Luz(?:\s*\(LDR\))?:\s*(\d+)""")

                val tMatch = tempRegex.find(line)?.groupValues?.get(1)?.toIntOrNull()
                val hMatch = humRegex.find(line)?.groupValues?.get(1)?.toIntOrNull()
                val lMatch = luzRegex.find(line)?.groupValues?.get(1)?.toIntOrNull()

                if (tMatch != null && hMatch != null && lMatch != null) {
                    return TelemetryData(tMatch, hMatch, lMatch)
                }
            } catch (e: Exception) {
                // Ignore parse errors
            }

            return null
        }
    }
}

