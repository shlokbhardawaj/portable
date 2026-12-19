package com.gamepad.app

import android.annotation.SuppressLint
import android.bluetooth.*
import android.content.Context
import java.util.concurrent.Executors

@SuppressLint("MissingPermission")
class BluetoothHidController(
    private val context: Context,
    private val onStatusChanged: (String) -> Unit
) {

    private var hidDevice: BluetoothHidDevice? = null
    private var hostDevice: BluetoothDevice? = null
    private val bluetoothAdapter: BluetoothAdapter? =
        (context.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter

    // Standard Gamepad HID Descriptor: 16 Buttons + 4 Axes (Left & Right Sticks)
    private val hidDescriptor = byteArrayOf(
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
        0xC0.toByte()
    )

    private val callback = object : BluetoothHidDevice.Callback() {
        override fun onAppStatusChanged(pluggedDevice: BluetoothDevice?, registered: Boolean) {
            if (registered) {
                hostDevice = pluggedDevice
                onStatusChanged("BT Ready - PC select karo")
            } else {
                onStatusChanged("BT Stopped")
            }
        }

        override fun onConnectionStateChanged(device: BluetoothDevice?, state: Int) {
            when (state) {
                BluetoothProfile.STATE_CONNECTED -> {
                    hostDevice = device
                    onStatusChanged("BT Connected: ${device?.name ?: "PC"}")
                }
                BluetoothProfile.STATE_CONNECTING -> {
                    onStatusChanged("Connecting...")
                }
                BluetoothProfile.STATE_DISCONNECTED -> {
                    hostDevice = null
                    onStatusChanged("BT Disconnected")
                }
            }
        }
    }

    fun start() {
        if (bluetoothAdapter == null || !bluetoothAdapter.isEnabled) {
            onStatusChanged("Phone ka Bluetooth ON karo")
            return
        }
        bluetoothAdapter.getProfileProxy(context, object : BluetoothProfile.ServiceListener {
            override fun onServiceConnected(profile: Int, proxy: BluetoothProfile) {
                if (profile == BluetoothProfile.HID_DEVICE) {
                    hidDevice = proxy as BluetoothHidDevice
                    val sdp = BluetoothHidDeviceAppSdpSettings(
                        "My Phone Gamepad",
                        "Custom Android Gamepad",
                        "Custom",
                        BluetoothHidDevice.SUBCLASS1_COMBO,
                        hidDescriptor
                    )
                    hidDevice?.registerApp(sdp, null, null, Executors.newSingleThreadExecutor(), callback)
                }
            }

            override fun onServiceDisconnected(profile: Int) {
                hidDevice = null
                onStatusChanged("BT Service Disconnected")
            }
        }, BluetoothProfile.HID_DEVICE)
    }

    fun getPairedDevices(): List<BluetoothDevice> {
        return bluetoothAdapter?.bondedDevices?.toList() ?: emptyList()
    }

    fun connectToDevice(device: BluetoothDevice) {
        hidDevice?.connect(device)
    }

    fun sendState(buttonsMask: Int, lx: Byte, ly: Byte, rx: Byte, ry: Byte) {
        val device = hostDevice ?: return
        val report = byteArrayOf(
            (buttonsMask and 0xFF).toByte(),
            ((buttonsMask shr 8) and 0xFF).toByte(),
            lx, ly, rx, ry
        )
        hidDevice?.sendReport(device, 1, report)
    }

    fun stop() {
        hidDevice?.unregisterApp()
    }
}