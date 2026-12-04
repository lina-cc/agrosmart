package com.agrosmart.iot.protocol

import com.agrosmart.iot.TelemetryData
import com.agrosmart.iot.security.SecurityManager
import java.nio.charset.StandardCharsets

/**
 * Protocolo de comunicación serial bidireccional con verificación de integridad CRC-8 (polinomio 0x07).
 *
 * Formatos soportados:
 * 1. Telemetría segura (MCU -> App):
 *    <T:24,H:68,L:720,M:A,S:0,U:0,B:0,SEQ:15*CK:XX>
 * 2. Telemetría desde buffer offline del MCU (MCU -> App tras reconexión):
 *    <BUF:T:24,H:68,L:720,M:A,S:0,U:0,B:0,SEQ:12*CK:XX>
 * 3. Comando seguro (App -> MCU):
 *    <CMD:SERVO:OPEN,SEQ:1,TOK:AGRO26*CK:XX>
 * 4. Confirmación ACK (MCU -> App):
 *    <ACK:SERVO:OPEN,OK,SEQ:1*CK:XX>
 * 5. Retrocompatibilidad controlada (Ev1):
 *    <T:24,H:68,L:720>  o  "Temp: 24 °C | Humedad: 68 % | Luz (LDR): 720"
 */
object TelemetryProtocol {

    enum class IntegrityStatus(val label: String) {
        VALID_CRC8("CRC-8 OK"),
        LEGACY_UNVERIFIED("LEGACY (Sin CRC)"),
        CORRUPTED_REJECTED("CRC INVÁLIDO")
    }

    enum class DeviceCommand(val wireCode: String, val displayLabel: String) {
        MODE_AUTO("MODE:AUTO", "Modo Automático"),
        MODE_MANUAL("MODE:MANUAL", "Modo Manual"),
        SERVO_OPEN("SERVO:OPEN", "Abrir Tragaluz (90°)"),
        SERVO_CLOSE("SERVO:CLOSE", "Cerrar Tragaluz (0°)"),
        LED_ON("LED:ON", "Encender LED UV"),
        LED_OFF("LED:OFF", "Apagar LED UV"),
        BUZZER_MUTE("BUZZER:MUTE", "Silenciar Buzzer"),
        BUZZER_TEST("BUZZER:TEST", "Probar Buzzer"),
        POWER_NORMAL("POWER:NORMAL", "Energía Normal (1.5s)"),
        POWER_ECO("POWER:ECO", "Energía Eco (5s)"),
        POWER_LOW("POWER:LOW", "Energía Crítica (10s)"),
        PING("PING:STATUS", "Heartbeat PING"),
        SYNC_BUFFER("SYNC_BUF:ALL", "Sincronizar Buffer MCU"),
        FAILSAFE_RESET("FAILSAFE:RESET", "Reiniciar Failsafe")
    }

    data class AckFrame(
        val commandCode: String,
        val status: String,
        val seq: Int,
        val integrityStatus: IntegrityStatus
    )

    data class ParsedCommand(
        val commandCode: String,
        val seq: Int,
        val token: String,
        val isTokenValid: Boolean,
        val integrityStatus: IntegrityStatus
    )

    sealed class IncomingFrame {
        data class Telemetry(val data: TelemetryData) : IncomingFrame()
        data class Ack(val ack: AckFrame) : IncomingFrame()
        data class Command(val command: ParsedCommand) : IncomingFrame()
        data class Corrupted(val raw: String, val reason: String) : IncomingFrame()
        data class Ignored(val raw: String) : IncomingFrame()
    }

    data class IntegrityMetrics(
        val validCrcFrames: Int = 0,
        val legacyFrames: Int = 0,
        val corruptedFrames: Int = 0,
        val commandsSent: Int = 0,
        val acksReceived: Int = 0,
        val bufferedRecovered: Int = 0
    ) {
        val totalReceived: Int get() = validCrcFrames + legacyFrames + corruptedFrames
        val integrityRatePercent: Int
            get() = if (totalReceived == 0) 100 else ((validCrcFrames + legacyFrames) * 100) / totalReceived
    }

    private var txSequence = 0

    @Synchronized
    fun nextTxSequence(): Int {
        txSequence = (txSequence + 1) % 10000
        return txSequence
    }

    /**
     * Calcula CRC-8 estándar (SMBus, polinomio 0x07, valor inicial 0x00).
     * Idéntico bit a bit a la función crc8_calc() en el firmware Arduino C++.
     */
    fun computeCrc8(payload: String): Int {
        val bytes = payload.toByteArray(StandardCharsets.US_ASCII)
        var crc = 0x00
        for (b in bytes) {
            crc = crc xor (b.toInt() and 0xFF)
            for (bit in 0 until 8) {
                crc = if ((crc and 0x80) != 0) {
                    ((crc shl 1) xor 0x07) and 0xFF
                } else {
                    (crc shl 1) and 0xFF
                }
            }
        }
        return crc and 0xFF
    }

    fun formatCrc8Hex(payload: String): String = "%02X".format(computeCrc8(payload))

    /**
     * Construye una trama de comando firmada con secuencia, token de autorización y CRC-8.
     */
    fun buildCommandFrame(
        command: DeviceCommand,
        seq: Int = nextTxSequence(),
        token: String = SecurityManager.DEFAULT_COMMAND_TOKEN
    ): String {
        val payload = "CMD:${command.wireCode},SEQ:$seq,TOK:$token"
        val crc = formatCrc8Hex(payload)
        return "<$payload*CK:$crc>"
    }

    /**
     * Construye una trama de telemetría protegida con CRC-8 (usada por Modo Simulación y Modo Nodo 2do Android).
     */
    fun buildTelemetryFrame(
        tempC: Int,
        humedad: Int,
        nivelLuz: Int,
        mode: String = "AUTO",
        servoOpen: Boolean,
        ledOn: Boolean,
        buzzerAlert: Boolean,
        seq: Int,
        isBuffered: Boolean = false
    ): String {
        val m = if (mode.equals("MANUAL", ignoreCase = true)) "M" else "A"
        val s = if (servoOpen) 1 else 0
        val u = if (ledOn) 1 else 0
        val b = if (buzzerAlert) 1 else 0
        val prefix = if (isBuffered) "BUF:" else ""
        val payload = "${prefix}T:$tempC,H:$humedad,L:$nivelLuz,M:$m,S:$s,U:$u,B:$b,SEQ:$seq"
        val crc = formatCrc8Hex(payload)
        return "<$payload*CK:$crc>"
    }

    /**
     * Construye una trama ACK con CRC-8 (usada por Modo Nodo 2do Android).
     */
    fun buildAckFrame(commandCode: String, status: String = "OK", seq: Int): String {
        val payload = "ACK:$commandCode,$status,SEQ:$seq"
        val crc = formatCrc8Hex(payload)
        return "<$payload*CK:$crc>"
    }

    /**
     * Decodifica y valida cualquier trama entrante desde Bluetooth SPP / Serial.
     */
    fun parseIncomingLine(rawLine: String, sourceDevice: String = "HC-05"): IncomingFrame {
        val line = rawLine.trim()
        if (line.isEmpty()) return IncomingFrame.Ignored(rawLine)

        val start = line.indexOf('<')
        val end = line.indexOf('>', start + 1)

        if (start >= 0 && end > start) {
            val inner = line.substring(start + 1, end)
            val ckIndex = inner.indexOf("*CK:")

            val payload: String
            val integrity: IntegrityStatus

            if (ckIndex >= 0) {
                payload = inner.substring(0, ckIndex)
                val receivedCrc = inner.substring(ckIndex + 4).trim().uppercase()
                val expectedCrc = formatCrc8Hex(payload)
                if (receivedCrc != expectedCrc) {
                    return IncomingFrame.Corrupted(
                        raw = line,
                        reason = "CRC-8 inválido (recibido=$receivedCrc, esperado=$expectedCrc)"
                    )
                }
                integrity = IntegrityStatus.VALID_CRC8
            } else {
                payload = inner
                integrity = IntegrityStatus.LEGACY_UNVERIFIED
            }

            // 1. Trama ACK
            if (payload.startsWith("ACK:")) {
                val body = payload.removePrefix("ACK:")
                val parts = body.split(",")
                val cmdCode = parts.getOrNull(0)?.trim() ?: "UNKNOWN"
                val status = parts.getOrNull(1)?.trim() ?: "OK"
                val seq = parts.find { it.trim().startsWith("SEQ:") }
                    ?.substringAfter("SEQ:")?.trim()?.toIntOrNull() ?: -1
                return IncomingFrame.Ack(AckFrame(cmdCode, status, seq, integrity))
            }

            // 2. Trama CMD (cuando el teléfono actúa como Nodo IoT / 2do Android)
            if (payload.startsWith("CMD:")) {
                val body = payload.removePrefix("CMD:")
                val parts = body.split(",")
                val cmdCode = parts.getOrNull(0)?.trim() ?: ""
                val seq = parts.find { it.trim().startsWith("SEQ:") }
                    ?.substringAfter("SEQ:")?.trim()?.toIntOrNull() ?: -1
                val token = parts.find { it.trim().startsWith("TOK:") }
                    ?.substringAfter("TOK:")?.trim() ?: ""
                val tokenOk = token == SecurityManager.DEFAULT_COMMAND_TOKEN
                return IncomingFrame.Command(
                    ParsedCommand(cmdCode, seq, token, tokenOk, integrity)
                )
            }

            // 3. Trama de telemetría (en vivo o recuperada de buffer MCU)
            val isBuffered = payload.startsWith("BUF:")
            val telemetryBody = if (isBuffered) payload.removePrefix("BUF:") else payload
            val parsedTelemetry = parseTelemetryFields(telemetryBody, integrity, isBuffered, sourceDevice)
            return if (parsedTelemetry != null) {
                IncomingFrame.Telemetry(parsedTelemetry)
            } else {
                IncomingFrame.Corrupted(line, "Campos fuera de rango o estructura inválida")
            }
        }

        // 4. Retrocompatibilidad Monitor Serie Debug (Ev1)
        val legacyDebug = parseLegacyDebugLine(line, sourceDevice)
        if (legacyDebug != null) {
            return IncomingFrame.Telemetry(legacyDebug)
        }

        return IncomingFrame.Ignored(line)
    }

    private fun parseTelemetryFields(
        content: String,
        integrity: IntegrityStatus,
        isBuffered: Boolean,
        sourceDevice: String
    ): TelemetryData? {
        var temp: Int? = null
        var hum: Int? = null
        var light: Int? = null
        var mode = "AUTO"
        var servoState: Boolean? = null
        var ledState: Boolean? = null
        var buzzerState: Boolean? = null
        var seq = -1

        for (rawPart in content.split(",")) {
            val part = rawPart.trim()
            when {
                part.startsWith("T:") -> temp = part.substring(2).trim().toIntOrNull()
                part.startsWith("H:") -> hum = part.substring(2).trim().toIntOrNull()
                part.startsWith("L:") -> light = part.substring(2).trim().toIntOrNull()
                part.startsWith("M:") -> mode = if (part.substring(2).trim().equals("M", true)) "MANUAL" else "AUTO"
                part.startsWith("S:") -> servoState = part.substring(2).trim() == "1"
                part.startsWith("U:") -> ledState = part.substring(2).trim() == "1"
                part.startsWith("B:") -> buzzerState = part.substring(2).trim() == "1"
                part.startsWith("SEQ:") -> seq = part.substring(4).trim().toIntOrNull() ?: -1
            }
        }

        if (temp == null || hum == null || light == null) return null
        // Sanitización y verificación de rangos físicos reales (protección contra inyección/corrupción)
        if (temp !in -40..85 || hum !in 0..100 || light !in 0..1023) return null

        return TelemetryData(
            tempC = temp,
            humedad = hum,
            nivelLuz = light,
            mode = mode,
            servoStateOverride = servoState,
            ledStateOverride = ledState,
            buzzerStateOverride = buzzerState,
            seq = seq,
            integrityStatus = integrity,
            isBufferedFromMcu = isBuffered,
            sourceDevice = sourceDevice
        )
    }

    private fun parseLegacyDebugLine(line: String, sourceDevice: String): TelemetryData? {
        return try {
            val tempRegex = Regex("""Temp:\s*(-?\d+)""")
            val humRegex = Regex("""Humedad:\s*(\d+)""")
            val luzRegex = Regex("""Luz(?:\s*\(LDR\))?:\s*(\d+)""")

            val t = tempRegex.find(line)?.groupValues?.get(1)?.toIntOrNull()
            val h = humRegex.find(line)?.groupValues?.get(1)?.toIntOrNull()
            val l = luzRegex.find(line)?.groupValues?.get(1)?.toIntOrNull()

            if (t != null && h != null && l != null && t in -40..85 && h in 0..100 && l in 0..1023) {
                TelemetryData(
                    tempC = t,
                    humedad = h,
                    nivelLuz = l,
                    integrityStatus = IntegrityStatus.LEGACY_UNVERIFIED,
                    sourceDevice = sourceDevice
                )
            } else null
        } catch (_: Exception) {
            null
        }
    }
}
