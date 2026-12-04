package com.agrosmart.iot

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.agrosmart.iot.protocol.TelemetryProtocol
import com.google.android.material.button.MaterialButton
import kotlinx.coroutines.*

/**
 * Modo Nodo IoT (Servidor Bluetooth SPP) para demostración directa entre dos dispositivos Android.
 * Emula la Estación de Campo + Control de AgroSmart:
 * - Emite tramas seriales protegidas con CRC-8 hacia el teléfono controlador.
 * - Recibe instrucciones <CMD:...> desde el teléfono controlador, valida token/CRC y responde <ACK:...>.
 * - Acumula hasta 32 tramas en un buffer circular offline si se desconecta y las reenvía con <BUF:...>.
 */
class NodeServerActivity : AppCompatActivity() {

    private lateinit var btManager: BluetoothManager

    private lateinit var tvNodeStatus: TextView
    private lateinit var tvNodeBufferInfo: TextView
    private lateinit var btnToggleNodeServer: MaterialButton
    private lateinit var tvSliderTemp: TextView
    private lateinit var seekTemp: SeekBar
    private lateinit var tvSliderHum: TextView
    private lateinit var seekHum: SeekBar
    private lateinit var tvSliderLight: TextView
    private lateinit var seekLight: SeekBar
    private lateinit var tvNodeActuators: TextView
    private lateinit var tvNodeConsole: TextView

    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private var txLoopJob: Job? = null

    private var tempC = 24
    private var humPct = 60
    private var lightAdc = 650
    private var mode = "AUTO"
    private var manualServo = false
    private var manualLed = false
    private var buzzerMuted = false
    private var buzzerTest = false
    private var samplingIntervalMs = 1500L
    private var seq = 0

    // Buffer circular offline de 32 tramas (idéntico en diseño al ring buffer del Arduino Uno)
    private val maxRingSlots = 32
    private val offlineRingBuffer = ArrayDeque<String>()

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { granted ->
        if (granted.all { it.value }) {
            startServerAndTelemetry()
        } else {
            Toast.makeText(this, "Se requieren permisos Bluetooth para iniciar el Nodo IoT.", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_node_server)

        btManager = BluetoothManager(this)

        findViewById<MaterialButton>(R.id.btnBackNode).setOnClickListener { finish() }
        tvNodeStatus = findViewById(R.id.tvNodeStatus)
        tvNodeBufferInfo = findViewById(R.id.tvNodeBufferInfo)
        btnToggleNodeServer = findViewById(R.id.btnToggleNodeServer)
        tvSliderTemp = findViewById(R.id.tvSliderTemp)
        seekTemp = findViewById(R.id.seekTemp)
        tvSliderHum = findViewById(R.id.tvSliderHum)
        seekHum = findViewById(R.id.seekHum)
        tvSliderLight = findViewById(R.id.tvSliderLight)
        seekLight = findViewById(R.id.seekLight)
        tvNodeActuators = findViewById(R.id.tvNodeActuators)
        tvNodeConsole = findViewById(R.id.tvNodeConsole)

        setupSliders()
        setupBluetoothNodeCallbacks()

        btnToggleNodeServer.setOnClickListener {
            if (btManager.isServerListening) {
                stopServerAndTelemetry()
            } else {
                checkPermissionsAndStartServer()
            }
        }
        updateActuatorPreview()
    }

    private fun setupSliders() {
        seekTemp.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                tempC = progress
                tvSliderTemp.text = "🌡️ Temperatura: $tempC °C"
                updateActuatorPreview()
            }
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        })

        seekHum.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                humPct = progress
                tvSliderHum.text = "💧 Humedad: $humPct %"
                updateActuatorPreview()
            }
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        })

        seekLight.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                lightAdc = progress
                tvSliderLight.text = "☀️ Luz LDR: $lightAdc ADC"
                updateActuatorPreview()
            }
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        })
    }

    private fun setupBluetoothNodeCallbacks() {
        btManager.onStatusChanged = { status, connected ->
            tvNodeStatus.text = "Estado: $status"
            tvNodeStatus.setTextColor(
                if (connected) Color.parseColor("#2E7D32") else Color.parseColor("#F57C00")
            )
            appendConsole("[SYS] $status")
        }

        btManager.onError = { err ->
            appendConsole("[ERROR] $err")
        }

        btManager.onDataReceived = { line ->
            handleIncomingControllerCommand(line)
        }
    }

    private fun checkPermissionsAndStartServer() {
        if (!btManager.isBluetoothSupported() || !btManager.isBluetoothEnabled()) {
            Toast.makeText(this, "Active Bluetooth antes de iniciar el servidor Nodo.", Toast.LENGTH_LONG).show()
            return
        }
        val perms = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            arrayOf(
                Manifest.permission.BLUETOOTH_CONNECT,
                Manifest.permission.BLUETOOTH_SCAN,
                Manifest.permission.BLUETOOTH_ADVERTISE
            )
        } else {
            arrayOf(Manifest.permission.BLUETOOTH, Manifest.permission.BLUETOOTH_ADMIN)
        }
        val missing = perms.filter { ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isEmpty()) {
            startServerAndTelemetry()
        } else {
            permissionLauncher.launch(missing.toTypedArray())
        }
    }

    private fun startServerAndTelemetry() {
        btManager.startNodeServer()
        btnToggleNodeServer.text = "Detener Servidor Bluetooth SPP"
        appendConsole("[SYS] Servidor SPP '${btManager.getLocalAdapterName()}' escuchando UUID SPP...")

        txLoopJob?.cancel()
        txLoopJob = scope.launch {
            while (isActive) {
                val servo = computeServo()
                val led = computeLed()
                val buzzer = computeBuzzer()
                val nextSeq = ++seq

                if (btManager.isConnected) {
                    val frame = TelemetryProtocol.buildTelemetryFrame(
                        tempC, humPct, lightAdc, mode, servo, led, buzzer, nextSeq, isBuffered = false
                    )
                    btManager.sendCommand(frame)
                    appendConsole("[TX] $frame")
                } else {
                    // Sin controlador conectado: almacena en buffer circular offline
                    val bufFrame = TelemetryProtocol.buildTelemetryFrame(
                        tempC, humPct, lightAdc, mode, servo, led, buzzer, nextSeq, isBuffered = true
                    )
                    if (offlineRingBuffer.size >= maxRingSlots) {
                        offlineRingBuffer.removeFirst()
                    }
                    offlineRingBuffer.addLast(bufFrame)
                    tvNodeBufferInfo.text = "Buffer circular offline del Nodo: ${offlineRingBuffer.size} / $maxRingSlots tramas"
                }
                delay(samplingIntervalMs)
            }
        }
    }

    private fun stopServerAndTelemetry() {
        txLoopJob?.cancel()
        txLoopJob = null
        btManager.stopNodeServer()
        btnToggleNodeServer.text = "Iniciar Servidor Bluetooth SPP (AgroSmartNode)"
        tvNodeStatus.text = "Estado: Servidor Bluetooth detenido"
        tvNodeStatus.setTextColor(Color.parseColor("#D32F2F"))
    }

    private fun handleIncomingControllerCommand(rawLine: String) {
        when (val frame = TelemetryProtocol.parseIncomingLine(rawLine, "Controlador")) {
            is TelemetryProtocol.IncomingFrame.Command -> {
                val cmd = frame.command
                appendConsole("[RX CMD] ${cmd.commandCode} (SEQ=${cmd.seq}, ${cmd.integrityStatus.label})")
                if (!cmd.isTokenValid) {
                    val errAck = TelemetryProtocol.buildAckFrame(cmd.commandCode, "ERR_AUTH", cmd.seq)
                    btManager.sendCommand(errAck)
                    appendConsole("[SEC] Token inválido rechazado.")
                    return
                }

                when (cmd.commandCode) {
                    "MODE:AUTO" -> {
                        mode = "AUTO"
                        buzzerMuted = false
                        buzzerTest = false
                    }
                    "MODE:MANUAL" -> mode = "MANUAL"
                    "SERVO:OPEN" -> {
                        mode = "MANUAL"
                        manualServo = true
                    }
                    "SERVO:CLOSE" -> {
                        mode = "MANUAL"
                        manualServo = false
                    }
                    "LED:ON" -> {
                        mode = "MANUAL"
                        manualLed = true
                    }
                    "LED:OFF" -> {
                        mode = "MANUAL"
                        manualLed = false
                    }
                    "BUZZER:MUTE" -> {
                        buzzerMuted = true
                        buzzerTest = false
                    }
                    "BUZZER:TEST" -> {
                        buzzerMuted = false
                        buzzerTest = true
                    }
                    "POWER:NORMAL" -> samplingIntervalMs = 1500L
                    "POWER:ECO" -> samplingIntervalMs = 5000L
                    "POWER:LOW" -> samplingIntervalMs = 10000L
                    "SYNC_BUF:ALL" -> flushOfflineBuffer()
                    "PING:STATUS" -> {}
                }
                updateActuatorPreview()
                val ack = TelemetryProtocol.buildAckFrame(cmd.commandCode, "OK", cmd.seq)
                btManager.sendCommand(ack)
                appendConsole("[TX ACK] $ack")
            }
            is TelemetryProtocol.IncomingFrame.Corrupted -> {
                appendConsole("[CRC ERR] Comando corrupto descartado: ${frame.reason}")
            }
            else -> {}
        }
    }

    private fun flushOfflineBuffer() {
        val count = offlineRingBuffer.size
        while (offlineRingBuffer.isNotEmpty()) {
            val bufferedFrame = offlineRingBuffer.removeFirst()
            btManager.sendCommand(bufferedFrame)
            appendConsole("[TX BUF] $bufferedFrame")
        }
        tvNodeBufferInfo.text = "Buffer circular offline del Nodo: 0 / $maxRingSlots tramas (vaciadas $count)"
    }

    private fun computeServo(): Boolean = if (mode == "MANUAL") manualServo else (tempC > 28 || humPct > 75)
    private fun computeLed(): Boolean = if (mode == "MANUAL") manualLed else (lightAdc < 300)
    private fun computeBuzzer(): Boolean = if (buzzerTest) true else (!buzzerMuted && (tempC < 10 || tempC > 38))

    private fun updateActuatorPreview() {
        val servoStr = if (computeServo()) "ABIERTO (90°)" else "CERRADO (0°)"
        val ledStr = if (computeLed()) "ON" else "OFF"
        val buzStr = if (computeBuzzer()) "ALERTA" else "NORMAL"
        tvNodeActuators.text = "Modo: $mode | Servo: $servoStr | LED UV: $ledStr | Buzzer: $buzStr"
    }

    private fun appendConsole(line: String) {
        val lines = tvNodeConsole.text.toString().lines().takeLast(30).toMutableList()
        lines.add(line)
        tvNodeConsole.text = lines.joinToString("\n")
    }

    override fun onDestroy() {
        super.onDestroy()
        txLoopJob?.cancel()
        btManager.release()
        scope.cancel()
    }
}
