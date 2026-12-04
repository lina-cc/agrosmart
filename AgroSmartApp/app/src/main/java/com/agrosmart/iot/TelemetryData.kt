package com.agrosmart.iot

import com.agrosmart.iot.protocol.TelemetryProtocol

data class TelemetryData(
    val tempC: Int,
    val humedad: Int,
    val nivelLuz: Int,
    val timestamp: Long = System.currentTimeMillis(),
    val mode: String = "AUTO",
    val servoStateOverride: Boolean? = null,
    val ledStateOverride: Boolean? = null,
    val buzzerStateOverride: Boolean? = null,
    val seq: Int = -1,
    val integrityStatus: TelemetryProtocol.IntegrityStatus = TelemetryProtocol.IntegrityStatus.VALID_CRC8,
    val isBufferedFromMcu: Boolean = false,
    val sourceDevice: String = "HC-05",
    val synced: Boolean = false,
    val id: Long = 0L
) {
    // Reglas ciberfísicas AgroSmart (en modo MANUAL prevalece el estado reportado por el actuador)
    val isServoOpen: Boolean
        get() = servoStateOverride ?: (tempC > 28 || humedad > 75)

    val isLedOn: Boolean
        get() = ledStateOverride ?: (nivelLuz < 300)

    val isBuzzerAlert: Boolean
        get() = buzzerStateOverride ?: (tempC < 10 || tempC > 38)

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
         * Mantiene compatibilidad directa con invocaciones simples delegando al protocolo seguro CRC-8.
         */
        fun parse(rawLine: String, sourceDevice: String = "HC-05"): TelemetryData? {
            return when (val frame = TelemetryProtocol.parseIncomingLine(rawLine, sourceDevice)) {
                is TelemetryProtocol.IncomingFrame.Telemetry -> frame.data
                else -> null
            }
        }
    }
}
