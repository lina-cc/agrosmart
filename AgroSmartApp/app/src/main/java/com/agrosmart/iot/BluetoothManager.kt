package com.agrosmart.iot

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothSocket
import android.content.Context
import kotlinx.coroutines.*
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStream
import java.util.UUID

class BluetoothManager(private val context: Context) {

    companion object {
        // UUID estándar para perfil serie Bluetooth SPP (Serial Port Profile) compatible con HC-05 / HC-06
        val SPP_UUID: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")
    }

    private val bluetoothAdapter: BluetoothAdapter? = BluetoothAdapter.getDefaultAdapter()
    private var socket: BluetoothSocket? = null
    private var outputStream: OutputStream? = null
    private var readJob: Job? = null
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    var isConnected: Boolean = false
        private set

    var onStatusChanged: ((status: String, isConnected: Boolean) -> Unit)? = null
    var onDataReceived: ((rawLine: String) -> Unit)? = null
    var onError: ((message: String) -> Unit)? = null

    fun isBluetoothSupported(): Boolean = bluetoothAdapter != null

    fun isBluetoothEnabled(): Boolean = bluetoothAdapter?.isEnabled == true

    @SuppressLint("MissingPermission")
    fun getPairedDevices(): List<BluetoothDevice> {
        return bluetoothAdapter?.bondedDevices?.toList() ?: emptyList()
    }

    @SuppressLint("MissingPermission")
    fun connect(device: BluetoothDevice) {
        disconnect()

        scope.launch {
            try {
                withContext(Dispatchers.Main) {
                    onStatusChanged?.invoke("Conectando con ${device.name ?: device.address}...", false)
                }

                bluetoothAdapter?.cancelDiscovery()
                val currentSocket = device.createRfcommSocketToServiceRecord(SPP_UUID)
                currentSocket.connect()

                socket = currentSocket
                outputStream = currentSocket.outputStream
                isConnected = true

                withContext(Dispatchers.Main) {
                    onStatusChanged?.invoke("Conectado: ${device.name ?: device.address}", true)
                }

                startReading(currentSocket)

            } catch (e: Exception) {
                disconnect()
                withContext(Dispatchers.Main) {
                    onError?.invoke("Error de conexión: ${e.localizedMessage ?: "Fallo al abrir socket"}")
                    onStatusChanged?.invoke("Desconectado", false)
                }
            }
        }
    }

    private fun startReading(currentSocket: BluetoothSocket) {
        readJob = scope.launch {
            try {
                val reader = BufferedReader(InputStreamReader(currentSocket.inputStream))
                while (isActive && isConnected) {
                    val line = reader.readLine()
                    if (line != null) {
                        withContext(Dispatchers.Main) {
                            onDataReceived?.invoke(line)
                        }
                    }
                }
            } catch (e: Exception) {
                if (isActive) {
                    withContext(Dispatchers.Main) {
                        disconnect()
                        onError?.invoke("Conexión perdida con el dispositivo.")
                        onStatusChanged?.invoke("Desconectado", false)
                    }
                }
            }
        }
    }

    fun sendCommand(command: String) {
        if (!isConnected || outputStream == null) return
        scope.launch {
            try {
                outputStream?.write((command + "\n").toByteArray())
                outputStream?.flush()
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    onError?.invoke("Error al enviar comando: ${e.localizedMessage}")
                }
            }
        }
    }

    fun disconnect() {
        isConnected = false
        readJob?.cancel()
        readJob = null
        try {
            outputStream?.close()
        } catch (_: Exception) {}
        outputStream = null
        try {
            socket?.close()
        } catch (_: Exception) {}
        socket = null

        scope.launch(Dispatchers.Main) {
            onStatusChanged?.invoke("Desconectado", false)
        }
    }

    fun release() {
        disconnect()
        scope.cancel()
    }
}

