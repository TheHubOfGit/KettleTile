package com.kettletile.wear.kettle

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.ParcelUuid
import java.io.Closeable
import java.util.UUID
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

@SuppressLint("MissingPermission")
class KettleBleClient(private val context: Context) : Closeable {
    private val manager = context.getSystemService(BluetoothManager::class.java)
    private val connectionEvents = LinkedBlockingQueue<Pair<Int, Int>>()
    private val discoveryEvents = LinkedBlockingQueue<Int>()
    private val operationEvents = LinkedBlockingQueue<Int>()
    private val frames = LinkedBlockingQueue<KettleFrame>()
    private val accumulator = FrameAccumulator()
    private var gatt: BluetoothGatt? = null
    private var tx: BluetoothGattCharacteristic? = null
    private var sequence = 0

    /** False once the kettle or the watch drops the link; the controller then reconnects instead of writing to it. */
    @Volatile var linkUp = false
        private set

    private val callback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
            if (newState == BluetoothProfile.STATE_DISCONNECTED && linkUp) {
                linkUp = false
                // Fail a write that is waiting on this link now, instead of after its timeout.
                operationEvents.offer(LINK_LOST)
            }
            connectionEvents.offer(status to newState)
        }

        override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
            discoveryEvents.offer(status)
        }

        @Deprecated("Required for Android 12")
        override fun onCharacteristicWrite(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic, status: Int) {
            operationEvents.offer(status)
        }

        @Deprecated("Required for Android 12")
        override fun onDescriptorWrite(gatt: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) {
            operationEvents.offer(status)
        }

        @Deprecated("Required for Android 12")
        override fun onCharacteristicChanged(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic) {
            characteristic.value?.let(::acceptNotification)
        }

        override fun onCharacteristicChanged(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            value: ByteArray,
        ) {
            acceptNotification(value)
        }
    }

    fun connectAndAuthenticate(key: ByteArray) {
        val adapter = manager.adapter ?: throw KettleException("Bluetooth is unavailable.", false)
        if (!adapter.isEnabled) throw KettleException("Turn Bluetooth on first.", false)
        val savedAddress = KettlePrefs.current.deviceAddress.ifBlank { null }
        if (savedAddress != null) {
            val direct = adapter.getRemoteDevice(savedAddress)
            try {
                connect(direct)
            } catch (first: Exception) {
                close()
                val discovered = scanForKettle() ?: throw first
                KettlePrefs.update { it.copy(deviceAddress = discovered.address) }
                connect(discovered)
            }
        } else {
            val discovered = scanForKettle()
                ?: throw KettleException("Could not find a COSORI kettle nearby.")
            KettlePrefs.update { it.copy(deviceAddress = discovered.address) }
            connect(discovered)
        }
        subscribe()
        val hello = KettleProtocol.hello(key)
        val sentSequence = send(hello)
        val ack = awaitFrame(4_000) { KettleProtocol.isSuccessfulAck(it, sentSequence, hello) }
        // No ack is usually a busy or flaky link rather than a wrong key, so this stays retryable.
        if (ack == null) throw KettleException("The kettle didn't answer the pairing handshake.")
    }

    fun poll(): KettleStatus {
        frames.clear()
        send(KettleProtocol.POLL)
        return awaitFrame(4_000) { KettleProtocol.parseStatus(it) != null }
            ?.let(KettleProtocol::parseStatus)
            ?: throw KettleException("The kettle did not return its status.")
    }

    fun stopHeating() = command(KettleProtocol.STOP, "The kettle rejected the stop command.")
    fun setTemperature(targetF: Int) = command(KettleProtocol.setTemperature(targetF), "The kettle rejected the temperature.")
    fun startHeating(targetF: Int, holdSeconds: Int) =
        command(KettleProtocol.start(targetF, holdSeconds), "The kettle rejected the start command.")

    private fun command(command: ByteArray, error: String) {
        frames.clear()
        val sentSequence = send(command)
        if (awaitFrame(4_000) { KettleProtocol.isSuccessfulAck(it, sentSequence, command) } == null) {
            throw KettleException(error)
        }
    }

    private fun connect(device: BluetoothDevice) {
        connectionEvents.clear()
        gatt = device.connectGatt(context, false, callback, BluetoothDevice.TRANSPORT_LE)
        val event = connectionEvents.poll(8, TimeUnit.SECONDS)
            ?: throw KettleException("Timed out connecting to the kettle. Disconnect another kettle controller and retry.")
        if (event.first != BluetoothGatt.GATT_SUCCESS || event.second != BluetoothProfile.STATE_CONNECTED) {
            throw KettleException("Could not connect to the kettle (Bluetooth status ${event.first}).")
        }
        linkUp = true
        discoveryEvents.clear()
        if (gatt?.discoverServices() != true) throw KettleException("Could not inspect kettle services.")
        if (discoveryEvents.poll(10, TimeUnit.SECONDS) != BluetoothGatt.GATT_SUCCESS) {
            throw KettleException("Kettle service discovery failed.")
        }
    }

    private fun subscribe() {
        val service: BluetoothGattService = gatt?.getService(SERVICE_UUID)
            ?: throw KettleException("The kettle's Bluetooth service wasn't found; reconnecting.")
        val rx = service.getCharacteristic(RX_UUID) ?: throw KettleException("Kettle notification channel is missing.", false)
        tx = service.getCharacteristic(TX_UUID) ?: throw KettleException("Kettle command channel is missing.", false)
        if (gatt?.setCharacteristicNotification(rx, true) != true) throw KettleException("Could not enable kettle notifications.")
        val descriptor = rx.getDescriptor(CCCD_UUID) ?: throw KettleException("Kettle notification descriptor is missing.", false)
        operationEvents.clear()
        descriptor.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
        if (gatt?.writeDescriptor(descriptor) != true || operationEvents.poll(5, TimeUnit.SECONDS) != BluetoothGatt.GATT_SUCCESS) {
            throw KettleException("Could not subscribe to kettle notifications.")
        }
    }

    private fun send(payload: ByteArray): Int {
        val currentSequence = sequence++ and 0xff
        for (chunk in KettleProtocol.chunks(KettleProtocol.packet(currentSequence, payload))) {
            val characteristic = tx ?: throw KettleException("Kettle is not connected.")
            operationEvents.clear()
            characteristic.writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
            characteristic.value = chunk
            if (gatt?.writeCharacteristic(characteristic) != true ||
                operationEvents.poll(5, TimeUnit.SECONDS) != BluetoothGatt.GATT_SUCCESS
            ) throw KettleException("Bluetooth command write failed.")
        }
        return currentSequence
    }

    private fun acceptNotification(value: ByteArray) {
        accumulator.append(value).mapNotNull(KettleProtocol::parseFrame).forEach(frames::offer)
    }

    private fun awaitFrame(timeoutMs: Long, predicate: (KettleFrame) -> Boolean): KettleFrame? {
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
        while (true) {
            val remaining = deadline - System.nanoTime()
            if (remaining <= 0 || !linkUp) return null
            val frame = frames.poll(minOf(remaining, SLICE_NS), TimeUnit.NANOSECONDS) ?: continue
            if (predicate(frame)) return frame
        }
    }

    private fun scanForKettle(): BluetoothDevice? {
        val adapter = manager.adapter ?: return null
        val found = LinkedBlockingQueue<BluetoothDevice>()
        val callback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                val name = result.scanRecord?.deviceName.orEmpty().lowercase()
                val services = result.scanRecord?.serviceUuids.orEmpty()
                if (services.contains(ParcelUuid(SERVICE_UUID)) || name.contains("kettle") || name.contains("cosori")) {
                    found.offer(result.device)
                }
            }
        }
        val scanner = adapter.bluetoothLeScanner ?: return null
        scanner.startScan(null, ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), callback)
        return try { found.poll(5, TimeUnit.SECONDS) } finally { scanner.stopScan(callback) }
    }

    override fun close() {
        linkUp = false
        try { gatt?.disconnect() } finally {
            gatt?.close()
            gatt = null
            tx = null
        }
    }

    companion object {
        private const val LINK_LOST = -1
        private val SLICE_NS = TimeUnit.MILLISECONDS.toNanos(250)
        val SERVICE_UUID: UUID = UUID.fromString("0000fff0-0000-1000-8000-00805f9b34fb")
        val RX_UUID: UUID = UUID.fromString("0000fff1-0000-1000-8000-00805f9b34fb")
        val TX_UUID: UUID = UUID.fromString("0000fff2-0000-1000-8000-00805f9b34fb")
        val CCCD_UUID: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
    }
}

class KettleException(message: String, val recoverable: Boolean = true) : Exception(message)
