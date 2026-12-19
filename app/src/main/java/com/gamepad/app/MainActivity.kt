package com.gamepad.app

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.bluetooth.BluetoothAdapter
import android.content.Context
import android.content.Intent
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
import android.view.WindowManager
import android.widget.Button
import android.widget.GridLayout
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.abs

class MainActivity : Activity(), SensorEventListener {

    private lateinit var btController: BluetoothHidController
    private lateinit var sensorManager: SensorManager
    private lateinit var statusText: TextView

    private val padButtons = mutableMapOf<String, Button>()

    private var buttonsMask = 0
    private val pressedKeys = LinkedHashSet<Byte>()
    private var mouseButtonsMask = 0

    private var kbMouseMode = false
    private var gyroEnabled = false
    private var hapticEnabled = true
    private var hasGyroscope = false

    private var lxVal = 0f
    private var lyVal = 0f
    private var rxVal = 0f
    private var ryVal = 0f
    private var lastSensorTime = 0L

    private val btnBits = mapOf(
        "CROSS" to 0, "CIRCLE" to 1, "SQUARE" to 2, "TRIANGLE" to 3,
        "L1" to 4, "R1" to 5, "SELECT" to 6, "START" to 7,
        "UP" to 8, "DOWN" to 9, "LEFT" to 10, "RIGHT" to 11
    )

    // USB HID Keyboard Scan Codes
    private val kbKeyMap = mapOf(
        "UP" to 0x1A.toByte(),       // W
        "DOWN" to 0x16.toByte(),     // S
        "LEFT" to 0x04.toByte(),     // A
        "RIGHT" to 0x07.toByte(),    // D
        "CROSS" to 0x2C.toByte(),    // Space
        "CIRCLE" to 0x08.toByte(),   // E
        "SQUARE" to 0x15.toByte(),   // R
        "TRIANGLE" to 0x09.toByte(), // F
        "SELECT" to 0x2B.toByte(),   // Tab
        "START" to 0x29.toByte()     // Esc
    )

    private val gamepadLabels = mapOf(
        "UP" to "UP", "DOWN" to "DOWN", "LEFT" to "LEFT", "RIGHT" to "RIGHT",
        "CROSS" to "X", "CIRCLE" to "O", "SQUARE" to "SQ", "TRIANGLE" to "TR",
        "L1" to "L1", "R1" to "R1", "SELECT" to "SELECT", "START" to "START"
    )

    private val kbLabels = mapOf(
        "UP" to "W", "DOWN" to "S", "LEFT" to "A", "RIGHT" to "D",
        "CROSS" to "SPACE", "CIRCLE" to "E", "SQUARE" to "R", "TRIANGLE" to "F",
        "L1" to "R-CLK", "R1" to "L-CLK", "SELECT" to "TAB", "START" to "ESC"
    )

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        btController = BluetoothHidController(this) { msg ->
            runOnUiThread { statusText.text = msg }
        }
        sensorManager = getSystemService(Context.SENSOR_SERVICE) as SensorManager
        hasGyroscope = sensorManager.getDefaultSensor(Sensor.TYPE_GYROSCOPE) != null

        buildUI()
        requestBtPermissions()
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun buildUI() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#121212"))
            setPadding(dp(12), dp(8), dp(12), dp(8))
        }

        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        statusText = TextView(this).apply {
            text = "Starting BT..."
            setTextColor(Color.WHITE)
            textSize = 13f
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        topBar.addView(statusText)

        topBar.addView(makeActionBtn("Make Visible") { makeDiscoverable() })
        topBar.addView(makeActionBtn("BT Connect") { showPairedDevicesDialog() })
        topBar.addView(makeActionBtn("Mode: Gamepad") { btn ->
            kbMouseMode = !kbMouseMode
            btn.text = if (kbMouseMode) "Mode: KB+Mouse" else "Mode: Gamepad"
            buttonsMask = 0
            pressedKeys.clear()
            mouseButtonsMask = 0
            lxVal = 0f; lyVal = 0f; rxVal = 0f; ryVal = 0f
            btController.releaseAll()
            updateButtonLabels()
        })
        topBar.addView(makeActionBtn("Gyro: OFF") { btn ->
            gyroEnabled = !gyroEnabled
            btn.text = if (gyroEnabled) "Gyro: ON" else "Gyro: OFF"
            if (!gyroEnabled) {
                rxVal = 0f; ryVal = 0f
                if (!kbMouseMode) sendGamepadUpdate()
            }
        })
        topBar.addView(makeActionBtn("Vibe: ON") { btn ->
            hapticEnabled = !hapticEnabled
            btn.text = if (hapticEnabled) "Vibe: ON" else "Vibe: OFF"
            if (hapticEnabled) vibratePhone(25)
        })

        root.addView(topBar)

        val padRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
            )
        }

        val btnSz = dp(58)
        val shW = dp(115)
        val shH = dp(42)

        // Left: L1 + D-Pad
        val leftCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
        }
        leftCol.addView(makePadButton("L1", shW, shH))
        val dpad = GridLayout(this).apply { columnCount = 3; rowCount = 3 }
        dpad.addView(spacer(btnSz, btnSz))
        dpad.addView(makePadButton("UP", btnSz, btnSz))
        dpad.addView(spacer(btnSz, btnSz))
        dpad.addView(makePadButton("LEFT", btnSz, btnSz))
        dpad.addView(spacer(btnSz, btnSz))
        dpad.addView(makePadButton("RIGHT", btnSz, btnSz))
        dpad.addView(spacer(btnSz, btnSz))
        dpad.addView(makePadButton("DOWN", btnSz, btnSz))
        dpad.addView(spacer(btnSz, btnSz))
        leftCol.addView(dpad)
        padRow.addView(leftCol)

        // Center: SELECT & START
        val centerCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            setPadding(dp(6), 0, dp(6), dp(12))
        }
        centerCol.addView(makePadButton("SELECT", dp(78), dp(38)))
        centerCol.addView(makePadButton("START", dp(78), dp(38)))
        padRow.addView(centerCol)

        // Right: R1 + Action Buttons
        val rightCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
        }
        rightCol.addView(makePadButton("R1", shW, shH))
        val actions = GridLayout(this).apply { columnCount = 3; rowCount = 3 }
        actions.addView(spacer(btnSz, btnSz))
        actions.addView(makePadButton("TRIANGLE", btnSz, btnSz))
        actions.addView(spacer(btnSz, btnSz))
        actions.addView(makePadButton("SQUARE", btnSz, btnSz))
        actions.addView(spacer(btnSz, btnSz))
        actions.addView(makePadButton("CIRCLE", btnSz, btnSz))
        actions.addView(spacer(btnSz, btnSz))
        actions.addView(makePadButton("CROSS", btnSz, btnSz))
        actions.addView(spacer(btnSz, btnSz))
        rightCol.addView(actions)
        padRow.addView(rightCol)

        root.addView(padRow)
        setContentView(root)
        updateButtonLabels()
    }

    private fun updateButtonLabels() {
        val labels = if (kbMouseMode) kbLabels else gamepadLabels
        for ((name, btn) in padButtons) {
            btn.text = labels[name] ?: name
        }
    }

    private fun makeActionBtn(label: String, onClick: (Button) -> Unit): Button {
        return Button(this).apply {
            text = label
            textSize = 11f
            isAllCaps = false
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.parseColor("#2A2A2A"))
            setPadding(dp(8), dp(4), dp(8), dp(4))
            val lp = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(36)
            )
            lp.setMargins(dp(4), 0, dp(4), 0)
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
    private fun makePadButton(name: String, w: Int, h: Int): Button {
        val defaultColor = Color.parseColor("#2E2E2E")
        val pressedColor = Color.parseColor("#00C853")
        val btn = Button(this).apply {
            text = name
            textSize = 12f
            isAllCaps = false
            setTextColor(Color.WHITE)
            setBackgroundColor(defaultColor)
            val lp = LinearLayout.LayoutParams(w, h)
            lp.setMargins(dp(4), dp(4), dp(4), dp(4))
            layoutParams = lp

            setOnTouchListener { _, event ->
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        setBackgroundColor(pressedColor)
                        if (hapticEnabled) vibratePhone(15)
                        handleButtonChange(name, true)
                        true
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        setBackgroundColor(defaultColor)
                        handleButtonChange(name, false)
                        true
                    }
                    else -> false
                }
            }
        }
        padButtons[name] = btn
        return btn
    }

    private fun handleButtonChange(name: String, pressed: Boolean) {
        if (!kbMouseMode) {
            val bit = btnBits[name] ?: return
            buttonsMask = if (pressed) {
                buttonsMask or (1 shl bit)
            } else {
                buttonsMask and (1 shl bit).inv()
            }
            updateDpadAxes()
            sendGamepadUpdate()
        } else {
            when (name) {
                "R1" -> { // Left Mouse Click
                    mouseButtonsMask = if (pressed) (mouseButtonsMask or 1) else (mouseButtonsMask and 1.inv())
                    btController.sendMouse(mouseButtonsMask.toByte(), 0, 0)
                }
                "L1" -> { // Right Mouse Click
                    mouseButtonsMask = if (pressed) (mouseButtonsMask or 2) else (mouseButtonsMask and 2.inv())
                    btController.sendMouse(mouseButtonsMask.toByte(), 0, 0)
                }
                else -> {
                    val code = kbKeyMap[name] ?: return
                    if (pressed) pressedKeys.add(code) else pressedKeys.remove(code)
                    btController.sendKeyboard(0, pressedKeys)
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

    private fun sendGamepadUpdate() {
        val lxB = (lxVal * 127f).toInt().coerceIn(-127, 127).toByte()
        val lyB = (lyVal * 127f).toInt().coerceIn(-127, 127).toByte()
        val rxB = (rxVal * 127f).toInt().coerceIn(-127, 127).toByte()
        val ryB = (ryVal * 127f).toInt().coerceIn(-127, 127).toByte()
        btController.sendGamepad(buttonsMask, lxB, lyB, rxB, ryB)
    }

    private fun vibratePhone(durationMs: Long) {
        val vib = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            (getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager).defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
        }
        if (vib.hasVibrator()) {
            val amp = if (vib.hasAmplitudeControl()) 100 else VibrationEffect.DEFAULT_AMPLITUDE
            vib.vibrate(VibrationEffect.createOneShot(durationMs, amp))
        }
    }

    @SuppressLint("MissingPermission")
    private fun makeDiscoverable() {
        btController.start()
        try {
            val intent = Intent(BluetoothAdapter.ACTION_REQUEST_DISCOVERABLE).apply {
                putExtra(BluetoothAdapter.EXTRA_DISCOVERABLE_DURATION, 300)
            }
            startActivity(intent)
            statusText.text = "Visible (5 min) - Ab PC se Add Device karo"
        } catch (_: Exception) {
            statusText.text = "Bluetooth permission check karo"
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
        btController.start()
        val devices = btController.getPairedDevices()
        if (devices.isEmpty()) {
            statusText.text = "Pehle 'Make Visible' dabakar PC se pair karo"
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
        val gyro = sensorManager.getDefaultSensor(Sensor.TYPE_GYROSCOPE)
        val accel = sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        if (gyro != null) {
            sensorManager.registerListener(this, gyro, SensorManager.SENSOR_DELAY_GAME)
        }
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
        val now = System.currentTimeMillis()
        if (now - lastSensorTime < 25L) return // ~40Hz throttle so BT never floods

        if (!kbMouseMode) {
            if (event.sensor.type == Sensor.TYPE_ACCELEROMETER) {
                lastSensorTime = now
                rxVal = (event.values[1] / 6f).coerceIn(-1f, 1f)
                ryVal = ((event.values[0] - 5f) / 6f).coerceIn(-1f, 1f)
                sendGamepadUpdate()
            }
        } else {
            if (hasGyroscope && event.sensor.type == Sensor.TYPE_GYROSCOPE) {
                lastSensorTime = now
                val rawX = -event.values[0]
                val rawY = -event.values[1]
                val dx = if (abs(rawX) > 0.08f) (rawX * 14f).toInt().coerceIn(-35, 35) else 0
                val dy = if (abs(rawY) > 0.08f) (rawY * 14f).toInt().coerceIn(-35, 35) else 0
                if (dx != 0 || dy != 0) {
                    btController.sendMouse(mouseButtonsMask.toByte(), dx.toByte(), dy.toByte())
                }
            } else if (!hasGyroscope && event.sensor.type == Sensor.TYPE_ACCELEROMETER) {
                lastSensorTime = now
                val tiltX = event.values[1]
                val tiltY = event.values[0] - 5f
                val dx = if (abs(tiltX) > 1.2f) (tiltX * 2.5f).toInt().coerceIn(-25, 25) else 0
                val dy = if (abs(tiltY) > 1.2f) (tiltY * 2.5f).toInt().coerceIn(-25, 25) else 0
                if (dx != 0 || dy != 0) {
                    btController.sendMouse(mouseButtonsMask.toByte(), dx.toByte(), dy.toByte())
                }
            }
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    override fun onDestroy() {
        btController.stop()
        super.onDestroy()
    }
}