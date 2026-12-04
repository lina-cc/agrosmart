package com.agrosmart.iot

import com.agrosmart.iot.protocol.TelemetryProtocol
import com.agrosmart.iot.protocol.TelemetryProtocol.DeviceCommand
import com.agrosmart.iot.protocol.TelemetryProtocol.IncomingFrame
import com.agrosmart.iot.protocol.TelemetryProtocol.IntegrityStatus
import org.junit.Assert.*
import org.junit.Test

class TelemetryProtocolTest {

    @Test
    fun crc8_isDeterministicAndMatchesKnownVector() {
        val payload = "T:24,H:68,L:720,M:A,S:0,U:0,B:0,SEQ:1"
        val crc1 = TelemetryProtocol.formatCrc8Hex(payload)
        val crc2 = TelemetryProtocol.formatCrc8Hex(payload)
        assertEquals(crc1, crc2)
        assertEquals(2, crc1.length)
        // Vector estándar SMBus CRC-8 para "123456789" es 0xF4
        assertEquals("F4", TelemetryProtocol.formatCrc8Hex("123456789"))
    }

    @Test
    fun buildAndParseTelemetryFrame_validatesCrcAndFields() {
        val frame = TelemetryProtocol.buildTelemetryFrame(
            tempC = 31,
            humedad = 78,
            nivelLuz = 250,
            mode = "AUTO",
            servoOpen = true,
            ledOn = true,
            buzzerAlert = false,
            seq = 42
        )

        val parsed = TelemetryProtocol.parseIncomingLine(frame, "HC-05")
        assertTrue(parsed is IncomingFrame.Telemetry)
        val data = (parsed as IncomingFrame.Telemetry).data
        assertEquals(31, data.tempC)
        assertEquals(78, data.humedad)
        assertEquals(250, data.nivelLuz)
        assertTrue(data.isServoOpen)
        assertTrue(data.isLedOn)
        assertFalse(data.isBuzzerAlert)
        assertEquals(42, data.seq)
        assertEquals(IntegrityStatus.VALID_CRC8, data.integrityStatus)
        assertFalse(data.isBufferedFromMcu)
    }

    @Test
    fun corruptedCrcFrame_isRejected() {
        val valid = TelemetryProtocol.buildTelemetryFrame(
            tempC = 24, humedad = 60, nivelLuz = 600,
            mode = "AUTO", servoOpen = false, ledOn = false, buzzerAlert = false, seq = 7
        )
        // Alterar un carácter de temperatura sin recalcular CRC
        val tampered = valid.replace("T:24", "T:94")
        val parsed = TelemetryProtocol.parseIncomingLine(tampered, "HC-05")
        assertTrue(parsed is IncomingFrame.Corrupted)
    }

    @Test
    fun outOfRangePhysicalValues_areRejected() {
        val payload = "T:150,H:60,L:600,M:A,S:0,U:0,B:0,SEQ:3"
        val crc = TelemetryProtocol.formatCrc8Hex(payload)
        val parsed = TelemetryProtocol.parseIncomingLine("<$payload*CK:$crc>", "HC-05")
        assertTrue(parsed is IncomingFrame.Corrupted)
    }

    @Test
    fun commandAndAckFrames_roundTripCorrectly() {
        val cmdFrame = TelemetryProtocol.buildCommandFrame(DeviceCommand.SERVO_OPEN, seq = 10)
        val parsedCmd = TelemetryProtocol.parseIncomingLine(cmdFrame, "Controller")
        assertTrue(parsedCmd is IncomingFrame.Command)
        val cmd = (parsedCmd as IncomingFrame.Command).command
        assertEquals("SERVO:OPEN", cmd.commandCode)
        assertEquals(10, cmd.seq)
        assertTrue(cmd.isTokenValid)
        assertEquals(IntegrityStatus.VALID_CRC8, cmd.integrityStatus)

        val ackFrame = TelemetryProtocol.buildAckFrame("SERVO:OPEN", "OK", 10)
        val parsedAck = TelemetryProtocol.parseIncomingLine(ackFrame, "HC-05")
        assertTrue(parsedAck is IncomingFrame.Ack)
        val ack = (parsedAck as IncomingFrame.Ack).ack
        assertEquals("SERVO:OPEN", ack.commandCode)
        assertEquals("OK", ack.status)
        assertEquals(10, ack.seq)
    }

    @Test
    fun bufferedFrame_setsBufferedFlag() {
        val bufFrame = TelemetryProtocol.buildTelemetryFrame(
            tempC = 22, humedad = 55, nivelLuz = 500,
            mode = "AUTO", servoOpen = false, ledOn = false, buzzerAlert = false,
            seq = 12, isBuffered = true
        )
        val parsed = TelemetryProtocol.parseIncomingLine(bufFrame, "HC-05")
        assertTrue(parsed is IncomingFrame.Telemetry)
        assertTrue((parsed as IncomingFrame.Telemetry).data.isBufferedFromMcu)
    }

    @Test
    fun legacyEv1Format_remainsBackwardCompatible() {
        val parsed = TelemetryProtocol.parseIncomingLine("<T:24,H:68,L:720>", "HC-05")
        assertTrue(parsed is IncomingFrame.Telemetry)
        val data = (parsed as IncomingFrame.Telemetry).data
        assertEquals(24, data.tempC)
        assertEquals(IntegrityStatus.LEGACY_UNVERIFIED, data.integrityStatus)
    }
}
