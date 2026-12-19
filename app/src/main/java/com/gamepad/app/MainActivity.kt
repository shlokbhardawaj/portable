package com.gamepad.app

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Color
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Build
import android.os.Bundle
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.view.Gravity
import android.view.MotionEvent
import android.view.ViewGroup
import android.widget.Button
import android.widget.GridLayout
import android.widget.LinearLayout
import android.widget.TextView
import org.json.JSONObject
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.util.concurrent.Executors
import kotlin.concurrent.thread

class MainActivity : Activity(), SensorEventListener {

    private lateinit var btController: BluetoothHidController
    private lateinit var sensorManager: SensorManager
    private lateinit var statusText: TextView

    private val netExecutor = Executors.newSingleThreadExecutor()
    private var udpSendSocket: DatagramSocket? = null
    private var vibeSocket: DatagramSocket? = null
    @Volatile private var running = true

    private var buttonsMask = 0
    private var gyroEnabled = false
    private var usbMode = false

    private var lxVal: Float = 0f
    private var lyVal: Float = 0f
    private var rxVal: Float = 0f
    private var ryVal: Float = 0f

    private val btnBits = mapOf(
        "CROSS" to 0, "CIRCLE" to 1, "SQUARE" to 2, "TRIANGLE" to 3,
        "L1" to 4, "R1" to 5, "SELECT" to 6, "START" to 7,
        "UP" to 8, "DOWN" to 9, "LEFT" to 10, "RIGHT" to 11
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        btController = BluetoothHidController(this) { msg ->
            runOnUiThread { statusText.text = msg }
        }
        sensorManager = getSystemService(Context.SENSOR_SERVICE) as SensorManager
        udpSendSocket = DatagramSocket()

        buildBasicUI()
        startVibrationReceiver()
        requestBtPermissions()
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun buildBasicUI() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#121212"))
            setPadding(24, 16, 24, 16)
        }

        // Top Bar: Status + Controls
        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        statusText = TextView(this).apply {
            text = "Ready"
            setTextColor(Color.WHITE)
            textSize = 15f
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        topBar.addView(statusText)

        topBar.addView(makeActionBtn("BT Connect") { showPairedDevicesDialog() })
        topBar.addView(makeActionBtn("Mode: BT") { btn ->
            usbMode = !usbMode
            btn.text = if (usbMode) "Mode: USB" else "Mode: BT"
            statusText.text = if (usbMode) "USB/ADB Mode (localhost:5005)" else "Bluetooth HID Mode"
        })
        topBar.addView(makeActionBtn("Gyro: OFF") { btn ->
            gyroEnabled = !gyroEnabled
            btn.text = if (gyroEnabled) "Gyro: ON" else "Gyro: OFF"
            if (!gyroEnabled) {
                rxVal = 0f; ryVal = 0f
                sendControllerUpdate()
            }
        })
        topBar.addView(makeActionBtn("Vibe") { vibratePhone(200, 150) })

        root.addView(topBar)

        // Main Gamepad Area (Left D-Pad | Center Menu | Right Face Buttons)
        val padRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
            )
        }

        // Left: L1 + D-Pad
        val leftCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
        }
        leftCol.addView(makePadButton("L1", 220, 90))
        val dpad = GridLayout(this).apply { columnCount = 3; rowCount = 3 }
        dpad.addView(spacer(110, 110))
        dpad.addView(makePadButton("UP", 110, 110))
        dpad.addView(spacer(110, 110))
        dpad.addView(makePadButton("LEFT", 110, 110))
        dpad.addView(spacer(110, 110))
        dpad.addView(makePadButton("RIGHT", 110, 110))
        dpad.addView(spacer(110, 110))
        dpad.addView(makePadButton("DOWN", 110, 110))
        dpad.addView(spacer(110, 110))
        leftCol.addView(dpad)
        padRow.addView(leftCol)

        // Center: SELECT & START
        val centerCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            setPadding(12, 0, 12, 30)
        }
        centerCol.addView(makePadButton("SELECT", 160, 80))
        centerCol.addView(makePadButton("START", 160, 80))
        padRow.addView(centerCol)

        // Right: R1 + Action Buttons
        val rightCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
        }
        rightCol.addView(makePadButton("R1", 220, 90))
        val actions = GridLayout(this).apply { columnCount = 3; rowCount = 3 }
        actions.addView(spacer(110, 110))
        actions.addView(makePadButton("TRIANGLE", 110, 110, "△"))
        actions.addView(spacer(110, 110))
        actions.addView(makePadButton("SQUARE", 110, 110, "□"))
        actions.addView(spacer(110, 110))
        actions.addView(makePadButton("CIRCLE", 110, 110, "○"))
        actions.addView(spacer(110, 110))
        actions.addView(makePadButton("CROSS", 110, 110, "✕"))
        actions.addView(spacer(110, 110))
        rightCol.addView(actions)
        padRow.addView(rightCol)

        root.addView(padRow)
        setContentView(root)
    }

    private fun makeActionBtn(label: String, onClick: (Button) -> Unit): Button {
        return Button(this).apply {
            text = label
            textSize = 12f
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.parseColor("#2A2A2A"))
            val lp = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            )
            lp.setMargins(8, 0, 8, 0)
            layoutParams = lp
            setOnClickListener { onClick(this) }
        }
    }

    private fun spacer(w: Int, h: Int): TextView {
        return TextView(this).apply {
            layoutParams = ViewGroup.LayoutParams(w, h)
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun makePadButton(name: String, w: Int, h: Int, label: String = name): Button {
        val defaultColor = Color.parseColor("#2E2E2E")
        val pressedColor = Color.parseColor("#00C853")
        return Button(this).apply {
            text = label
            textSize = 15f
            setTextColor(Color.WHITE)
            setBackgroundColor(defaultColor)
            val lp = LinearLayout.LayoutParams(w, h)
            lp.setMargins(8, 8, 8, 8)
            layoutParams = lp

            setOnTouchListener { _, event ->
                val bit = btnBits[name] ?: return@setOnTouchListener false
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        buttonsMask = buttonsMask or (1 shl bit)
                        setBackgroundColor(pressedColor)
                        updateDpadAxes()
                        sendControllerUpdate()
                        true
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        buttonsMask = buttonsMask and (1 shl bit).inv()
                        setBackgroundColor(defaultColor)
                        updateDpadAxes()
                        sendControllerUpdate()
                        true
                    }
                    else -> false
                }
            }
        }
    }

    private fun updateDpadAxes() {
        val left = (buttonsMask and (1 shl 10)) != 0
        val right = (buttonsMask and (1 shl 11)) != 0
        val up = (buttonsMask and (1 shl 8)) != 0
        val down = (buttonsMask and (1 shl 9)) != 0
        lxVal = when {
            left -> -1f
            right -> 1f
            else -> 0f
        }
        lyVal = when {
            up -> -1f
            down -> 1f
            else -> 0f
        }
    }

    private fun sendControllerUpdate() {
        val lxB = (lxVal * 127f).toInt().coerceIn(-127, 127).toByte()
        val lyB = (lyVal * 127f).toInt().coerceIn(-127, 127).toByte()
        val rxB = (rxVal * 127f).toInt().coerceIn(-127, 127).toByte()
        val ryB = (ryVal * 127f).toInt().coerceIn(-127, 127).toByte()

        if (!usbMode) {
            btController.sendState(buttonsMask, lxB, lyB, rxB, ryB)
        } else {
            val maskCopy = buttonsMask
            val lx = lxVal; val ly = lyVal; val rx = rxVal; val ry = ryVal
            netExecutor.execute {
                try {
                    val btns = JSONObject()
                    for ((k, bit) in btnBits) {
                        btns.put(k, (maskCopy and (1 shl bit)) != 0)
                    }
                    val payload = JSONObject().apply {
                        put("buttons", btns)
                        put("lx", lx)
                        put("ly", ly)
                        put("rx", rx)
                        put("ry", ry)
                    }.toString().toByteArray()
                    val pkt = DatagramPacket(payload, payload.size, InetAddress.getByName("127.0.0.1"), 5005)
                    udpSendSocket?.send(pkt)
                } catch (_: Exception) {}
            }
        }
    }

    private fun startVibrationReceiver() {
        thread(isDaemon = true) {
            try {
                vibeSocket = DatagramSocket(5006)
                val buf = ByteArray(256)
                while (running) {
                    val pkt = DatagramPacket(buf, buf.size)
                    vibeSocket?.receive(pkt)
                    val msg = String(pkt.data, 0, pkt.length)
                    val json = JSONObject(msg)
                    val power = maxOf(json.optInt("large", 0), json.optInt("small", 0))
                    if (power > 10) {
                        vibratePhone(power, 120)
                    }
                }
            } catch (_: Exception) {}
        }
    }

    private fun vibratePhone(strength: Int, durationMs: Long) {
        val amp = strength.coerceIn(1, 255)
        val vib = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            (getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager).defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
        }
        if (vib.hasVibrator()) {
            vib.vibrate(VibrationEffect.createOneShot(durationMs, amp))
        }
    }

    private fun requestBtPermissions() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val perms = arrayOf(
                Manifest.permission.BLUETOOTH_CONNECT,
                Manifest.permission.BLUETOOTH_ADVERTISE
            )
            if (perms.any { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }) {
                requestPermissions(perms, 101)
                return
            }
        }
        btController.start()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 101) btController.start()
    }

    @SuppressLint("MissingPermission")
    private fun showPairedDevicesDialog() {
        val devices = btController.getPairedDevices()
        if (devices.isEmpty()) {
            statusText.text = "Pehle phone ko PC se Bluetooth pair karo"
            return
        }
        val names = devices.map { it.name ?: it.address }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Paired PC select karo")
            .setItems(names) { _, which ->
                btController.connectToDevice(devices[which])
            }
            .show()
    }

    override fun onResume() {
        super.onResume()
        val accel = sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        if (accel != null) {
            sensorManager.registerListener(this, accel, SensorManager.SENSOR_DELAY_GAME)
        }
    }

    override fun onPause() {
        super.onPause()
        sensorManager.unregisterListener(this)
    }

    override fun onSensorChanged(event: SensorEvent) {
        if (!gyroEnabled) return
        // Landscape orientation mein phone tilt -> Right Stick (Gyro look/steer)
        val tiltX = (event.values[1] / 6f).coerceIn(-1f, 1f)
        val tiltY = ((event.values[0] - 5f) / 6f).coerceIn(-1f, 1f)
        rxVal = tiltX
        ryVal = tiltY
        sendControllerUpdate()
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    override fun onDestroy() {
        running = false
        vibeSocket?.close()
        udpSendSocket?.close()
        btController.stop()
        super.onDestroy()
    }
}