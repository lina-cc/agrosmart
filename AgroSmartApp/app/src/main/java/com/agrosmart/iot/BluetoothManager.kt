package com.agrosmart.iot

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager as AndroidBluetoothManager
import android.bluetooth.BluetoothServerSocket
import android.bluetooth.BluetoothSocket
import android.content.Context
import com.agrosmart.iot.protocol.TelemetryProtocol
import kotlinx.coroutines.*
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStream
import java.nio.charset.StandardCharsets
import java.util.UUID

/**
 * Gestor Bluetooth SPP (Serial Port Profile) bidireccional con:
 * - Modo Cliente (conexión a HC-05/HC-06 o a un 2do teléfono Android en Modo Nodo).
 * - Modo Servidor RFCOMM (permite que el dispositivo actúe como Nodo IoT para demostración Android <-> Android).
 * - Reconexión automática con backoff exponencial ante pérdida de enlace (Criterio 3.1.1.18).
 * - Heartbeat PING y solicitud automática de vaciado de buffer del microcontrolador al reconectar.
 */
class BluetoothManager(private val context: Context) {

    companion object {
        // UUID estándar Serial Port Profile (SPP) compatible con HC-05 / HC-06 y RFCOMM Android <-> Android
        val SPP_UUID: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")
        const val SERVICE_NAME = "AgroSmartNode"
        private val RECONNECT_DELAYS_MS = longArrayOf(2000L, 4000L, 8000L, 15000L, 30000L)
    }

    private val bluetoothAdapter: BluetoothAdapter? = run {
        val sysManager = context.applicationContext.getSystemService(Context.BLUETOOTH_SERVICE) as? AndroidBluetoothManager
        sysManager?.adapter
    }

    private var socket: BluetoothSocket? = null
    private var serverSocket: BluetoothServerSocket? = null
    private var outputStream: OutputStream? = null
    private var readJob: Job? = null
    private var heartbeatJob: Job? = null
    private var reconnectJob: Job? = null
    private var serverAcceptJob: Job? = null
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    @Volatile
    var isConnected: Boolean = false
        private set

    @Volatile
    var isServerListening: Boolean = false
        private set

    @Volatile
    private var manualDisconnect: Boolean = false

    @Volatile
    var autoReconnectEnabled: Boolean = true

    @Volatile
    var heartbeatIntervalMs: Long = 4000L

    var lastConnectedDevice: BluetoothDevice? = null
        private set

    var onStatusChanged: ((status: String, isConnected: Boolean) -> Unit)? = null
    var onDataReceived: ((rawLine: String) -> Unit)? = null
    var onError: ((message: String) -> Unit)? = null
    var onReconnecting: ((attempt: Int, maxAttempts: Int, delaySeconds: Int) -> Unit)? = null
    var onReconnected: ((deviceName: String) -> Unit)? = null

    fun isBluetoothSupported(): Boolean = bluetoothAdapter != null

    fun isBluetoothEnabled(): Boolean = bluetoothAdapter?.isEnabled == true

    @SuppressLint("MissingPermission")
    fun getLocalAdapterName(): String = bluetoothAdapter?.name ?: "Android AgroSmart"

    @SuppressLint("MissingPermission")
    fun getLastConnectedDeviceName(): String = lastConnectedDevice?.name ?: lastConnectedDevice?.address ?: "HC-05"

    @SuppressLint("MissingPermission")
    fun getPairedDevices(): List<BluetoothDevice> {
        return bluetoothAdapter?.bondedDevices?.toList() ?: emptyList()
    }

    @SuppressLint("MissingPermission")
    fun findPairedDeviceByAddress(macAddress: String): BluetoothDevice? {
        return getPairedDevices().firstOrNull { it.address.equals(macAddress, ignoreCase = true) }
    }

    /**
     * Inicia conexión cliente SPP hacia un HC-05/HC-06 o hacia otro Android en Modo Nodo.
     */
    @SuppressLint("MissingPermission")
    fun connect(device: BluetoothDevice, isAutoReconnectAttempt: Boolean = false) {
        if (!isAutoReconnectAttempt) {
            manualDisconnect = false
            reconnectJob?.cancel()
            reconnectJob = null
        }
        closeCurrentSocketOnly()
        lastConnectedDevice = device

        scope.launch {
            try {
                val displayName = device.name ?: device.address
                withContext(Dispatchers.Main) {
                    val prefix = if (isAutoReconnectAttempt) "Reconectando con" else "Conectando con"
                    onStatusChanged?.invoke("$prefix $displayName...", false)
                }

                if (bluetoothAdapter?.isDiscovering == true) {
                    bluetoothAdapter.cancelDiscovery()
                }

                val currentSocket = device.createRfcommSocketToServiceRecord(SPP_UUID)
                currentSocket.connect()

                socket = currentSocket
                outputStream = currentSocket.outputStream
                isConnected = true

                withContext(Dispatchers.Main) {
                    onStatusChanged?.invoke("Conectado: $displayName (${device.address})", true)
                    if (isAutoReconnectAttempt) {
                        onReconnected?.invoke(displayName)
                    }
                }

                startReading(currentSocket, isServerSide = false)
                startHeartbeatLoop()

                // Si fue reconexión automática, solicita automáticamente el buffer offline al microcontrolador
                if (isAutoReconnectAttempt) {
                    delay(400)
                    sendCommand(TelemetryProtocol.buildCommandFrame(TelemetryProtocol.DeviceCommand.SYNC_BUFFER))
                }
            } catch (e: Exception) {
                closeCurrentSocketOnly()
                withContext(Dispatchers.Main) {
                    if (!isAutoReconnectAttempt) {
                        onError?.invoke("Error de conexión: ${e.localizedMessage ?: "Fallo al abrir socket SPP"}")
                        onStatusChanged?.invoke("Desconectado", false)
                    }
                }
                if (!isAutoReconnectAttempt && autoReconnectEnabled && !manualDisconnect) {
                    scheduleAutoReconnect(device)
                }
            }
        }
    }

    /**
     * Inicia servidor Bluetooth SPP para que este teléfono actúe como Nodo IoT (comunicación Android <-> Android).
     */
    @SuppressLint("MissingPermission")
    fun startNodeServer() {
        manualDisconnect = false
        stopNodeServer()

        serverAcceptJob = scope.launch {
            try {
                val srv = bluetoothAdapter?.listenUsingRfcommWithServiceRecord(SERVICE_NAME, SPP_UUID)
                if (srv == null) {
                    withContext(Dispatchers.Main) {
                        onError?.invoke("No se pudo abrir servidor Bluetooth SPP.")
                    }
                    return@launch
                }
                serverSocket = srv
                isServerListening = true

                withContext(Dispatchers.Main) {
                    onStatusChanged?.invoke("Esperando conexión del controlador Android...", false)
                }

                while (isActive && isServerListening) {
                    val clientSocket = srv.accept()
                    if (clientSocket != null) {
                        closeCurrentSocketOnly()
                        socket = clientSocket
                        outputStream = clientSocket.outputStream
                        isConnected = true
                        val remoteName = clientSocket.remoteDevice?.name ?: clientSocket.remoteDevice?.address ?: "Controlador"

                        withContext(Dispatchers.Main) {
                            onStatusChanged?.invoke("Controlador conectado: $remoteName", true)
                        }
                        // Atiende lecturas hasta desconexión del cliente, luego vuelve a aceptar
                        readLoopBlocking(clientSocket)

                        closeCurrentSocketOnly()
                        withContext(Dispatchers.Main) {
                            onStatusChanged?.invoke("Controlador desconectado. Esperando reconexión...", false)
                        }
                    }
                }
            } catch (e: Exception) {
                if (isActive && isServerListening) {
                    withContext(Dispatchers.Main) {
                        onError?.invoke("Servidor BT detenido: ${e.localizedMessage ?: "socket cerrado"}")
                        onStatusChanged?.invoke("Servidor detenido", false)
                    }
                }
            } finally {
                isServerListening = false
            }
        }
    }

    fun stopNodeServer() {
        isServerListening = false
        serverAcceptJob?.cancel()
        serverAcceptJob = null
        try {
            serverSocket?.close()
        } catch (_: Exception) {
        }
        serverSocket = null
        closeCurrentSocketOnly()
    }

    private fun startReading(currentSocket: BluetoothSocket, isServerSide: Boolean) {
        readJob?.cancel()
        readJob = scope.launch {
            try {
                readLoopBlocking(currentSocket)
            } finally {
                if (isActive && !manualDisconnect && !isServerSide) {
                    closeCurrentSocketOnly()
                    withContext(Dispatchers.Main) {
                        onError?.invoke("Conexión perdida con el dispositivo IoT.")
                        onStatusChanged?.invoke("Enlace perdido", false)
                    }
                    val target = lastConnectedDevice
                    if (autoReconnectEnabled && target != null) {
                        scheduleAutoReconnect(target)
                    }
                }
            }
        }
    }

    private suspend fun readLoopBlocking(currentSocket: BluetoothSocket) {
        try {
            val reader = BufferedReader(InputStreamReader(currentSocket.inputStream, StandardCharsets.US_ASCII))
            while (currentCoroutineContext().isActive && isConnected) {
                val line = reader.readLine() ?: break
                withContext(Dispatchers.Main) {
                    onDataReceived?.invoke(line)
                }
            }
        } catch (_: Exception) {
            // Socket cerrado o enlace perdido
        }
    }

    private fun startHeartbeatLoop() {
        heartbeatJob?.cancel()
        heartbeatJob = scope.launch {
            while (isActive && isConnected) {
                delay(heartbeatIntervalMs.coerceAtLeast(3000L))
                if (isConnected) {
                    val ping = TelemetryProtocol.buildCommandFrame(TelemetryProtocol.DeviceCommand.PING)
                    sendCommandSilent(ping)
                }
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun scheduleAutoReconnect(device: BluetoothDevice) {
        if (reconnectJob?.isActive == true) return
        reconnectJob = scope.launch {
            val maxAttempts = RECONNECT_DELAYS_MS.size
            for (index in RECONNECT_DELAYS_MS.indices) {
                if (!isActive || manualDisconnect || !autoReconnectEnabled || isConnected) break
                val delayMs = RECONNECT_DELAYS_MS[index]
                val attempt = index + 1
                withContext(Dispatchers.Main) {
                    onReconnecting?.invoke(attempt, maxAttempts, (delayMs / 1000L).toInt())
                    onStatusChanged?.invoke("Reconectando ($attempt/$maxAttempts) en ${delayMs / 1000}s...", false)
                }
                delay(delayMs)
                if (!isActive || manualDisconnect || !autoReconnectEnabled || isConnected) break

                try {
                    if (bluetoothAdapter?.isDiscovering == true) {
                        bluetoothAdapter.cancelDiscovery()
                    }
                    val retrySocket = device.createRfcommSocketToServiceRecord(SPP_UUID)
                    retrySocket.connect()

                    socket = retrySocket
                    outputStream = retrySocket.outputStream
                    isConnected = true
                    val displayName = device.name ?: device.address

                    withContext(Dispatchers.Main) {
                        onStatusChanged?.invoke("Reconectado: $displayName", true)
                        onReconnected?.invoke(displayName)
                    }

                    startReading(retrySocket, isServerSide = false)
                    startHeartbeatLoop()

                    delay(400)
                    sendCommand(TelemetryProtocol.buildCommandFrame(TelemetryProtocol.DeviceCommand.SYNC_BUFFER))
                    return@launch
                } catch (_: Exception) {
                    closeCurrentSocketOnly()
                }
            }
            if (!isConnected && !manualDisconnect) {
                withContext(Dispatchers.Main) {
                    onStatusChanged?.invoke("Desconectado (reintentos agotados)", false)
                    onError?.invoke("No fue posible restablecer Bluetooth tras $maxAttempts intentos. Active contingencia.")
                }
            }
        }
    }

    fun sendCommand(command: String): Boolean {
        if (!isConnected || outputStream == null) return false
        scope.launch {
            try {
                outputStream?.write((command + "\n").toByteArray(StandardCharsets.US_ASCII))
                outputStream?.flush()
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    onError?.invoke("Error al enviar instrucción serial: ${e.localizedMessage}")
                }
            }
        }
        return true
    }

    private fun sendCommandSilent(command: String) {
        if (!isConnected || outputStream == null) return
        try {
            outputStream?.write((command + "\n").toByteArray(StandardCharsets.US_ASCII))
            outputStream?.flush()
        } catch (_: Exception) {
            // La pérdida de enlace la detectará el bucle de lectura
        }
    }

    private fun closeCurrentSocketOnly() {
        isConnected = false
        heartbeatJob?.cancel()
        heartbeatJob = null
        readJob?.cancel()
        readJob = null
        try {
            outputStream?.close()
        } catch (_: Exception) {
        }
        outputStream = null
        try {
            socket?.close()
        } catch (_: Exception) {
        }
        socket = null
    }

    fun disconnect() {
        manualDisconnect = true
        reconnectJob?.cancel()
        reconnectJob = null
        closeCurrentSocketOnly()

        scope.launch(Dispatchers.Main) {
            onStatusChanged?.invoke("Desconectado", false)
        }
    }

    fun release() {
        manualDisconnect = true
        reconnectJob?.cancel()
        stopNodeServer()
        closeCurrentSocketOnly()
        scope.cancel()
    }
}
