package com.gamepad.app

import android.annotation.SuppressLint
import android.bluetooth.*
import android.content.Context
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

@SuppressLint("MissingPermission")
class BluetoothHidController(
    private val context: Context,
    private val onStatusChanged: (String) -> Unit
) {

    private var hidDevice: BluetoothHidDevice? = null
    private var hostDevice: BluetoothDevice? = null
    private var isRegistered = false

    private var lastGamepadReport = byteArrayOf(0, 0, 0, 0, 0, 0)
    private var lastKeyboardReport = ByteArray(8)
    private var lastMouseReport = byteArrayOf(0, 0, 0)

    private val scheduler: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor()
    private var heartbeatFuture: ScheduledFuture<*>? = null

    private val bluetoothAdapter: BluetoothAdapter? =
        (context.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter

    // Composite HID Descriptor:
    // Report ID 1: Gamepad (16 buttons + 4 axes)
    // Report ID 2: Keyboard (modifiers + reserved + 6 keys)
    // Report ID 3: Mouse (3 buttons + X/Y relative)
    private val hidDescriptor = byteArrayOf(
        // --- Gamepad (Report ID 1) ---
        0x05, 0x01,
        0x09, 0x05,
        0xA1.toByte(), 0x01,
        0x85.toByte(), 0x01,
        0x05, 0x09,
        0x19, 0x01,
        0x29, 0x10,
        0x15, 0x00,
        0x25, 0x01,
        0x75, 0x01,
        0x95.toByte(), 0x10,
        0x81.toByte(), 0x02,
        0x05, 0x01,
        0x09, 0x30,
        0x09, 0x31,
        0x09, 0x32,
        0x09, 0x35,
        0x15, 0x81.toByte(),
        0x25, 0x7F,
        0x75, 0x08,
        0x95.toByte(), 0x04,
        0x81.toByte(), 0x02,
        0xC0.toByte(),

        // --- Keyboard (Report ID 2) ---
        0x05, 0x01,
        0x09, 0x06,
        0xA1.toByte(), 0x01,
        0x85.toByte(), 0x02,
        0x05, 0x07,
        0x19, 0xE0.toByte(),
        0x29, 0xE7.toByte(),
        0x15, 0x00,
        0x25, 0x01,
        0x75, 0x01,
        0x95.toByte(), 0x08,
        0x81.toByte(), 0x02,
        0x95.toByte(), 0x01,
        0x75, 0x08,
        0x81.toByte(), 0x01,
        0x95.toByte(), 0x06,
        0x75, 0x08,
        0x15, 0x00,
        0x25, 0x65,
        0x05, 0x07,
        0x19, 0x00,
        0x29, 0x65,
        0x81.toByte(), 0x00,
        0xC0.toByte(),

        // --- Mouse (Report ID 3) ---
        0x05, 0x01,
        0x09, 0x02,
        0xA1.toByte(), 0x01,
        0x85.toByte(), 0x03,
        0x09, 0x01,
        0xA1.toByte(), 0x00,
        0x05, 0x09,
        0x19, 0x01,
        0x29, 0x03,
        0x15, 0x00,
        0x25, 0x01,
        0x95.toByte(), 0x03,
        0x75, 0x01,
        0x81.toByte(), 0x02,
        0x95.toByte(), 0x01,
        0x75, 0x05,
        0x81.toByte(), 0x01,
        0x05, 0x01,
        0x09, 0x30,
        0x09, 0x31,
        0x15, 0x81.toByte(),
        0x25, 0x7F,
        0x75, 0x08,
        0x95.toByte(), 0x02,
        0x81.toByte(), 0x06,
        0xC0.toByte(),
        0xC0.toByte()
    )

    private val callback = object : BluetoothHidDevice.Callback() {
        override fun onAppStatusChanged(pluggedDevice: BluetoothDevice?, registered: Boolean) {
            isRegistered = registered
            if (registered) {
                hostDevice = pluggedDevice
                if (pluggedDevice != null) {
                    startHeartbeat()
                    onStatusChanged("Connected: ${pluggedDevice.name ?: "PC"}")
                } else {
                    onStatusChanged("BT Ready - Make Visible ya BT Connect dabao")
                }
            } else {
                hostDevice = null
                stopHeartbeat()
                onStatusChanged("BT Stopped")
            }
        }

        override fun onConnectionStateChanged(device: BluetoothDevice?, state: Int) {
            when (state) {
                BluetoothProfile.STATE_CONNECTED -> {
                    hostDevice = device
                    if (device != null) {
                        hidDevice?.sendReport(device, 1, lastGamepadReport)
                    }
                    startHeartbeat()
                    onStatusChanged("Connected: ${device?.name ?: "PC"}")
                }
                BluetoothProfile.STATE_CONNECTING -> {
                    onStatusChanged("Connecting...")
                }
                BluetoothProfile.STATE_DISCONNECTED -> {
                    hostDevice = null
                    stopHeartbeat()
                    onStatusChanged("Disconnected")
                }
            }
        }

        override fun onGetReport(device: BluetoothDevice?, type: Byte, id: Byte, bufferSize: Int) {
            if (device != null) {
                val data = when (id.toInt()) {
                    1 -> lastGamepadReport
                    2 -> lastKeyboardReport
                    3 -> lastMouseReport
                    else -> lastGamepadReport
                }
                hidDevice?.replyReport(device, type, id, data)
            }
        }

        override fun onSetReport(device: BluetoothDevice?, type: Byte, id: Byte, data: ByteArray?) {
            if (device != null) {
                hidDevice?.reportError(device, BluetoothHidDevice.ERROR_RSP_SUCCESS)
            }
        }

        override fun onSetProtocol(device: BluetoothDevice?, protocol: Byte) {
            if (device != null) {
                hidDevice?.reportError(device, BluetoothHidDevice.ERROR_RSP_SUCCESS)
            }
        }
    }

    fun start() {
        if (bluetoothAdapter == null || !bluetoothAdapter.isEnabled) {
            onStatusChanged("Phone ka Bluetooth ON karo")
            return
        }
        if (isRegistered && hidDevice != null) return

        try {
            bluetoothAdapter.getProfileProxy(context, object : BluetoothProfile.ServiceListener {
                override fun onServiceConnected(profile: Int, proxy: BluetoothProfile) {
                    if (profile == BluetoothProfile.HID_DEVICE) {
                        hidDevice = proxy as BluetoothHidDevice
                        val sdp = BluetoothHidDeviceAppSdpSettings(
                            "My Phone Gamepad",
                            "Bluetooth Gamepad and KB/Mouse",
                            "Custom",
                            BluetoothHidDevice.SUBCLASS1_COMBO,
                            hidDescriptor
                        )
                        hidDevice?.registerApp(
                            sdp,
                            null,
                            null,
                            Executors.newSingleThreadExecutor(),
                            callback
                        )
                    }
                }

                override fun onServiceDisconnected(profile: Int) {
                    hidDevice = null
                    isRegistered = false
                    stopHeartbeat()
                    onStatusChanged("BT Service Disconnected")
                }
            }, BluetoothProfile.HID_DEVICE)
        } catch (_: SecurityException) {
            onStatusChanged("Bluetooth permission Allow karo")
        }
    }

    private fun startHeartbeat() {
        stopHeartbeat()
        heartbeatFuture = scheduler.scheduleAtFixedRate({
            try {
                val device = hostDevice
                if (device != null && hidDevice != null) {
                    hidDevice?.sendReport(device, 1, lastGamepadReport)
                }
            } catch (_: Exception) {}
        }, 2, 2, TimeUnit.SECONDS)
    }

    private fun stopHeartbeat() {
        heartbeatFuture?.cancel(false)
        heartbeatFuture = null
    }

    fun getPairedDevices(): List<BluetoothDevice> {
        return try {
            bluetoothAdapter?.bondedDevices?.toList() ?: emptyList()
        } catch (_: SecurityException) {
            emptyList()
        }
    }

    fun connectToDevice(device: BluetoothDevice) {
        if (hidDevice == null || !isRegistered) {
            onStatusChanged("BT ready ho raha hai, 2 sec baad try karo")
            start()
            return
        }
        onStatusChanged("Connecting: ${device.name ?: "PC"}")
        try {
            hidDevice?.connect(device)
        } catch (_: SecurityException) {
            onStatusChanged("Bluetooth permission missing")
        }
    }

    fun sendGamepad(buttonsMask: Int, lx: Byte, ly: Byte, rx: Byte, ry: Byte) {
        val report = byteArrayOf(
            (buttonsMask and 0xFF).toByte(),
            ((buttonsMask shr 8) and 0xFF).toByte(),
            lx, ly, rx, ry
        )
        lastGamepadReport = report
        val device = hostDevice ?: return
        try {
            hidDevice?.sendReport(device, 1, report)
        } catch (_: Exception) {}
    }

    fun sendKeyboard(modifier: Byte, keys: Collection<Byte>) {
        val report = ByteArray(8)
        report[0] = modifier
        report[1] = 0
        var i = 2
        for (k in keys) {
            if (i >= 8) break
            report[i++] = k
        }
        lastKeyboardReport = report
        val device = hostDevice ?: return
        try {
            hidDevice?.sendReport(device, 2, report)
        } catch (_: Exception) {}
    }

    fun sendMouse(buttons: Byte, dx: Byte, dy: Byte) {
        val report = byteArrayOf(buttons, dx, dy)
        lastMouseReport = report
        val device = hostDevice ?: return
        try {
            hidDevice?.sendReport(device, 3, report)
        } catch (_: Exception) {}
    }

    fun releaseAll() {
        sendGamepad(0, 0, 0, 0, 0)
        sendKeyboard(0, emptyList())
        sendMouse(0, 0, 0)
    }

    fun stop() {
        stopHeartbeat()
        try {
            releaseAll()
            hostDevice?.let { hidDevice?.disconnect(it) }
            hidDevice?.unregisterApp()
        } catch (_: Exception) {}
        scheduler.shutdownNow()
    }
}