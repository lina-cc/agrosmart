package com.agrosmart.iot

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.google.android.material.button.MaterialButton
import com.google.android.material.switchmaterial.SwitchMaterial
import kotlinx.coroutines.*

class MainActivity : AppCompatActivity() {

    private lateinit var bluetoothManager: BluetoothManager

    // UI Views
    private lateinit var tvConnectionStatus: TextView
    private lateinit var tvConnectedDevice: TextView
    private lateinit var tvAlertBanner: TextView
    private lateinit var btnConnectBt: MaterialButton
    private lateinit var switchSimulation: SwitchMaterial

    private lateinit var tvTempValue: TextView
    private lateinit var tvTempStatus: TextView
    private lateinit var tvHumValue: TextView
    private lateinit var tvHumStatus: TextView
    private lateinit var tvLightValue: TextView
    private lateinit var tvLightStatus: TextView

    private lateinit var tvServoState: TextView
    private lateinit var tvLedState: TextView
    private lateinit var tvBuzzerState: TextView

    private lateinit var btnClearLog: TextView
    private lateinit var tvSerialLog: TextView

    private var simulationJob: Job? = null
    private val mainScope = CoroutineScope(Dispatchers.Main + SupervisorJob())

    // Failsafe watchdog (Informe AgroSmart: timeout de 5 segundos)
    private var lastDataTimestamp: Long = 0
    private val watchdogHandler = Handler(Looper.getMainLooper())
    private val watchdogRunnable = object : Runnable {
        override fun run() {
            val now = System.currentTimeMillis()
            if (lastDataTimestamp > 0 && (now - lastDataTimestamp) > 5000) {
                // Timeout Failsafe
                tvAlertBanner.visibility = View.VISIBLE
                tvAlertBanner.text = "⚠️ MODO FAILSAFE ACTIVO: Sin señal de campo (> 5s). Cierre preventivo."
                tvServoState.text = "CERRADO (Failsafe)"
                tvServoState.setTextColor(Color.parseColor("#D32F2F"))
                tvLedState.text = "APAGADO"
                tvLedState.setTextColor(Color.parseColor("#64748B"))
            }
            watchdogHandler.postDelayed(this, 2000)
        }
    }

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { permissions ->
        val allGranted = permissions.all { it.value }
        if (allGranted) {
            showDevicePicker()
        } else {
            Toast.makeText(this, "Se requieren permisos Bluetooth para conectar", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        initViews()
        bluetoothManager = BluetoothManager(this)
        setupListeners()
        setupBluetoothCallbacks()

        // Iniciar watchdog cada 2 segundos
        watchdogHandler.post(watchdogRunnable)
    }

    private fun initViews() {
        tvConnectionStatus = findViewById(R.id.tvConnectionStatus)
        tvConnectedDevice = findViewById(R.id.tvConnectedDevice)
        tvAlertBanner = findViewById(R.id.tvAlertBanner)
        btnConnectBt = findViewById(R.id.btnConnectBt)
        switchSimulation = findViewById(R.id.switchSimulation)

        tvTempValue = findViewById(R.id.tvTempValue)
        tvTempStatus = findViewById(R.id.tvTempStatus)
        tvHumValue = findViewById(R.id.tvHumValue)
        tvHumStatus = findViewById(R.id.tvHumStatus)
        tvLightValue = findViewById(R.id.tvLightValue)
        tvLightStatus = findViewById(R.id.tvLightStatus)

        tvServoState = findViewById(R.id.tvServoState)
        tvLedState = findViewById(R.id.tvLedState)
        tvBuzzerState = findViewById(R.id.tvBuzzerState)

        btnClearLog = findViewById(R.id.btnClearLog)
        tvSerialLog = findViewById(R.id.tvSerialLog)
    }

    override fun onDestroy() {
        super.onDestroy()
        watchdogHandler.removeCallbacks(watchdogRunnable)
        simulationJob?.cancel()
        bluetoothManager.release()
        mainScope.cancel()
    }

    private fun setupListeners() {
        btnConnectBt.setOnClickListener {
            if (bluetoothManager.isConnected) {
                bluetoothManager.disconnect()
            } else {
                checkPermissionsAndConnect()
            }
        }

        switchSimulation.setOnCheckedChangeListener { _, isChecked ->
            if (isChecked) {
                if (bluetoothManager.isConnected) {
                    bluetoothManager.disconnect()
                }
                startSimulationMode()
            } else {
                stopSimulationMode()
            }
        }

        btnClearLog.setOnClickListener {
            tvSerialLog.text = ""
        }
    }

    private fun setupBluetoothCallbacks() {
        bluetoothManager.onStatusChanged = { status, isConnected ->
            tvConnectionStatus.text = if (isConnected) "Conectado" else "Desconectado"
            tvConnectionStatus.setTextColor(
                if (isConnected) Color.parseColor("#2E7D32") else Color.parseColor("#D32F2F")
            )
            btnConnectBt.text = if (isConnected) "Desconectar" else "Conectar Bluetooth"
            tvConnectedDevice.text = status
            if (isConnected) {
                appendLog(">>> Bluetooth enlazado con éxito.")
            }
        }

        bluetoothManager.onDataReceived = { line ->
            appendLog(line)
            val telemetry = TelemetryData.parse(line)
            if (telemetry != null) {
                updateUI(telemetry)
            }
        }

        bluetoothManager.onError = { error ->
            Toast.makeText(this, error, Toast.LENGTH_SHORT).show()
            appendLog("[ERROR] $error")
        }
    }

    private fun checkPermissionsAndConnect() {
        if (!bluetoothManager.isBluetoothSupported()) {
            Toast.makeText(this, "Este dispositivo no soporta Bluetooth", Toast.LENGTH_SHORT).show()
            return
        }

        val requiredPermissions = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            arrayOf(
                Manifest.permission.BLUETOOTH_CONNECT,
                Manifest.permission.BLUETOOTH_SCAN
            )
        } else {
            arrayOf(
                Manifest.permission.BLUETOOTH,
                Manifest.permission.BLUETOOTH_ADMIN,
                Manifest.permission.ACCESS_FINE_LOCATION
            )
        }

        val missing = requiredPermissions.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }

        if (missing.isEmpty()) {
            showDevicePicker()
        } else {
            permissionLauncher.launch(missing.toTypedArray())
        }
    }

    @SuppressLint("MissingPermission")
    private fun showDevicePicker() {
        val pairedDevices = bluetoothManager.getPairedDevices()
        if (pairedDevices.isEmpty()) {
            Toast.makeText(this, "No hay dispositivos Bluetooth vinculados (HC-05/HC-06). Empareje uno en Ajustes.", Toast.LENGTH_LONG).show()
            return
        }

        val deviceNames = pairedDevices.map { "${it.name ?: "Desconocido"}\n(${it.address})" }.toTypedArray()

        AlertDialog.Builder(this)
            .setTitle("Seleccione Módulo Bluetooth")
            .setItems(deviceNames) { _, which ->
                val selectedDevice = pairedDevices[which]
                switchSimulation.isChecked = false
                bluetoothManager.connect(selectedDevice)
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    /**
     * Actualiza la interfaz con la telemetría recibida o simulada.
     */
    private fun updateUI(data: TelemetryData) {
        lastDataTimestamp = System.currentTimeMillis()
        tvAlertBanner.visibility = View.GONE

        // 1. Temperatura
        tvTempValue.text = "${data.tempC} °C"
        tvTempStatus.text = data.tempStatus
        tvTempStatus.setTextColor(
            when {
                data.tempC < 10 || data.tempC > 38 -> Color.parseColor("#D32F2F")
                data.tempC > 28 -> Color.parseColor("#F57C00")
                else -> Color.parseColor("#2E7D32")
            }
        )

        // 2. Humedad
        tvHumValue.text = "${data.humedad} %"
        tvHumStatus.text = data.humStatus
        tvHumStatus.setTextColor(
            if (data.humedad > 75) Color.parseColor("#F57C00") else Color.parseColor("#2E7D32")
        )

        // 3. Luz LDR
        tvLightValue.text = "${data.nivelLuz}"
        tvLightStatus.text = data.lightStatus
        tvLightStatus.setTextColor(
            if (data.isLedOn) Color.parseColor("#7B1FA2") else Color.parseColor("#FFA726")
        )

        // 4. Actuador Tragaluz (Servo)
        if (data.isServoOpen) {
            tvServoState.text = "ABIERTO (90°)"
            tvServoState.setTextColor(Color.parseColor("#0288D1")) // Ventilando
        } else {
            tvServoState.text = "CERRADO (0°)"
            tvServoState.setTextColor(Color.parseColor("#2E7D32"))
        }

        // 5. Actuador LED UV
        if (data.isLedOn) {
            tvLedState.text = "ENCENDIDO"
            tvLedState.setTextColor(Color.parseColor("#7B1FA2"))
        } else {
            tvLedState.text = "APAGADO"
            tvLedState.setTextColor(Color.parseColor("#64748B"))
        }

        // 6. Actuador Alarma Buzzer
        if (data.isBuzzerAlert) {
            tvBuzzerState.text = "ALERTA (1000 Hz)"
            tvBuzzerState.setTextColor(Color.parseColor("#D32F2F"))
            tvAlertBanner.visibility = View.VISIBLE
            tvAlertBanner.text = if (data.tempC < 10) {
                "🚨 ALERTA CRÍTICA: RIESGO DE HELADA (${data.tempC}°C)!"
            } else {
                "🚨 ALERTA CRÍTICA: GOLPE TÉRMICO SEVERO (${data.tempC}°C)!"
            }
        } else {
            tvBuzzerState.text = "NORMAL"
            tvBuzzerState.setTextColor(Color.parseColor("#2E7D32"))
        }
    }

    private fun appendLog(line: String) {
        val currentText = tvSerialLog.text.toString()
        val lines = currentText.lines().takeLast(30).toMutableList()
        lines.add(line)
        tvSerialLog.text = lines.joinToString("\n")
    }

    /**
     * MODO SIMULACIÓN INTERACTIVA
     * Genera ciclos con variación de variables ambientales cada 1.5s para pruebas y demostraciones.
     */
    private fun startSimulationMode() {
        tvConnectionStatus.text = "Simulación Activa"
        tvConnectionStatus.setTextColor(Color.parseColor("#F57C00"))
        tvConnectedDevice.text = "Dispositivo: Generador Virtual AgroSmart"
        appendLog("=== INICIANDO MODO SIMULACIÓN ===")

        simulationJob?.cancel()
        simulationJob = mainScope.launch {
            var step = 0
            while (isActive) {
                // Alternamos entre escenarios para demostrar todas las reglas ciberfísicas
                val (t, h, l) = when (step % 5) {
                    0 -> Triple(22, 60, 650) // Óptimo
                    1 -> Triple(31, 55, 700) // Calor moderado -> Abre Tragaluz
                    2 -> Triple(24, 82, 500) // Exceso humedad -> Abre Tragaluz
                    3 -> Triple(20, 50, 180) // Penumbra -> Enciende LED UV
                    4 -> Triple(8, 65, 450)  // Helada -> Dispara Buzzer
                    else -> Triple(25, 60, 600)
                }

                // Generar trama delimitada estándar: <T:xx,H:yy,L:zz>
                val fakeFrame = "<T:$t,H:$h,L:$l>"
                appendLog("[SIM RX] $fakeFrame")
                val data = TelemetryData.parse(fakeFrame)
                if (data != null) {
                    updateUI(data)
                }

                step++
                delay(1500)
            }
        }
    }

    private fun stopSimulationMode() {
        simulationJob?.cancel()
        simulationJob = null
        tvConnectionStatus.text = "Desconectado"
        tvConnectionStatus.setTextColor(Color.parseColor("#D32F2F"))
        tvConnectedDevice.text = "Dispositivo: Ninguno seleccionado"
        appendLog("=== FIN MODO SIMULACIÓN ===")
    }
}
