package com.agrosmart.iot

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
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
import com.agrosmart.iot.data.AgroSmartDbHelper
import com.agrosmart.iot.data.ExternalSyncManager
import com.agrosmart.iot.power.PowerProfileManager
import com.agrosmart.iot.protocol.TelemetryProtocol
import com.agrosmart.iot.protocol.TelemetryProtocol.DeviceCommand
import com.agrosmart.iot.security.SessionManager
import com.google.android.material.button.MaterialButton
import com.google.android.material.switchmaterial.SwitchMaterial
import kotlinx.coroutines.*

class MainActivity : AppCompatActivity() {

    private lateinit var bluetoothManager: BluetoothManager
    private lateinit var dbHelper: AgroSmartDbHelper
    private lateinit var sessionManager: SessionManager
    private lateinit var syncManager: ExternalSyncManager
    private lateinit var powerManager: PowerProfileManager
    private var currentSession: SessionManager.UserSession? = null

    // UI Views
    private lateinit var tvUserSession: TextView
    private lateinit var tvConnectionStatus: TextView
    private lateinit var btnLogout: MaterialButton
    private lateinit var tvConnectedDevice: TextView
    private lateinit var tvIntegritySummary: TextView
    private lateinit var tvAlertBanner: TextView
    private lateinit var btnConnectBt: MaterialButton
    private lateinit var switchSimulation: SwitchMaterial
    private lateinit var btnOpenNodeServer: MaterialButton
    private lateinit var btnPowerProfile: MaterialButton
    private lateinit var switchAutoReconnect: SwitchMaterial

    private lateinit var tvTempValue: TextView
    private lateinit var tvTempStatus: TextView
    private lateinit var tvHumValue: TextView
    private lateinit var tvHumStatus: TextView
    private lateinit var tvLightValue: TextView
    private lateinit var tvLightStatus: TextView

    private lateinit var tvControlModeBadge: TextView
    private lateinit var btnModeAuto: MaterialButton
    private lateinit var btnModeManual: MaterialButton
    private lateinit var tvServoState: TextView
    private lateinit var btnServoOpen: MaterialButton
    private lateinit var btnServoClose: MaterialButton
    private lateinit var tvLedState: TextView
    private lateinit var btnLedOn: MaterialButton
    private lateinit var btnLedOff: MaterialButton
    private lateinit var tvBuzzerState: TextView
    private lateinit var btnBuzzerMute: MaterialButton
    private lateinit var btnBuzzerTest: MaterialButton

    private lateinit var btnOpenHistorySync: MaterialButton
    private lateinit var btnSyncMcuBuffer: MaterialButton
    private lateinit var btnTestCorruptFrame: MaterialButton
    private lateinit var btnClearLog: TextView
    private lateinit var tvSerialLog: TextView

    // Estado operativo y métricas
    private var simulationJob: Job? = null
    private val mainScope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private var integrityMetrics = TelemetryProtocol.IntegrityMetrics()
    private var currentMode = "AUTO"
    private var simManualServo = false
    private var simManualLed = false
    private var simBuzzerMuted = false
    private var simBuzzerTest = false
    private var simSeq = 0
    private var failsafeLogged = false

    // Watchdog Failsafe (timeout 5s en modo Normal, escalado según perfil de energía)
    private var lastDataTimestamp: Long = 0L
    private val watchdogHandler = Handler(Looper.getMainLooper())
    private val watchdogRunnable = object : Runnable {
        override fun run() {
            val now = System.currentTimeMillis()
            val timeoutMs = (powerManager.currentProfile.intervalMs * 3L).coerceAtLeast(5000L)
            if (lastDataTimestamp > 0L && (now - lastDataTimestamp) > timeoutMs) {
                tvAlertBanner.visibility = View.VISIBLE
                tvAlertBanner.text =
                    "⚠️ MODO FAILSAFE ACTIVO: Sin señal > ${timeoutMs / 1000}s. Cierre preventivo y contingencia."
                tvServoState.text = "CERRADO (Failsafe)"
                tvServoState.setTextColor(Color.parseColor("#D32F2F"))
                tvLedState.text = "APAGADO"
                tvLedState.setTextColor(Color.parseColor("#64748B"))
                if (!failsafeLogged) {
                    failsafeLogged = true
                    dbHelper.logSecurityEvent(
                        "FAILSAFE_TRIGGERED",
                        currentSession?.username ?: "system",
                        "Timeout de telemetría > ${timeoutMs}ms. Cierre preventivo activado.",
                        "HIGH"
                    )
                }
            }
            refreshIntegrityAndBatterySummary()
            watchdogHandler.postDelayed(this, 2000L)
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

        sessionManager = SessionManager(this)
        currentSession = sessionManager.getActiveSession()
        if (currentSession == null) {
            startActivity(Intent(this, LoginActivity::class.java))
            finish()
            return
        }

        setContentView(R.layout.activity_main)

        dbHelper = AgroSmartDbHelper(this)
        bluetoothManager = BluetoothManager(this)
        syncManager = ExternalSyncManager(this, dbHelper, sessionManager)
        powerManager = PowerProfileManager(this)

        initViews()
        applyInitialPreferences()
        setupListeners()
        setupBluetoothCallbacks()
        setupSyncCallbacks()

        syncManager.startAutoSyncMonitor()
        watchdogHandler.post(watchdogRunnable)
    }

    override fun onResume() {
        super.onResume()
        val active = sessionManager.getActiveSession()
        if (active == null) {
            dbHelper.logSecurityEvent("SESSION_TIMEOUT", currentSession?.username ?: "user", "Sesión expirada por inactividad.", "WARN")
            Toast.makeText(this, "Sesión expirada por inactividad (ISO 27400).", Toast.LENGTH_LONG).show()
            startActivity(Intent(this, LoginActivity::class.java))
            finish()
            return
        }
        sessionManager.touchActivity()
        val recommended = powerManager.recommendProfile()
        if (recommended != powerManager.currentProfile && recommended == PowerProfileManager.PowerProfile.CRITICAL) {
            applyPowerProfile(recommended, notifyMcu = false)
            appendLog("[POWER] Batería <=20%: activado perfil Crítico (10s) automáticamente.")
        }
        refreshIntegrityAndBatterySummary()
    }

    private fun initViews() {
        tvUserSession = findViewById(R.id.tvUserSession)
        tvConnectionStatus = findViewById(R.id.tvConnectionStatus)
        btnLogout = findViewById(R.id.btnLogout)
        tvConnectedDevice = findViewById(R.id.tvConnectedDevice)
        tvIntegritySummary = findViewById(R.id.tvIntegritySummary)
        tvAlertBanner = findViewById(R.id.tvAlertBanner)
        btnConnectBt = findViewById(R.id.btnConnectBt)
        switchSimulation = findViewById(R.id.switchSimulation)
        btnOpenNodeServer = findViewById(R.id.btnOpenNodeServer)
        btnPowerProfile = findViewById(R.id.btnPowerProfile)
        switchAutoReconnect = findViewById(R.id.switchAutoReconnect)

        tvTempValue = findViewById(R.id.tvTempValue)
        tvTempStatus = findViewById(R.id.tvTempStatus)
        tvHumValue = findViewById(R.id.tvHumValue)
        tvHumStatus = findViewById(R.id.tvHumStatus)
        tvLightValue = findViewById(R.id.tvLightValue)
        tvLightStatus = findViewById(R.id.tvLightStatus)

        tvControlModeBadge = findViewById(R.id.tvControlModeBadge)
        btnModeAuto = findViewById(R.id.btnModeAuto)
        btnModeManual = findViewById(R.id.btnModeManual)
        tvServoState = findViewById(R.id.tvServoState)
        btnServoOpen = findViewById(R.id.btnServoOpen)
        btnServoClose = findViewById(R.id.btnServoClose)
        tvLedState = findViewById(R.id.tvLedState)
        btnLedOn = findViewById(R.id.btnLedOn)
        btnLedOff = findViewById(R.id.btnLedOff)
        tvBuzzerState = findViewById(R.id.tvBuzzerState)
        btnBuzzerMute = findViewById(R.id.btnBuzzerMute)
        btnBuzzerTest = findViewById(R.id.btnBuzzerTest)

        btnOpenHistorySync = findViewById(R.id.btnOpenHistorySync)
        btnSyncMcuBuffer = findViewById(R.id.btnSyncMcuBuffer)
        btnTestCorruptFrame = findViewById(R.id.btnTestCorruptFrame)
        btnClearLog = findViewById(R.id.btnClearLog)
        tvSerialLog = findViewById(R.id.tvSerialLog)
    }

    private fun applyInitialPreferences() {
        val session = currentSession!!
        tvUserSession.text = "Sesión: ${session.username} (${session.role}) • ISO 27400"

        val autoRec = sessionManager.isAutoReconnectEnabled()
        switchAutoReconnect.isChecked = autoRec
        bluetoothManager.autoReconnectEnabled = autoRec

        val savedProfile = powerManager.setProfileByName(sessionManager.getPowerProfileName())
        applyPowerProfile(savedProfile, notifyMcu = false)

        val lastDev = sessionManager.getLastBluetoothDevice()
        if (lastDev != null) {
            tvConnectedDevice.text = "Último módulo: ${lastDev.first} (${lastDev.second})"
        }
        updateControlModeUi()
        refreshIntegrityAndBatterySummary()
    }

    private fun setupListeners() {
        btnLogout.setOnClickListener {
            dbHelper.logSecurityEvent("LOGOUT", currentSession?.username ?: "user", "Cierre de sesión manual.", "INFO")
            sessionManager.clearSession()
            bluetoothManager.disconnect()
            startActivity(Intent(this, LoginActivity::class.java))
            finish()
        }

        btnConnectBt.setOnClickListener {
            sessionManager.touchActivity()
            if (bluetoothManager.isConnected) {
                bluetoothManager.disconnect()
            } else {
                checkPermissionsAndConnect()
            }
        }

        switchSimulation.setOnCheckedChangeListener { _, isChecked ->
            sessionManager.touchActivity()
            if (isChecked) {
                if (bluetoothManager.isConnected) {
                    bluetoothManager.disconnect()
                }
                startSimulationMode()
            } else {
                stopSimulationMode()
            }
        }

        switchAutoReconnect.setOnCheckedChangeListener { _, isChecked ->
            bluetoothManager.autoReconnectEnabled = isChecked
            sessionManager.setAutoReconnectEnabled(isChecked)
            appendLog("[SYS] Reconexión automática: ${if (isChecked) "ACTIVADA" else "DESACTIVADA"}")
        }

        btnPowerProfile.setOnClickListener {
            sessionManager.touchActivity()
            val next = powerManager.nextProfile()
            applyPowerProfile(next, notifyMcu = true)
        }

        btnOpenNodeServer.setOnClickListener {
            sessionManager.touchActivity()
            if (bluetoothManager.isConnected) {
                bluetoothManager.disconnect()
            }
            startActivity(Intent(this, NodeServerActivity::class.java))
        }

        btnOpenHistorySync.setOnClickListener {
            sessionManager.touchActivity()
            startActivity(Intent(this, HistorySyncActivity::class.java))
        }

        // Controles bidireccionales TX -> Arduino / 2do Android
        btnModeAuto.setOnClickListener { dispatchControlCommand(DeviceCommand.MODE_AUTO) }
        btnModeManual.setOnClickListener { dispatchControlCommand(DeviceCommand.MODE_MANUAL) }
        btnServoOpen.setOnClickListener { dispatchControlCommand(DeviceCommand.SERVO_OPEN) }
        btnServoClose.setOnClickListener { dispatchControlCommand(DeviceCommand.SERVO_CLOSE) }
        btnLedOn.setOnClickListener { dispatchControlCommand(DeviceCommand.LED_ON) }
        btnLedOff.setOnClickListener { dispatchControlCommand(DeviceCommand.LED_OFF) }
        btnBuzzerMute.setOnClickListener { dispatchControlCommand(DeviceCommand.BUZZER_MUTE) }
        btnBuzzerTest.setOnClickListener { dispatchControlCommand(DeviceCommand.BUZZER_TEST) }
        btnSyncMcuBuffer.setOnClickListener { dispatchControlCommand(DeviceCommand.SYNC_BUFFER) }

        // Botón de demostración en vivo para criterio 3.1.1.17 (rechazo de trama corrupta)
        btnTestCorruptFrame.setOnClickListener {
            sessionManager.touchActivity()
            val tamperedFrame = "<T:99,H:68,L:720,M:A,S:0,U:0,B:0,SEQ:999*CK:00>"
            appendLog("[TEST RX] $tamperedFrame")
            processIncomingSerialLine(tamperedFrame, "Prueba Integridad")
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
                appendLog(">>> Bluetooth SPP enlazado con éxito.")
            }
        }

        bluetoothManager.onDataReceived = { line ->
            val src = bluetoothManager.getLastConnectedDeviceName()
            processIncomingSerialLine(line, src)
        }

        bluetoothManager.onReconnecting = { attempt, maxAttempts, delaySec ->
            tvAlertBanner.visibility = View.VISIBLE
            tvAlertBanner.text =
                "🔄 CONTINGENCIA: Enlace perdido. Reconexión automática ($attempt/$maxAttempts) en ${delaySec}s..."
            appendLog("[RECONNECT] Intento $attempt/$maxAttempts en ${delaySec}s...")
            dbHelper.logSecurityEvent(
                "RECONNECT_ATTEMPT",
                currentSession?.username ?: "system",
                "Intento automático $attempt/$maxAttempts (espera ${delaySec}s).",
                "WARN"
            )
        }

        bluetoothManager.onReconnected = { devName ->
            tvAlertBanner.visibility = View.GONE
            failsafeLogged = false
            appendLog("[RECONNECT OK] Reconectado con $devName. Solicitando buffer offline del MCU...")
            dbHelper.logSecurityEvent(
                "RECONNECT_SUCCESS",
                currentSession?.username ?: "system",
                "Reconexión automática exitosa con $devName.",
                "INFO"
            )
        }

        bluetoothManager.onError = { error ->
            Toast.makeText(this, error, Toast.LENGTH_SHORT).show()
            appendLog("[ERROR] $error")
        }
    }

    private fun setupSyncCallbacks() {
        syncManager.onSyncCompleted = { result ->
            if (result.syncedCount > 0) {
                appendLog("[CLOUD SYNC] ${result.message}")
                refreshIntegrityAndBatterySummary()
            }
        }
    }

    /**
     * Envía una instrucción serial firmada con token y CRC-8 al microcontrolador o al simulador local.
     */
    private fun dispatchControlCommand(command: DeviceCommand) {
        sessionManager.touchActivity()
        val user = currentSession?.username ?: "operario"
        val isAdmin = currentSession?.isAdmin == true

        // Control de acceso RBAC (ISO 27400): Operario no puede ejecutar test forzado de alarma ni override crítico sin aviso
        if (!isAdmin && command == DeviceCommand.BUZZER_TEST) {
            Toast.makeText(this, "RBAC ISO 27400: solo el rol ADMIN puede ejecutar prueba manual de alarma.", Toast.LENGTH_LONG).show()
            dbHelper.logSecurityEvent("RBAC_DENIED", user, "Intento no autorizado de ${command.wireCode}.", "WARN")
            return
        }

        val seq = TelemetryProtocol.nextTxSequence()
        val frame = TelemetryProtocol.buildCommandFrame(command, seq)

        when {
            bluetoothManager.isConnected -> {
                val sent = bluetoothManager.sendCommand(frame)
                if (sent) {
                    integrityMetrics = integrityMetrics.copy(commandsSent = integrityMetrics.commandsSent + 1)
                    dbHelper.insertCommandLog(user, command.wireCode, frame, "ENVIADO_BT")
                    dbHelper.logSecurityEvent("CMD_SENT", user, "TX Bluetooth: ${command.wireCode} (SEQ=$seq)", "INFO")
                    appendLog("[TX BT] $frame")
                    applyLocalCommandPreview(command)
                }
            }
            switchSimulation.isChecked -> {
                integrityMetrics = integrityMetrics.copy(commandsSent = integrityMetrics.commandsSent + 1)
                dbHelper.insertCommandLog(user, command.wireCode, frame, "SIM_ACK_OK")
                appendLog("[TX SIM] $frame")
                handleSimulatedCommand(command, seq)
            }
            else -> {
                Toast.makeText(this, "Conecte Bluetooth o active 'Simular' para enviar comandos.", Toast.LENGTH_SHORT).show()
            }
        }
        refreshIntegrityAndBatterySummary()
    }

    private fun applyLocalCommandPreview(command: DeviceCommand) {
        when (command) {
            DeviceCommand.MODE_AUTO -> currentMode = "AUTO"
            DeviceCommand.MODE_MANUAL,
            DeviceCommand.SERVO_OPEN,
            DeviceCommand.SERVO_CLOSE,
            DeviceCommand.LED_ON,
            DeviceCommand.LED_OFF -> currentMode = "MANUAL"
            else -> {}
        }
        updateControlModeUi()
    }

    private fun handleSimulatedCommand(command: DeviceCommand, seq: Int) {
        when (command) {
            DeviceCommand.MODE_AUTO -> {
                currentMode = "AUTO"
                simBuzzerMuted = false
                simBuzzerTest = false
            }
            DeviceCommand.MODE_MANUAL -> currentMode = "MANUAL"
            DeviceCommand.SERVO_OPEN -> {
                currentMode = "MANUAL"
                simManualServo = true
            }
            DeviceCommand.SERVO_CLOSE -> {
                currentMode = "MANUAL"
                simManualServo = false
            }
            DeviceCommand.LED_ON -> {
                currentMode = "MANUAL"
                simManualLed = true
            }
            DeviceCommand.LED_OFF -> {
                currentMode = "MANUAL"
                simManualLed = false
            }
            DeviceCommand.BUZZER_MUTE -> {
                simBuzzerMuted = true
                simBuzzerTest = false
            }
            DeviceCommand.BUZZER_TEST -> {
                simBuzzerMuted = false
                simBuzzerTest = true
            }
            DeviceCommand.SYNC_BUFFER -> {
                // Simula recuperación de 2 tramas del buffer circular SRAM del Arduino
                val b1 = TelemetryProtocol.buildTelemetryFrame(26, 71, 510, "AUTO", false, false, false, ++simSeq, isBuffered = true)
                val b2 = TelemetryProtocol.buildTelemetryFrame(29, 77, 290, "AUTO", true, true, false, ++simSeq, isBuffered = true)
                processIncomingSerialLine(b1, "MCU-Buffer")
                processIncomingSerialLine(b2, "MCU-Buffer")
            }
            else -> {}
        }
        updateControlModeUi()
        val ack = TelemetryProtocol.buildAckFrame(command.wireCode, "OK", seq)
        processIncomingSerialLine(ack, "Simulador")
    }

    private fun processIncomingSerialLine(rawLine: String, sourceDevice: String) {
        when (val frame = TelemetryProtocol.parseIncomingLine(rawLine, sourceDevice)) {
            is TelemetryProtocol.IncomingFrame.Telemetry -> {
                val data = frame.data
                val tag = if (data.isBufferedFromMcu) "[RX BUF]" else "[RX]"
                appendLog("$tag $rawLine  (${data.integrityStatus.label})")

                integrityMetrics = integrityMetrics.copy(
                    validCrcFrames = integrityMetrics.validCrcFrames +
                        if (data.integrityStatus == TelemetryProtocol.IntegrityStatus.VALID_CRC8) 1 else 0,
                    legacyFrames = integrityMetrics.legacyFrames +
                        if (data.integrityStatus == TelemetryProtocol.IntegrityStatus.LEGACY_UNVERIFIED) 1 else 0,
                    bufferedRecovered = integrityMetrics.bufferedRecovered + if (data.isBufferedFromMcu) 1 else 0
                )

                currentMode = data.mode
                updateControlModeUi()
                dbHelper.insertTelemetry(data)
                updateUI(data)
            }
            is TelemetryProtocol.IncomingFrame.Ack -> {
                val ack = frame.ack
                integrityMetrics = integrityMetrics.copy(acksReceived = integrityMetrics.acksReceived + 1)
                dbHelper.updateLastCommandAck(ack.commandCode, "ACK_${ack.status}")
                appendLog("[RX ACK] ${ack.commandCode} -> ${ack.status} (SEQ=${ack.seq}, ${ack.integrityStatus.label})")
            }
            is TelemetryProtocol.IncomingFrame.Corrupted -> {
                integrityMetrics = integrityMetrics.copy(corruptedFrames = integrityMetrics.corruptedFrames + 1)
                appendLog("[CRC RECHAZADO] ${frame.reason}")
                dbHelper.logSecurityEvent(
                    "CRC_ERROR",
                    currentSession?.username ?: "system",
                    "Trama descartada por integridad: ${frame.reason}",
                    "HIGH"
                )
                Toast.makeText(this, "Integridad CRC-8: trama corrupta descartada.", Toast.LENGTH_SHORT).show()
            }
            is TelemetryProtocol.IncomingFrame.Command,
            is TelemetryProtocol.IncomingFrame.Ignored -> {
                if (rawLine.isNotBlank()) appendLog("[RAW] $rawLine")
            }
        }
        refreshIntegrityAndBatterySummary()
    }

    private fun applyPowerProfile(profile: PowerProfileManager.PowerProfile, notifyMcu: Boolean) {
        powerManager.setProfile(profile)
        sessionManager.setPowerProfileName(profile.name)
        bluetoothManager.heartbeatIntervalMs = profile.heartbeatMs
        btnPowerProfile.text = "🔋 ${profile.label}"
        appendLog("[POWER] Perfil ${profile.label} (~${profile.estimatedMcuMa}mA MCU, ${profile.estimatedAppDrainPerHourPct}%/h móvil)")
        if (notifyMcu && (bluetoothManager.isConnected || switchSimulation.isChecked)) {
            dispatchControlCommand(profile.mcuCommand)
        }
        refreshIntegrityAndBatterySummary()
    }

    private fun updateControlModeUi() {
        tvControlModeBadge.text = "MODO: $currentMode"
        if (currentMode == "MANUAL") {
            tvControlModeBadge.setTextColor(Color.parseColor("#F57C00"))
        } else {
            tvControlModeBadge.setTextColor(Color.parseColor("#1B5E20"))
        }
    }

    private fun refreshIntegrityAndBatterySummary() {
        val storage = dbHelper.getStorageMetrics()
        val bat = powerManager.readBatteryStatus()
        val batIcon = if (bat.isCharging) "⚡" else "🔋"
        tvIntegritySummary.text =
            "🛡️ CRC-8: ${integrityMetrics.integrityRatePercent}% (${integrityMetrics.validCrcFrames} OK / ${integrityMetrics.corruptedFrames} err) • SQLite pend.: ${storage.pendingSync} • $batIcon ${bat.percent}%"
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
            Toast.makeText(
                this,
                "No hay dispositivos Bluetooth vinculados (HC-05/HC-06 o 2do Android). Empareje en Ajustes.",
                Toast.LENGTH_LONG
            ).show()
            return
        }

        val deviceNames = pairedDevices.map { "${it.name ?: "Desconocido"}\n(${it.address})" }.toTypedArray()

        AlertDialog.Builder(this)
            .setTitle("Seleccione Módulo IoT / 2° Android")
            .setItems(deviceNames) { _, which ->
                val selectedDevice = pairedDevices[which]
                switchSimulation.isChecked = false
                sessionManager.saveLastBluetoothDevice(
                    selectedDevice.name ?: "Módulo IoT",
                    selectedDevice.address
                )
                bluetoothManager.connect(selectedDevice)
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun updateUI(data: TelemetryData) {
        lastDataTimestamp = System.currentTimeMillis()
        failsafeLogged = false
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
            tvServoState.setTextColor(Color.parseColor("#0288D1"))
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
            tvAlertBanner.text = when {
                data.tempC < 10 -> "🚨 ALERTA CRÍTICA: RIESGO DE HELADA (${data.tempC}°C)!"
                data.tempC > 38 -> "🚨 ALERTA CRÍTICA: GOLPE TÉRMICO SEVERO (${data.tempC}°C)!"
                else -> "🚨 ALERTA ACÚSTICA ACTIVA (Prueba Manual Buzzer)"
            }
        } else {
            tvBuzzerState.text = "NORMAL"
            tvBuzzerState.setTextColor(Color.parseColor("#2E7D32"))
        }
    }

    private fun appendLog(line: String) {
        val currentText = tvSerialLog.text.toString()
        val lines = currentText.lines().takeLast(35).toMutableList()
        lines.add(line)
        tvSerialLog.text = lines.joinToString("\n")
    }

    private fun startSimulationMode() {
        tvConnectionStatus.text = "Simulación"
        tvConnectionStatus.setTextColor(Color.parseColor("#F57C00"))
        tvConnectedDevice.text = "Dispositivo: Emulador Bidireccional CRC-8"
        appendLog("=== INICIANDO MODO SIMULACIÓN BIDIRECCIONAL CRC-8 ===")

        simulationJob?.cancel()
        simulationJob = mainScope.launch {
            var step = 0
            while (isActive) {
                val (t, h, l) = when (step % 5) {
                    0 -> Triple(22, 60, 650)
                    1 -> Triple(31, 55, 700)
                    2 -> Triple(24, 82, 500)
                    3 -> Triple(20, 50, 180)
                    4 -> Triple(8, 65, 450)
                    else -> Triple(25, 60, 600)
                }

                val servo = if (currentMode == "MANUAL") simManualServo else (t > 28 || h > 75)
                val led = if (currentMode == "MANUAL") simManualLed else (l < 300)
                val buzzer = if (simBuzzerTest) true else (!simBuzzerMuted && (t < 10 || t > 38))

                val frame = TelemetryProtocol.buildTelemetryFrame(
                    tempC = t,
                    humedad = h,
                    nivelLuz = l,
                    mode = currentMode,
                    servoOpen = servo,
                    ledOn = led,
                    buzzerAlert = buzzer,
                    seq = ++simSeq
                )
                processIncomingSerialLine(frame, "Simulador-CRC8")
                step++
                delay(powerManager.currentProfile.intervalMs)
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

    override fun onDestroy() {
        super.onDestroy()
        watchdogHandler.removeCallbacks(watchdogRunnable)
        simulationJob?.cancel()
        bluetoothManager.release()
        syncManager.release()
        dbHelper.close()
        mainScope.cancel()
    }
}
