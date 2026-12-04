package com.agrosmart.iot.power

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.PowerManager
import com.agrosmart.iot.protocol.TelemetryProtocol

/**
 * Gestor de optimización de consumo energético para el dispositivo móvil y el nodo IoT (Criterio 3.1.3.25).
 *
 * Monitorea el nivel real de batería y modo de ahorro de Android para adaptar dinámicamente:
 * - El intervalo de muestreo y transmisión serial (1.5s / 5s / 10s).
 * - La frecuencia del heartbeat Bluetooth y la política de sincronización externa.
 * - El perfil de energía del microcontrolador mediante comandos <CMD:POWER:...>.
 */
class PowerProfileManager(private val context: Context) {

    enum class PowerProfile(
        val label: String,
        val intervalMs: Long,
        val heartbeatMs: Long,
        val mcuCommand: TelemetryProtocol.DeviceCommand,
        val estimatedMcuMa: Int,
        val estimatedAppDrainPerHourPct: Double
    ) {
        NORMAL(
            label = "Normal (1.5s)",
            intervalMs = 1500L,
            heartbeatMs = 4000L,
            mcuCommand = TelemetryProtocol.DeviceCommand.POWER_NORMAL,
            estimatedMcuMa = 92,
            estimatedAppDrainPerHourPct = 4.2
        ),
        ECO(
            label = "Eco (5s)",
            intervalMs = 5000L,
            heartbeatMs = 8000L,
            mcuCommand = TelemetryProtocol.DeviceCommand.POWER_ECO,
            estimatedMcuMa = 54,
            estimatedAppDrainPerHourPct = 2.1
        ),
        CRITICAL(
            label = "Crítico (10s)",
            intervalMs = 10000L,
            heartbeatMs = 12000L,
            mcuCommand = TelemetryProtocol.DeviceCommand.POWER_LOW,
            estimatedMcuMa = 38,
            estimatedAppDrainPerHourPct = 1.2
        )
    }

    data class BatteryStatus(
        val percent: Int,
        val isCharging: Boolean,
        val osPowerSaveMode: Boolean
    )

    var currentProfile: PowerProfile = PowerProfile.NORMAL
        private set

    fun readBatteryStatus(): BatteryStatus {
        val intent = context.applicationContext.registerReceiver(
            null,
            IntentFilter(Intent.ACTION_BATTERY_CHANGED)
        )
        val level = intent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = intent?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val status = intent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val percent = if (level >= 0 && scale > 0) (level * 100) / scale else 100
        val isCharging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
            status == BatteryManager.BATTERY_STATUS_FULL

        val pm = context.applicationContext.getSystemService(Context.POWER_SERVICE) as PowerManager
        return BatteryStatus(
            percent = percent,
            isCharging = isCharging,
            osPowerSaveMode = pm.isPowerSaveMode
        )
    }

    fun setProfile(profile: PowerProfile) {
        currentProfile = profile
    }

    fun setProfileByName(name: String): PowerProfile {
        currentProfile = try {
            PowerProfile.valueOf(name)
        } catch (_: Exception) {
            PowerProfile.NORMAL
        }
        return currentProfile
    }

    /**
     * Recomienda ajuste automático a perfil Crítico/Eco si la batería baja del 20% o Android activa ahorro.
     */
    fun recommendProfile(): PowerProfile {
        val status = readBatteryStatus()
        return when {
            !status.isCharging && status.percent <= 20 -> PowerProfile.CRITICAL
            status.osPowerSaveMode || (!status.isCharging && status.percent <= 35) -> PowerProfile.ECO
            else -> currentProfile
        }
    }

    fun nextProfile(): PowerProfile {
        currentProfile = when (currentProfile) {
            PowerProfile.NORMAL -> PowerProfile.ECO
            PowerProfile.ECO -> PowerProfile.CRITICAL
            PowerProfile.CRITICAL -> PowerProfile.NORMAL
        }
        return currentProfile
    }
}
